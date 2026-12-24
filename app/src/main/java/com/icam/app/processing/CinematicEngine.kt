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
import com.icam.app.camera.CinematicClipMetadata
import com.icam.app.camera.PortraitLighting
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

    /**
     * Renders a Cinematic frame with OpticalBokehEngine (Guided Filter + Background Inpainting + Linear Disc Bokeh).
     */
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
        return OpticalBokehEngine.applyAppleOpticalBokeh(
            source = source,
            fStop = meta.fStop,
            lighting = PortraitLighting.NATURAL,
            subjectSharpness = resolved.subjectSharpness,
            backgroundSharpness = resolved.backgroundSharpness,
            focusTarget = resolved.targetType,
            focusX = resolved.focusX,
            focusY = resolved.focusY,
            useStreamSegmenter = useStreamSegmenter
        )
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

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}