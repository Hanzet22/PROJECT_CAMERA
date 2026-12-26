package net.sourceforge.opencamera.live

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.camera.core.ImageProxy

/**
 * PROJECT_CAMERA Phase 5a: deterministic luminance metering for the live
 * intelligence system (pure Kotlin, no model required).
 *
 * Operates directly on the Y plane of CameraX YUV_420_888 frames, downsampled
 * to a small grid so the analyzer stays well inside a 33 ms frame budget.
 * Produces the statistics the capture advisor consumes: histogram, exposure
 * percentiles, highlight/shadow extremes, a Laplacian-based noise estimate
 * and the frame-to-frame motion energy.
 */
class LiveMeter {

    /** Downsampled luminance plane (one 0..255 value per grid cell). */
    data class Grid(val width: Int, val height: Int, val luma: IntArray)

    data class Stats(
        val mean: Int,
        val p50: Int,
        val p90: Int,
        val p95: Int,
        val min: Int,
        val max: Int,
        val highlightClipRatio: Double,
        val shadowCrushRatio: Double,
        val contrast: Double,
        val noise: Double,
        val histogram: IntArray
    )

    /** Downsamples the Y plane into a grid of at most [maxDim] columns. */
    fun extractLumaGrid(image: ImageProxy, maxDim: Int = METER_GRID_DIM): Grid? {
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val width = image.width
            val height = image.height
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val gridW = if (width <= maxDim) width else maxDim
            val gridH = (height * gridW / width).coerceAtLeast(1)
            val luma = IntArray(gridW * gridH)
            var index = 0
            for (gy in 0 until gridH) {
                val sy = (gy * height) / gridH
                val rowBase = sy * rowStride
                for (gx in 0 until gridW) {
                    val sx = (gx * width) / gridW
                    luma[index++] = buffer.get(rowBase + sx * pixelStride).toInt() and 0xFF
                }
            }
            Grid(gridW, gridH, luma)
        } catch (e: Exception) {
            null
        }
    }

    fun analyze(grid: Grid): Stats {
        val luma = grid.luma
        val count = luma.size
        val histogram = IntArray(HISTOGRAM_BINS)
        var sum = 0L
        var clipped = 0
        var crushed = 0
        var min = 255
        var max = 0
        for (v in luma) {
            histogram[v * HISTOGRAM_BINS / 256]++
            sum += v
            if (v >= HIGHLIGHT_LEVEL) clipped++
            if (v <= SHADOW_LEVEL) crushed++
            if (v < min) min = v
            if (v > max) max = v
        }
        val p50 = percentile(histogram, count, 0.50)
        val p90 = percentile(histogram, count, 0.90)
        val p95 = percentile(histogram, count, 0.95)
        val mean = (sum / count).toInt()
        var variance = 0.0
        for (v in luma) {
            val d = (v - mean).toDouble()
            variance += d * d
        }
        variance /= count
        // noise: mean absolute horizontal Laplacian on the downsampled grid
        var lapSum = 0.0
        var lapCount = 0
        val w = grid.width
        val h = grid.height
        for (y in 0 until h) {
            for (x in 1 until w - 1) {
                val c = luma[y * w + x]
                val l = luma[y * w + x - 1]
                val r = luma[y * w + x + 1]
                lapSum += Math.abs(c * 2 - l - r)
                lapCount++
            }
        }
        return Stats(
            mean = mean,
            p50 = p50,
            p90 = p90,
            p95 = p95,
            min = min,
            max = max,
            highlightClipRatio = clipped / count.toDouble(),
            shadowCrushRatio = crushed / count.toDouble(),
            contrast = Math.sqrt(variance),
            noise = if (lapCount > 0) lapSum / lapCount else 0.0,
            histogram = histogram
        )
    }

    /** Mean absolute difference between two same-shape grids, 0..255 scale. */
    fun motionEnergy(current: Grid, previous: Grid?): Double {
        if (previous == null || previous.width != current.width || previous.height != current.height) {
            return 0.0
        }
        var total = 0L
        val a = current.luma
        val b = previous.luma
        for (i in a.indices) {
            total += Math.abs(a[i] - b[i])
        }
        return total / a.size.toDouble()
    }

    /** Renders the 64-bin histogram as a compact ARGB bitmap for the UI. */
    fun renderHistogram(histogram: IntArray, width: Int = HISTOGRAM_VIEW_WIDTH, height: Int = HISTOGRAM_VIEW_HEIGHT): Bitmap {
        val maxCount = (histogram.maxOrNull() ?: 1).coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF1A1A22.toInt())
        val paint = Paint()
        paint.color = 0xFF7C4DFF.toInt()
        val binWidth = width.toFloat() / histogram.size
        for (i in histogram.indices) {
            val barHeight = histogram[i] * height / maxCount
            if (barHeight > 0) {
                val left = i * binWidth
                val right = if (i == histogram.size - 1) width.toFloat() else (i + 1) * binWidth
                canvas.drawRect(left, (height - barHeight).toFloat(), right, height.toFloat(), paint)
            }
        }
        return bitmap
    }

    private fun percentile(histogram: IntArray, count: Int, fraction: Double): Int {
        val target = (count * fraction).toInt().coerceAtLeast(1)
        var cumulative = 0
        for (bin in histogram.indices) {
            cumulative += histogram[bin]
            if (cumulative >= target) {
                return (bin * 256 / HISTOGRAM_BINS).coerceAtMost(255)
            }
        }
        return 255
    }

    companion object {
        private const val HISTOGRAM_BINS = 64
        private const val HIGHLIGHT_LEVEL = 250
        private const val SHADOW_LEVEL = 8
        const val METER_GRID_DIM = 96
        const val PEAKING_GRID_DIM = 256
        const val HISTOGRAM_VIEW_WIDTH = 512
        const val HISTOGRAM_VIEW_HEIGHT = 128
    }
}
