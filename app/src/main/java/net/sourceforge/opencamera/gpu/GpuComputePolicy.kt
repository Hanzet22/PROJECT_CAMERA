package net.sourceforge.opencamera.gpu

/**
 * Phase 11a — GPU compute policy (RenderScript migration, §11 item 4).
 *
 * Pure Kotlin decision logic for routing a legacy RenderScript kernel to the
 * GLES 3.1 compute path or falling back to the pure-Kotlin CPU reference
 * implementation. No Android imports: this file is pinned by the JVM unit
 * test suite exactly like the Phase 6-9 engines, so the routing policy can
 * never drift from the tests.
 *
 * The migration arc (one script per PR, per TECHNOLOGY_ANALYSIS.md §11
 * item 4) keeps `buildFeatures.renderScript true` and the RenderScript
 * allocation path intact until the LAST script is ported; the GPU layer is
 * purely additive until then. The final switchover PR drops the flag and
 * removes the `llvm-rs-cc`/libncurses5 CI dependency.
 */

/** Device capability snapshot, filled by [Gles31ComputeRuntime] after an
 *  offscreen GLES 3.1 context is current. Pure data so the policy stays
 *  JVM-testable. */
data class GpuDeviceInfo(
    /** Major GLES version of the live context (3 if ES 3.x). */
    val glesMajor: Int,
    /** Minor GLES version of the live context (1 = compute-capable ES 3.1). */
    val glesMinor: Int,
    /** GL_MAX_COMPUTE_WORK_GROUP_COUNT for the x axis. */
    val maxWorkGroupCountX: Int,
    /** GL_MAX_COMPUTE_WORK_GROUP_COUNT for the y axis. */
    val maxWorkGroupCountY: Int,
    /** GL_MAX_COMPUTE_WORK_GROUP_SIZE for the x axis. */
    val maxWorkGroupSizeX: Int,
    /** GL_MAX_COMPUTE_WORK_GROUP_SIZE for the y axis. */
    val maxWorkGroupSizeY: Int,
    /** GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS (total local size per group). */
    val maxInvocations: Int,
    /** GL_MAX_TEXTURE_SIZE — image2D inputs larger than this fail on upload. */
    val maxTextureSize: Int,
) {
    /** Compute shaders exist on ES 3.1+ contexts only. */
    val supportsCompute: Boolean
        get() = glesMajor > 3 || (glesMajor == 3 && glesMinor >= 1)
}

/**
 * A validated dispatch grid: [groupsX] x [groupsY] local groups of
 * [localX] x [localY] invocations cover every pixel of the image.
 */
data class WorkDispatch(
    val groupsX: Int,
    val groupsY: Int,
    val localX: Int,
    val localY: Int,
) {
    val totalGroups: Int get() = groupsX * groupsY
    val invocationsPerGroup: Int get() = localX * localY
}

object GpuComputePolicy {
    /** ES 3.1 introduces compute shaders, SSBOs and image load/store. */
    const val REQUIRED_GLES_MAJOR = 3
    const val REQUIRED_GLES_MINOR = 1

    /** Local work group used by every Phase 11a image kernel (16x16 = 256
     *  invocations, the standard 2D image tiling). */
    const val DEFAULT_LOCAL_X = 16
    const val DEFAULT_LOCAL_Y = 16

    /** Ceil division — groups needed to cover [dimension] with [localSize]
     *  invocations per group. */
    fun workGroupsNeeded(dimension: Int, localSize: Int): Int {
        require(dimension >= 0) { "dimension must be >= 0, got $dimension" }
        require(localSize > 0) { "localSize must be > 0, got $localSize" }
        if (dimension == 0) return 0
        return (dimension + localSize - 1) / localSize
    }

    /** Whether this device can run GLES 3.1 compute kernels at all. */
    fun isComputeCapable(device: GpuDeviceInfo?): Boolean {
        if (device == null) return false
        return device.supportsCompute &&
            device.maxInvocations >= DEFAULT_LOCAL_X * DEFAULT_LOCAL_Y &&
            device.maxWorkGroupSizeX >= DEFAULT_LOCAL_X &&
            device.maxWorkGroupSizeY >= DEFAULT_LOCAL_Y &&
            device.maxWorkGroupCountX >= 1 &&
            device.maxWorkGroupCountY >= 1 &&
            device.maxTextureSize >= 1
    }

    /**
     * Validate a dispatch grid for [width] x [height] on [device], with the
     * image kernels' default 16x16 local size. Returns null (route to the
     * CPU reference kernel) when the device is not compute-capable, the
     * image exceeds the texture limit, or the grid would exceed any driver
     * work group limit — never throws for capability reasons.
     */
    fun dispatchFor(
        device: GpuDeviceInfo?,
        width: Int,
        height: Int,
        localX: Int = DEFAULT_LOCAL_X,
        localY: Int = DEFAULT_LOCAL_Y,
    ): WorkDispatch? {
        if (device == null || width <= 0 || height <= 0) return null
        if (localX <= 0 || localY <= 0) return null
        if (!isComputeCapable(device)) return null
        if (width > device.maxTextureSize || height > device.maxTextureSize) return null
        if (localX > device.maxWorkGroupSizeX || localY > device.maxWorkGroupSizeY) return null
        if (localX * localY > device.maxInvocations) return null
        val groupsX = workGroupsNeeded(width, localX)
        val groupsY = workGroupsNeeded(height, localY)
        if (groupsX > device.maxWorkGroupCountX || groupsY > device.maxWorkGroupCountY) return null
        return WorkDispatch(groupsX, groupsY, localX, localY)
    }
}
