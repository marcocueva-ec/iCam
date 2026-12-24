package com.icam.app.processing

import android.graphics.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object PanoramaStitcher {

    private data class RegFrame(val luma: IntArray, val edgeX: IntArray)
    private data class PlacedSlice(val bmp: Bitmap, val posX: Int, val posY: Int)

    fun stitch(slices: List<Bitmap>): Bitmap? {
        if (slices.size < 2) return null

        val sliceW = slices.first().width
        val sliceH = slices.first().height
        if (sliceW < 64 || sliceH < 64) return null

        val regW = 160
        val regH = max(96, (regW.toFloat() * sliceH / sliceW).roundToInt())
        val scaleToFullX = sliceW.toFloat() / regW.toFloat()
        val scaleToFullY = sliceH.toFloat() / regH.toFloat()

        val regFrames = slices.map { buildRegFrame(it, regW, regH) }

        val placed = mutableListOf(PlacedSlice(slices[0], 0, 0))
        var lastAcceptedIdx = 0
        var curX = 0
        var curY = 0
        val minStepSmall = max(5, (regW * 0.045f).roundToInt())

        for (i in 1 until slices.size) {
            val (dxSmall, dySmall) = estimateShift(
                prev = regFrames[lastAcceptedIdx],
                curr = regFrames[i],
                w = regW,
                h = regH
            )
            // Skip frames where camera hasn't panned enough yet
            if (dxSmall < minStepSmall) continue

            val dxFull = (dxSmall * scaleToFullX).roundToInt().coerceIn(16, (sliceW * 0.45f).roundToInt())
            val dyFull = (dySmall * scaleToFullY).roundToInt().coerceIn(-(sliceH / 12), sliceH / 12)

            curX += dxFull
            curY += dyFull
            placed.add(PlacedSlice(slices[i], curX, curY))
            lastAcceptedIdx = i
        }

        if (placed.size < 2) return null

        val totalW = placed.last().posX + sliceW
        val rawCropTop = placed.maxOf { it.posY }
        val rawCropBottom = placed.minOf { it.posY + sliceH }

        val minAllowedH = (sliceH * 0.68f).roundToInt()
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

        // Blend each next frame cleanly along the exact overlap midpoint (zero duplicates!)
        for (k in 1 until placed.size) {
            val prev = placed[k - 1]
            val curr = placed[k]
            val dx = (curr.posX - prev.posX).coerceAtLeast(1)

            val seamCanvasX = (prev.posX + curr.posX) / 2 + sliceW / 2
            val localSeamX = (seamCanvasX - curr.posX).coerceIn(0, sliceW - 1)
            val feather = min(dx * 0.55f, 56f).coerceAtLeast(14f).roundToInt()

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

    private fun buildRegFrame(src: Bitmap, w: Int, h: Int): RegFrame {
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        val pix = IntArray(w * h)
        scaled.getPixels(pix, 0, w, 0, 0, w, h)
        scaled.recycle()

        val luma = IntArray(w * h)
        for (i in pix.indices) {
            val p = pix[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            luma[i] = (r * 77 + g * 150 + b * 29) ushr 8
        }

        // Horizontal derivative emphasizes vertical edges (monitors, mugs, doors, walls) for rock-solid X alignment
        val edgeX = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 1 until w - 1) {
                edgeX[row + x] = luma[row + x + 1] - luma[row + x - 1]
            }
        }
        return RegFrame(luma, edgeX)
    }

    private fun estimateShift(prev: RegFrame, curr: RegFrame, w: Int, h: Int): Pair<Int, Int> {
        val tx0 = (w * 0.40f).roundToInt()
        val tx1 = (w * 0.86f).roundToInt()
        val ty0 = (h * 0.16f).roundToInt()
        val ty1 = (h * 0.84f).roundToInt()

        val maxDx = (w * 0.38f).roundToInt()
        val maxDy = (h * 0.08f).roundToInt()

        var bestDx = 0
        var bestDy = 0
        var bestScore = Long.MAX_VALUE

        for (dy in -maxDy..maxDy step 2) {
            for (dx in 0..maxDx step 2) {
                val score = computeScore(prev, curr, w, tx0, tx1, ty0, ty1, dx, dy, stride = 3)
                if (score < bestScore) {
                    bestScore = score
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        var fineDx = bestDx
        var fineDy = bestDy
        var fineScore = Long.MAX_VALUE
        for (dy in (bestDy - 2).coerceAtLeast(-maxDy)..(bestDy + 2).coerceAtMost(maxDy)) {
            for (dx in (bestDx - 2).coerceAtLeast(0)..(bestDx + 2).coerceAtMost(maxDx)) {
                val score = computeScore(prev, curr, w, tx0, tx1, ty0, ty1, dx, dy, stride = 2)
                if (score < fineScore) {
                    fineScore = score
                    fineDx = dx
                    fineDy = dy
                }
            }
        }
        return fineDx to fineDy
    }

    private fun computeScore(
        prev: RegFrame,
        curr: RegFrame,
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
        val pLuma = prev.luma; val cLuma = curr.luma
        val pEdge = prev.edgeX; val cEdge = curr.edgeX
        while (y < ty1) {
            val cy = y - dy
            val pRow = y * w
            val cRow = cy * w
            var x = tx0
            while (x < tx1) {
                val pi = pRow + x
                val ci = cRow + (x - dx)
                sum += abs(pLuma[pi] - cLuma[ci]) + 2L * abs(pEdge[pi] - cEdge[ci])
                x += stride
            }
            y += stride
        }
        return sum
    }
}