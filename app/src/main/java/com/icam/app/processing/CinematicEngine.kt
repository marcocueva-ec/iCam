package com.icam.app.processing

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.icam.app.camera.CinematicClipMetadata
import com.icam.app.camera.FocusTargetType
import com.icam.app.camera.TrackedFace
import com.icam.app.data.CinematicMetadataStore
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object CinematicEngine {

    private val faceDetector by lazy {
        val opts = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .enableTracking()
            .setMinFaceSize(0.08f)
            .build()
        FaceDetection.getClient(opts)
    }

    private val streamSegmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    private val singleSegmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    fun detectFacesFromBitmap(
        frame: Bitmap,
        lockedFaceId: Int?,
        focusX: Float,
        focusY: Float,
        isFocusOnBackground: Boolean
    ): List<TrackedFace> {
        return try {
            val faces = Tasks.await(faceDetector.process(InputImage.fromBitmap(frame, 0)))
            if (faces.isEmpty()) return emptyList()

            val w = frame.width.toFloat().coerceAtLeast(1f)
            val h = frame.height.toFloat().coerceAtLeast(1f)

            val mapped = faces.mapIndexed { idx, f ->
                val b = f.boundingBox
                TrackedFace(
                    trackingId = f.trackingId ?: (idx + 1),
                    left = (b.left / w).coerceIn(0f, 1f),
                    top = (b.top / h).coerceIn(0f, 1f),
                    right = (b.right / w).coerceIn(0f, 1f),
                    bottom = (b.bottom / h).coerceIn(0f, 1f)
                )
            }

            if (isFocusOnBackground) {
                return mapped.map { it.copy(isPrimaryFocus = false, isLocked = false) }
            }

            val lockedMatch = if (lockedFaceId != null) {
                mapped.firstOrNull { it.trackingId == lockedFaceId }
            } else null

            val primaryId = lockedMatch?.trackingId ?: mapped.minByOrNull {
                hypot((it.centerX - focusX).toDouble(), (it.centerY - focusY).toDouble())
            }?.trackingId

            mapped.map { tf ->
                val isPrimary = tf.trackingId == primaryId
                tf.copy(
                    isPrimaryFocus = isPrimary,
                    isLocked = isPrimary && (lockedFaceId != null && tf.trackingId == lockedFaceId)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Generates a lightweight real-time bokeh overlay (transparent over the in-focus subject/plane
     * so the crisp 60fps TextureView shines through, blurred over out-of-focus depth).
     */
    fun renderLiveBokehOverlay(
        frame: Bitmap,
        fStop: Float,
        focusTarget: FocusTargetType,
        focusX: Float,
        focusY: Float
    ): Bitmap? {
        if (fStop >= 15.5f) return null
        val w = frame.width
        val h = frame.height
        val depthStrength = ((16f - fStop) / 14f).coerceIn(0.08f, 1f)
        val radius = max(2, (depthStrength * 11f).roundToInt())

        val blurred = fastBoxBlur(frame, radius)
        val overlay = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(overlay)
        val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Try ML Kit fast stream segmentation for human subjects
        var maskBmp: Bitmap? = null
        var hasSubject = false
        if (focusTarget != FocusTargetType.POINT) {
            try {
                val mask = Tasks.await(streamSegmenter.process(InputImage.fromBitmap(frame, 0)))
                val mw = mask.width
                val mh = mask.height
                val buf = mask.buffer
                buf.rewind()
                val pixels = IntArray(mw * mh)
                var fgCount = 0
                for (i in pixels.indices) {
                    val conf = buf.float
                    if (conf > 0.5f) fgCount++
                    val alpha = (((conf - 0.35f) / 0.42f).coerceIn(0f, 1f) * 255f).roundToInt()
                    pixels[i] = Color.argb(alpha, 255, 255, 255)
                }
                val ratio = fgCount.toFloat() / pixels.size.toFloat()
                if (ratio in 0.03f..0.92f) {
                    hasSubject = true
                    val raw = Bitmap.createBitmap(pixels, mw, mh, Bitmap.Config.ARGB_8888)
                    maskBmp = fastBoxBlur(raw, 2)
                    raw.recycle()
                }
            } catch (_: Exception) {
                hasSubject = false
            }
        }

        val fullRect = Rect(0, 0, w, h)
        if (hasSubject && maskBmp != null) {
            val layer = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
            canvas.drawBitmap(blurred, null, fullRect, filterPaint)
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                // Subject in focus -> cut out subject (DST_OUT) so live sharp subject shows through
                // Background in focus -> keep only subject blurred (DST_IN) so live sharp background shows through
                xfermode = PorterDuffXfermode(
                    if (focusTarget == FocusTargetType.BACKGROUND) PorterDuff.Mode.DST_IN
                    else PorterDuff.Mode.DST_OUT
                )
            }
            canvas.drawBitmap(maskBmp, null, fullRect, maskPaint)
            canvas.restoreToCount(layer)
            maskBmp.recycle()
        } else {
            // Object / scene Rack Focus: radial transparent sharp window around tapped focus point
            val layer = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
            canvas.drawBitmap(blurred, null, fullRect, filterPaint)
            val cx = focusX.coerceIn(0.08f, 0.92f) * w
            val cy = focusY.coerceIn(0.08f, 0.92f) * h
            val sharpR = max(w, h) * (0.24f + (1f - depthStrength) * 0.25f)
            val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx, cy, sharpR,
                    intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), cutPaint)
            canvas.restoreToCount(layer)
        }

        blurred.recycle()
        return overlay
    }

    fun extractPreviewFrame(
        context: Context,
        uri: Uri,
        timeMs: Long,
        maxDim: Int = 960
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val scale = min(1f, maxDim.toFloat() / max(rawW, rawH).toFloat())
            val targetW = max(160, (rawW * scale).roundToInt())
            val targetH = max(160, (rawH * scale).roundToInt())
            retriever.getScaledFrameAtTime(
                timeMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST,
                targetW,
                targetH
            )
        } catch (_: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    fun renderCinematicFrame(
        source: Bitmap,
        meta: CinematicClipMetadata,
        timeMs: Long,
        useStreamSegmenter: Boolean = false
    ): Bitmap {
        if (!meta.cinematicEnabled || meta.fStop >= 15.8f) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val resolved = CinematicMetadataStore.resolveFocusAt(meta, timeMs)
        val depthStrength = ((16f - meta.fStop) / 14f).coerceIn(0.04f, 1f)
        val maxBlurRadius = max(2, (depthStrength * 16f).roundToInt())

        val w = source.width
        val h = source.height

        val segScale = min(1f, 320f / max(w, h).toFloat())
        val segW = max(64, (w * segScale).roundToInt())
        val segH = max(64, (h * segScale).roundToInt())
        val smallSeg = Bitmap.createScaledBitmap(source, segW, segH, true)

        var smoothMask: Bitmap? = null
        try {
            val segmenter = if (useStreamSegmenter) streamSegmenter else singleSegmenter
            val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(smallSeg, 0)))
            val mw = mask.width
            val mh = mask.height
            val buf = mask.buffer
            buf.rewind()
            val pixels = IntArray(mw * mh)
            var fgCount = 0
            for (i in pixels.indices) {
                val conf = buf.float
                if (conf > 0.5f) fgCount++
                val alpha = (((conf - 0.34f) / 0.44f).coerceIn(0f, 1f) * 255f).roundToInt()
                pixels[i] = Color.argb(alpha, 255, 255, 255)
            }
            val subjectRatio = fgCount.toFloat() / pixels.size.toFloat()
            if (subjectRatio > 0.025f && subjectRatio < 0.94f) {
                val rawMask = Bitmap.createBitmap(pixels, mw, mh, Bitmap.Config.ARGB_8888)
                smoothMask = fastBoxBlur(rawMask, 2)
                rawMask.recycle()
            }
        } catch (_: Exception) {
            smoothMask = null
        } finally {
            smallSeg.recycle()
        }

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val fullRect = Rect(0, 0, w, h)
        val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        if (smoothMask != null && resolved.targetType != FocusTargetType.POINT) {
            val bgBlurAmount = (1f - resolved.backgroundSharpness).coerceIn(0f, 1f)
            val fgBlurAmount = (1f - resolved.subjectSharpness).coerceIn(0f, 1f)

            if (bgBlurAmount > 0.05f) {
                val r = max(1, (maxBlurRadius * bgBlurAmount).roundToInt())
                val blurredBg = createBlurredCopy(source, r)
                canvas.drawBitmap(blurredBg, null, fullRect, filterPaint)
                blurredBg.recycle()
            } else {
                canvas.drawBitmap(source, 0f, 0f, filterPaint)
            }

            val layerId = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
            if (fgBlurAmount > 0.05f) {
                val r = max(1, (maxBlurRadius * fgBlurAmount).roundToInt())
                val blurredFg = createBlurredCopy(source, r)
                canvas.drawBitmap(blurredFg, null, fullRect, filterPaint)
                blurredFg.recycle()
            } else {
                canvas.drawBitmap(source, 0f, 0f, filterPaint)
            }
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            canvas.drawBitmap(smoothMask, null, fullRect, maskPaint)
            canvas.restoreToCount(layerId)
            smoothMask.recycle()
            return result
        }

        smoothMask?.recycle()

        val blurredFull = createBlurredCopy(source, maxBlurRadius)
        canvas.drawBitmap(blurredFull, null, fullRect, filterPaint)
        blurredFull.recycle()

        val focusPx = resolved.focusX.coerceIn(0.05f, 0.95f) * w
        val focusPy = resolved.focusY.coerceIn(0.05f, 0.95f) * h
        val sharpRadius = max(w, h) * (0.20f + (1f - depthStrength) * 0.28f)

        val layerId = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        canvas.drawBitmap(source, 0f, 0f, filterPaint)
        val radialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                focusPx, focusPy, sharpRadius,
                intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), radialPaint)
        canvas.restoreToCount(layerId)
        return result
    }

    fun exportCinematicVideo(
        context: Context,
        sourceUri: Uri,
        meta: CinematicClipMetadata,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): Pair<Uri, String>? {
        val retriever = MediaMetadataRetriever()
        val audioExtractor = MediaExtractor()
        var encoder: MediaCodec? = null
        var inputSurface: android.view.Surface? = null
        var muxer: MediaMuxer? = null
        val tempOut = File(context.cacheDir, "icam_cine_export_${timestamp()}.mp4")

        return try {
            retriever.setDataSource(context, sourceUri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: meta.durationMs.coerceAtLeast(1000L)
            val fps = meta.fps.coerceIn(24, 30)
            val frameStepMs = 1000.0 / fps.toDouble()
            val totalFrames = max(1, (durationMs / frameStepMs).roundToInt())

            val firstFrame = extractPreviewFrame(context, sourceUri, 0L, maxDim = 1280) ?: return null
            val outW = ((firstFrame.width / 16) * 16).coerceAtLeast(320)
            val outH = ((firstFrame.height / 16) * 16).coerceAtLeast(320)
            firstFrame.recycle()

            var audioTrackSrcIdx = -1
            var audioFormat: MediaFormat? = null
            try {
                audioExtractor.setDataSource(context, sourceUri, null)
                for (i in 0 until audioExtractor.trackCount) {
                    val fmt = audioExtractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackSrcIdx = i
                        audioFormat = fmt
                        break
                    }
                }
            } catch (_: Exception) {}

            val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 16_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = encoder.createInputSurface()
            encoder.start()

            val activeMuxer = MediaMuxer(tempOut.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer
            var muxerStarted = false
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            var outputFrameIndex = 0L
            val frameDurationUs = 1_000_000L / fps.toLong()
            val bufferInfo = MediaCodec.BufferInfo()

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) encoder.signalEndOfInputStream()
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!endOfStream) break }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerVideoTrack = activeMuxer.addTrack(encoder.outputFormat)
                                if (audioFormat != null) {
                                    muxerAudioTrack = activeMuxer.addTrack(audioFormat)
                                }
                                activeMuxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val encodedData = encoder.getOutputBuffer(outIdx)
                            if (encodedData != null && bufferInfo.size > 0 &&
                                (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                muxerStarted
                            ) {
                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                bufferInfo.presentationTimeUs = outputFrameIndex * frameDurationUs
                                outputFrameIndex++
                                activeMuxer.writeSampleData(muxerVideoTrack, encodedData, bufferInfo)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            val dstRect = Rect(0, 0, outW, outH)
            val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)

            for (i in 0 until totalFrames) {
                if (isCancelled()) return null
                val tMs = (i * frameStepMs).toLong().coerceAtMost(durationMs)
                val srcFrame = retriever.getScaledFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, outW, outH)
                if (srcFrame != null) {
                    val rendered = renderCinematicFrame(srcFrame, meta, tMs, useStreamSegmenter = true)
                    srcFrame.recycle()
                    val canvas = inputSurface.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLACK)
                        canvas.drawBitmap(rendered, null, dstRect, drawPaint)
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }
                    rendered.recycle()
                    drainEncoder(endOfStream = false)
                }
                onProgress(((i + 1).toFloat() / totalFrames.toFloat()) * 0.92f)
            }

            drainEncoder(endOfStream = true)

            if (muxerStarted && muxerAudioTrack >= 0 && audioTrackSrcIdx >= 0) {
                try {
                    audioExtractor.selectTrack(audioTrackSrcIdx)
                    val audioBuf = ByteBuffer.allocate(512 * 1024)
                    val audioInfo = MediaCodec.BufferInfo()
                    val maxAudioUs = durationMs * 1000L
                    while (true) {
                        val sz = audioExtractor.readSampleData(audioBuf, 0)
                        if (sz < 0) break
                        val sampleUs = audioExtractor.sampleTime
                        if (sampleUs > maxAudioUs) break
                        audioInfo.offset = 0
                        audioInfo.size = sz
                        audioInfo.presentationTimeUs = sampleUs.coerceAtLeast(0L)
                        audioInfo.flags = if ((audioExtractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else 0
                        activeMuxer.writeSampleData(muxerAudioTrack, audioBuf, audioInfo)
                        audioExtractor.advance()
                    }
                } catch (_: Exception) {}
            }

            onProgress(0.97f)
            if (muxerStarted) activeMuxer.stop()
            activeMuxer.release()
            muxer = null

            val displayName = "ICAM_CINE_EDIT_${timestamp()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/iCam")
            }
            val savedUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            context.contentResolver.openOutputStream(savedUri)?.use { out ->
                tempOut.inputStream().use { inp -> inp.copyTo(out) }
            }
            CinematicMetadataStore.save(context, meta.copy(clipName = displayName))
            onProgress(1f)
            savedUri to displayName
        } catch (_: Exception) {
            null
        } finally {
            try { encoder?.stop() } catch (_: Exception) {}
            try { encoder?.release() } catch (_: Exception) {}
            try { inputSurface?.release() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            try { retriever.release() } catch (_: Exception) {}
            try { audioExtractor.release() } catch (_: Exception) {}
            try { tempOut.delete() } catch (_: Exception) {}
        }
    }

    private fun createBlurredCopy(src: Bitmap, radius: Int): Bitmap {
        val scale = 0.25f
        val sw = max(64, (src.width * scale).roundToInt())
        val sh = max(64, (src.height * scale).roundToInt())
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val blurred = fastBoxBlur(small, radius)
        small.recycle()
        return blurred
    }

    private fun fastBoxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        val r = radius.coerceIn(1, 24)
        val div = r * 2 + 1

        repeat(3) {
            for (y in 0 until h) {
                var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
                val row = y * w
                for (i in -r..r) {
                    val p = pix[row + i.coerceIn(0, w - 1)]
                    aSum += (p ushr 24) and 0xFF; rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF; bSum += p and 0xFF
                }
                for (x in 0 until w) {
                    tmp[row + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val addP = pix[row + (x + r + 1).coerceIn(0, w - 1)]
                    val remP = pix[row + (x - r).coerceIn(0, w - 1)]
                    aSum += ((addP ushr 24) and 0xFF) - ((remP ushr 24) and 0xFF)
                    rSum += ((addP ushr 16) and 0xFF) - ((remP ushr 16) and 0xFF)
                    gSum += ((addP ushr 8) and 0xFF) - ((remP ushr 8) and 0xFF)
                    bSum += (addP and 0xFF) - (remP and 0xFF)
                }
            }
            for (x in 0 until w) {
                var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
                for (i in -r..r) {
                    val p = tmp[i.coerceIn(0, h - 1) * w + x]
                    aSum += (p ushr 24) and 0xFF; rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF; bSum += p and 0xFF
                }
                for (y in 0 until h) {
                    pix[y * w + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val addP = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                    val remP = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                    aSum += ((addP ushr 24) and 0xFF) - ((remP ushr 24) and 0xFF)
                    rSum += ((addP ushr 16) and 0xFF) - ((remP ushr 16) and 0xFF)
                    gSum += ((addP ushr 8) and 0xFF) - ((remP ushr 8) and 0xFF)
                    bSum += (addP and 0xFF) - (remP and 0xFF)
                }
            }
        }
        return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}