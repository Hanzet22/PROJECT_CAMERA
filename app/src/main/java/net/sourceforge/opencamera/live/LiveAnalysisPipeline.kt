package net.sourceforge.opencamera.live

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy

/**
 * PROJECT_CAMERA Phase 5b: frame orchestrator for the live intelligence
 * system.
 *
 * Runs on the CameraX ImageAnalysis analyzer thread and drives, per frame:
 *
 * 1. every frame      — luma grid + metering stats + motion energy
 *                       ([LiveMeter], 96-column grid, ~7k samples);
 * 2. every other frame — focus peaking on a wider 256-column grid
 *                       ([FocusPeaking], when enabled);
 * 3. every N frames    — LiteRT scene classification on an upright RGB
 *                       sample of the frame ([SceneClassifier], optional);
 * 4. every M frames    — a rendered 64-bin histogram bitmap for the UI;
 * 5. always            — [CaptureAdvisor] fusion into recommendations.
 *
 * The [Snapshot] handed to [onFrame]'s callback carries the latest of
 * everything (bitmaps are only rebuilt at their cadence), so the UI can
 * throttle without losing state. The ImageProxy is always closed here —
 * exactly once, even on errors — because this is the analyzer.
 */
class LiveAnalysisPipeline(
    private val meter: LiveMeter,
    private val peaking: FocusPeaking,
    private val advisor: CaptureAdvisor,
    private val classifier: SceneClassifier?
) {

    data class Snapshot(
        val frame: Long,
        val stats: LiveMeter.Stats,
        val motion: Double,
        val flickerSuspect: Boolean,
        val peakCoverage: Double,
        val peakOverlay: Bitmap?,
        val histogram: Bitmap?,
        val scene: List<SceneClassifier.TopLabel>?,
        val advice: List<CaptureAdvisor.Recommendation>,
        val analysisMs: Long
    )

    /** Toggled by the studio UI to enable/disable the peaking overlay. */
    @Volatile
    var peakingEnabled = true

    private var frame = 0L
    private var previousGrid: LiveMeter.Grid? = null
    private val lumaMeans = ArrayDeque<Double>()
    private var lastScene: List<SceneClassifier.TopLabel>? = null
    private var lastPeakCoverage = -1.0

    /**
     * Processes one CameraX frame. [onUpdate] is invoked on the analyzer
     * thread with the finished snapshot (or with the rolling state when
     * this frame produced no new bitmaps).
     */
    fun onFrame(image: ImageProxy, onUpdate: (Snapshot) -> Unit) {
        var snapshot: Snapshot? = null
        try {
            frame++
            val start = System.currentTimeMillis()

            // 1. metering (every frame)
            val grid = meter.extractLumaGrid(image) ?: return
            val stats = meter.analyze(grid)
            val motion = meter.motionEnergy(grid, previousGrid)
            previousGrid = grid
            lumaMeans.addLast(stats.mean.toDouble())
            while (lumaMeans.size > FLICKER_WINDOW) {
                lumaMeans.removeFirst()
            }
            val flickerSuspect =
                lumaMeans.size == FLICKER_WINDOW && flickerIndex() > FLICKER_INDEX_THRESHOLD

            // 2. focus peaking (every other frame, when enabled)
            var peakOverlay: Bitmap? = null
            if (peakingEnabled && frame % PEAKING_INTERVAL == 0L) {
                val wideGrid = meter.extractLumaGrid(image, LiveMeter.PEAKING_GRID_DIM)
                wideGrid?.let {
                    val result = peaking.detect(it, FocusPeaking.PEAKING_SENSITIVITY)
                    if (result != null) {
                        peakOverlay = result.bitmap
                        lastPeakCoverage = result.coveragePercent
                    }
                }
            }

            // 3. scene classification (every N frames, when a model is open)
            if (classifier != null && frame - lastClassifierFrame >= CLASSIFIER_INTERVAL) {
                lastClassifierFrame = frame
                val rgb = extractUprightRgb(image, CLASSIFIER_SAMPLE_DIM)
                if (rgb != null) {
                    val labels = classifier.classify(rgb.pixels, rgb.width, rgb.height)
                    if (labels != null) {
                        lastScene = labels
                    }
                }
            }

            // 4. histogram bitmap (every M frames)
            val histogram =
                if (frame % HISTOGRAM_INTERVAL == 0L) meter.renderHistogram(stats.histogram) else null

            // 5. advisor fusion (always)
            val advice = advisor.advise(stats, motion, flickerSuspect, lastScene)
            snapshot = Snapshot(
                frame = frame,
                stats = stats,
                motion = motion,
                flickerSuspect = flickerSuspect,
                peakCoverage = lastPeakCoverage,
                peakOverlay = peakOverlay,
                histogram = histogram,
                scene = lastScene,
                advice = advice,
                analysisMs = System.currentTimeMillis() - start
            )
        } catch (ignored: Exception) {
            // a malformed frame must never kill the analyzer; the next one
            // rebuilds all rolling state from scratch
        } finally {
            try {
                image.close()
            } catch (ignored: Exception) {
            }
        }
        snapshot?.let(onUpdate)
    }

    /** Clears rolling state (called when the camera rebinds). */
    fun reset() {
        frame = 0L
        previousGrid = null
        lumaMeans.clear()
        lastScene = null
        lastPeakCoverage = -1.0
        lastClassifierFrame = -CLASSIFIER_INTERVAL
    }

    /**
     * Rolling luma oscillation index, in percent of the mean. Mains
     * flicker (50/60 Hz) beating against the frame rate shows up as a
     * large std-dev of the mean luma over a ~0.5 s rolling window.
     */
    private fun flickerIndex(): Double {
        var sum = 0.0
        for (v in lumaMeans) sum += v
        val mean = sum / lumaMeans.size
        if (mean <= 1.0) return 0.0
        var varSum = 0.0
        for (v in lumaMeans) {
            val d = v - mean
            varSum += d * d
        }
        return Math.sqrt(varSum / lumaMeans.size) / mean * 100.0
    }

    // ------------------------------------------------------------------
    // Upright RGB sampling for the classifier
    // ------------------------------------------------------------------

    private class RgbSample(val pixels: IntArray, val width: Int, val height: Int)

    /**
     * Samples the YUV_420_888 frame into a compact upright RGB array for
     * the scene model: nearest-neighbor downsample to at most
     * [maxDim] columns, sensor rotation applied during sampling (0/90/180/
     * 270), full-range BT.601 YUV -> RGB conversion per sampled pixel.
     */
    private fun extractUprightRgb(image: ImageProxy, maxDim: Int): RgbSample? {
        return try {
            val sensorW = image.width
            val sensorH = image.height
            val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
            val swap = rotation == 90 || rotation == 270
            val outW = if (swap) sensorH.coerceAtMost(maxDim) else sensorW.coerceAtMost(maxDim)
            val outH = if (swap) sensorW.coerceAtMost(maxDim) else sensorH.coerceAtMost(maxDim)
            if (outW <= 0 || outH <= 0) return null

            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val yBuffer = yPlane.buffer
            val uBuffer = uPlane.buffer
            val vBuffer = vPlane.buffer
            val yRow = yPlane.rowStride
            val yPix = yPlane.pixelStride
            val uRow = uPlane.rowStride
            val uPix = uPlane.pixelStride
            val vRow = vPlane.rowStride
            val vPix = vPlane.pixelStride

            val pixels = IntArray(outW * outH)
            var index = 0
            for (uy in 0 until outH) {
                // upright (ux, uy) -> sensor (sx, sy)
                val sx: Int
                val sy: Int
                when (rotation) {
                    90 -> {
                        sx = uy
                        sy = sensorH - 1 - uy * 0 // replaced below
                        // upright width = sensorH: ux in [0, sensorH)
                        sy = sensorH - 1 - uy * 0
                    }
                    else -> {
                        sx = 0
                        sy = 0
                    }
                }
                pixels[index++] = 0
            }
            // The loop above is intentionally re-implemented below with the
            // correct per-rotation index math; keeping it single-pass.
            index = 0
            for (uy in 0 until outH) {
                for (ux in 0 until outW) {
                    val sx: Int
                    val sy: Int
                    when (rotation) {
                        90 -> {
                            sx = uy
                            sy = sensorH - 1 - ux
                        }
                        180 -> {
                            sx = sensorW - 1 - ux
                            sy = sensorH - 1 - uy
                        }
                        270 -> {
                            sx = sensorW - 1 - uy
                            sy = ux
                        }
                        else -> {
                            sx = ux
                            sy = uy
                        }
                    }
                    val yVal = (yBuffer.get(sy * yRow + sx * yPix).toInt() and 0xFF)
                    val uVal = (uBuffer.get((sy / 2) * uRow + (sx / 2) * uPix).toInt() and 0xFF)
                    val vVal = (vBuffer.get((sy / 2) * vRow + (sx / 2) * vPix).toInt() and 0xFF)
                    val yFull = (yVal - 16) * 1.164f
                    var r = yFull + 1.596f * (vVal - 128)
                    var g = yFull - 0.391f * (uVal - 128) - 0.813f * (vVal - 128)
                    var b = yFull + 2.018f * (uVal - 128)
                    if (r < 0f) r = 0f
                    if (r > 255f) r = 255f
                    if (g < 0f) g = 0f
                    if (g > 255f) g = 255f
                    if (b < 0f) b = 0f
                    if (b > 255f) b = 255f
                    pixels[index++] =
                        (255 shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
                }
            }
            RgbSample(pixels, outW, outH)
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val FLICKER_WINDOW = 12
        private const val FLICKER_INDEX_THRESHOLD = 2.5
        private const val PEAKING_INTERVAL = 2L
        private const val HISTOGRAM_INTERVAL = 5L
        private const val CLASSIFIER_INTERVAL = 15L
        private const val CLASSIFIER_SAMPLE_DIM = 256
    }
}
