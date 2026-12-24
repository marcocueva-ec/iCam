package com.icam.app.processing

import android.graphics.Bitmap
import com.icam.app.camera.TrackedTargetBox
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lightweight user-initiated visual object tracker (Mean-Subtracted SAD template matching).
 * - NEVER activates automatically; only locks onto the exact object/subject the user taps.
 * - Brightness/exposure invariant (mean-subtracted), so auto-exposure changes don't break lock.
 * - Works on anything: hands, products, cars, faces, pets.
 */
class TouchTracker {

    private var template: FloatArray? = null
    private var tplSize = 24
    private var lastCxPx = 0f
    private var lastCyPx = 0f
    private var frameW = 0
    private var frameH = 0
    private var lostFrames = 0

    @Synchronized
    fun clear() {
        template = null
        lostFrames = 0
    }

    @Synchronized
    fun isLocked(): Boolean = template != null

    @Synchronized
    fun lockAt(frame: Bitmap, normX: Float, normY: Float): TrackedTargetBox {
        frameW = frame.width
        frameH = frame.height
        tplSize = (minOf(frameW, frameH) * 0.16f).roundToInt().coerceIn(18, 28)
        if (tplSize % 2 != 0) tplSize++

        val half = tplSize / 2
        val cx = (normX.coerceIn(0.08f, 0.92f) * frameW).roundToInt().coerceIn(half, frameW - half - 1)
        val cy = (normY.coerceIn(0.08f, 0.92f) * frameH).roundToInt().coerceIn(half, frameH - half - 1)

        val luma = toLuma(frame)
        template = extractZeroMeanPatch(luma, frameW, cx, cy, tplSize)
        lastCxPx = cx.toFloat()
        lastCyPx = cy.toFloat()
        lostFrames = 0

        val hw = (half.toFloat() / frameW.toFloat()).coerceIn(0.08f, 0.16f)
        val hh = (half.toFloat() / frameH.toFloat()).coerceIn(0.06f, 0.14f)
        return TrackedTargetBox(
            centerX = cx.toFloat() / frameW.toFloat(),
            centerY = cy.toFloat() / frameH.toFloat(),
            halfW = hw,
            halfH = hh,
            isLost = false
        )
    }

    @Synchronized
    fun update(frame: Bitmap): TrackedTargetBox? {
        val tpl = template ?: return null
        if (frame.width != frameW || frame.height != frameH) {
            clear()
            return null
        }

        val luma = toLuma(frame)
        val half = tplSize / 2
        val searchR = if (lostFrames > 0) 36 else 24

        val minX = (lastCxPx.roundToInt() - searchR).coerceAtLeast(half)
        val maxX = (lastCxPx.roundToInt() + searchR).coerceAtMost(frameW - half - 1)
        val minY = (lastCyPx.roundToInt() - searchR).coerceAtLeast(half)
        val maxY = (lastCyPx.roundToInt() + searchR).coerceAtMost(frameH - half - 1)

        var bestX = lastCxPx.roundToInt().coerceIn(minX, maxX)
        var bestY = lastCyPx.roundToInt().coerceIn(minY, maxY)
        var bestErr = Float.MAX_VALUE

        // Coarse pass (step 2, patch stride 2)
        var y = minY
        while (y <= maxY) {
            var x = minX
            while (x <= maxX) {
                val err = matchPatchError(luma, frameW, x, y, tpl, tplSize, stride = 2)
                if (err < bestErr) {
                    bestErr = err
                    bestX = x
                    bestY = y
                }
                x += 2
            }
            y += 2
        }

        // Fine pass (+-2px, stride 1)
        val fMinX = (bestX - 2).coerceAtLeast(half)
        val fMaxX = (bestX + 2).coerceAtMost(frameW - half - 1)
        val fMinY = (bestY - 2).coerceAtLeast(half)
        val fMaxY = (bestY + 2).coerceAtMost(frameH - half - 1)
        var fineX = bestX
        var fineY = bestY
        var fineErr = Float.MAX_VALUE
        for (fy in fMinY..fMaxY) {
            for (fx in fMinX..fMaxX) {
                val err = matchPatchError(luma, frameW, fx, fy, tpl, tplSize, stride = 1)
                if (err < fineErr) {
                    fineErr = err
                    fineX = fx
                    fineY = fy
                }
            }
        }

        val hw = (half.toFloat() / frameW.toFloat()).coerceIn(0.08f, 0.16f)
        val hh = (half.toFloat() / frameH.toFloat()).coerceIn(0.06f, 0.14f)

        // Mean absolute error threshold (0..255 scale)
        if (fineErr > 34f) {
            lostFrames++
            return TrackedTargetBox(
                centerX = lastCxPx / frameW.toFloat(),
                centerY = lastCyPx / frameH.toFloat(),
                halfW = hw,
                halfH = hh,
                isLost = lostFrames >= 6
            )
        }

        lostFrames = 0
        // Smooth damping avoids micro-jitter on reticle
        lastCxPx = lastCxPx * 0.30f + fineX * 0.70f
        lastCyPx = lastCyPx * 0.30f + fineY * 0.70f

        // Gentle template adaptation handles gradual rotation/lighting shifts without drifting
        if (fineErr < 22f) {
            val fresh = extractZeroMeanPatch(luma, frameW, fineX, fineY, tplSize)
            for (i in tpl.indices) {
                tpl[i] = tpl[i] * 0.90f + fresh[i] * 0.10f
            }
        }

        return TrackedTargetBox(
            centerX = (lastCxPx / frameW.toFloat()).coerceIn(0.04f, 0.96f),
            centerY = (lastCyPx / frameH.toFloat()).coerceIn(0.04f, 0.96f),
            halfW = hw,
            halfH = hh,
            isLost = false
        )
    }

    private fun toLuma(bmp: Bitmap): IntArray {
        val w = bmp.width
        val h = bmp.height
        val pix = IntArray(w * h)
        bmp.getPixels(pix, 0, w, 0, 0, w, h)
        for (i in pix.indices) {
            val p = pix[i]
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            pix[i] = (r * 77 + g * 150 + b * 29) ushr 8
        }
        return pix
    }

    private fun extractZeroMeanPatch(luma: IntArray, w: Int, cx: Int, cy: Int, size: Int): FloatArray {
        val half = size / 2
        val out = FloatArray(size * size)
        var sum = 0f
        var idx = 0
        for (dy in -half until half) {
            val row = (cy + dy) * w
            for (dx in -half until half) {
                val v = luma[row + (cx + dx)].toFloat()
                out[idx++] = v
                sum += v
            }
        }
        val mean = sum / out.size.toFloat()
        for (i in out.indices) out[i] -= mean
        return out
    }

    private fun matchPatchError(
        luma: IntArray,
        w: Int,
        cx: Int,
        cy: Int,
        tpl: FloatArray,
        size: Int,
        stride: Int
    ): Float {
        val half = size / 2
        var sumVal = 0f
        var cnt = 0
        var dy = -half
        while (dy < half) {
            val row = (cy + dy) * w
            var dx = -half
            while (dx < half) {
                sumVal += luma[row + (cx + dx)]
                cnt++
                dx += stride
            }
            dy += stride
        }
        val mean = sumVal / cnt.coerceAtLeast(1)

        var errSum = 0f
        dy = -half
        while (dy < half) {
            val row = (cy + dy) * w
            val tRow = (dy + half) * size
            var dx = -half
            while (dx < half) {
                val v = luma[row + (cx + dx)] - mean
                val tv = tpl[tRow + (dx + half)]
                errSum += abs(v - tv)
                dx += stride
            }
            dy += stride
        }
        return errSum / cnt.coerceAtLeast(1)
    }
}