package com.icam.app.processing

import android.graphics.*
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.icam.app.camera.FocusTargetType
import com.icam.app.camera.PortraitLighting
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Silky 3-Pass Separable Optical Aperture Bokeh Engine (0, 60, 120 degrees):
 * - Convolution of 3 directional 1D kernels at 60-degree intervals produces a creamy
 *   6-blade cinema-lens circular/hexagonal aperture with ZERO stippling or dots.
 * - Live Viewfinder (Android 13+): Chains 3 lightweight AGSL RuntimeShader passes on GPU
 *   with ~1.4px tap stride (zero gaps) and foreground-bleed rejection in every pass.
 * - Offline Portrait Stills / Editor / Cinematic Video Export: Uses Guided Filter matte,
 *   background inpainting behind subject, and dense 1px-step 3-pass linear-light bokeh.
 */
object OpticalBokehEngine {

    private const val DIRECTIONAL_BOKEH_AGSL = """
        uniform shader content;
        uniform shader depthMap;
        uniform float2 uViewSize;
        uniform float2 uMaskSize;
        uniform float2 uDir;
        uniform float uPassRadius;
        uniform float uMode;
        uniform float2 uFocusPoint;
        uniform float uHasSubject;

        half4 main(float2 fragCoord) {
            float4 centerCol = content.eval(fragCoord);
            if (uPassRadius <= 0.45) {
                return half4(centerCol);
            }

            float2 invView = 1.0 / max(uViewSize, float2(1.0));
            float2 uv = fragCoord * invView;
            float mCenter = depthMap.eval(uv * uMaskSize).r;

            // Compute Circle of Confusion (0 = native razor sharp, 1 = full optical bokeh)
            float coc = 0.0;
            if (uHasSubject > 0.5 && uMode < 1.5) {
                float bgDepthGrad = mix(0.68, 1.0, smoothstep(1.0, 0.16, uv.y));
                if (uMode < 0.5) {
                    coc = (1.0 - smoothstep(0.38, 0.66, mCenter)) * bgDepthGrad;
                } else {
                    coc = smoothstep(0.34, 0.64, mCenter) * 0.88;
                }
            } else {
                float aspect = uViewSize.y * invView.x;
                float2 d = (uv - uFocusPoint) * float2(1.0, aspect);
                coc = smoothstep(0.16, 0.50, length(d));
            }

            // Subject stays 100% native camera resolution with zero GPU blur cost
            if (coc < 0.025) {
                return half4(centerCol);
            }

            // Tiny interleaved gradient jitter removes any trace of directional stepping
            float jitter = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715)))) - 0.5;
            float stepLen = (uPassRadius * coc) / 7.0;

            float3 acc = float3(0.0);
            float totalW = 0.0;

            for (int i = -7; i <= 7; i++) {
                float fi = float(i) + jitter * 0.35;
                float2 sCoord = clamp(fragCoord + uDir * (fi * stepLen), float2(0.0), uViewSize - float2(1.0));

                // Foreground-bleed rejection: background bokeh never drags pixels from the subject
                float sampleW = 1.0;
                if (uHasSubject > 0.5 && uMode < 0.5) {
                    float sMask = depthMap.eval((sCoord * invView) * uMaskSize).r;
                    sampleW = 1.0 - smoothstep(0.35, 0.60, sMask);
                }

                // Soft optical disc falloff weight
                float normDist = abs(fi) / 7.5;
                float kernelW = 1.0 - 0.25 * normDist * normDist;

                float3 sRgb = max(content.eval(sCoord).rgb, float3(0.0));
                float3 sLin = sRgb * sRgb;
                // Gentle per-pass specular boost (compounds smoothly across the 3 passes)
                float lum = dot(sLin, float3(0.2126, 0.7152, 0.0722));
                float fw = sampleW * kernelW * (1.0 + 0.65 * lum * lum);
                acc += sLin * fw;
                totalW += fw;
            }

            float3 centerLin = max(centerCol.rgb, float3(0.0));
            centerLin = centerLin * centerLin;
            float3 outLin = (totalW > 0.002) ? (acc / totalW) : centerLin;
            float3 outRgb = sqrt(max(outLin, float3(0.0)));

            float edgeBlend = smoothstep(0.025, 0.18, coc);
            return half4(mix(centerCol.rgb, outRgb, edgeBlend), 1.0);
        }
    """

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

    private val srgbToLinear = FloatArray(256) { i -> (i / 255f).pow(2.2f) }
    private val linearToSrgb = IntArray(4096) { i ->
        ((i / 4095f).pow(1f / 2.2f) * 255f).roundToInt().coerceIn(0, 255)
    }

    private var prevLiveMask: FloatArray? = null
    private var prevLiveW = 0
    private var prevLiveH = 0

    fun resetLiveTemporalMask() {
        prevLiveMask = null
        prevLiveW = 0
        prevLiveH = 0
    }

    fun computeLiveDepthMask(frame: Bitmap): Pair<Bitmap, Boolean> {
        val w = frame.width
        val h = frame.height
        val empty = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

        return try {
            val mask = Tasks.await(streamSegmenter.process(InputImage.fromBitmap(frame, 0)))
            val mw = mask.width
            val mh = mask.height
            val buf = mask.buffer
            buf.rewind()

            val total = mw * mh
            val rawConf = FloatArray(total)
            var fgCount = 0
            for (i in 0 until total) {
                val c = buf.float.coerceIn(0f, 1f)
                if (c > 0.52f) fgCount++
                rawConf[i] = c
            }

            val ratio = fgCount.toFloat() / total.toFloat()
            val hasSubject = ratio in 0.025f..0.93f

            val smoothed = if (prevLiveMask != null && prevLiveW == mw && prevLiveH == mh) {
                val prev = prevLiveMask!!
                FloatArray(total) { i ->
                    val diff = abs(rawConf[i] - prev[i])
                    val alpha = if (diff > 0.22f) 0.72f else 0.34f
                    prev[i] * (1f - alpha) + rawConf[i] * alpha
                }
            } else {
                rawConf
            }
            prevLiveMask = smoothed
            prevLiveW = mw
            prevLiveH = mh

            if (!hasSubject) {
                return empty to false
            }

            val guideBmp = if (w == mw && h == mh) frame else Bitmap.createScaledBitmap(frame, mw, mh, true)
            val refined = fastGuidedFilter(guideBmp, smoothed, mw, mh, radius = 4, eps = 0.0022f)
            if (guideBmp !== frame) guideBmp.recycle()

            val pixels = IntArray(total)
            for (i in 0 until total) {
                val v = (refined[i].coerceIn(0f, 1f) * 255f).roundToInt()
                pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
            empty.recycle()
            Bitmap.createBitmap(pixels, mw, mh, Bitmap.Config.ARGB_8888) to true
        } catch (_: Exception) {
            empty to false
        }
    }

    /**
     * Manages 3 chained AGSL RuntimeShader passes (0, 60, 120 deg) on the 60fps TextureView.
     */
    class LiveGpuBokehController {
        private var pass1: RuntimeShader? = null
        private var pass2: RuntimeShader? = null
        private var pass3: RuntimeShader? = null
        private val fallbackMask: Bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

        fun applyEffect(
            view: View?,
            styleMatrix: ColorMatrix,
            bokehEnabled: Boolean,
            fStop: Float,
            maskBitmap: Bitmap?,
            hasSubject: Boolean,
            focusTarget: FocusTargetType,
            focusX: Float,
            focusY: Float
        ) {
            if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            val styleEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(styleMatrix))

            if (!bokehEnabled || fStop >= 15.5f || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                view.width <= 0 || view.height <= 0
            ) {
                view.setRenderEffect(styleEffect)
                return
            }

            try {
                apply3PassAgslBokeh(
                    view = view,
                    styleEffect = styleEffect,
                    fStop = fStop,
                    maskBitmap = maskBitmap ?: fallbackMask,
                    hasSubject = hasSubject && maskBitmap != null,
                    focusTarget = focusTarget,
                    focusX = focusX,
                    focusY = focusY
                )
            } catch (_: Throwable) {
                view.setRenderEffect(styleEffect)
            }
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun apply3PassAgslBokeh(
            view: View,
            styleEffect: RenderEffect,
            fStop: Float,
            maskBitmap: Bitmap,
            hasSubject: Boolean,
            focusTarget: FocusTargetType,
            focusX: Float,
            focusY: Float
        ) {
            val s1 = pass1 ?: RuntimeShader(DIRECTIONAL_BOKEH_AGSL).also { pass1 = it }
            val s2 = pass2 ?: RuntimeShader(DIRECTIONAL_BOKEH_AGSL).also { pass2 = it }
            val s3 = pass3 ?: RuntimeShader(DIRECTIONAL_BOKEH_AGSL).also { pass3 = it }

            // Optically realistic per-pass radius: 3 passes combine into ~1.7x outer creamy disc
            val depthStrength = ((16f - fStop) / 14.6f).coerceIn(0f, 1f).pow(1.3f)
            val passRadiusPx = (depthStrength * min(view.width, view.height) * 0.0135f).coerceIn(0f, 16f)

            val modeFloat = when (focusTarget) {
                FocusTargetType.SUBJECT -> 0f
                FocusTargetType.BACKGROUND -> 1f
                FocusTargetType.POINT -> 2f
            }
            val maskShader = BitmapShader(maskBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val vw = view.width.toFloat()
            val vh = view.height.toFloat()
            val mw = maskBitmap.width.toFloat()
            val mh = maskBitmap.height.toFloat()
            val fx = focusX.coerceIn(0.05f, 0.95f)
            val fy = focusY.coerceIn(0.05f, 0.95f)
            val hasSubjF = if (hasSubject) 1f else 0f

            fun bind(shader: RuntimeShader, dx: Float, dy: Float): RenderEffect {
                shader.setInputBuffer("depthMap", maskShader)
                shader.setFloatUniform("uViewSize", vw, vh)
                shader.setFloatUniform("uMaskSize", mw, mh)
                shader.setFloatUniform("uDir", dx, dy)
                shader.setFloatUniform("uPassRadius", passRadiusPx)
                shader.setFloatUniform("uMode", modeFloat)
                shader.setFloatUniform("uFocusPoint", fx, fy)
                shader.setFloatUniform("uHasSubject", hasSubjF)
                return RenderEffect.createRuntimeShaderEffect(shader, "content")
            }

            // 0 deg, 60 deg, 120 deg -> smooth circular/hexagonal optical bokeh
            val e1 = bind(s1, 1.0f, 0.0f)
            val e2 = bind(s2, 0.5f, 0.8660254f)
            val e3 = bind(s3, -0.5f, 0.8660254f)

            val chain12 = RenderEffect.createChainEffect(e2, e1)
            val chain123 = RenderEffect.createChainEffect(e3, chain12)
            view.setRenderEffect(RenderEffect.createChainEffect(styleEffect, chain123))
        }
    }

    /**
     * High-Precision Offline Apple-Style Optical Bokeh for Portrait Stills, Photo Editor
     * and Cinematic Video Export:
     * 1) Guided Filter edge refinement
     * 2) Background inpainting behind subject (zero halo!)
     * 3) Dense 3-pass separable linear-light hexagonal/circular bokeh (0, 60, 120 deg) - ZERO dots
     */
    fun applyAppleOpticalBokeh(
        source: Bitmap,
        fStop: Float,
        lighting: PortraitLighting = PortraitLighting.NATURAL,
        subjectSharpness: Float = 1.0f,
        backgroundSharpness: Float = 0.0f,
        focusTarget: FocusTargetType = FocusTargetType.SUBJECT,
        focusX: Float = 0.5f,
        focusY: Float = 0.45f,
        useStreamSegmenter: Boolean = false
    ): Bitmap {
        if (fStop >= 15.8f) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val fullW = source.width
        val fullH = source.height
        val depthStrength = ((16f - fStop) / 14.6f).coerceIn(0.04f, 1f).pow(1.25f)

        val workMaxDim = if (useStreamSegmenter) 540 else 900
        val workScale = min(1f, workMaxDim.toFloat() / max(fullW, fullH).toFloat())
        val workW = max(96, (fullW * workScale).roundToInt())
        val workH = max(96, (fullH * workScale).roundToInt())
        val workBmp = if (workW == fullW && workH == fullH) source else Bitmap.createScaledBitmap(source, workW, workH, true)

        var refinedMask: FloatArray? = null
        var hasSubject = false

        if (focusTarget != FocusTargetType.POINT) {
            try {
                val segScale = min(1f, 320f / max(workW, workH).toFloat())
                val segW = max(64, (workW * segScale).roundToInt())
                val segH = max(64, (workH * segScale).roundToInt())
                val segBmp = Bitmap.createScaledBitmap(workBmp, segW, segH, true)

                val segmenter = if (useStreamSegmenter) streamSegmenter else singleSegmenter
                val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(segBmp, 0)))
                segBmp.recycle()

                val mw = mask.width
                val mh = mask.height
                val buf = mask.buffer
                buf.rewind()
                val raw = FloatArray(mw * mh)
                var fgCount = 0
                for (i in raw.indices) {
                    val c = buf.float.coerceIn(0f, 1f)
                    if (c > 0.52f) fgCount++
                    raw[i] = c
                }
                val fgRatio = fgCount.toFloat() / raw.size.toFloat()
                if (fgRatio in 0.025f..0.93f) {
                    hasSubject = true
                    val upMask = bilinearResizeFloat(raw, mw, mh, workW, workH)
                    refinedMask = fastGuidedFilter(workBmp, upMask, workW, workH, radius = 6, eps = 0.0022f)
                }
            } catch (_: Exception) {
                hasSubject = false
            }
        }

        val workPixels = IntArray(workW * workH)
        workBmp.getPixels(workPixels, 0, workW, 0, 0, workW, workH)
        if (workBmp !== source) workBmp.recycle()

        // Each pass half-radius; 3 directional passes produce creamy ~1.7x hexagonal/circular bokeh
        val passRadius = (min(workW, workH) * 0.015f * depthStrength).coerceIn(1.5f, 15f)
        val result = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val fullRect = Rect(0, 0, fullW, fullH)
        val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        if (hasSubject && refinedMask != null) {
            val bgBlurAmt = (1f - backgroundSharpness).coerceIn(0f, 1f)
            val fgBlurAmt = (1f - subjectSharpness).coerceIn(0f, 1f)
            val maskBitmap = buildFeatheredMaskBitmap(refinedMask, workW, workH)

            if (lighting == PortraitLighting.STAGE) {
                canvas.drawColor(Color.BLACK)
            } else if (bgBlurAmt > 0.04f) {
                val cleanBgPixels = inpaintBackgroundBehindSubject(workPixels, refinedMask, workW, workH, passes = 8)
                val bokehBg = render3PassOpticalBokeh(
                    srcPixels = cleanBgPixels,
                    w = workW,
                    h = workH,
                    passRadius = passRadius * bgBlurAmt,
                    useDepthGradient = true
                )
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                if (lighting == PortraitLighting.CONTOUR) {
                    bgPaint.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.66f, 0.66f, 0.70f, 1f) })
                }
                canvas.drawBitmap(bokehBg, null, fullRect, bgPaint)
                bokehBg.recycle()
            } else {
                canvas.drawBitmap(source, 0f, 0f, filterPaint)
            }

            val layer = canvas.saveLayer(0f, 0f, fullW.toFloat(), fullH.toFloat(), null)
            val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (lighting == PortraitLighting.STUDIO) {
                fgPaint.colorFilter = ColorMatrixColorFilter(
                    ColorMatrix(
                        floatArrayOf(
                            1.06f, 0f, 0f, 0f, 10f,
                            0f, 1.06f, 0f, 0f, 10f,
                            0f, 0f, 1.04f, 0f, 8f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            if (fgBlurAmt > 0.06f) {
                val bokehFg = render3PassOpticalBokeh(
                    srcPixels = workPixels,
                    w = workW,
                    h = workH,
                    passRadius = passRadius * fgBlurAmt * 0.85f,
                    useDepthGradient = false
                )
                canvas.drawBitmap(bokehFg, null, fullRect, fgPaint)
                bokehFg.recycle()
            } else {
                canvas.drawBitmap(source, 0f, 0f, fgPaint)
            }

            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            canvas.drawBitmap(maskBitmap, null, fullRect, maskPaint)
            canvas.restoreToCount(layer)
            maskBitmap.recycle()
            return result
        }

        // Objects / landscapes without person: smooth optical bokeh + crisp radial focal plane
        val fullBokeh = render3PassOpticalBokeh(workPixels, workW, workH, passRadius, useDepthGradient = false)
        canvas.drawBitmap(fullBokeh, null, fullRect, filterPaint)
        fullBokeh.recycle()

        val fx = focusX.coerceIn(0.05f, 0.95f) * fullW
        val fy = focusY.coerceIn(0.05f, 0.95f) * fullH
        val sharpR = max(fullW, fullH) * (0.20f + (1f - depthStrength) * 0.26f)
        val layer = canvas.saveLayer(0f, 0f, fullW.toFloat(), fullH.toFloat(), null)
        canvas.drawBitmap(source, 0f, 0f, filterPaint)
        val radialCut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                fx, fy, sharpR,
                intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        canvas.drawRect(0f, 0f, fullW.toFloat(), fullH.toFloat(), radialCut)
        canvas.restoreToCount(layer)
        return result
    }

    /**
     * Dense 1px-stride 3-Pass Separable Linear-Light Bokeh (0, 60, 120 deg) on CPU.
     * Produces completely smooth, dot-free circular/hexagonal bokeh with glowing highlights.
     */
    private fun render3PassOpticalBokeh(
        srcPixels: IntArray,
        w: Int,
        h: Int,
        passRadius: Float,
        useDepthGradient: Boolean
    ): Bitmap {
        val total = w * h
        var rBuf = FloatArray(total)
        var gBuf = FloatArray(total)
        var bBuf = FloatArray(total)

        for (i in 0 until total) {
            val p = srcPixels[i]
            val r = srgbToLinear[(p ushr 16) and 0xFF]
            val g = srgbToLinear[(p ushr 8) and 0xFF]
            val b = srgbToLinear[p and 0xFF]
            // Subtle highlight lift in linear space for natural optical bokeh balls
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val boost = 1f + 0.55f * lum * lum * lum
            rBuf[i] = r * boost
            gBuf[i] = g * boost
            bBuf[i] = b * boost
        }

        val dirs = arrayOf(
            1.0f to 0.0f,
            0.5f to 0.8660254f,
            -0.5f to 0.8660254f
        )

        val rNext = FloatArray(total)
        val gNext = FloatArray(total)
        val bNext = FloatArray(total)
        val wm1 = w - 1
        val hm1 = h - 1

        for ((dx, dy) in dirs) {
            for (y in 0 until h) {
                val depthMult = if (useDepthGradient) {
                    val t = ((1f - y.toFloat() / hm1.coerceAtLeast(1)) / 0.82f).coerceIn(0f, 1f)
                    0.64f + 0.36f * (t * t * (3f - 2f * t))
                } else 1f
                val rad = max(1, (passRadius * depthMult).roundToInt())
                val row = y * w

                for (x in 0 until w) {
                    var rSum = 0f; var gSum = 0f; var bSum = 0f; var wSum = 0f
                    for (k in -rad..rad) {
                        val sx = (x + dx * k).roundToInt().coerceIn(0, wm1)
                        val sy = (y + dy * k).roundToInt().coerceIn(0, hm1)
                        val sIdx = sy * w + sx
                        val kw = 1f - 0.20f * (abs(k).toFloat() / (rad + 0.5f))
                        rSum += rBuf[sIdx] * kw
                        gSum += gBuf[sIdx] * kw
                        bSum += bBuf[sIdx] * kw
                        wSum += kw
                    }
                    val inv = 1f / wSum
                    val idx = row + x
                    rNext[idx] = rSum * inv
                    gNext[idx] = gSum * inv
                    bNext[idx] = bSum * inv
                }
            }
            System.arraycopy(rNext, 0, rBuf, 0, total)
            System.arraycopy(gNext, 0, gBuf, 0, total)
            System.arraycopy(bNext, 0, bBuf, 0, total)
        }

        val outPixels = IntArray(total)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                // Soft highlight roll-off back to [0..1] + organic micro-grain
                val hash = ((x * 374761393 + y * 668265263) xor (x * y)) and 0xFF
                val grain = ((hash / 255f) - 0.5f) * 0.005f
                val rr = (rBuf[idx] / (1f + 0.22f * rBuf[idx]) + grain).coerceIn(0f, 1f)
                val gg = (gBuf[idx] / (1f + 0.22f * gBuf[idx]) + grain).coerceIn(0f, 1f)
                val bb = (bBuf[idx] / (1f + 0.22f * bBuf[idx]) + grain).coerceIn(0f, 1f)
                outPixels[idx] = (0xFF shl 24) or
                    (linearToSrgb[(rr * 4095f).roundToInt()] shl 16) or
                    (linearToSrgb[(gg * 4095f).roundToInt()] shl 8) or
                    linearToSrgb[(bb * 4095f).roundToInt()]
            }
        }
        return Bitmap.createBitmap(outPixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun inpaintBackgroundBehindSubject(
        pixels: IntArray,
        mask: FloatArray,
        w: Int,
        h: Int,
        passes: Int
    ): IntArray {
        val out = pixels.copyOf()
        val valid = BooleanArray(w * h) { i -> mask[i] < 0.35f }
        val nextOut = out.copyOf()
        val nextValid = valid.copyOf()

        repeat(passes) {
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    if (valid[idx]) continue
                    var rSum = 0; var gSum = 0; var bSum = 0; var cnt = 0
                    val n1 = idx - 1; val n2 = idx + 1; val n3 = idx - w; val n4 = idx + w
                    if (valid[n1]) { val p = out[n1]; rSum += (p ushr 16) and 0xFF; gSum += (p ushr 8) and 0xFF; bSum += p and 0xFF; cnt++ }
                    if (valid[n2]) { val p = out[n2]; rSum += (p ushr 16) and 0xFF; gSum += (p ushr 8) and 0xFF; bSum += p and 0xFF; cnt++ }
                    if (valid[n3]) { val p = out[n3]; rSum += (p ushr 16) and 0xFF; gSum += (p ushr 8) and 0xFF; bSum += p and 0xFF; cnt++ }
                    if (valid[n4]) { val p = out[n4]; rSum += (p ushr 16) and 0xFF; gSum += (p ushr 8) and 0xFF; bSum += p and 0xFF; cnt++ }
                    if (cnt > 0) {
                        nextOut[idx] = (0xFF shl 24) or ((rSum / cnt) shl 16) or ((gSum / cnt) shl 8) or (bSum / cnt)
                        nextValid[idx] = true
                    }
                }
            }
            System.arraycopy(nextOut, 0, out, 0, out.size)
            System.arraycopy(nextValid, 0, valid, 0, valid.size)
        }
        return out
    }

    private fun buildFeatheredMaskBitmap(mask: FloatArray, w: Int, h: Int): Bitmap {
        val pix = IntArray(w * h)
        for (i in pix.indices) {
            val t = ((mask[i] - 0.35f) / 0.36f).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            val a = (smooth * 255f).roundToInt().coerceIn(0, 255)
            pix[i] = (a shl 24) or 0x00FFFFFF
        }
        return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun fastGuidedFilter(
        guideBmp: Bitmap,
        p: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        eps: Float
    ): FloatArray {
        val total = w * h
        val pix = IntArray(total)
        guideBmp.getPixels(pix, 0, w, 0, 0, w, h)
        val guide = FloatArray(total) { i ->
            val c = pix[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }

        val meanI = boxFilterFloat(guide, w, h, radius)
        val meanP = boxFilterFloat(p, w, h, radius)
        val ii = FloatArray(total) { i -> guide[i] * guide[i] }
        val ip = FloatArray(total) { i -> guide[i] * p[i] }
        val corrI = boxFilterFloat(ii, w, h, radius)
        val corrIP = boxFilterFloat(ip, w, h, radius)

        val a = FloatArray(total)
        val b = FloatArray(total)
        for (i in 0 until total) {
            val varI = (corrI[i] - meanI[i] * meanI[i]).coerceAtLeast(0f)
            val covIP = corrIP[i] - meanI[i] * meanP[i]
            val ai = covIP / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * meanI[i]
        }

        val meanA = boxFilterFloat(a, w, h, radius)
        val meanB = boxFilterFloat(b, w, h, radius)
        return FloatArray(total) { i -> (meanA[i] * guide[i] + meanB[i]).coerceIn(0f, 1f) }
    }

    private fun boxFilterFloat(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        val div = (r * 2 + 1).toFloat()

        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (i in -r..r) sum += src[row + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum / div
                sum += src[row + (x + r + 1).coerceIn(0, w - 1)] - src[row + (x - r).coerceIn(0, w - 1)]
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (i in -r..r) sum += tmp[i.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / div
                sum += tmp[(y + r + 1).coerceIn(0, h - 1) * w + x] - tmp[(y - r).coerceIn(0, h - 1) * w + x]
            }
        }
        return out
    }

    private fun bilinearResizeFloat(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        if (sw == dw && sh == dh) return src.copyOf()
        val dst = FloatArray(dw * dh)
        val xRatio = (sw - 1).toFloat() / (dw - 1).coerceAtLeast(1)
        val yRatio = (sh - 1).toFloat() / (dh - 1).coerceAtLeast(1)
        for (y in 0 until dh) {
            val gy = y * yRatio
            val y0 = gy.toInt().coerceIn(0, sh - 1)
            val y1 = (y0 + 1).coerceAtMost(sh - 1)
            val dy = gy - y0
            val rowDst = y * dw
            for (x in 0 until dw) {
                val gx = x * xRatio
                val x0 = gx.toInt().coerceIn(0, sw - 1)
                val x1 = (x0 + 1).coerceAtMost(sw - 1)
                val dx = gx - x0
                val v00 = src[y0 * sw + x0]
                val v10 = src[y0 * sw + x1]
                val v01 = src[y1 * sw + x0]
                val v11 = src[y1 * sw + x1]
                val top = v00 + (v10 - v00) * dx
                val bot = v01 + (v11 - v01) * dx
                dst[rowDst + x] = top + (bot - top) * dy
            }
        }
        return dst
    }
}