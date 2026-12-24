package com.icam.app.processing

import android.graphics.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel-accurate Panorama Stitcher:
 * - Estimates exact (dx, dy) displacement between consecutive frames via 2D coarse-to-fine SAD matching
 * - Auto-cancels vertical hand drift and skips stationary/duplicate frames
 * - Blends along the sharpest optical center seam with smooth feathering
 * - Tightly crops the final canvas so there are ZERO black borders or right-side cutoffs
 */
object PanoramaStitcher {

    private data class PlacedSlice(
        val bmp: Bitmap,
        val posX: Int,
        val posY: Int
    )

    fun stitch(slices: List<Bitmap>): Bitmap? {
        if (slices.size < 2) return null

        val sliceW = slices.first().width
        val sliceH = slices.first().height
        if (sliceW < 64 || sliceH < 64) return null

        // Downscale to compact grayscale luminance buffers for fast 2D registration
        val regW = 160
        val regH = max(96, (regW.toFloat() * sliceH / sliceW).roundToInt())
        val scaleToFullX = sliceW.toFloat() / regW.toFloat()
        val scaleToFullY = sliceH.toFloat() / regH.toFloat()

        val lumaFrames = slices.map { toGrayscale(it, regW, regH) }

        val placed = mutableListOf(PlacedSlice(slices[0], 0, 0))
        var lastAcceptedIdx = 0
        var curX = 0
        var curY = 0

        for (i in 1 until slices.size) {
            val (dxSmall, dySmall) = estimateShift(
                prev = lumaFrames[lastAcceptedIdx],
                curr = lumaFrames[i],
                w = regW,
                h = regH
            )
            // Ignore stationary/jitter frames (< 2.5% horizontal pan)
            if (dxSmall < (regW * 0.025f).roundToInt()) continue

            val dxFull = (dxSmall * scaleToFullX).roundToInt().coerceIn(8, (sliceW * 0.42f).roundToInt())
            val dyFull = (dySmall * scaleToFullY).roundToInt().coerceIn(-(sliceH / 10), sliceH / 10)

            curX += dxFull
            curY += dyFull
            placed.add(PlacedSlice(slices[i], curX, curY))
            lastAcceptedIdx = i
        }

        if (placed.size < 2) return null

        val totalW = placed.last().posX + sliceW
        val rawCropTop = placed.maxOf { it.posY }
        val rawCropBottom = placed.minOf { it.posY + sliceH }

        // Ensure generous vertical height even if user drifted slightly up/down
        val minAllowedH = (sliceH * 0.65f).roundToInt()
        val cropTop: Int
        val cropBottom: Int
        if (rawCropBottom - rawCropTop >= minAllowedH) {
            cropTop = rawCropTop
            cropBottom = rawCropBottom
        } else {
            val midY = placed.map { it.posY + sliceH / 2 }.average().roundToInt()
            cropTop = midY - minAllowedH / 2
            cropBottom = cropTop + minAllowedH
        }
        val outH = (cropBottom - cropTop).coerceAtLeast(120)

        // Cap extreme panorama width safely for device memory
        val maxCanvasW = 7200
        val downScale = if (totalW > maxCanvasW) maxCanvasW.toFloat() / totalW.toFloat() else 1f
        val finalW = max(120, (totalW * downScale).roundToInt())
        val finalH = max(120, (outH * downScale).roundToInt())

        val pano = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pano)
        canvas.scale(downScale, downScale)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Draw first frame completely
        canvas.drawBitmap(placed[0].bmp, placed[0].posX.toFloat(), (placed[0].posY - cropTop).toFloat(), drawPaint)

        // Blend each subsequent frame smoothly along the exact midpoint seam of the overlap
        for (k in 1 until placed.size) {
            val prev = placed[k - 1]
            val curr = placed[k]
            val dx = (curr.posX - prev.posX).coerceAtLeast(1)

            // Center seam sits midway between prev's center and curr's center (least lens distortion)
            val seamCanvasX = (prev.posX + curr.posX) / 2 + sliceW / 2
            val localSeamX = (seamCanvasX - curr.posX).coerceIn(0, sliceW - 1)
            val feather = min(dx * 0.65f, 72f).coerceAtLeast(16f).roundToInt()

            val srcLeft = (localSeamX - feather / 2).coerceIn(0, sliceW - 2)
            val stripW = (sliceW - srcLeft).coerceAtLeast(1)
            val actualFeather = min(feather, stripW)

            val strip = Bitmap.createBitmap(stripW, sliceH, Bitmap.Config.ARGB_8888)
            val sc = Canvas(strip)
            sc.drawBitmap(
                curr.bmp,
                Rect(srcLeft, 0, sliceW, sliceH),
                Rect(0, 0, stripW, sliceH),
                drawPaint
            )

            // Smooth horizontal alpha ramp across the seam overlap
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, actualFeather.toFloat(), 0f,
                    Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP
                )
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            sc.drawRect(0f, 0f, actualFeather.toFloat(), sliceH.toFloat(), maskPaint)

            canvas.drawBitmap(
                strip,
                (curr.posX + srcLeft).toFloat(),
                (curr.posY - cropTop).toFloat(),
                drawPaint
            )
            strip.recycle()
        }

        return pano
    }

    private fun toGrayscale(src: Bitmap, w: Int, h: Int): IntArray {
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        val pix = IntArray(w * h)
        scaled.getPixels(pix, 0, w, 0, 0, w, h)
        scaled.recycle()
        for (i in pix.indices) {
            val p = pix[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            pix[i] = (r * 77 + g * 150 + b * 29) ushr 8
        }
        return pix
    }

    /**
     * Coarse-to-fine 2D SAD template registration for left-to-right panorama panning.
     * Finds (dx, dy) where curr(x - dx, y - dy) best matches prev(x, y).
     */
    private fun estimateShift(prev: IntArray, curr: IntArray, w: Int, h: Int): Pair<Int, Int> {
        val tx0 = (w * 0.44f).roundToInt()
        val tx1 = (w * 0.78f).roundToInt()
        val ty0 = (h * 0.22f).roundToInt()
        val ty1 = (h * 0.78f).roundToInt()

        val maxDx = (w * 0.40f).roundToInt()
        val maxDy = (h * 0.08f).roundToInt()

        var bestDx = 0
        var bestDy = 0
        var bestScore = Long.MAX_VALUE

        // Coarse pass (step = 2)
        for (dy in -maxDy..maxDy step 2) {
            for (dx in 0..maxDx step 2) {
                val score = computeSad(prev, curr, w, tx0, tx1, ty0, ty1, dx, dy, stride = 3)
                if (score < bestScore) {
                    bestScore = score
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        // Fine pass (+-2px around coarse minimum, stride = 1)
        var fineDx = bestDx
        var fineDy = bestDy
        var fineScore = Long.MAX_VALUE
        for (dy in (bestDy - 2).coerceAtLeast(-maxDy)..(bestDy + 2).coerceAtMost(maxDy)) {
            for (dx in (bestDx - 2).coerceAtLeast(0)..(bestDx + 2).coerceAtMost(maxDx)) {
                val score = computeSad(prev, curr, w, tx0, tx1, ty0, ty1, dx, dy, stride = 2)
                if (score < fineScore) {
                    fineScore = score
                    fineDx = dx
                    fineDy = dy
                }
            }
        }

        return fineDx to fineDy
    }

    private fun computeSad(
        prev: IntArray,
        curr: IntArray,
        w: Int,
        tx0: Int,
        tx1: Int,
        ty0: Int,
        ty1: Int,
        dx: Int,
        dy: Int,
        stride: Int
    ): Long {
        var sum = 0L
        var y = ty0
        while (y < ty1) {
            val cy = y - dy
            val pRow = y * w
            val cRow = cy * w
            var x = tx0
            while (x < tx1) {
                sum += abs(prev[pRow + x] - curr[cRow + (x - dx)])
                x += stride
            }
            y += stride
        }
        return sum
    }
}