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
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Apple-style Optical Lens Bokeh Engine:
 * 1) Real-time GPU AGSL RuntimeShader (Android 13+) running directly on the 60fps TextureView:
 *    - 28-tap Golden-Angle Vogel Spiral circular disc aperture
 *    - Linear-light specular highlight bloom (real circular glowing bokeh balls)
 *    - Foreground-bleed rejection inside the shader (zero halo around subject)
 *    - Per-pixel color-guided edge snapping at native viewfinder resolution
 * 2) High-precision offline pipeline for Portrait Stills, Photo Editor & Cinematic Video Export:
 *    - Fast Guided Filter matte refinement snapping ML Kit mask to true hair/edge boundaries
 *    - Background dilation/inpainting behind subject prior to blur (eliminates color bleeding)
 *    - Linear-light Vogel disc bokeh with natural near-to-far depth gradient & sensor grain matching
 */
object OpticalBokehEngine {

    private const val LIVE_BOKEH_AGSL = """
        uniform shader content;
        uniform shader depthMap;
        uniform float2 uViewSize;
        uniform float2 uMaskSize;
        uniform float uBlurRadius;
        uniform float uMode;
        uniform float2 uFocusPoint;
        uniform float uHasSubject;

        half4 main(float2 fragCoord) {
            float4 centerCol = content.eval(fragCoord);
            if (uBlurRadius <= 0.6) {
                return half4(centerCol);
            }

            float2 invView = 1.0 / max(uViewSize, float2(1.0));
            float2 uv = fragCoord * invView;
            float2 maskCoord = uv * uMaskSize;
            float mCenter = depthMap.eval(maskCoord).r;

            // Color-guided edge refinement at full native resolution near subject boundary
            float mRefined = mCenter;
            if (uHasSubject > 0.5 && mCenter > 0.03 && mCenter < 0.97) {
                float wSum = 1.0;
                float mSum = mCenter;
                float2 offsets[4];
                offsets[0] = float2(3.0, 0.0);
                offsets[1] = float2(-3.0, 0.0);
                offsets[2] = float2(0.0, 3.0);
                offsets[3] = float2(0.0, -3.0);
                for (int k = 0; k < 4; k++) {
                    float2 nCoord = clamp(fragCoord + offsets[k], float2(0.0), uViewSize - float2(1.0));
                    float3 nRgb = content.eval(nCoord).rgb;
                    float3 diff = nRgb - centerCol.rgb;
                    float cw = exp(-dot(diff, diff) * 26.0);
                    float nm = depthMap.eval((nCoord * invView) * uMaskSize).r;
                    mSum += nm * cw;
                    wSum += cw;
                }
                mRefined = mSum / wSum;
            }

            // Compute Circle of Confusion (0 = razor sharp, 1 = full optical bokeh)
            float coc = 0.0;
            if (uHasSubject > 0.5 && uMode < 1.5) {
                // Natural optical depth gradient (near floor/body plane transitions smoothly to far background)
                float bgDepthGrad = mix(0.62, 1.0, smoothstep(1.0, 0.18, uv.y));
                if (uMode < 0.5) {
                    // Subject in focus, background optically blurred
                    coc = (1.0 - smoothstep(0.36, 0.68, mRefined)) * bgDepthGrad;
                } else {
                    // Rack Focus to background: subject softly defocused
                    coc = smoothstep(0.32, 0.66, mRefined) * 0.92;
                }
            } else {
                // Object / scene Rack Focus: smooth optical focal plane falloff
                float aspect = uViewSize.y * invView.x;
                float2 d = (uv - uFocusPoint) * float2(1.0, aspect);
                float dist = length(d);
                coc = smoothstep(0.15, 0.48, dist);
            }

            // Razor-sharp fast path on focused subject (zero GPU blur cost, native sensor crispness)
            if (coc < 0.03) {
                return half4(centerCol);
            }

            float radius = uBlurRadius * coc;
            float3 acc = float3(0.0);
            float totalW = 0.0;

            for (int i = 0; i < 28; i++) {
                float fi = float(i) + 0.5;
                float r = sqrt(fi / 28.0) * radius;
                float theta = fi * 2.39996323;
                float2 off = float2(cos(theta), sin(theta)) * r;
                float2 sCoord = clamp(fragCoord + off, float2(0.0), uViewSize - float2(1.0));

                // Foreground-bleed rejection: background bokeh NEVER samples foreground subject pixels!
                float sampleWeight = 1.0;
                if (uHasSubject > 0.5 && uMode < 0.5) {
                    float sMask = depthMap.eval((sCoord * invView) * uMaskSize).r;
                    sampleWeight = 1.0 - smoothstep(0.34, 0.60, sMask);
                }

                float3 sRgb = max(content.eval(sCoord).rgb, float3(0.0));
                float3 sLin = sRgb * sRgb;
                // Specular highlight bloom creates authentic glowing circular bokeh balls
                float lum = dot(sLin, float3(0.2126, 0.7152, 0.0722));
                float bokehBloom = 1.0 + 3.4 * lum * lum;
                float fw = sampleWeight * bokehBloom;
                acc += sLin * fw;
                totalW += fw;
            }

            float3 centerLin = max(centerCol.rgb, float3(0.0));
            centerLin = centerLin * centerLin;
            float3 blurredLin = (totalW > 0.002) ? (acc / totalW) : centerLin;
            float3 blurredRgb = sqrt(max(blurredLin, float3(0.0)));

            float edgeBlend = smoothstep(0.03, 0.24, coc);
            float3 finalRgb = mix(centerCol.rgb, blurredRgb, edgeBlend);
            return half4(finalRgb, 1.0);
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

    // Fast LUTs for accurate Linear Light (gamma 2.2) specular bokeh on CPU
    private val srgbToLinear = FloatArray(256) { i -> (i / 255f).pow(2.2f) }
    private val linearToSrgb = IntArray(4096) { i ->
        val lin = i / 4095f
        (lin.pow(1f / 2.2f) * 255f).roundToInt().coerceIn(0, 255)
    }

    // Precomputed 28-tap unit Golden-Angle Vogel Spiral circular disc
    private val discOffsetsX = FloatArray(28)
    private val discOffsetsY = FloatArray(28)

    init {
        val goldenAngle = 2.39996323
        for (i in 0 until 28) {
            val r = sqrt((i + 0.5) / 28.0).toFloat()
            val theta = (i + 0.5) * goldenAngle
            discOffsetsX[i] = (cos(theta) * r).toFloat()
            discOffsetsY[i] = (sin(theta) * r).toFloat()
        }
    }

    // Temporal EMA buffer for jitter-free live preview mask
    private var prevLiveMask: FloatArray? = null
    private var prevLiveW = 0
    private var prevLiveH = 0

    fun resetLiveTemporalMask() {
        prevLiveMask = null
        prevLiveW = 0
        prevLiveH = 0
    }

    /**
     * Extracts a temporally smoothed, edge-refined grayscale depth matte for the live GPU shader.
     * Returns Pair(maskBitmap, hasSubject).
     */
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

            // Temporal EMA smoothing eliminates mask shimmer while keeping motion responsive
            val smoothed = if (prevLiveMask != null && prevLiveW == mw && prevLiveH == mh) {
                val prev = prevLiveMask!!
                FloatArray(total) { i ->
                    val diff = kotlin.math.abs(rawConf[i] - prev[i])
                    // Fast response on real motion, high stability on static edges
                    val alpha = if (diff > 0.25f) 0.72f else 0.38f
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

            // Lightweight luminance-guided refinement on the compact mask
            val guideBmp = if (w == mw && h == mh) frame else Bitmap.createScaledBitmap(frame, mw, mh, true)
            val refined = fastGuidedFilter(guideBmp, smoothed, mw, mh, radius = 3, eps = 0.004f)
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
     * Stateful controller that manages the GPU AGSL RuntimeShader on a TextureView
     * without recompiling the shader on every frame.
     */
    class LiveGpuBokehController {
        private var runtimeShader: RuntimeShader? = null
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
                applyAgslBokeh(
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
        private fun applyAgslBokeh(
            view: View,
            styleEffect: RenderEffect,
            fStop: Float,
            maskBitmap: Bitmap,
            hasSubject: Boolean,
            focusTarget: FocusTargetType,
            focusX: Float,
            focusY: Float
        ) {
            val shader = runtimeShader ?: RuntimeShader(LIVE_BOKEH_AGSL).also { runtimeShader = it }

            // Map f/1.4..f/16.0 -> optically realistic disc radius proportional to screen width
            val depthStrength = ((16f - fStop) / 14.6f).coerceIn(0f, 1f).pow(1.25f)
            val maxRadiusPx = min(view.width, view.height) * 0.036f
            val blurRadiusPx = (depthStrength * maxRadiusPx).coerceIn(0f, 44f)

            val modeFloat = when (focusTarget) {
                FocusTargetType.SUBJECT -> 0f
                FocusTargetType.BACKGROUND -> 1f
                FocusTargetType.POINT -> 2f
            }

            val maskShader = BitmapShader(maskBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setInputBuffer("depthMap", maskShader)
            shader.setFloatUniform("uViewSize", view.width.toFloat(), view.height.toFloat())
            shader.setFloatUniform("uMaskSize", maskBitmap.width.toFloat(), maskBitmap.height.toFloat())
            shader.setFloatUniform("uBlurRadius", blurRadiusPx)
            shader.setFloatUniform("uMode", modeFloat)
            shader.setFloatUniform("uFocusPoint", focusX.coerceIn(0.05f, 0.95f), focusY.coerceIn(0.05f, 0.95f))
            shader.setFloatUniform("uHasSubject", if (hasSubject) 1f else 0f)

            val bokehEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
            view.setRenderEffect(RenderEffect.createChainEffect(styleEffect, bokehEffect))
        }
    }

    /**
     * High-Precision Apple-Style Optical Bokeh Renderer for Portrait Stills, Photo Editor,
     * and Cinematic Video Export:
     * 1) Guided-Filter refined edge matte
     * 2) Background dilation/inpainting behind subject (zero halo bleed!)
     * 3) Linear-light 28-tap circular Vogel disc bokeh with specular highlight bloom
     * 4) Subtle sensor micro-grain matching + Apple Portrait Lighting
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
        val depthStrength = ((16f - fStop) / 14.6f).coerceIn(0.04f, 1f).pow(1.2f)

        // Work at clean optical resolution for fast, ultra-smooth bokeh discs, then composite full-res crisp subject
        val workMaxDim = if (useStreamSegmenter) 540 else 840
        val workScale = min(1f, workMaxDim.toFloat() / max(fullW, fullH).toFloat())
        val workW = max(96, (fullW * workScale).roundToInt())
        val workH = max(96, (fullH * workScale).roundToInt())
        val workBmp = if (workW == fullW && workH == fullH) source else Bitmap.createScaledBitmap(source, workW, workH, true)

        // 1. Run ML Kit segmentation and refine matte using Guided Filter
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
                    refinedMask = fastGuidedFilter(workBmp, upMask, workW, workH, radius = 6, eps = 0.0025f)
                }
            } catch (_: Exception) {
                hasSubject = false
            }
        }

        val workPixels = IntArray(workW * workH)
        workBmp.getPixels(workPixels, 0, workW, 0, 0, workW, workH)
        if (workBmp !== source) workBmp.recycle()

        val maxRadius = (min(workW, workH) * 0.038f * depthStrength).coerceIn(2f, 34f)
        val result = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val fullRect = Rect(0, 0, fullW, fullH)
        val filterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        if (hasSubject && refinedMask != null) {
            val bgBlurAmt = (1f - backgroundSharpness).coerceIn(0f, 1f)
            val fgBlurAmt = (1f - subjectSharpness).coerceIn(0f, 1f)

            // Build feathered high-accuracy alpha mask
            val maskBitmap = buildFeatheredMaskBitmap(refinedMask, workW, workH)

            // 2. Render Background Layer (with Subject Inpainted Out -> ZERO HALO!)
            if (lighting == PortraitLighting.STAGE) {
                canvas.drawColor(Color.BLACK)
            } else if (bgBlurAmt > 0.04f) {
                val cleanBgPixels = inpaintBackgroundBehindSubject(workPixels, refinedMask, workW, workH, passes = 6)
                val bokehBg = renderVogelDiscBokeh(
                    srcPixels = cleanBgPixels,
                    mask = refinedMask,
                    w = workW,
                    h = workH,
                    maxRadius = maxRadius * bgBlurAmt,
                    excludeSubject = true,
                    useDepthGradient = true,
                    radialMode = false,
                    focusX = focusX,
                    focusY = focusY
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

            // 3. Composite Foreground Subject (Full-res crisp OR softly defocused during Rack Focus to background)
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
                val bokehFg = renderVogelDiscBokeh(
                    srcPixels = workPixels,
                    mask = refinedMask,
                    w = workW,
                    h = workH,
                    maxRadius = maxRadius * fgBlurAmt * 0.88f,
                    excludeSubject = false,
                    useDepthGradient = false,
                    radialMode = false,
                    focusX = focusX,
                    focusY = focusY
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

        // Fallback for objects / landscapes without a person: optical radial disc bokeh around tapped focus point
        val radialBokeh = renderVogelDiscBokeh(
            srcPixels = workPixels,
            mask = null,
            w = workW,
            h = workH,
            maxRadius = maxRadius,
            excludeSubject = false,
            useDepthGradient = false,
            radialMode = true,
            focusX = focusX,
            focusY = focusY
        )
        canvas.drawBitmap(radialBokeh, null, fullRect, filterPaint)
        radialBokeh.recycle()

        // Blend full-resolution crisp center around tapped focus point
        val fx = focusX.coerceIn(0.05f, 0.95f) * fullW
        val fy = focusY.coerceIn(0.05f, 0.95f) * fullH
        val sharpR = max(fullW, fullH) * (0.20f + (1f - depthStrength) * 0.25f)
        val layer = canvas.saveLayer(0f, 0f, fullW.toFloat(), fullH.toFloat(), null)
        canvas.drawBitmap(source, 0f, 0f, filterPaint)
        val radialCut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                fx, fy, sharpR,
                intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        canvas.drawRect(0f, 0f, fullW.toFloat(), fullH.toFloat(), radialCut)
        canvas.restoreToCount(layer)
        return result
    }

    /**
     * Pulls surrounding background colors inward across the subject area before blurring.
     * Completely eliminates foreground skin/hair color bleeding (halo) into the blurred background.
     */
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

    /**
     * 28-tap Linear-Light Vogel Spiral Circular Disc Bokeh with Specular Highlight Bloom
     * and subtle sensor micro-grain matching.
     */
    private fun renderVogelDiscBokeh(
        srcPixels: IntArray,
        mask: FloatArray?,
        w: Int,
        h: Int,
        maxRadius: Float,
        excludeSubject: Boolean,
        useDepthGradient: Boolean,
        radialMode: Boolean,
        focusX: Float,
        focusY: Float
    ): Bitmap {
        val total = w * h
        val linR = FloatArray(total)
        val linG = FloatArray(total)
        val linB = FloatArray(total)
        val lumBoost = FloatArray(total)

        // Precompute linear light & specular highlight weights once per pixel
        for (i in 0 until total) {
            val p = srcPixels[i]
            val r = srgbToLinear[(p ushr 16) and 0xFF]
            val g = srgbToLinear[(p ushr 8) and 0xFF]
            val b = srgbToLinear[p and 0xFF]
            linR[i] = r
            linG[i] = g
            linB[i] = b
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            // Highlight bloom gives authentic circular glowing bokeh discs on bright lights
            lumBoost[i] = 1f + 3.2f * lum * lum * lum
        }

        val outPixels = IntArray(total)
        val aspect = h.toFloat() / w.toFloat()
        val wm1 = w - 1
        val hm1 = h - 1

        for (y in 0 until h) {
            val uvY = y.toFloat() / hm1.coerceAtLeast(1)
            val row = y * w
            val depthGrad = if (useDepthGradient) {
                val t = ((1f - uvY) / 0.82f).coerceIn(0f, 1f)
                0.60f + 0.40f * (t * t * (3f - 2f * t))
            } else 1f

            for (x in 0 until w) {
                val idx = row + x
                val coc = if (radialMode) {
                    val dx = (x.toFloat() / wm1.coerceAtLeast(1)) - focusX
                    val dy = (uvY - focusY) * aspect
                    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    ((dist - 0.14f) / 0.34f).coerceIn(0f, 1f)
                } else {
                    depthGrad
                }

                val rad = maxRadius * coc
                if (rad < 1.1f) {
                    outPixels[idx] = srcPixels[idx]
                    continue
                }

                var rAcc = 0f
                var gAcc = 0f
                var bAcc = 0f
                var wAcc = 0f

                for (k in 0 until 28) {
                    val sx = (x + discOffsetsX[k] * rad).roundToInt().coerceIn(0, wm1)
                    val sy = (y + discOffsetsY[k] * rad).roundToInt().coerceIn(0, hm1)
                    val sIdx = sy * w + sx

                    var sw = lumBoost[sIdx]
                    if (excludeSubject && mask != null) {
                        val sm = mask[sIdx]
                        if (sm > 0.58f) continue
                        if (sm > 0.32f) sw *= (1f - (sm - 0.32f) / 0.26f)
                    }
                    rAcc += linR[sIdx] * sw
                    gAcc += linG[sIdx] * sw
                    bAcc += linB[sIdx] * sw
                    wAcc += sw
                }

                if (wAcc > 0.001f) {
                    val inv = 1f / wAcc
                    // Subtle deterministic filmic micro-grain so bokeh matches real sensor texture
                    val hash = ((x * 374761393 + y * 668265263) xor (x * y)) and 0xFF
                    val grain = ((hash / 255f) - 0.5f) * 0.006f
                    val rIdx = ((rAcc * inv + grain).coerceIn(0f, 1f) * 4095f).roundToInt()
                    val gIdx = ((gAcc * inv + grain).coerceIn(0f, 1f) * 4095f).roundToInt()
                    val bIdx = ((bAcc * inv + grain).coerceIn(0f, 1f) * 4095f).roundToInt()
                    outPixels[idx] = (0xFF shl 24) or (linearToSrgb[rIdx] shl 16) or (linearToSrgb[gIdx] shl 8) or linearToSrgb[bIdx]
                } else {
                    outPixels[idx] = srcPixels[idx]
                }
            }
        }
        return Bitmap.createBitmap(outPixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun buildFeatheredMaskBitmap(mask: FloatArray, w: Int, h: Int): Bitmap {
        val pix = IntArray(w * h)
        for (i in pix.indices) {
            // Crisp yet organic optical edge curve
            val t = ((mask[i] - 0.34f) / 0.38f).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            val a = (smooth * 255f).roundToInt().coerceIn(0, 255)
            pix[i] = (a shl 24) or 0x00FFFFFF
        }
        return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * O(N) Fast Guided Filter (He et al.): refines low-res AI segmentation mask p
     * using RGB luminance guidance I so hair, face, and clothing edges snap cleanly.
     */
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

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (i in -r..r) sum += src[row + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum / div
                sum += src[row + (x + r + 1).coerceIn(0, w - 1)] - src[row + (x - r).coerceIn(0, w - 1)]
            }
        }
        // Vertical pass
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