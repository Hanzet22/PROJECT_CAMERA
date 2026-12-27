package net.sourceforge.opencamera.pipeline.color

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 6e (roadmap Tahap 5): JVM unit tests for the Adobe .cube parser and
 * its 1D/3D sampling (roadmap Tahap 3, §32).
 */
class CubeLutTest {

    private fun assertVec(actual: CubeLut.Vec3, r: Float, g: Float, b: Float, delta: Float = 1e-4f) {
        assertEquals(r, actual.r, delta)
        assertEquals(g, actual.g, delta)
        assertEquals(b, actual.b, delta)
    }

    /** Red-fastest .cube rows for an identity grid of [size] per axis. */
    private fun identityRows3d(size: Int): String {
        val rows = StringBuilder()
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val rf = r.toFloat() / (size - 1)
                    val gf = g.toFloat() / (size - 1)
                    val bf = b.toFloat() / (size - 1)
                    rows.append(String.format(Locale.US, "%.6f %.6f %.6f%n", rf, gf, bf))
                }
            }
        }
        return rows.toString()
    }

    @Test
    fun `3d identity cube reproduces its input everywhere`() {
        val lut = parseCubeLut("TITLE identity\nLUT_3D_SIZE 4\n" + identityRows3d(4)) as CubeLut.Lut3d
        assertEquals(4, lut.size)
        assertEquals("identity", lut.title)
        for (i in 0..5) {
            val v = i / 5f
            assertVec(lut.sample(v, v, v), v, v, v)
        }
        // Trilinear interpolation of a linear (identity) grid is exact.
        assertVec(lut.sample(0.2f, 0.5f, 0.9f), 0.2f, 0.5f, 0.9f)
    }

    @Test
    fun `1d lut samples per channel`() {
        val text = """
            TITLE test
            LUT_1D_SIZE 3
            0.0 0.0 0.0
            0.5 1.0 0.0
            1.0 0.0 1.0
        """.trimIndent()
        val lut = parseCubeLut(text) as CubeLut.Lut1d
        assertEquals(3, lut.size)
        assertVec(lut.sample(0.5f, 0.5f, 0.5f), 0.5f, 1f, 0f)
        assertVec(lut.sample(0.25f, 0.75f, 0.0f), 0.25f, 0.5f, 0f)
    }

    @Test
    fun `domain remap is applied before sampling`() {
        val text = "TITLE narrow\nLUT_3D_SIZE 2\nDOMAIN_MIN 0.0 0.0 0.0\nDOMAIN_MAX 2.0 2.0 2.0\n" + identityRows3d(2)
        val lut = parseCubeLut(text) as CubeLut.Lut3d
        // Input 1.0 sits at the middle of the [0, 2] domain -> lattice coord 0.5.
        assertVec(lut.sample(1f, 1f, 1f), 0.5f, 0.5f, 0.5f)
    }

    @Test
    fun `trailing alpha column is tolerated`() {
        val text = "LUT_1D_SIZE 2\n0.0 0.0 0.0 1.0\n1.0 1.0 1.0 1.0\n"
        val lut = parseCubeLut(text) as CubeLut.Lut1d
        assertVec(lut.sample(1f, 1f, 1f), 1f, 1f, 1f)
    }

    @Test
    fun `malformed documents are rejected with readable errors`() {
        val cases = listOf(
            // no size declaration
            "TITLE only\n",
            // wrong row count (8 expected for size 2)
            "LUT_3D_SIZE 2\n0.0 0.0 0.0\n",
            // both 1D and 3D sizes declared
            "LUT_1D_SIZE 2\nLUT_3D_SIZE 2\n",
            // non-float token inside a data row
            "LUT_1D_SIZE 3\n0.0 0.0 0.0\n0.5 0.5 x\n1.0 1.0 1.0\n",
            // size outside the supported 2..256 range
            "LUT_3D_SIZE 300\n",
        )
        for (text in cases) {
            try {
                parseCubeLut(text)
                fail("expected rejection for ${text.lines().first()}")
            } catch (expected: CubeLutParseException) {
                // expected
            }
        }
        assertTrue(true)
    }
}
