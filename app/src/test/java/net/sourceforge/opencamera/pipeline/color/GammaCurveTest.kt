package net.sourceforge.opencamera.pipeline.color

import net.sourceforge.opencamera.pipeline.profile.GammaMode
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 6e (roadmap Tahap 5): JVM unit tests for the gamma stage
 * (roadmap Tahap 3, §32).
 */
class GammaCurveTest {

    @Test
    fun `srgb mode is the identity`() {
        val gamma = GammaCurve(GammaMode.SRGB)
        assertEquals(0.35f, gamma.apply(0.35f), 1e-6f)
        assertEquals(0f, gamma.apply(-1f), 1e-6f)
        assertEquals(1f, gamma.apply(2f), 1e-6f)
    }

    @Test
    fun `linear mode decodes srgb to linear light`() {
        val gamma = GammaCurve(GammaMode.LINEAR)
        assertEquals(1f, gamma.apply(1f), 1e-6f)
        assertEquals(0f, gamma.apply(0f), 1e-6f)
        assertEquals(GammaCurve.srgbDecode(0.5f), gamma.apply(0.5f), 1e-6f)
    }

    @Test
    fun `pure mode applies 1 over exponent in linear light`() {
        val gamma = GammaCurve(GammaMode.PURE, 2.2f)
        assertEquals(1f, gamma.apply(1f), 1e-6f)
        assertEquals(GammaCurve.srgbDecode(0.5f).pow(1f / 2.2f), gamma.apply(0.5f), 1e-5f)
    }

    @Test
    fun `rec709 mode stays monotonic and inside the unit range`() {
        val gamma = GammaCurve(GammaMode.REC709)
        var previous = gamma.apply(0f)
        for (i in 1..255) {
            val value = gamma.apply(i / 255f)
            if (value < previous) fail("rec709 dipped at step $i: $value < $previous")
            previous = value
        }
        assertTrue(previous <= 1f)
    }

    @Test
    fun `srgb decode and encode round trip over the full byte range`() {
        for (i in 0..255) {
            val encoded = i / 255f
            assertEquals(encoded, GammaCurve.srgbEncode(GammaCurve.srgbDecode(encoded)), 1e-5f)
        }
    }

    @Test
    fun `non positive exponent is rejected`() {
        try {
            GammaCurve(GammaMode.PURE, 0f)
            fail("expected rejection for exponent <= 0")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }
}
