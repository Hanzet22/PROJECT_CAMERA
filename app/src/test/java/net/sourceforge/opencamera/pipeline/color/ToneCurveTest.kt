package net.sourceforge.opencamera.pipeline.color

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 6e (roadmap Tahap 5): JVM unit tests for the monotone tone curve
 * engine (roadmap Tahap 3, §25.5).
 */
class ToneCurveTest {

    @Test
    fun `identity curve maps endpoints and midpoint exactly`() {
        val curve = ToneCurve(
            listOf(
                ToneCurve.ControlPoint(0f, 0f),
                ToneCurve.ControlPoint(0.5f, 0.5f),
                ToneCurve.ControlPoint(1f, 1f),
            )
        )
        assertEquals(0f, curve.evaluate(0f), 1e-4f)
        assertEquals(0.5f, curve.evaluate(0.5f), 1e-4f)
        assertEquals(1f, curve.evaluate(1f), 1e-4f)
    }

    @Test
    fun `spline output stays monotonic across a dense sweep`() {
        val curve = ToneCurve(
            listOf(
                ToneCurve.ControlPoint(0f, 0f),
                ToneCurve.ControlPoint(0.25f, 0.18f),
                ToneCurve.ControlPoint(0.75f, 0.85f),
                ToneCurve.ControlPoint(1f, 1f),
            )
        )
        var previous = curve.evaluate(0f)
        for (i in 1..255) {
            val value = curve.evaluate(i / 255f)
            if (value < previous - 1e-6f) fail("curve dipped at step $i: $value < $previous")
            previous = value
        }
    }

    @Test
    fun `buildLut covers both endpoints`() {
        val lut = ToneCurve(listOf(ToneCurve.ControlPoint(0f, 0f), ToneCurve.ControlPoint(1f, 1f))).buildLut()
        assertEquals(ToneCurve.LUT_SIZE, lut.size)
        assertEquals(0f, lut.first(), 1e-4f)
        assertEquals(1f, lut.last(), 1e-4f)
    }

    @Test
    fun `inputs outside the unit range are clamped`() {
        val curve = ToneCurve(listOf(ToneCurve.ControlPoint(0f, 0.1f), ToneCurve.ControlPoint(1f, 0.9f)))
        assertEquals(0.1f, curve.evaluate(-0.5f), 1e-4f)
        assertEquals(0.9f, curve.evaluate(1.5f), 1e-4f)
    }

    @Test
    fun `duplicate x keeps the last point`() {
        val curve = ToneCurve(
            listOf(
                ToneCurve.ControlPoint(0f, 0f),
                ToneCurve.ControlPoint(0.5f, 0.4f),
                ToneCurve.ControlPoint(0.5f, 0.6f),
                ToneCurve.ControlPoint(1f, 1f),
            )
        )
        assertEquals(0.6f, curve.evaluate(0.5f), 1e-4f)
    }

    @Test
    fun `invalid point sets are rejected`() {
        val cases = listOf(
            // fewer than 2 distinct points
            listOf(ToneCurve.ControlPoint(0f, 0f)),
            // the first anchor must sit at x = 0
            listOf(ToneCurve.ControlPoint(0.1f, 0f), ToneCurve.ControlPoint(1f, 1f)),
            // the last anchor must sit at x = 1
            listOf(ToneCurve.ControlPoint(0f, 0f), ToneCurve.ControlPoint(0.9f, 1f)),
            // y outside 0..1
            listOf(
                ToneCurve.ControlPoint(0f, 0f),
                ToneCurve.ControlPoint(0.5f, 1.5f),
                ToneCurve.ControlPoint(1f, 1f),
            ),
        )
        for (case in cases) {
            try {
                ToneCurve(case)
                fail("expected rejection for $case")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
    }
}
