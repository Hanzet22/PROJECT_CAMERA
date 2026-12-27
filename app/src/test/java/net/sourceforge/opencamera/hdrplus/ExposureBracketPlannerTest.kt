package net.sourceforge.opencamera.hdrplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

/**
 * Phase 7: JVM unit tests for the exposure bracket planner
 * (TECHNOLOGY_ANALYSIS.md §11 item 3).
 */
class ExposureBracketPlannerTest {

    /** Generous device: ISO 50..12800, 100 us .. 1 s - nothing clamps. */
    private val wide = DeviceLimits(
        minIso = 50,
        maxIso = 12800,
        minExposureNs = 100_000L,
        maxExposureNs = 1_000_000_000L,
    )

    @Test
    fun `five frames over four stops follow the HDR+ capture order`() {
        val planner = ExposureBracketPlanner(wide)
        val frames = planner.plan(baseIso = 100, baseExposureNs = 10_000_000L, frameCount = 5, spanStops = 4.0)
        assertEquals(listOf(0.0, -1.0, 1.0, -2.0, 2.0), frames.map { it.evOffsetStops })
        frames.forEachIndexed { index, frame -> assertEquals(index, frame.sequenceIndex) }
    }

    @Test
    fun `unclamped frames achieve the requested EV on exposure time alone`() {
        val planner = ExposureBracketPlanner(wide)
        val frames = planner.plan(baseIso = 100, baseExposureNs = 10_000_000L, frameCount = 5, spanStops = 4.0)
        for (frame in frames) {
            assertEquals(frame.evOffsetStops, frame.effectiveEvStops, 1e-6)
            assertFalse(frame.compensatedByIso)
            assertEquals(100, frame.iso)
        }
        // The base frame keeps the requested exposure time.
        assertEquals(10_000_000L, frames[0].exposureNs)
    }

    @Test
    fun `exposure saturation compensates through ISO`() {
        val tight = DeviceLimits(
            minIso = 50,
            maxIso = 6400,
            minExposureNs = 2_000_000L,
            maxExposureNs = 40_000_000L,
        )
        val planner = ExposureBracketPlanner(tight)
        // Base 10 ms @ ISO 400; +3 EV wants 80 ms > max 40 ms -> exposure
        // clamps to 40 ms and the residual gain moves to ISO (400 -> 800:
        // 4x from the time times 2x from the gain = the requested 8x).
        val over = planner.plan(baseIso = 400, baseExposureNs = 10_000_000L, frameCount = 3, spanStops = 6.0)
            .last { it.evOffsetStops == 3.0 }
        assertTrue(over.compensatedByIso)
        assertEquals(40_000_000L, over.exposureNs)
        assertEquals(800, over.iso)
        assertEquals(3.0, over.effectiveEvStops, 1e-6)

        // -3 EV wants 1.25 ms < min 2 ms -> exposure clamps to 2 ms, ISO
        // covers the residual (400 -> 250) and the achieved EV is exact.
        val under = planner.plan(baseIso = 400, baseExposureNs = 10_000_000L, frameCount = 3, spanStops = 6.0)
            .last { it.evOffsetStops == -3.0 }
        assertTrue(under.compensatedByIso)
        assertEquals(2_000_000L, under.exposureNs)
        assertEquals(250, under.iso)
        assertEquals(-3.0, under.effectiveEvStops, 1e-6)
    }

    @Test
    fun `flicker safe mode rounds exposure to 10 ms multiples and compensates with ISO`() {
        val planner = ExposureBracketPlanner(wide, flickerSafe = true)
        // Base 12 ms @ ISO 100; +1 EV wants 24 ms -> rounds to 20 ms, ISO
        // picks the residual 24/20 -> 120.
        val frame = planner.plan(baseIso = 100, baseExposureNs = 12_000_000L, frameCount = 3, spanStops = 2.0)
            .last { it.evOffsetStops == 1.0 }
        assertEquals(20_000_000L, frame.exposureNs)
        assertEquals(120, frame.iso)
        assertEquals(1.0, frame.effectiveEvStops, 1e-6)
        assertTrue(frame.compensatedByIso)
    }

    @Test
    fun `even frame counts snap the closest offset to zero`() {
        val planner = ExposureBracketPlanner(wide)
        val frames = planner.plan(baseIso = 100, baseExposureNs = 10_000_000L, frameCount = 4, spanStops = 3.0)
        val offsets = frames.map { it.evOffsetStops }
        assertEquals(1, offsets.count { it == 0.0 })
        assertEquals(setOf(-1.5, 0.5, 1.5), offsets.filter { it != 0.0 }.toSet())
    }

    @Test
    fun `single frame is just the base exposure`() {
        val planner = ExposureBracketPlanner(wide)
        val frames = planner.plan(baseIso = 200, baseExposureNs = 8_000_000L, frameCount = 1)
        assertEquals(1, frames.size)
        assertEquals(0.0, frames[0].evOffsetStops, 1e-9)
        assertEquals(0.0, frames[0].effectiveEvStops, 1e-6)
        assertEquals(200, frames[0].iso)
        assertEquals(8_000_000L, frames[0].exposureNs)
    }

    @Test
    fun `base exposure outside the device range is clamped first`() {
        val planner = ExposureBracketPlanner(wide)
        val frames = planner.plan(baseIso = 20000, baseExposureNs = 2_000_000_000L, frameCount = 1)
        assertEquals(12800, frames[0].iso)
        assertEquals(1_000_000_000L, frames[0].exposureNs)
        assertEquals(0.0, frames[0].effectiveEvStops, 1e-6)
    }

    @Test
    fun `iso stays inside the device range on extreme brackets`() {
        val tight = DeviceLimits(minIso = 100, maxIso = 200, minExposureNs = 1_000_000L, maxExposureNs = 4_000_000L)
        val planner = ExposureBracketPlanner(tight)
        // Base 4 ms @ ISO 200, span far beyond what the device can reach:
        // every frame must clamp without violating either limit.
        val frames = planner.plan(baseIso = 200, baseExposureNs = 4_000_000L, frameCount = 5, spanStops = 8.0)
        for (frame in frames) {
            assertTrue(frame.iso in 100..200)
            assertTrue(frame.exposureNs in 1_000_000L..4_000_000L)
        }
    }

    @Test
    fun `invalid arguments are rejected`() {
        val planner = ExposureBracketPlanner(wide)
        val cases = listOf(
            { planner.plan(100, 10_000_000L, 0) },
            { planner.plan(100, 10_000_000L, ExposureBracketPlanner.MAX_FRAMES + 1) },
            { planner.plan(100, 10_000_000L, 5, spanStops = 0.2) },
            { planner.plan(100, 10_000_000L, 5, spanStops = ExposureBracketPlanner.MAX_SPAN_STOPS + 1) },
        )
        for (case in cases) {
            try {
                case()
                fail("expected IllegalArgumentException")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
        try {
            // Validation lives in the planner's init block.
            ExposureBracketPlanner(DeviceLimits(minIso = 400, maxIso = 100, minExposureNs = 1L, maxExposureNs = 2L))
            fail("expected IllegalArgumentException for inverted ISO range")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            ExposureBracketPlanner(DeviceLimits(minIso = 100, maxIso = 200, minExposureNs = 2L, maxExposureNs = 1L))
            fail("expected IllegalArgumentException for inverted exposure range")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `capture order spreads motion with darker frames first per magnitude`() {
        val planner = ExposureBracketPlanner(wide)
        val frames = planner.plan(baseIso = 100, baseExposureNs = 10_000_000L, frameCount = 7, spanStops = 6.0)
        assertEquals(listOf(0.0, -1.0, 1.0, -2.0, 2.0, -3.0, 3.0), frames.map { it.evOffsetStops })
        // |offset| is non-decreasing along the capture order.
        var previous = 0.0
        for (frame in frames) {
            assertTrue(abs(frame.evOffsetStops) >= previous - 1e-9)
            previous = abs(frame.evOffsetStops)
        }
    }
}
