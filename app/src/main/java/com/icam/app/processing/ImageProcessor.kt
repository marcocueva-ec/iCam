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
import com.icam.app.camera.*
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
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

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    fun buildStyleColorMatrix(
        style: PhotographicStyle,
        tone: Float,
        color: Float,
        palette: Float,
        isLogPreview: Boolean = false
    ): ColorMatrix {
        if (isLogPreview) {
            val logMat = ColorMatrix().apply { setSaturation(0.55f) }
            val c = 0.76f
            val t = (-0.5f * c + 0.5f) * 255f + 12f
            logMat.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            return logMat
        }

        val result = ColorMatrix()
        val p = palette.coerceIn(0f, 1f)

        val baseR = 1.02f; val baseG = 1.00f; val baseB = 0.98f
        val baseContrast = 1.03f; val baseBright = 3f; val baseSat = 1.04f

        var targetR = baseR; var targetG = baseG; var targetB = baseB
        var targetContrast = baseContrast; var targetBright = baseBright; var targetSat = baseSat

        when (style) {
            PhotographicStyle.STANDARD -> {}
            PhotographicStyle.NEUTRAL -> {
                targetR = 0.99f; targetG = 1.00f; targetB = 1.02f; targetContrast = 1.00f; targetSat = 0.96f; targetBright = 2f
            }
            PhotographicStyle.AMBER -> {
                targetR = 1.11f; targetG = 1.02f; targetB = 0.87f; targetSat = 1.08f; targetBright = 5f
            }
            PhotographicStyle.GOLD -> {
                targetR = 1.09f; targetG = 1.04f; targetB = 0.88f; targetSat = 1.12f; targetContrast = 1.05f
            }
            PhotographicStyle.ROSE_GOLD -> {
                targetR = 1.10f; targetG = 0.96f; targetB = 1.02f; targetSat = 1.06f; targetBright = 6f
            }
            PhotographicStyle.BRIGHT -> {
                targetR = 1.03f; targetG = 1.02f; targetB = 1.00f; targetContrast = 0.98f; targetBright = 16f; targetSat = 1.10f
            }
            PhotographicStyle.DRAMATIC -> {
                targetR = 1.02f; targetG = 1.00f; targetB = 0.98f; targetContrast = 1.24f; targetBright = -12f; targetSat = 0.86f
            }
            PhotographicStyle.STARK_BW -> {
                targetSat = 0.0f; targetContrast = 1.28f; targetBright = -8f
            }
        }

        val rScale = lerp(baseR, targetR, p)
        val gScale = lerp(baseG, targetG, p)
        val bScale = lerp(baseB, targetB, p)
        val contrast = lerp(baseContrast, targetContrast, p)
        val brightness = lerp(baseBright, targetBright, p)
        val sat = lerp(baseSat, targetSat, p)

        val finalContrast = (contrast - tone * 0.16f).coerceIn(0.75f, 1.5f)
        val finalBrightness = brightness + tone * 26f
        val finalSat = if (style == PhotographicStyle.STARK_BW && p > 0.5f) 0f
        else (sat + color * 0.55f).coerceIn(0f, 1.85f)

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

    fun applyLiveStyleToView(
        view: View?,
        style: PhotographicStyle,
        tone: Float,
        color: Float,
        palette: Float,
        isLogPreview: Boolean
    ) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val cm = buildStyleColorMatrix(style, tone, color, palette, isLogPreview)
        view.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm)))
    }

    fun processAndSavePhoto(
        context: Context,
        rawBytes: ByteArray,
        format: CaptureFormat,
        aspectRatio: AspectRatioMode,
        style: PhotographicStyle,
        styleTone: Float,
        styleColor: Float,
        stylePalette: Float,
        isFrontCamera: Boolean,
        mirrorFront: Boolean,
        isPortrait: Boolean,
        portraitFStop: Float,
        portraitLighting: PortraitLighting
    ): Triple<Uri, String, String>? {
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

        val styled = applyStyleToBitmap(afterPortrait, style, styleTone, styleColor, stylePalette)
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

    /**
     * Smart HDR Exposure Fusion: merges 3 bracketed exposures (-1.5 EV, 0 EV, +1.3 EV)
     * using well-exposedness Gaussian weights so skies stay detailed and shadows open up cleanly.
     */
    fun processAndSaveHdrPhoto(
        context: Context,
        framesBytes: List<ByteArray>,
        format: CaptureFormat,
        aspectRatio: AspectRatioMode,
        style: PhotographicStyle,
        styleTone: Float,
        styleColor: Float,
        stylePalette: Float,
        isFrontCamera: Boolean,
        mirrorFront: Boolean,
        isPortrait: Boolean,
        portraitFStop: Float,
        portraitLighting: PortraitLighting
    ): Triple<Uri, String, String>? {
        if (framesBytes.size < 2) {
            return processAndSavePhoto(
                context, framesBytes.first(), format, aspectRatio, style, styleTone, styleColor,
                stylePalette, isFrontCamera, mirrorFront, isPortrait, portraitFStop, portraitLighting
            )
        }

        var w = 0
        var h = 0
        var rAcc: FloatArray? = null
        var gAcc: FloatArray? = null
        var bAcc: FloatArray? = null
        var wAcc: FloatArray? = null
        var rowPix: IntArray? = null

        for (raw in framesBytes) {
            val decoded = decodeSafeForFusion(raw, maxLongEdge = 2800) ?: continue
            val upright = applyExifOrientation(decoded, raw, isFrontCamera && mirrorFront)
            if (upright !== decoded) decoded.recycle()
            val cropped = cropToAspectRatio(upright, aspectRatio)
            if (cropped !== upright) upright.recycle()

            val working = if (w == 0) {
                w = cropped.width
                h = cropped.height
                val total = w * h
                rAcc = FloatArray(total)
                gAcc = FloatArray(total)
                bAcc = FloatArray(total)
                wAcc = FloatArray(total)
                rowPix = IntArray(total)
                cropped
            } else if (cropped.width != w || cropped.height != h) {
                val scaled = Bitmap.createScaledBitmap(cropped, w, h, true)
                cropped.recycle()
                scaled
            } else {
                cropped
            }

            val pix = rowPix!!
            working.getPixels(pix, 0, w, 0, 0, w, h)
            working.recycle()

            val rA = rAcc!!; val gA = gAcc!!; val bA = bAcc!!; val wA = wAcc!!
            for (i in pix.indices) {
                val p = pix[i]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                val diff = lum - 0.50f
                // Gaussian well-exposedness weight (sigma = 0.23)
                val weight = (exp(-(diff * diff) / 0.1058f) + 0.04f)
                rA[i] += r * weight
                gA[i] += g * weight
                bA[i] += b * weight
                wA[i] += weight
            }
        }

        if (w == 0 || h == 0 || rAcc == null) return null

        val outPix = rowPix!!
        val rA = rAcc; val gA = gAcc!!; val bA = bAcc!!; val wA = wAcc!!
        for (i in outPix.indices) {
            val inv = 1f / wA[i].coerceAtLeast(0.001f)
            val r = (rA[i] * inv).roundToInt().coerceIn(0, 255)
            val g = (gA[i] * inv).roundToInt().coerceIn(0, 255)
            val b = (bA[i] * inv).roundToInt().coerceIn(0, 255)
            outPix[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        var fused = Bitmap.createBitmap(outPix, w, h, Bitmap.Config.ARGB_8888)
        if (isPortrait) {
            val p = applyPortraitBokeh(fused, portraitFStop, portraitLighting)
            if (p !== fused) fused.recycle()
            fused = p
        }
        val styled = applyStyleToBitmap(fused, style, styleTone, styleColor, stylePalette)
        if (styled !== fused) fused.recycle()

        val saved = saveBitmapToGallery(
            context = context,
            bitmap = styled,
            preferHeif = (format == CaptureFormat.HEIF),
            prefix = if (isPortrait) "ICAM_PORTRAIT_HDR" else "ICAM_HDR"
        )
        styled.recycle()
        return saved
    }

    /**
     * Night Mode Multi-Frame Stacking with motion/ghost rejection and gentle shadow lift.
     */
    fun processAndSaveNightPhoto(
        context: Context,
        framesBytes: List<ByteArray>,
        format: CaptureFormat,
        aspectRatio: AspectRatioMode,
        style: PhotographicStyle,
        styleTone: Float,
        styleColor: Float,
        stylePalette: Float,
        isFrontCamera: Boolean,
        mirrorFront: Boolean
    ): Triple<Uri, String, String>? {
        if (framesBytes.isEmpty()) return null

        var w = 0
        var h = 0
        var refPix: IntArray? = null
        var rAcc: FloatArray? = null
        var gAcc: FloatArray? = null
        var bAcc: FloatArray? = null
        var wAcc: FloatArray? = null
        var curPix: IntArray? = null

        for ((idx, raw) in framesBytes.withIndex()) {
            val decoded = decodeSafeForFusion(raw, maxLongEdge = 2600) ?: continue
            val upright = applyExifOrientation(decoded, raw, isFrontCamera && mirrorFront)
            if (upright !== decoded) decoded.recycle()
            val cropped = cropToAspectRatio(upright, aspectRatio)
            if (cropped !== upright) upright.recycle()

            val working = if (w == 0) {
                w = cropped.width
                h = cropped.height
                val total = w * h
                refPix = IntArray(total)
                curPix = IntArray(total)
                rAcc = FloatArray(total)
                gAcc = FloatArray(total)
                bAcc = FloatArray(total)
                wAcc = FloatArray(total)
                cropped
            } else if (cropped.width != w || cropped.height != h) {
                val scaled = Bitmap.createScaledBitmap(cropped, w, h, true)
                cropped.recycle()
                scaled
            } else {
                cropped
            }

            val pix = if (idx == 0) refPix!! else curPix!!
            working.getPixels(pix, 0, w, 0, 0, w, h)
            working.recycle()

            val rA = rAcc!!; val gA = gAcc!!; val bA = bAcc!!; val wA = wAcc!!
            val ref = refPix!!
            for (i in pix.indices) {
                val p = pix[i]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val weight = if (idx == 0) {
                    1.2f
                } else {
                    val rp = ref[i]
                    val dr = abs(r - ((rp ushr 16) and 0xFF))
                    val dg = abs(g - ((rp ushr 8) and 0xFF))
                    val db = abs(b - (rp and 0xFF))
                    val diff = (dr + dg + db) / 3f
                    // Reject moving pixels to prevent ghosting while stacking static noise away
                    if (diff < 22f) 1.0f else if (diff < 45f) 0.35f else 0.05f
                }
                rA[i] += r * weight
                gA[i] += g * weight
                bA[i] += b * weight
                wA[i] += weight
            }
        }

        if (w == 0 || h == 0 || rAcc == null) return null

        val outPix = curPix!!
        val rA = rAcc; val gA = gAcc!!; val bA = bAcc!!; val wA = wAcc!!
        // Soft S-curve shadow lift tuned for low-light Night Mode
        for (i in outPix.indices) {
            val inv = 1f / wA[i].coerceAtLeast(0.001f)
            val rf = liftShadow((rA[i] * inv) / 255f)
            val gf = liftShadow((gA[i] * inv) / 255f)
            val bf = liftShadow((bA[i] * inv) / 255f)
            val r = (rf * 255f).roundToInt().coerceIn(0, 255)
            val g = (gf * 255f).roundToInt().coerceIn(0, 255)
            val b = (bf * 255f).roundToInt().coerceIn(0, 255)
            outPix[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val nightBmp = Bitmap.createBitmap(outPix, w, h, Bitmap.Config.ARGB_8888)
        val styled = applyStyleToBitmap(nightBmp, style, styleTone, styleColor, stylePalette)
        if (styled !== nightBmp) nightBmp.recycle()

        val saved = saveBitmapToGallery(
            context = context,
            bitmap = styled,
            preferHeif = (format == CaptureFormat.HEIF),
            prefix = "ICAM_NIGHT"
        )
        styled.recycle()
        return saved
    }

    private fun liftShadow(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        // Lifts dark shadows smoothly while rolling off highlights cleanly
        return (x + 0.18f * x * (1f - x) * (1f - x) * 2.4f).coerceIn(0f, 1f)
    }

    private fun decodeSafeForFusion(bytes: ByteArray, maxLongEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longEdge = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longEdge / sample > maxLongEdge) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /**
     * Full non-destructive Photo Editor renderer (Gallery -> Edit Photo).
     */
    fun renderEditedPhoto(source: Bitmap, params: PhotoEditParams): Bitmap {
        var working = if (params.cropAspect != null) {
            cropToAspectRatio(source, params.cropAspect)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }

        if (params.portraitEnabled) {
            val p = applyPortraitBokeh(working, params.portraitFStop, params.portraitLighting)
            if (p !== working) working.recycle()
            working = p
        }

        // Apply Photographic Style + manual Exposure/Contrast/Warmth/Saturation
        val cm = buildStyleColorMatrix(params.style, params.styleTone, params.styleColor, params.stylePalette)
        val extraSat = (1f + params.saturation * 0.65f).coerceIn(0f, 2f)
        if (abs(params.saturation) > 0.01f) {
            cm.postConcat(ColorMatrix().apply { setSaturation(extraSat) })
        }

        val c = (1f + params.contrast * 0.45f).coerceIn(0.55f, 1.65f)
        val expShift = params.exposure * 55f
        val rWarm = 1f + params.warmth * 0.14f
        val bWarm = 1f - params.warmth * 0.14f
        val t = (-0.5f * c + 0.5f) * 255f + expShift

        cm.postConcat(
            ColorMatrix(
                floatArrayOf(
                    rWarm * c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, bWarm * c, 0f, t,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )

        val graded = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(graded)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(working, 0f, 0f, paint)
        working.recycle()

        // Apply Shadows & Highlights curve if modified
        if (abs(params.shadows) > 0.02f || abs(params.highlights) > 0.02f) {
            val w = graded.width
            val h = graded.height
            val pix = IntArray(w * h)
            graded.getPixels(pix, 0, w, 0, 0, w, h)
            val sAmt = params.shadows
            val hAmt = params.highlights
            val lut = IntArray(256) { i ->
                val x = i / 255f
                val shadowWeight = (1f - x) * (1f - x)
                val highWeight = x * x
                val y = (x + sAmt * 0.28f * shadowWeight * x * 2.5f + hAmt * 0.24f * highWeight * (1f - x) * 2.5f)
                    .coerceIn(0f, 1f)
                (y * 255f).roundToInt().coerceIn(0, 255)
            }
            for (i in pix.indices) {
                val p = pix[i]
                val a = (p ushr 24) and 0xFF
                val r = lut[(p ushr 16) and 0xFF]
                val g = lut[(p ushr 8) and 0xFF]
                val b = lut[p and 0xFF]
                pix[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            graded.setPixels(pix, 0, w, 0, 0, w, h)
        }
        return graded
    }

    private fun applyExifOrientation(bmp: Bitmap, bytes: ByteArray, mirrorX: Boolean): Bitmap {
        val exif = try { ExifInterface(ByteArrayInputStream(bytes)) } catch (_: Exception) { null }
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        }
        if (mirrorX) matrix.postScale(-1f, 1f)
        if (matrix.isIdentity) return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    }

    private fun cropToAspectRatio(src: Bitmap, mode: AspectRatioMode): Bitmap {
        val targetRatio = mode.ratio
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
        color: Float,
        palette: Float
    ): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(buildStyleColorMatrix(style, tone, color, palette))
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    fun applyPortraitBokeh(src: Bitmap, fStop: Float, lighting: PortraitLighting): Bitmap {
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
                val alpha = (((conf - 0.35f) / 0.45f).coerceIn(0f, 1f) * 255f).roundToInt()
                maskPixels[i] = Color.argb(alpha, 255, 255, 255)
            }
            val rawMaskBmp = Bitmap.createBitmap(maskPixels, mw, mh, Bitmap.Config.ARGB_8888)
            val smoothMask = fastBoxBlur(rawMaskBmp, 3)
            rawMaskBmp.recycle()

            val blurFactor = ((16f - fStop) / 14.6f).coerceIn(0.05f, 1f)
            val bgScale = 0.22f
            val bgSmall = Bitmap.createScaledBitmap(src, max(64, (src.width * bgScale).roundToInt()), max(64, (src.height * bgScale).roundToInt()), true)
            val blurredSmall = fastBoxBlur(bgSmall, max(2, (blurFactor * 16f).roundToInt()))
            bgSmall.recycle()

            val result = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            val fullRect = Rect(0, 0, src.width, src.height)

            when (lighting) {
                PortraitLighting.STAGE -> canvas.drawColor(Color.BLACK)
                PortraitLighting.CONTOUR -> {
                    val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.68f, 0.68f, 0.72f, 1f) })
                    }
                    canvas.drawBitmap(blurredSmall, null, fullRect, bgPaint)
                }
                else -> canvas.drawBitmap(blurredSmall, null, fullRect, Paint(Paint.FILTER_BITMAP_FLAG))
            }
            blurredSmall.recycle()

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

    fun stitchAndSavePanorama(
        context: Context,
        slices: List<Bitmap>,
        style: PhotographicStyle,
        styleTone: Float,
        styleColor: Float,
        stylePalette: Float
    ): Triple<Uri, String, String>? {
        if (slices.size < 2) return null
        val h = slices.first().height
        val sliceW = slices.first().width
        val step = max(24, (sliceW * 0.24f).roundToInt())
        val feather = max(12, (step * 0.45f).roundToInt())
        val totalW = sliceW + (slices.size - 1) * step

        val pano = Bitmap.createBitmap(totalW, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pano)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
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
            val feathered = Bitmap.createBitmap(srcStrip.width, srcStrip.height, Bitmap.Config.ARGB_8888)
            val fc = Canvas(feathered)
            fc.drawBitmap(srcStrip, 0f, 0f, null)
            val gradPaint = Paint().apply {
                shader = LinearGradient(0f, 0f, feather.toFloat(), 0f, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            fc.drawRect(0f, 0f, feather.toFloat(), srcStrip.height.toFloat(), gradPaint)
            srcStrip.recycle()

            val drawX = (sliceW / 2) + (i - 1) * step - feather / 2
            canvas.drawBitmap(feathered, drawX.toFloat(), 0f, paint)
            feathered.recycle()
        }

        val styled = applyStyleToBitmap(pano, style, styleTone, styleColor, stylePalette)
        pano.recycle()
        val saved = saveBitmapToGallery(context, styled, preferHeif = false, prefix = "ICAM_PANO")
        styled.recycle()
        return saved
    }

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
            val activeMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                activeMuxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }
            val outTrack = activeMuxer.addTrack(videoFormat)
            activeMuxer.start()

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
                activeMuxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            activeMuxer.stop()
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
    ): Triple<Uri, String, String>? {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        if (preferHeif) {
            try {
                val evenW = (bitmap.width / 2) * 2
                val evenH = (bitmap.height / 2) * 2
                val heifBmp = if (evenW != bitmap.width || evenH != bitmap.height) {
                    Bitmap.createBitmap(bitmap, 0, 0, evenW, evenH)
                } else bitmap

                val name = "${prefix}_$ts.heic"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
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
                    val msg = when {
                        prefix.contains("NIGHT") -> "Modo Noche HEIF"
                        prefix.contains("HDR") -> "Smart HDR HEIF"
                        prefix.contains("PORTRAIT") -> "Retrato HEIF"
                        else -> "HEIF guardado"
                    }
                    return Triple(uri, msg, name)
                }
                if (heifBmp !== bitmap) heifBmp.recycle()
            } catch (_: Exception) {}
        }

        val name = "${prefix}_$ts.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/iCam")
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        context.contentResolver.openOutputStream(uri)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 97, out)
        }
        val msg = when {
            prefix.contains("NIGHT") -> "Modo Noche guardado"
            prefix.contains("HDR") -> "Smart HDR guardado"
            prefix.contains("PORTRAIT") -> "Retrato guardado"
            prefix.contains("PANO") -> "Panor\u00E1mica guardada"
            prefix.contains("EDIT") -> "Edici\u00F3n guardada"
            else -> "Foto guardada"
        }
        return Triple(uri, msg, name)
    }
}