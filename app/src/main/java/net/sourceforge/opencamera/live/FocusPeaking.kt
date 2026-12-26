package net.sourceforge.opencamera.live

import android.graphics.Bitmap

/**
 * PROJECT_CAMERA Phase 5a: focus peaking for the live intelligence system.
 *
 * Runs a Sobel operator over the downsampled luminance grid and highlights
 * the cells whose edge energy exceeds an adaptive threshold
 * (mean + k * std). High-energy cells are painted with a green "peaking"
 * overlay whose alpha scales with edge strength, the way manual-focus
 * assistants in pro camera apps do.
 *
 * Works on the same Grid type as [LiveMeter] so the analyzer can extract a
 * wider 256-column grid every other frame without touching the preview
 * pipeline.
 */
class FocusPeaking {

    data class Result(val bitmap: Bitmap, val coveragePercent: Double)

    /**
     * Detects in-focus regions on [grid]. [sensitivity] shifts the adaptive
     * threshold: 1.0 is balanced, lower values peak more aggressively.
     * Returns null when the grid is too small to differentiate.
     */
    fun detect(grid: LiveMeter.Grid, sensitivity: Double = PEAKING_SENSITIVITY): Result? {
        val w = grid.width
        val h = grid.height
        if (w < 3 || h < 3) return null
        val luma = grid.luma
        val mag = DoubleArray(w * h)
        var magSum = 0.0
        var magSqSum = 0.0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val tl = luma[i - w - 1].toDouble()
                val t = luma[i - w].toDouble()
                val tr = luma[i - w + 1].toDouble()
                val l = luma[i - 1].toDouble()
                val r = luma[i + 1].toDouble()
                val bl = luma[i + w - 1].toDouble()
                val b = luma[i + w].toDouble()
                val br = luma[i + w + 1].toDouble()
                val gx = (tr + 2 * r + br) - (tl + 2 * l + bl)
                val gy = (bl + 2 * b + br) - (tl + 2 * t + tr)
                val m = Math.sqrt(gx * gx + gy * gy)
                mag[i] = m
                magSum += m
                magSqSum += m * m
            }
        }
        val inner = (w - 2) * (h - 2)
        if (inner <= 0) return null
        val mean = magSum / inner
        val std = Math.sqrt(Math.max(magSqSum / inner - mean * mean, 0.0))
        val threshold = Math.max(mean + sensitivity * std * 0.8, MIN_THRESHOLD)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        var peaked = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val m = mag[y * w + x]
                if (m >= threshold) {
                    peaked++
                    val strength = ((m - threshold) / (std * 3.0 + 1.0)).coerceIn(0.0, 1.0)
                    val alpha = (64 + strength * 191).toInt()
                    pixels[y * w + x] = (alpha shl 24) or 0x00E850
                }
            }
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        val coverage = peaked / inner.toDouble() * 100.0
        return Result(bitmap, coverage)
    }

    companion object {
        const val PEAKING_SENSITIVITY = 1.0
        private const val MIN_THRESHOLD = 12.0
    }
}
