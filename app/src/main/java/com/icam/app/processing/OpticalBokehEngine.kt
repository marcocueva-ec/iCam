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
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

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
        uniform float uMaxMix;

        half4 main(float2 fragCoord) {
            float4 centerCol = content.eval(fragCoord);
            if (uPassRadius <= 0.30) {
                return half4(centerCol);
            }

            float2 invView = 1.0 / max(uViewSize, float2(1.0));
            float2 uv = fragCoord * invView;
            float mCenter = depthMap.eval(uv * uMaskSize).r;

            float coc = 0.0;
            if (uHasSubject > 0.5 && uMode < 1.5) {
                float bgDepthGrad = mix(0.60, 1.0, smoothstep(1.0, 0.14, uv.y));
                if (uMode < 0.5) {
                    coc = (1.0 - smoothstep(0.30, 0.72, mCenter)) * bgDepthGrad;
                } else {
                    coc = smoothstep(0.30, 0.70, mCenter) * 0.82;
                }
            } else {
                float aspect = uViewSize.y * invView.x;
                float2 d = (uv - uFocusPoint) * float2(1.0, aspect);
                float dist = length(d);
                float baseCoc = smoothstep(0.20, 0.64, dist);
                float3 focusRgb = content.eval(uFocusPoint * uViewSize).rgb;
                float3 diffRgb = centerCol.rgb - focusRgb;
                float colorSim = exp(-dot(diffRgb, diffRgb) * 12.0);
                float midZone = 1.0 - smoothstep(0.30, 0.62, dist);
                coc = clamp(baseCoc * (1.0 - 0.75 * colorSim * midZone), 0.0, 1.0);
            }

            if (coc < 0.03) {
                return half4(centerCol);
            }

            float jitter = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715)))) - 0.5;
            float stepLen = (uPassRadius * coc) / 7.0;

            float3 acc = float3(0.0);
            float totalW = 0.0;

            for (int i = -7; i <= 7; i++) {
                float fi = float(i) + jitter * 0.35;
                float2 sCoord = clamp(fragCoord + uDir * (fi * stepLen), float2(0.0), uViewSize - float2(1.0));

                float sampleW = 1.0;
                if (uHasSubject > 0.5 && uMode < 0.5) {
                    float sMask = depthMap.eval((sCoord * invView) * uMaskSize).r;
                    sampleW = 1.0 - smoothstep(0.32, 0.62, sMask);
                }

                float normDist = abs(fi) / 7.5;
                float kernelW = 1.0 - 0.30 * normDist * normDist;

                float3 sRgb = max(content.eval(sCoord).rgb, float3(0.0));
                float3 sLin = sRgb * sRgb;
                float lum = dot(sLin, float3(0.2126, 0.7152, 0.0722));
                float fw = sampleW * kernelW * (1.0 + 0.35 * lum * lum);
                acc += sLin * fw;
                totalW += fw;
            }

            float3 centerLin = max(centerCol.rgb, float3(0.0));
            centerLin = centerLin * centerLin;
            float3 outLin = (totalW > 0.002) ? (acc / totalW) : centerLin;
            float3 outRgb = sqrt(max(outLin, float3(0.0)));

            float edgeBlend = smoothstep(0.03, 0.34, coc) * uMaxMix;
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
                if (c > 0.48f) fgCount++
                rawConf[i] = c
            }

            val ratio = fgCount.toFloat() / total.toFloat()
            val hasSubject = ratio in 0.015f..0.94f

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
            focusY: Float,
            strengthScale: Float = 1.0f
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
                    focusY = focusY,
                    strengthScale = strengthScale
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
            focusY: Float,
            strengthScale: Float
        ) {
            val s1 = pass1 ?: RuntimeShader(DIRECTIONAL_BOKEH_AGSL).also { pass1 = it }
            val s2 = pass2 ?: RuntimeShader(DIRECTIONAL_BOKEH_AGSL).also { pass2 = it }
            val s3 = pass3 ?: RuntimeShader(DIRECTIONAL_BOKEH_AGSL).also { pass3 = it }

            val isSubtleCine = strengthScale < 0.8f
            val curveExp = if (isSubtleCine) 1.55f else 1.30f
            val maxCap = if (isSubtleCine) 5.5f else 15.0f
            val depthStrength = ((16f - fStop) / 14.6f).coerceIn(0f, 1f).pow(curveExp)
            val passRadiusPx = (depthStrength * min(view.width, view.height) * 0.0125f * strengthScale).coerceIn(0f, maxCap)
            val maxMix = if (isSubtleCine) 0.80f else 1.0f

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
                shader.setFloatUniform("uMaxMix", maxMix)
                return RenderEffect.createRuntimeShaderEffect(shader, "content")
            }

            val e1 = bind(s1, 1.0f, 0.0f)
            val e2 = bind(s2, 0.5f, 0.8660254f)
            val e3 = bind(s3, -0.5f, 0.8660254f)

            val chain12 = RenderEffect.createChainEffect(e2, e1)
            val chain123 = RenderEffect.createChainEffect(e3, chain12)
            view.setRenderEffect(RenderEffect.createChainEffect(styleEffect, chain123))
        }
    }

    fun applyAppleOpticalBokeh(
        source: Bitmap,
        fStop: Float,
        lighting: PortraitLighting = PortraitLighting.NATURAL,
        subjectSharpness: Float = 1.0f,
        backgroundSharpness: Float = 0.0f,
        focusTarget: FocusTargetType = FocusTargetType.SUBJECT,
        focusX: Float = 0.5f,
        focusY: Float = 0.45f,
        useStreamSegmenter: Boolean = false,
        strengthScale: Float = 1.0f
    ): Bitmap {
        if (fStop >= 15.8f) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val fullW = source.width
        val fullH = source.height
        val isSubtleCine = strengthScale < 0.8f
        val depthStrength = ((16f - fStop) / 14.6f).coerceIn(0.02f, 1f).pow(if (isSubtleCine) 1.50f else 1.22f)

        val workMaxDim = if (useStreamSegmenter) 440 else 860
        val workScale = min(1f, workMaxDim.toFloat() / max(fullW, fullH).toFloat())
        val workW = max(96, (fullW * workScale).roundToInt())
        val workH = max(96, (fullH * workScale).roundToInt())
        val workBmp = if (workW == fullW && workH == fullH) source else Bitmap.createScaledBitmap(source, workW, workH, true)

        val workPixels = IntArray(workW * workH)
        workBmp.getPixels(workPixels, 0, workW, 0, 0, workW, workH)

        var refinedMask: FloatArray? = null
        var hasSubject = false

        if (focusTarget != FocusTargetType.POINT) {
            try {
                val segScale = min(1f, 300f / max(workW, workH).toFloat())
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
                    if (c > 0.48f) fgCount++
                    raw[i] = c
                }
                val fgRatio = fgCount.toFloat() / raw.size.toFloat()
                if (fgRatio in 0.015f..0.94f) {
                    hasSubject = true
                    val upMask = bilinearResizeFloat(raw, mw, mh, workW, workH)
                    refinedMask = fastGuidedFilter(workBmp, upMask, workW, workH, radius = 5, eps = 0.0022f)
                }
            } catch (_: Exception) {
                hasSubject = false
            }
        }

        val activeMask: FloatArray = if (hasSubject && refinedMask != null) {
            refinedMask
        } else {
            val objRaw = buildObjectFocusMatte(workPixels, workW, workH, focusX, focusY)
            fastGuidedFilter(workBmp, objRaw, workW, workH, radius = 6, eps = 0.003f)
        }

        if (workBmp !== source) workBmp.recycle()

        val maxCap = if (isSubtleCine) 4.8f else 13.5f
        val passRadius = (min(workW, workH) * 0.0145f * depthStrength * strengthScale).coerceIn(0f, maxCap)
        if (passRadius < 0.25f) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val result = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val fullRect = Rect(0, 0, fullW, fullH)
        val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val bgBlurAmt = (1f - backgroundSharpness).coerceIn(0f, 1f)
        val fgBlurAmt = (1f - subjectSharpness).coerceIn(0f, 1f)
        val maskBitmap = buildFeatheredMaskBitmap(activeMask, workW, workH, gentleFeather = isSubtleCine)

        // 1. Background Layer (soft blend prevents abrupt jumps on subtle f-stops)
        if (lighting == PortraitLighting.STAGE && hasSubject) {
            canvas.drawColor(Color.BLACK)
        } else if (bgBlurAmt > 0.04f) {
            val effBgRad = passRadius * bgBlurAmt
            val cleanBgPixels = inpaintBackgroundBehindSubject(
                workPixels,
                activeMask,
                workW,
                workH,
                passes = if (useStreamSegmenter) 4 else 8
            )
            val bokehBg = render3PassOpticalBokeh(
                srcPixels = cleanBgPixels,
                w = workW,
                h = workH,
                passRadius = effBgRad,
                useDepthGradient = hasSubject
            )
            canvas.drawBitmap(source, 0f, 0f, filterPaint)
            val subtleAlpha = ((effBgRad / 1.4f).coerceIn(0.25f, 1f) * (if (isSubtleCine) 0.84f else 1.0f) * 255f)
                .roundToInt().coerceIn(0, 255)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = subtleAlpha
                if (lighting == PortraitLighting.CONTOUR && hasSubject) {
                    colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.66f, 0.66f, 0.70f, 1f) })
                }
            }
            canvas.drawBitmap(bokehBg, null, fullRect, bgPaint)
            bokehBg.recycle()
        } else {
            canvas.drawBitmap(source, 0f, 0f, filterPaint)
        }

        // 2. Foreground Subject / Hand / Object Layer
        val layer = canvas.saveLayer(0f, 0f, fullW.toFloat(), fullH.toFloat(), null)
        val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (lighting == PortraitLighting.STUDIO && hasSubject) {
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
            val effFgRad = passRadius * fgBlurAmt * 0.82f
            val bokehFg = render3PassOpticalBokeh(
                srcPixels = workPixels,
                w = workW,
                h = workH,
                passRadius = effFgRad,
                useDepthGradient = false
            )
            canvas.drawBitmap(source, 0f, 0f, fgPaint)
            val fgBlend = Paint(fgPaint).apply {
                alpha = ((effFgRad / 1.4f).coerceIn(0.25f, 1f) * (if (isSubtleCine) 0.84f else 1.0f) * 255f)
                    .roundToInt().coerceIn(0, 255)
            }
            canvas.drawBitmap(bokehFg, null, fullRect, fgBlend)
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

    private fun buildObjectFocusMatte(
        pixels: IntArray,
        w: Int,
        h: Int,
        focusX: Float,
        focusY: Float
    ): FloatArray {
        val cx = (focusX.coerceIn(0.08f, 0.92f) * (w - 1)).roundToInt()
        val cy = (focusY.coerceIn(0.08f, 0.92f) * (h - 1)).roundToInt()
        var rSum = 0f; var gSum = 0f; var bSum = 0f; var cnt = 0
        for (dy in -6..6) {
            val py = (cy + dy).coerceIn(0, h - 1)
            for (dx in -6..6) {
                val px = (cx + dx).coerceIn(0, w - 1)
                val p = pixels[py * w + px]
                rSum += ((p ushr 16) and 0xFF) / 255f
                gSum += ((p ushr 8) and 0xFF) / 255f
                bSum += (p and 0xFF) / 255f
                cnt++
            }
        }
        val refR = rSum / cnt.coerceAtLeast(1)
        val refG = gSum / cnt.coerceAtLeast(1)
        val refB = bSum / cnt.coerceAtLeast(1)

        val aspect = h.toFloat() / w.toFloat()
        val out = FloatArray(w * h)
        val wm1 = (w - 1).coerceAtLeast(1).toFloat()
        val hm1 = (h - 1).coerceAtLeast(1).toFloat()

        for (y in 0 until h) {
            val ny = y / hm1
            val row = y * w
            for (x in 0 until w) {
                val nx = x / wm1
                val dx = nx - focusX
                val dy = (ny - focusY) * aspect
                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()

                val p = pixels[row + x]
                val dr = ((p ushr 16) and 0xFF) / 255f - refR
                val dg = ((p ushr 8) and 0xFF) / 255f - refG
                val db = (p and 0xFF) / 255f - refB
                val colorSim = exp(-(dr * dr + dg * dg + db * db) * 14f)

                val core = (1f - ((dist - 0.12f) / 0.18f).coerceIn(0f, 1f))
                val reach = (1f - ((dist - 0.22f) / 0.42f).coerceIn(0f, 1f))
                out[row + x] = max(core, reach * colorSim).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun render3PassOpticalBokeh(
        srcPixels: IntArray,
        w: Int,
        h: Int,
        passRadius: Float,
        useDepthGradient: Boolean
    ): Bitmap {
        val total = w * h
        val rBuf = FloatArray(total)
        val gBuf = FloatArray(total)
        val bBuf = FloatArray(total)

        for (i in 0 until total) {
            val p = srcPixels[i]
            val r = srgbToLinear[(p ushr 16) and 0xFF]
            val g = srgbToLinear[(p ushr 8) and 0xFF]
            val b = srgbToLinear[p and 0xFF]
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val boost = 1f + 0.35f * lum * lum * lum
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
                    0.60f + 0.40f * (t * t * (3f - 2f * t))
                } else 1f
                val rad = max(1, (passRadius * depthMult).roundToInt())
                val row = y * w

                for (x in 0 until w) {
                    var rSum = 0f; var gSum = 0f; var bSum = 0f; var wSum = 0f
                    for (k in -rad..rad) {
                        val sx = (x + dx * k).roundToInt().coerceIn(0, wm1)
                        val sy = (y + dy * k).roundToInt().coerceIn(0, hm1)
                        val sIdx = sy * w + sx
                        val kw = 1f - 0.25f * (abs(k).toFloat() / (rad + 0.5f))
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
                val hash = ((x * 374761393 + y * 668265263) xor (x * y)) and 0xFF
                val grain = ((hash / 255f) - 0.5f) * 0.004f
                val rr = (rBuf[idx] / (1f + 0.16f * rBuf[idx]) + grain).coerceIn(0f, 1f)
                val gg = (gBuf[idx] / (1f + 0.16f * gBuf[idx]) + grain).coerceIn(0f, 1f)
                val bb = (bBuf[idx] / (1f + 0.16f * bBuf[idx]) + grain).coerceIn(0f, 1f)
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

    private fun buildFeatheredMaskBitmap(mask: FloatArray, w: Int, h: Int, gentleFeather: Boolean = false): Bitmap {
        val pix = IntArray(w * h)
        val lo = if (gentleFeather) 0.28f else 0.35f
        val span = if (gentleFeather) 0.44f else 0.36f
        for (i in pix.indices) {
            val t = ((mask[i] - lo) / span).coerceIn(0f, 1f)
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