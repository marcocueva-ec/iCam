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

    /**
     * Extracts an upright preview frame. If a clean non-destructive master exists for clipName,
     * reads from the clean master so re-editing f-stop or disabling CINE never double-blurs.
     */
    fun extractPreviewFrame(
        context: Context,
        uri: Uri,
        timeMs: Long,
        maxDim: Int = 960,
        clipName: String? = null
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            val origFile = clipName?.let { CinematicMetadataStore.getOriginalFile(context, it) }
            if (origFile != null) {
                retriever.setDataSource(origFile.absolutePath)
            } else {
                retriever.setDataSource(context, uri)
            }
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
        return OpticalBokehEngine.applyAppleOpticalBokeh(
            source = source,
            fStop = meta.fStop,
            lighting = PortraitLighting.NATURAL,
            subjectSharpness = resolved.subjectSharpness,
            backgroundSharpness = resolved.backgroundSharpness,
            focusTarget = resolved.targetType,
            focusX = resolved.focusX,
            focusY = resolved.focusY,
            useStreamSegmenter = useStreamSegmenter,
            strengthScale = 0.35f
        )
    }

    /**
     * Auto-renders a newly recorded Cinematic Mode file into an MP4 with silky 3-pass bokeh
     * and intact original audio track before saving to DCIM/iCam.
     */
    fun renderCinematicFileToMp4(
        context: Context,
        sourceFile: File,
        outputFile: File,
        meta: CinematicClipMetadata,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        return renderSourceToMp4(
            context = context,
            sourceFile = sourceFile,
            sourceUri = null,
            outputFile = outputFile,
            meta = meta,
            onProgress = onProgress,
            isCancelled = isCancelled
        )
    }

    /**
     * Non-destructive Gallery Editor exporter: always renders from the clean master if available.
     */
    fun exportCinematicVideo(
        context: Context,
        sourceUri: Uri,
        meta: CinematicClipMetadata,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): Pair<Uri, String>? {
        val tempOut = File(context.cacheDir, "icam_cine_export_${timestamp()}.mp4")
        return try {
            val origFile = CinematicMetadataStore.getOriginalFile(context, meta.clipName)
            val ok = renderSourceToMp4(
                context = context,
                sourceFile = origFile,
                sourceUri = if (origFile == null) sourceUri else null,
                outputFile = tempOut,
                meta = meta,
                onProgress = { p -> onProgress(p * 0.96f) },
                isCancelled = isCancelled
            )
            if (!ok || !tempOut.exists() || tempOut.length() <= 1024L) return null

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
            CinematicMetadataStore.linkOriginalReference(context, displayName, meta.clipName)
            onProgress(1f)
            savedUri to displayName
        } catch (_: Exception) {
            null
        } finally {
            try { tempOut.delete() } catch (_: Exception) {}
        }
    }

    private fun renderSourceToMp4(
        context: Context,
        sourceFile: File?,
        sourceUri: Uri?,
        outputFile: File,
        meta: CinematicClipMetadata,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean
    ): Boolean {
        val retriever = MediaMetadataRetriever()
        val audioExtractor = MediaExtractor()
        var encoderRef: MediaCodec? = null
        var surfaceRef: android.view.Surface? = null
        var muxerRef: MediaMuxer? = null

        return try {
            if (sourceFile != null) {
                retriever.setDataSource(sourceFile.absolutePath)
            } else if (sourceUri != null) {
                retriever.setDataSource(context, sourceUri)
            } else {
                return false
            }

            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: meta.durationMs.coerceAtLeast(1000L)
            val fps = meta.fps.coerceIn(24, 30)
            val frameStepMs = 1000.0 / fps.toDouble()
            val totalFrames = max(1, (durationMs / frameStepMs).roundToInt())

            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val initScale = min(1f, 1280f / max(rawW, rawH).toFloat())
            val probeW = max(160, (rawW * initScale).roundToInt())
            val probeH = max(160, (rawH * initScale).roundToInt())
            val firstFrame = retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST, probeW, probeH)
                ?: return false
            val outW = ((firstFrame.width / 16) * 16).coerceAtLeast(320)
            val outH = ((firstFrame.height / 16) * 16).coerceAtLeast(320)
            firstFrame.recycle()

            var audioTrackSrcIdx = -1
            var audioFormat: MediaFormat? = null
            try {
                if (sourceFile != null) {
                    audioExtractor.setDataSource(sourceFile.absolutePath)
                } else if (sourceUri != null) {
                    audioExtractor.setDataSource(context, sourceUri, null)
                }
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

            val activeEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoderRef = activeEncoder
            activeEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val activeSurface = activeEncoder.createInputSurface()
            surfaceRef = activeSurface
            activeEncoder.start()

            val activeMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxerRef = activeMuxer
            var muxerStarted = false
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            var outputFrameIndex = 0L
            val frameDurationUs = 1_000_000L / fps.toLong()
            val bufferInfo = MediaCodec.BufferInfo()

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) activeEncoder.signalEndOfInputStream()
                while (true) {
                    val outIdx = activeEncoder.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!endOfStream) break }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerVideoTrack = activeMuxer.addTrack(activeEncoder.outputFormat)
                                if (audioFormat != null) {
                                    muxerAudioTrack = activeMuxer.addTrack(audioFormat)
                                }
                                activeMuxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val encodedData = activeEncoder.getOutputBuffer(outIdx)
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
                            activeEncoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            val dstRect = Rect(0, 0, outW, outH)
            val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)

            for (i in 0 until totalFrames) {
                if (isCancelled()) return false
                val tMs = (i * frameStepMs).toLong().coerceAtMost(durationMs)
                val srcFrame = retriever.getScaledFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, outW, outH)
                if (srcFrame != null) {
                    val rendered = renderCinematicFrame(srcFrame, meta, tMs, useStreamSegmenter = true)
                    srcFrame.recycle()
                    val canvas = activeSurface.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLACK)
                        canvas.drawBitmap(rendered, null, dstRect, drawPaint)
                    } finally {
                        activeSurface.unlockCanvasAndPost(canvas)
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

            if (muxerStarted) activeMuxer.stop()
            activeMuxer.release()
            muxerRef = null
            onProgress(1f)
            true
        } catch (_: Exception) {
            false
        } finally {
            try { encoderRef?.stop() } catch (_: Exception) {}
            try { encoderRef?.release() } catch (_: Exception) {}
            try { surfaceRef?.release() } catch (_: Exception) {}
            try { muxerRef?.release() } catch (_: Exception) {}
            try { retriever.release() } catch (_: Exception) {}
            try { audioExtractor.release() } catch (_: Exception) {}
        }
    }

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}