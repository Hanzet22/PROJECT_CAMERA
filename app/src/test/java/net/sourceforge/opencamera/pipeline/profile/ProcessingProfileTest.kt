package net.sourceforge.opencamera.pipeline.profile

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Phase 6e (roadmap Tahap 5): JVM unit tests for the versioned profile model
 * and the file store (roadmap §35, Tahap 2).
 */
class ProcessingProfileTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "pc_profile_test_${System.nanoTime()}").apply { mkdirs() }

    private fun sample(): ProcessingProfile = ProcessingProfile(
        id = "sample",
        name = "Sample",
        description = "doc",
        color = ColorStage(
            toneCurve = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.45f), CurvePoint(1f, 1f)),
            gammaMode = GammaMode.PURE,
            gammaExponent = 2.2f,
            lut = LutReference(fileName = "warm.cube", size3d = 33),
            saturation = 1.1f,
        ),
        noise = NoiseStage(model = "lmc-auto", mode = "luma", strength = 0.8f),
        perLens = mapOf(
            "1" to LensOverride(
                color = ColorStage(
                    toneCurve = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 0.9f)),
                    saturation = 0.6f,
                ),
            ),
        ),
    )

    @Test
    fun `json round trip preserves everything`() {
        val text = json.encodeToString(ProcessingProfile.serializer(), sample())
        val decoded = json.decodeFromString(ProcessingProfile.serializer(), text)
        assertEquals(sample(), decoded)
    }

    @Test
    fun `unknown future keys are ignored on read`() {
        val text = json.encodeToString(ProcessingProfile.serializer(), sample())
        val withFuture = text.replaceFirst("{", "{ \"future_field\": 42, ")
        val decoded = json.decodeFromString(ProcessingProfile.serializer(), withFuture)
        assertEquals("sample", decoded.id)
    }

    @Test
    fun `validate flags broken documents and accepts the sample`() {
        assertTrue(sample().validate().isEmpty())
        val broken = sample().copy(
            name = "  ",
            color = sample().color.copy(
                toneCurve = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 1.5f), CurvePoint(1f, 1f)),
                lut = LutReference(fileName = "../evil.cube", size3d = 2),
            ),
        )
        val issues = broken.validate()
        assertTrue(issues.any { "name" in it })
        assertTrue(issues.any { "0..1" in it })
        assertTrue(issues.any { "plain file name" in it })
    }

    @Test
    fun `resolveForLens merges overrides and falls back to the global stage`() {
        val profile = sample()
        val global = profile.resolveForLens("0")
        assertEquals(profile.color, global.color)
        assertEquals(profile.noise, global.noise)
        val overridden = profile.resolveForLens("1")
        assertEquals(0.6f, overridden.color.saturation, 1e-6f)
        assertEquals(2, overridden.color.toneCurve.size)
        assertEquals(profile.noise, overridden.noise)
    }

    @Test
    fun `store round trips through files`() {
        val root = tempRoot()
        try {
            val store = ProfileStore(root)
            store.seedDefaults()
            assertEquals(2, store.list().size)
            store.save(sample())
            assertEquals(3, store.list().size)
            assertEquals(sample(), store.load("sample"))
            assertNotNull(store.exportJson("sample"))
            assertTrue(store.delete("sample"))
            assertNull(store.load("sample"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `store rejects invalid ids and future schemas`() {
        val root = tempRoot()
        try {
            val store = ProfileStore(root)
            try {
                store.save(sample().copy(id = "bad id!"))
                fail("invalid id should be rejected")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
            try {
                store.migrate(sample().copy(schemaVersion = ProcessingProfile.SCHEMA_VERSION + 1))
                fail("future schema should be rejected")
            } catch (expected: ProfileStore.UnsupportedSchemaException) {
                // expected
            }
            assertNull(store.load("missing"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `built in seeds validate cleanly`() {
        assertTrue(DefaultProfiles.neutral().validate().isEmpty())
        assertTrue(DefaultProfiles.punch().validate().isEmpty())
    }
}
