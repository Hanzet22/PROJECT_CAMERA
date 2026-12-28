package net.sourceforge.opencamera.gpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM structural pins for the GLSL ES 3.1 programs of [MtbShaderSources]
 * (the port of app/src/main/rs/create_mtb.rs). These catch the classic
 * port regressions — missing version header, wrong local size, leftover
 * RenderScript tokens, undeclared uniforms — before a device ever sees
 * the source. Numeric parity is pinned on the CPU reference side.
 */
class MtbShaderSourcesTest {
    private fun allPrograms(): List<Pair<String, String>> = listOf(
        "createMtb" to MtbShaderSources.createMtb(),
        "createGreyscale" to MtbShaderSources.createGreyscale(),
        "createGreyscaleFloat" to MtbShaderSources.createGreyscaleFloat(),
    )

    @Test
    fun everyProgramTargetsGlslEs310() {
        allPrograms().forEach { (name, source) ->
            assertTrue("$name must start with the ES 3.1 version header",
                source.startsWith(MtbShaderSources.GLSL_VERSION))
            assertTrue("#version 310 es expected, got: ${source.take(20)}",
                source.startsWith("#version 310 es"))
        }
    }

    @Test
    fun localSizeMatchesThePolicy() {
        allPrograms().forEach { (name, source) ->
            assertTrue("$name local_size_x",
                source.contains("local_size_x = ${MtbShaderSources.LOCAL_SIZE_X}"))
            assertTrue("$name local_size_y",
                source.contains("local_size_y = ${MtbShaderSources.LOCAL_SIZE_Y}"))
        }
    }

    @Test
    fun imageBindingsDeclaredOnBothUnits() {
        allPrograms().forEach { (name, source) ->
            assertTrue("$name input binding",
                source.contains("binding = ${MtbShaderSources.IN_IMAGE_BINDING}"))
            assertTrue("$name output binding",
                source.contains("binding = ${MtbShaderSources.OUT_IMAGE_BINDING}"))
            assertTrue("$name writeonly output", source.contains("writeonly"))
        }
    }

    @Test
    fun exactlyOneMainPerProgram() {
        allPrograms().forEach { (name, source) ->
            assertEquals("$name must have exactly one main()",
                1, Regex("\\bvoid main\\(\\)").findAll(source).count())
        }
    }

    @Test
    fun programsAreDistinct() {
        val (mtb, grey, greyF) = allPrograms().map { it.second }
        assertNotEquals(mtb, grey)
        assertNotEquals(mtb, greyF)
        assertNotEquals(grey, greyF)
    }

    @Test
    fun noRenderScriptTokensSurviveThePort() {
        val rsTokens = listOf(
            "#pragma", "rs_", "rsAllocation", "rsGetElementAt", "rsSetElementAt",
            "uchar4", "float3 __attribute__", "__attribute__((kernel))", "rsAtomic",
        )
        allPrograms().forEach { (name, source) ->
            rsTokens.forEach { token ->
                assertTrue("$name must not contain the RS token '$token'",
                    !source.contains(token))
            }
        }
    }

    @Test
    fun uniformNamesAreConsistentWithTheRuntimeContract() {
        allPrograms().forEach { (name, source) ->
            assertTrue("$name declares u_start_x", source.contains("uniform int u_start_x"))
            assertTrue("$name declares u_start_y", source.contains("uniform int u_start_y"))
        }
        val mtb = MtbShaderSources.createMtb()
        assertTrue("only the MTB program declares the median uniform",
            mtb.contains("uniform int u_median_value"))
        assertTrue("greyscale must not declare the median uniform",
            !MtbShaderSources.createGreyscale().contains("u_median_value"))
        assertEquals("u_start_x", MtbShaderSources.UNIFORM_START_X)
        assertEquals("u_start_y", MtbShaderSources.UNIFORM_START_Y)
        assertEquals("u_median_value", MtbShaderSources.UNIFORM_MEDIAN_VALUE)
    }

    @Test
    fun mtbProgramPortsTheThresholdLadder() {
        val mtb = MtbShaderSources.createMtb()
        // the exact RS ladder: diff band -> 127, <= median -> 0, else 255
        assertTrue(mtb.contains("127u"))
        assertTrue(mtb.contains("0u"))
        assertTrue(mtb.contains("255u"))
        assertTrue(mtb.contains("diff <= 4")) // min_diff_c band
        assertTrue(mtb.contains("imageLoad"))
        assertTrue(mtb.contains("imageStore"))
    }

    @Test
    fun floatProgramUsesTheRgba32fLayoutAndQuantization() {
        val greyF = MtbShaderSources.createGreyscaleFloat()
        assertTrue(greyF.contains("rgba32f"))
        assertTrue(greyF.contains("quantizeChannel"))
        assertTrue(greyF.contains("clamp(v + 0.5, 0.0, 255.0)"))
        // rgba32f image layout requires a dedicated input image name
        assertTrue(greyF.contains("u_in_image_f"))
    }

    @Test
    fun programListCoversAllThreeKernels() {
        assertEquals(3, MtbShaderSources.programs.size)
    }
}
