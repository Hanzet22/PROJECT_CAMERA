package net.sourceforge.opencamera.night

import net.sourceforge.opencamera.hdrplus.HdrPlusPipeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.cancellation.CancellationException

/**
 * JVM tests for the Phase 8 end-to-end night pipeline: frame selection,
 * dark-frame subtraction, the Phase 7 merge reuse, the tone map stage,
 * dimension validation, cancellation and progress reporting.
 */
class NightPipelineTest {

    private val pipeline = NightPipeline()

    /** 48x48 sRGB-encoded diagonal gradient (deterministic). */
    private fun gradient(shiftX: Int = 0, shiftY: Int = 0, jitter: Int = 0): HdrPlusPipeline.FrameInput {
        val w = 48
        val h = 48
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val sx = (x - shiftX).coerceIn(0, w - 1)
                val sy = (y - shiftY).coerceIn(0, h - 1)
                val base = 12 + (sx * 2 + sy) / 3 // stays dark: bytes 12..43
                val v = (base + jitter).coerceIn(0, 255)
                pixels[y * w + x] =
                    0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
            }
        }
        return HdrPlusPipeline.FrameInput(pixels, w, h, 0.0, 1.0)
    }

    private fun plan(
        gain: Double,
        frames: Int,
        dark: Boolean,
    ) = NightPlanner.NightPlan(
        targetGainStops = gain,
        useFrameCount = frames,
        useDarkFrame = dark,
        motionAdvisory = NightPlanner.MotionAdvisory.LOW,
        highlightLimited = false,
        estimatedMergedSigma = 0.5,
    )

    private fun darkFrame(offset: Int, w: Int = 48, h: Int = 48, hotIndex: Int = -1): NightPipeline.DarkFrame {
        val pixels = IntArray(w * h) { i ->
            val v = if (i == hotIndex) 200 else offset
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        return NightPipeline.DarkFrame(pixels, w, h)
    }

    private fun meanGray(pixels: IntArray): Double {
        var sum = 0L
        for (p in pixels) sum += (p ushr 16 and 0xFF) + (p ushr 8 and 0xFF) + (p and 0xFF)
        return sum / (pixels.size * 3.0)
    }

    // ------------------------------------------------------------------
    // End to end
    // ------------------------------------------------------------------

    @Test
    fun endToEndMergeProducesStatsAndBrightens() {
        val frames = listOf(
            gradient(),
            gradient(shiftX = 2, jitter = 1),
            gradient(shiftY = 1, jitter = -1),
            gradient(shiftX = 1, shiftY = 1),
        )
        val result = pipeline.process(frames, null, plan(gain = 2.0, frames = 4, dark = false))
        assertEquals(4, result.framesUsed)
        assertEquals(3, result.frameStats.size)
        assertTrue(result.referenceIndex in 0..3)
        assertFalse(result.darkApplied)
        // The tone map brightened the merged output.
        assertTrue(
            "night gain must brighten: before=${result.tone.meanLumaBefore} after=${result.tone.meanLumaAfter}",
            result.tone.meanLumaAfter > result.tone.meanLumaBefore,
        )
        // Merged output is brighter than the untouched reference too.
        val refMean = meanGray(frames[0].pixels)
        assertTrue(meanGray(result.pixels) > refMean)
    }

    @Test
    fun darkFrameRemovesTheFixedOffset() {
        val frames = listOf(gradient(), gradient(jitter = 1), gradient(jitter = -1))
        val without = pipeline.process(frames, null, plan(gain = 0.0, frames = 3, dark = false))
        val with = pipeline.process(frames, darkFrame(offset = 14), plan(gain = 0.0, frames = 3, dark = true))
        assertTrue(with.darkApplied)
        assertTrue(
            "subtracting dark current must darken: ${with.tone.meanLumaAfter} vs ${without.tone.meanLumaAfter}",
            with.tone.meanLumaAfter < without.tone.meanLumaAfter,
        )
    }

    @Test
    fun darkFrameRemovesHotPixelArtifacts() {
        // A hot pixel (byte 200) present in every frame at the same
        // coordinate; the dark frame carries it too. With subtraction the
        // coordinate must come back at the surrounding gradient level.
        val w = 48
        val hotIndex = 24 * w + 24
        val frames = listOf(
            gradientWithHot(hotIndex),
            gradientWithHot(hotIndex, jitter = 1),
        )
        val withDark = pipeline.process(frames, darkFrame(offset = 12, hotIndex = hotIndex), plan(gain = 0.0, frames = 2, dark = true))
        val neighbor = withDark.pixels[(24 * w + 23)] and 0xFF
        val center = withDark.pixels[hotIndex] and 0xFF
        assertTrue(
            "hot spot must not survive: center=$center neighbor=$neighbor",
            kotlin.math.abs(center - neighbor) <= 3,
        )
        assertTrue("hot byte 200 must be gone", center < 100)
    }

    private fun gradientWithHot(hotIndex: Int, jitter: Int = 0): HdrPlusPipeline.FrameInput {
        val base = gradient(jitter = jitter)
        base.pixels[hotIndex] = 0xFF000000.toInt() or (200 shl 16) or (200 shl 8) or 200
        return base
    }

    // ------------------------------------------------------------------
    // Selection, validation, cancellation, progress
    // ------------------------------------------------------------------

    @Test
    fun frameSelectionFollowsThePlan() {
        val frames = listOf(
            gradient(),
            gradient(jitter = 1),
            gradient(jitter = -1),
            gradient(jitter = 2),
            gradient(jitter = -2),
            gradient(jitter = 3),
        )
        val result = pipeline.process(frames, null, plan(gain = 0.0, frames = 3, dark = false))
        assertEquals(3, result.framesUsed)
        assertEquals(2, result.frameStats.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun mismatchedDarkDimensionsThrow() {
        val frames = listOf(gradient(), gradient(jitter = 1))
        pipeline.process(frames, darkFrame(offset = 10, w = 24, h = 24), plan(gain = 0.0, frames = 2, dark = true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun mismatchedFrameDimensionsThrow() {
        val frames = listOf(gradient(), HdrPlusPipeline.FrameInput(IntArray(24 * 24), 24, 24, 0.0, 1.0))
        pipeline.process(frames, null, plan(gain = 0.0, frames = 2, dark = false))
    }

    @Test(expected = CancellationException::class)
    fun cancellationSurfaces() {
        val frames = listOf(gradient(), gradient(jitter = 1), gradient(jitter = -1))
        pipeline.process(frames, null, plan(gain = 1.0, frames = 3, dark = false), isCancelled = { true })
    }

    @Test
    fun progressReachesOne() {
        val frames = listOf(gradient(), gradient(jitter = 1), gradient(jitter = -1))
        var last = 0f
        pipeline.process(frames, darkFrame(offset = 12), plan(gain = 1.0, frames = 3, dark = true)) { f -> last = f }
        assertEquals(1f, last, 1e-6f)
    }

    // ------------------------------------------------------------------
    // Noise reduction (temporal averaging)
    // ------------------------------------------------------------------

    @Test
    fun mergingTwoOppositeJittersRecoversTheBase() {
        // frame0 = base - 6 bytes, frame1 = base + 6 bytes: the robust merge
        // averages in linear light and lands far closer to the base than
        // either input frame. The tone map runs with the lift disabled so
        // the comparison isolates the merge (the default lift would brighten
        // this whole dark gradient and dominate the error).
        val merging = NightPipeline(toneMap = NightToneMap(shadowLift = 0.0))
        val base = gradient()
        val low = gradient(jitter = -6)
        val high = gradient(jitter = 6)
        val result = merging.process(listOf(low, high), null, plan(gain = 0.0, frames = 2, dark = false))
        val mergedError = totalAbsError(result.pixels, base.pixels)
        val lowError = totalAbsError(low.pixels, base.pixels)
        assertTrue(
            "merged error ($mergedError) must beat the single-frame error ($lowError)",
            mergedError < lowError,
        )
    }

    private fun totalAbsError(a: IntArray, b: IntArray): Long {
        var sum = 0L
        for (i in a.indices) {
            sum += kotlin.math.abs((a[i] ushr 16 and 0xFF) - (b[i] ushr 16 and 0xFF))
            sum += kotlin.math.abs((a[i] ushr 8 and 0xFF) - (b[i] ushr 8 and 0xFF))
            sum += kotlin.math.abs((a[i] and 0xFF) - (b[i] and 0xFF))
        }
        return sum
    }
}
