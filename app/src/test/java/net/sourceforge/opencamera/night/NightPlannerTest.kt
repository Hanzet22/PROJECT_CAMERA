package net.sourceforge.opencamera.night

import net.sourceforge.opencamera.hdrplus.ImageLuma
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.log2

/**
 * JVM tests for the Phase 8 night planner: exact gain formula against the
 * canonical sRGB decode, highlight cap, motion ladder, frame-count bounds,
 * dark-frame decision and the deterministic metering helpers.
 */
class NightPlannerTest {

    private fun planner(
        target: Double = NightPlanner.DEFAULT_TARGET_MID_LUMA,
        maxGain: Double = NightPlanner.DEFAULT_MAX_GAIN_STOPS,
        maxFrames: Int = NightPlanner.DEFAULT_MAX_FRAMES,
    ) = NightPlanner(target, maxGain, maxFrames)

    private fun scene(p50: Double, p95: Double = p50, noise: Double = 0.0) =
        NightPlanner.SceneStats(
            meanLuma = p50,
            p50Luma = p50,
            p95Luma = p95,
            highlightFraction = 0.0,
            noiseEstimate = noise,
        )

    private fun motion(max: Double) = NightPlanner.MotionStats(meanMotion = max * 0.5, maxMotion = max)

    // ------------------------------------------------------------------
    // Target gain
    // ------------------------------------------------------------------

    @Test
    fun darkSceneGainsExactlyTheMidtoneStops() {
        // p50 = 0.05 -> target 0.35: gain = log2(decode(0.35) / decode(0.05)).
        val expected = log2(
            NightPlanner.srgbDecode(0.35f).toDouble() / NightPlanner.srgbDecode(0.05f).toDouble()
        )
        val plan = planner().plan(scene(p50 = 0.05), motion(max = 0.01), 8, false)
        assertEquals(expected, plan.targetGainStops, 1e-9)
        assertTrue("a dark scene needs a real boost: ${plan.targetGainStops}", plan.targetGainStops > 4.0)
        assertFalse(plan.highlightLimited)
    }

    @Test
    fun brightSceneGetsZeroGain() {
        val plan = planner().plan(scene(p50 = 0.5, p95 = 0.6), motion(max = 0.01), 8, false)
        assertEquals(0.0, plan.targetGainStops, 1e-12)
        assertFalse(plan.highlightLimited)
    }

    @Test
    fun gainIsCappedAtMaxStops() {
        // A near-black scene asks for far more than the 2-stop cap allows.
        val plan = planner(maxGain = 2.0).plan(scene(p50 = 0.02), motion(max = 0.01), 8, false)
        assertEquals(2.0, plan.targetGainStops, 1e-12)
    }

    @Test
    fun brightHighlightsLimitTheGain() {
        // Dark mid-tones but a bright window at P95: the highlight cap is
        // log2(decode(0.95)/decode(0.9)) ~= 0.18 stops and binds first.
        val expected = log2(
            NightPlanner.srgbDecode(0.95f).toDouble() / NightPlanner.srgbDecode(0.90f).toDouble()
        )
        val plan = planner().plan(scene(p50 = 0.05, p95 = 0.90), motion(max = 0.01), 8, false)
        assertEquals(expected, plan.targetGainStops, 1e-9)
        assertTrue("the highlight cap must be reported", plan.highlightLimited)
    }

    // ------------------------------------------------------------------
    // Frame-count ladder
    // ------------------------------------------------------------------

    @Test
    fun staticDarkSceneUsesTheWholeStack() {
        val plan = planner().plan(scene(p50 = 0.05), motion(max = 0.01), 12, false)
        assertEquals(NightPlanner.MotionAdvisory.LOW, plan.motionAdvisory)
        assertEquals(12, plan.useFrameCount)
    }

    @Test
    fun moderateMotionCapsTheStackAtEight() {
        val plan = planner().plan(scene(p50 = 0.05), motion(max = 0.07), 12, false)
        assertEquals(NightPlanner.MotionAdvisory.MODERATE, plan.motionAdvisory)
        assertEquals(NightPlanner.MOTION_FRAMES_MODERATE, plan.useFrameCount)
    }

    @Test
    fun highMotionCapsTheStackAtFour() {
        val plan = planner().plan(scene(p50 = 0.05), motion(max = 0.13), 12, false)
        assertEquals(NightPlanner.MotionAdvisory.HIGH, plan.motionAdvisory)
        assertEquals(NightPlanner.MOTION_FRAMES_HIGH, plan.useFrameCount)
    }

    @Test
    fun frameCountNeverExceedsTheStagedFrames() {
        val plan = planner().plan(scene(p50 = 0.05), motion(max = 0.01), 3, false)
        assertEquals(3, plan.useFrameCount)
    }

    @Test
    fun brightScenesKeepShortStacks() {
        // Gain below LOW_GAIN_STOPS -> the darkness cap applies even when static.
        val plan = planner().plan(scene(p50 = 0.45, p95 = 0.5), motion(max = 0.001), 12, false)
        assertTrue(plan.targetGainStops <= NightPlanner.LOW_GAIN_STOPS)
        assertTrue(
            "bright static scene must not stack ${plan.useFrameCount} frames",
            plan.useFrameCount <= NightPlanner.LOW_GAIN_FRAME_CAP,
        )
    }

    // ------------------------------------------------------------------
    // Dark-frame decision
    // ------------------------------------------------------------------

    @Test
    fun darkFrameIsRecommendedForStrongGains() {
        val plan = planner().plan(scene(p50 = 0.05), motion(max = 0.01), 8, true)
        assertTrue(plan.targetGainStops >= NightPlanner.DARK_FRAME_GAIN_STOPS)
        assertTrue(plan.useDarkFrame)
    }

    @Test
    fun darkFrameIsSkippedWhenBrightOrMissing() {
        val bright = planner().plan(scene(p50 = 0.5, p95 = 0.6), motion(max = 0.01), 8, true)
        assertFalse(bright.useDarkFrame)
        val darkWithoutFrame = planner().plan(scene(p50 = 0.05), motion(max = 0.01), 8, false)
        assertFalse(darkWithoutFrame.useDarkFrame)
    }

    // ------------------------------------------------------------------
    // Estimated merged sigma (advisory)
    // ------------------------------------------------------------------

    @Test
    fun estimatedSigmaShrinksWithTheStackAndGrowsWithGain() {
        val long = planner().plan(scene(p50 = 0.05), motion(max = 0.01), 12, false)
        val short = planner().plan(scene(p50 = 0.05), motion(max = 0.13), 4, false)
        assertTrue(
            "a longer stack must estimate less noise: ${long.estimatedMergedSigma} vs ${short.estimatedMergedSigma}",
            long.estimatedMergedSigma < short.estimatedMergedSigma,
        )
        val boosted = planner().plan(scene(p50 = 0.05), motion(max = 0.01), 4, false)
        val flat = planner().plan(scene(p50 = 0.5, p95 = 0.6), motion(max = 0.01), 4, false)
        assertTrue(
            "gain amplifies estimated noise",
            boosted.estimatedMergedSigma > flat.estimatedMergedSigma,
        )
    }

    // ------------------------------------------------------------------
    // Metering helpers
    // ------------------------------------------------------------------

    @Test
    fun measureSceneReadsAUniformPlaneExactly() {
        val luma = ImageLuma(64, 64, FloatArray(64 * 64) { 0.2f })
        val stats = NightPlanner.measureScene(luma)
        assertEquals(0.2, stats.meanLuma, 1e-6)
        assertEquals(0.2, stats.p50Luma, 1e-6)
        assertEquals(0.2, stats.p95Luma, 1e-6)
        assertEquals(0.0, stats.highlightFraction, 1e-12)
        assertEquals(0.0, stats.noiseEstimate, 1e-9)
    }

    @Test
    fun measureSceneCountsHighlights() {
        // 25 of 100 samples sit at 1.0 -> highlight fraction 0.25.
        val data = FloatArray(10 * 10) { i -> if (i < 25) 1.0f else 0.1f }
        val stats = NightPlanner.measureScene(ImageLuma(10, 10, data))
        assertEquals(0.25, stats.highlightFraction, 1e-12)
        assertEquals(1.0, stats.p95Luma, 1e-6)
    }

    @Test
    fun measureMotionOfIdenticalPlanesIsZero() {
        val plane = ImageLuma(32, 32, FloatArray(32 * 32) { i -> (i % 7) / 28f })
        val stats = NightPlanner.measureMotion(
            listOf(plane, ImageLuma(plane.width, plane.height, plane.data.copyOf()))
        )
        assertEquals(0.0, stats.meanMotion, 1e-12)
        assertEquals(0.0, stats.maxMotion, 1e-12)
    }

    @Test
    fun measureMotionReadsAConstantShift() {
        val a = ImageLuma(16, 16, FloatArray(16 * 16) { 0.3f })
        val b = ImageLuma(16, 16, FloatArray(16 * 16) { 0.4f })
        val stats = NightPlanner.measureMotion(listOf(a, b))
        // 0.4f - 0.3f carries float rounding (~1e-8).
        assertEquals(0.1, stats.meanMotion, 1e-6)
        assertEquals(0.1, stats.maxMotion, 1e-6)
    }

    @Test(expected = IllegalArgumentException::class)
    fun motionRequiresTwoPlanes() {
        NightPlanner.measureMotion(listOf(ImageLuma(8, 8, FloatArray(64))))
    }
}
