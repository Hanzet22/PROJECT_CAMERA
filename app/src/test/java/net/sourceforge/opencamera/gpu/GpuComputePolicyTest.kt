package net.sourceforge.opencamera.gpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM pins for the Phase 11a GPU routing policy ([GpuComputePolicy]). */
class GpuComputePolicyTest {
    private fun device(
        major: Int = 3,
        minor: Int = 1,
        countX: Int = 65535,
        countY: Int = 65535,
        sizeX: Int = 1024,
        sizeY: Int = 1024,
        invocations: Int = 1024,
        texture: Int = 4096,
    ) = GpuDeviceInfo(
        glesMajor = major, glesMinor = minor,
        maxWorkGroupCountX = countX, maxWorkGroupCountY = countY,
        maxWorkGroupSizeX = sizeX, maxWorkGroupSizeY = sizeY,
        maxInvocations = invocations, maxTextureSize = texture,
    )

    // ---- ceil dispatch math ----

    @Test
    fun exactMultipleNeedsNoExtraGroup() {
        assertEquals(1, GpuComputePolicy.workGroupsNeeded(16, 16))
        assertEquals(2, GpuComputePolicy.workGroupsNeeded(32, 16))
        assertEquals(4, GpuComputePolicy.workGroupsNeeded(64, 16))
    }

    @Test
    fun remainderAddsOneGroup() {
        assertEquals(2, GpuComputePolicy.workGroupsNeeded(17, 16))
        assertEquals(2, GpuComputePolicy.workGroupsNeeded(31, 16))
        assertEquals(3, GpuComputePolicy.workGroupsNeeded(33, 16))
        assertEquals(1, GpuComputePolicy.workGroupsNeeded(1, 16))
    }

    @Test
    fun zeroDimensionYieldsZeroGroups() {
        assertEquals(0, GpuComputePolicy.workGroupsNeeded(0, 16))
    }

    @Test
    fun nonPositiveLocalSizeIsRejected() {
        try {
            GpuComputePolicy.workGroupsNeeded(16, 0)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
        }
    }

    // ---- capability matrix ----

    @Test
    fun es31AndAboveSupportCompute() {
        assertTrue(device(major = 3, minor = 1).supportsCompute)
        assertTrue(device(major = 3, minor = 2).supportsCompute)
        assertTrue(device(major = 4, minor = 0).supportsCompute)
    }

    @Test
    fun es30AndBelowLackCompute() {
        assertFalse(device(major = 3, minor = 0).supportsCompute)
        assertFalse(device(major = 2, minor = 0).supportsCompute)
    }

    @Test
    fun nullDeviceIsNeverComputeCapable() {
        assertFalse(GpuComputePolicy.isComputeCapable(null))
    }

    @Test
    fun invocationLimitBelowLocalGroupBlocksGpu() {
        // ES 3.1 minimum-maximum is 128 invocations; the 16x16 group needs 256.
        val tiny = device(invocations = 128)
        assertFalse(GpuComputePolicy.isComputeCapable(tiny))
        assertNull(GpuComputePolicy.dispatchFor(tiny, 64, 64))
    }

    @Test
    fun perAxisLocalLimitBlocksGpu() {
        val narrow = device(sizeX = 8, sizeY = 1024)
        assertFalse(GpuComputePolicy.isComputeCapable(narrow))
    }

    @Test
    fun fullCapabilityDevicePasses() {
        val full = device()
        assertTrue(GpuComputePolicy.isComputeCapable(full))
        assertNotNull(GpuComputePolicy.dispatchFor(full, 1920, 1080))
    }

    // ---- dispatch validation ----

    @Test
    fun dispatchCoversEveryPixel() {
        val dispatch = GpuComputePolicy.dispatchFor(device(), 1920, 1088)
        assertNotNull(dispatch)
        dispatch!!
        assertEquals(120, dispatch.groupsX) // ceil(1920/16)
        assertEquals(68, dispatch.groupsY) // ceil(1088/16)
        assertEquals(16, dispatch.localX)
        assertEquals(16, dispatch.localY)
        assertEquals(120 * 68, dispatch.totalGroups)
        assertEquals(256, dispatch.invocationsPerGroup)
    }

    @Test
    fun dispatchIsRejectedBeyondTextureLimit() {
        val smallTextures = device(texture = 512)
        assertNull(GpuComputePolicy.dispatchFor(smallTextures, 1920, 1080))
        // but a fitting image still dispatches
        assertNotNull(GpuComputePolicy.dispatchFor(smallTextures, 512, 256))
    }

    @Test
    fun dispatchIsRejectedBeyondWorkGroupCount() {
        val lowCount = device(countX = 3, countY = 3)
        assertNull(GpuComputePolicy.dispatchFor(lowCount, 64, 64))
        assertNotNull(GpuComputePolicy.dispatchFor(lowCount, 16, 16))
    }

    @Test
    fun dispatchForInvalidInputsIsNullWithoutThrowing() {
        val full = device()
        assertNull(GpuComputePolicy.dispatchFor(null, 64, 64))
        assertNull(GpuComputePolicy.dispatchFor(full, 0, 64))
        assertNull(GpuComputePolicy.dispatchFor(full, 64, 0))
        assertNull(GpuComputePolicy.dispatchFor(full, -5, 64))
    }

    @Test
    fun policyConstantsMatchShaderLocalSize() {
        assertEquals(MtbShaderSources.LOCAL_SIZE_X, GpuComputePolicy.DEFAULT_LOCAL_X)
        assertEquals(MtbShaderSources.LOCAL_SIZE_Y, GpuComputePolicy.DEFAULT_LOCAL_Y)
    }
}
