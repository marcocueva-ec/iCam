package com.icam.app.processing

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.View
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.HeifWriter
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.icam.app.camera.AspectRatioMode
import com.icam.app.camera.CaptureFormat
import com.icam.app.camera.PhotographicStyle
import com.icam.app.camera.PortraitLighting
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object ImageProcessor {

    private val selfieSegmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    /**
     * Builds the unified iPhone 17 Photographic Style ColorMatrix
     * (Apple base color science + Preset + 2D Pad Tone & Color).
     */
    fun buildStyleColorMatrix(
        style: PhotographicStyle,
        tone: Float,
        color: Float
    ): ColorMatrix {
        val result = ColorMatrix()

        // 1. Subtle Apple baseline: clean shadow lift + warm skin preservation
        var rScale = 1.02f
        var gScale = 1.00f
        var bScale = 0.97f
        var contrast = 1.03f
        var brightness = 3f
        var sat = 1.04f

        // 2. Preset adjustments
        when (style) {
            PhotographicStyle.STANDARD -> {}
            PhotographicStyle.AMBER -> {
                rScale = 1.11f; gScale = 1.02f; bScale = 0.87f; sat = 1.08f; brightness = 5f
            }
            PhotographicStyle.GOLD -> {
                rScale = 1.09f; gScale = 1.04f; bScale = 0.89f; sat = 1.12f; contrast = 1.05f
            }
            PhotographicStyle.ROSE_GOLD -> {
                rScale = 1.10f; gScale = 0.96f; bScale = 1.02f; sat = 1.06f; brightness = 6f
            }
            PhotographicStyle.BRIGHT -> {
                rScale = 1.03f; gScale = 1.02f; bScale = 1.00f; contrast = 0.98f; brightness = 16f; sat = 1.10f
            }
            PhotographicStyle.DRAMATIC -> {
                rScale = 1.02f; gScale = 1.00f; bScale = 0.98f; contrast = 1.24f; brightness = -12f; sat = 0.86f
            }
            PhotographicStyle.STARK_BW -> {
                sat = 0.0f; contrast = 1.28f; brightness = -8f
            }
            PhotographicStyle.CINEMATIC -> {
                rScale = 1.05f; gScale = 1.01f; bScale = 0.93f; contrast = 1.12f; brightness = -4f; sat = 0.92f
            }
        }

        // 3. Apply 2D Pad Tone (-1..+1) and Color (-1..+1)
        val finalContrast = (contrast - tone * 0.14f).coerceIn(0.75f, 1.5f)
        val finalBrightness = brightness + tone * 26f
        val finalSat = if (style == PhotographicStyle.STARK_BW) 0f else (sat + color * 0.55f).coerceIn(0f, 1.85f)

        val satMatrix = ColorMatrix().apply { setSaturation(finalSat) }
        result.postConcat(satMatrix)

        val t = (-0.5f * finalContrast + 0.5f) * 255f + finalBrightness
        val toneAndTint = ColorMatrix(
            floatArrayOf(
                rScale * finalContrast, 0f, 0f, 0f, t,
                0f, gScale * finalContrast, 0f, 0f, t,
                0f, 0f, bScale * finalContrast, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
        result.postConcat(toneAndTint)
        return result
    }

    /**
     * Hardware-accelerated live preview grading on TextureView (API 31+).
     */
    fun applyLiveStyleToView(
        view: View?,
        style: PhotographicStyle,
        tone: Float,
        color: Float
    ) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cm = buildStyleColorMatrix(style, tone, color)
        val filter = ColorMatrixColorFilter(cm)
        view.setRenderEffect(RenderEffect.createColorFilterEffect(filter))
    }

    /**
     * Full photo pipeline: EXIF upright -> optional selfie mirror -> exact aspect crop ->
     * optional Portrait ML Kit bokeh & lighting -> Photographic Style -> Save HEIF/JPEG.
     */
    fun processAndSavePhoto(
        context: Context,
        rawBytes: ByteArray,
        format: CaptureFormat,
        aspectRatio: AspectRatioMode,
        style: PhotographicStyle,
        styleTone: Float,
        styleColor: Float,
        isFrontCamera: Boolean,
        mirrorFront: Boolean,
        isPortrait: Boolean,
        portraitFStop: Float,
        portraitLighting: PortraitLighting
    ): Pair<Uri, String>? {
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
        val upright = applyExifOrientation(decoded, rawBytes, isFrontCamera && mirrorFront)
        if (upright !== decoded) decoded.recycle()

        val cropped = cropToAspectRatio(upright, aspectRatio)
        if (cropped !== upright) upright.recycle()

        val afterPortrait = if (isPortrait) {
            val p = applyPortraitBokeh(cropped, portraitFStop, portraitLighting)
            if (p !== cropped) cropped.recycle()
            p
        } else {
            cropped
        }

        val styled = applyStyleToBitmap(afterPortrait, style, styleTone, styleColor)
        if (styled !== afterPortrait) afterPortrait.recycle()

        val saved = saveBitmapToGallery(
            context = context,
            bitmap = styled,
            preferHeif = (format == CaptureFormat.HEIF),
            prefix = if (isPortrait) "ICAM_PORTRAIT" else "ICAM"
        )
        styled.recycle()
        return saved
    }

    private fun applyExifOrientation(bmp: Bitmap, bytes: ByteArray, mirrorX: Boolean): Bitmap {
        val exif = try {
            ExifInterface(ByteArrayInputStream(bytes))
        } catch (_: Exception) {
            null
        }
        val orientation = exif?.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        ) ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        }
        if (mirrorX) {
            matrix.postScale(-1f, 1f)
        }
        if (matrix.isIdentity) return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    }

    private fun cropToAspectRatio(src: Bitmap, mode: AspectRatioMode): Bitmap {
        val targetRatio = mode.ratio // width / height in portrait
        val srcW = src.width
        val srcH = src.height
        val srcRatio = srcW.toFloat() / srcH.toFloat()

        var outW = srcW
        var outH = srcH
        if (srcRatio > targetRatio + 0.01f) {
            outW = (srcH * targetRatio).roundToInt()
        } else if (srcRatio < targetRatio - 0.01f) {
            outH = (srcW / targetRatio).roundToInt()
        }
        // Keep even dimensions for HEIF encoder compatibility
        outW = (outW / 2) * 2
        outH = (outH / 2) * 2
        if (outW == srcW && outH == srcH) return src
        val left = ((srcW - outW) / 2).coerceAtLeast(0)
        val top = ((srcH - outH) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(src, left, top, outW.coerceAtMost(srcW - left), outH.coerceAtMost(srcH - top))
    }

    private fun applyStyleToBitmap(
        src: Bitmap,
        style: PhotographicStyle,
        tone: Float,
        color: Float
    ): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(buildStyleColorMatrix(style, tone, color))
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    /**
     * Real ML Kit Portrait segmentation + optical-style multi-pass bokeh + Apple lighting modes.
     */
    private fun applyPortraitBokeh(
        src: Bitmap,
        fStop: Float,
        lighting: PortraitLighting
    ): Bitmap {
        return try {
            val scale = min(1f, 640f / max(src.width, src.height))
            val segW = max(64, (src.width * scale).roundToInt())
            val segH = max(64, (src.height * scale).roundToInt())
            val smallForSeg = Bitmap.createScaledBitmap(src, segW, segH, true)

            val mask = Tasks.await(selfieSegmenter.process(InputImage.fromBitmap(smallForSeg, 0)))
            smallForSeg.recycle()

            val mw = mask.width
            val mh = mask.height
            val maskPixels = IntArray(mw * mh)
            val buf = mask.buffer
            buf.rewind()
            for (i in maskPixels.indices) {
                val conf = buf.float
                // Smooth feathered alpha around edges
                val alpha = (((conf - 0.35f) / 0.45f).coerceIn(0f, 1f) * 255f).roundToInt()
                maskPixels[i] = Color.argb(alpha, 255, 255, 255)
            }
            val rawMaskBmp = Bitmap.createBitmap(maskPixels, mw, mh, Bitmap.Config.ARGB_8888)
            val smoothMask = fastBoxBlur(rawMaskBmp, 3)
            rawMaskBmp.recycle()

            // Background blur scaled by f/1.4 (strong) .. f/16 (light)
            val blurFactor = ((16f - fStop) / 14.6f).coerceIn(0.05f, 1f)
            val bgScale = 0.22f
            val bgSmallW = max(64, (src.width * bgScale).roundToInt())
            val bgSmallH = max(64, (src.height * bgScale).roundToInt())
            val bgSmall = Bitmap.createScaledBitmap(src, bgSmallW, bgSmallH, true)
            val blurRadius = max(2, (blurFactor * 16f).roundToInt())
            val blurredSmall = fastBoxBlur(bgSmall, blurRadius)
            bgSmall.recycle()

            val result = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            val fullRect = Rect(0, 0, src.width, src.height)

            // Draw background according to Portrait Lighting
            when (lighting) {
                PortraitLighting.STAGE -> {
                    canvas.drawColor(Color.BLACK)
                }
                PortraitLighting.CONTOUR -> {
                    val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply {
                            setScale(0.68f, 0.68f, 0.72f, 1f)
                        })
                    }
                    canvas.drawBitmap(blurredSmall, null, fullRect, bgPaint)
                }
                else -> {
                    canvas.drawBitmap(blurredSmall, null, fullRect, Paint(Paint.FILTER_BITMAP_FLAG))
                }
            }
            blurredSmall.recycle()

            // Composite crisp foreground using feathered mask
            val layerId = canvas.saveLayer(0f, 0f, src.width.toFloat(), src.height.toFloat(), null)
            val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (lighting == PortraitLighting.STUDIO) {
                fgPaint.colorFilter = ColorMatrixColorFilter(
                    ColorMatrix(
                        floatArrayOf(
                            1.06f, 0f, 0f, 0f, 10f,
                            0f, 1.06f, 0f, 0f, 10f,
                            0f, 0f, 1.05f, 0f, 10f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            canvas.drawBitmap(src, 0f, 0f, fgPaint)

            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            canvas.drawBitmap(smoothMask, null, fullRect, maskPaint)
            canvas.restoreToCount(layerId)
            smoothMask.recycle()

            result
        } catch (_: Exception) {
            src
        }
    }

    /**
     * Fast 3-pass separable box blur approximating smooth optical Gaussian bokeh.
     */
    private fun fastBoxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        val r = radius.coerceIn(1, 24)
        val div = r * 2 + 1

        repeat(3) {
            // Horizontal pass
            for (y in 0 until h) {
                var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
                val row = y * w
                for (i in -r..r) {
                    val p = pix[row + i.coerceIn(0, w - 1)]
                    aSum += (p ushr 24) and 0xFF
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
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
            // Vertical pass
            for (x in 0 until w) {
                var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
                for (i in -r..r) {
                    val p = tmp[i.coerceIn(0, h - 1) * w + x]
                    aSum += (p ushr 24) and 0xFF
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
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

    /**
     * Stitches vertical slices captured during a Panorama sweep with smooth feathered blending.
     */
    fun stitchAndSavePanorama(
        context: Context,
        slices: List<Bitmap>,
        style: PhotographicStyle,
        styleTone: Float,
        styleColor: Float
    ): Pair<Uri, String>? {
        if (slices.size < 2) return null
        val h = slices.first().height
        val sliceW = slices.first().width
        val step = max(24, (sliceW * 0.24f).roundToInt())
        val feather = max(12, (step * 0.45f).roundToInt())
        val totalW = sliceW + (slices.size - 1) * step

        val pano = Bitmap.createBitmap(totalW, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pano)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // First full frame
        canvas.drawBitmap(slices[0], 0f, 0f, paint)

        val centerStart = (sliceW - step - feather) / 2
        val stripWidth = step + feather

        for (i in 1 until slices.size) {
            val s = slices[i]
            val srcStrip = Bitmap.createBitmap(
                s,
                centerStart.coerceIn(0, s.width - stripWidth),
                0,
                stripWidth.coerceAtMost(s.width),
                min(h, s.height)
            )
            // Feather left edge smoothly
            val feathered = Bitmap.createBitmap(srcStrip.width, srcStrip.height, Bitmap.Config.ARGB_8888)
            val fc = Canvas(feathered)
            fc.drawBitmap(srcStrip, 0f, 0f, null)
            val gradPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, feather.toFloat(), 0f,
                    Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP
                )
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            fc.drawRect(0f, 0f, feather.toFloat(), srcStrip.height.toFloat(), gradPaint)
            srcStrip.recycle()

            val drawX = (sliceW / 2) + (i - 1) * step - feather / 2
            canvas.drawBitmap(feathered, drawX.toFloat(), 0f, paint)
            feathered.recycle()
        }

        val styled = applyStyleToBitmap(pano, style, styleTone, styleColor)
        pano.recycle()
        val saved = saveBitmapToGallery(context, styled, preferHeif = false, prefix = "ICAM_PANO")
        styled.recycle()
        return saved
    }

    /**
     * Retimes a 60fps MP4 clip to 0.5x smooth slow motion without audio pitch distortion.
     */
    fun retimeVideoToSlowMotion(inputFile: File, outputFile: File): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var videoTrackIndex = -1
            var videoFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    videoFormat = fmt
                    break
                }
            }
            if (videoTrackIndex < 0 || videoFormat == null) return false

            extractor.selectTrack(videoTrackIndex)
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }
            val outTrack = muxer.addTrack(videoFormat)
            muxer.start()

            val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime * 2L
                info.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else 0
                muxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            muxer.stop()
            true
        } catch (_: Exception) {
            false
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        preferHeif: Boolean,
        prefix: String
    ): Pair<Uri, String>? {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        if (preferHeif) {
            try {
                val evenW = (bitmap.width / 2) * 2
                val evenH = (bitmap.height / 2) * 2
                val heifBmp = if (evenW != bitmap.width || evenH != bitmap.height) {
                    Bitmap.createBitmap(bitmap, 0, 0, evenW, evenH)
                } else bitmap

                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "${prefix}_$ts.heic")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/heic")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/iCam")
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                        val writer = HeifWriter.Builder(
                            pfd.fileDescriptor,
                            heifBmp.width,
                            heifBmp.height,
                            HeifWriter.INPUT_MODE_BITMAP
                        ).setQuality(95).build()
                        writer.start()
                        writer.addBitmap(heifBmp)
                        writer.stop(5000)
                        writer.close()
                    }
                    if (heifBmp !== bitmap) heifBmp.recycle()
                    return uri to "HEIF guardado"
                }
                if (heifBmp !== bitmap) heifBmp.recycle()
            } catch (_: Exception) {
                // Fallback transparently to high-quality JPEG
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${prefix}_$ts.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/iCam")
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        context.contentResolver.openOutputStream(uri)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 97, out)
        }
        return uri to if (prefix.contains("PORTRAIT")) "Retrato guardado"
        else if (prefix.contains("PANO")) "Panorámica guardada"
        else "Foto guardada"
    }
}