package net.sourceforge.opencamera.gpu

import android.graphics.Bitmap

/** Where an MTB operation actually executed — provenance for the Phase 11b
 *  wiring and A/B verification (TECHNOLOGY_ANALYSIS.md §11 item 4: "uji
 *  A/B"). */
enum class MtbRoute {
    /** GLES 3.1 compute shader on the offscreen EGL context. */
    GPU_GLES31,

    /** Pure-Kotlin CPU reference kernel ([CpuMtbKernels]). */
    CPU_FALLBACK,
}

/** Result of an MTB-family operation: single-byte row-major MTB (the RS
 *  Element.U8 wire format align_mtb will consume in Phase 11b) plus the
 *  route it was produced by. */
class MtbResult(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val route: MtbRoute,
)

/**
 * Phase 11a — GPU facade for the create_mtb.rs port.
 *
 * Routes every operation GPU-first ([Gles31ComputeRuntime] + the GLSL
 * programs of [MtbShaderSources]) and degrades to the pure-Kotlin CPU
 * reference ([CpuMtbKernels]) on ANY transport failure — no capability
 * check, GL error, shader compile failure or OOM may propagate into the
 * caller. Caller-coordinate bugs (bad window geometry, wrong bitmap config)
 * are NOT silently routed: the same IllegalArgumentException the CPU kernels
 * throw surfaces either way, so the Phase 11b wiring sees real contract
 * violations.
 *
 * The legacy RenderScript path (ScriptC_create_mtb via HDRProcessor /
 * NoiseReductionProcessor) is untouched in Phase 11a; this facade is the
 * seam the switchover PR will call instead. Not JVM-testable (Android GL);
 * the numeric contract is pinned by CpuMtbKernelsTest and the shader
 * structure by MtbShaderSourcesTest.
 */
object MtbGpuOps {
    /** GL confinement: one runtime, one thread inside the lock at a time. */
    private val lock = Any()

    @Volatile
    private var runtime: Gles31ComputeRuntime? = null

    /** Close the shared runtime (tests / future switchover teardown). */
    fun close() {
        synchronized(lock) {
            runtime?.close()
            runtime = null
        }
    }

    /**
     * Port of HDRProcessor's createMTBScript.forEach_create_mtb over the
     * window (startX, startY)..(startX+outWidth, startY+outHeight). The
     * median value is expected pre-clamped by the caller
     * ([CpuMtbKernels.clampMedianValue] mirrors HDRProcessor's clamp).
     */
    fun createMtb(
        bitmap: Bitmap,
        medianValue: Int,
        startX: Int,
        startY: Int,
        outWidth: Int,
        outHeight: Int,
    ): MtbResult {
        require(bitmap.config == Bitmap.Config.ARGB_8888) {
            "create_mtb expects ARGB_8888 like the RS uchar4 allocation, got ${bitmap.config}"
        }
        val cpu = {
            val argb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            MtbResult(
                CpuMtbKernels.createMtb(
                    argb, bitmap.width, bitmap.height,
                    medianValue, startX, startY, outWidth, outHeight,
                ),
                outWidth, outHeight, MtbRoute.CPU_FALLBACK,
            )
        }
        return gpuOrCpu(outWidth, outHeight, bitmap.width, bitmap.height, startX, startY, cpu) { runtime ->
            val rgba = bitmap.copyToRgba8Buffer()
            val rgbaOut = runtime.runComputeProgram(
                MtbShaderSources.createMtb(),
                inputRgba8 = rgba,
                inputRgba32f = null,
                inputWidth = bitmap.width,
                inputHeight = bitmap.height,
                outWidth = outWidth,
                outHeight = outHeight,
                uniformInts = mapOf(
                    MtbShaderSources.UNIFORM_START_X to startX,
                    MtbShaderSources.UNIFORM_START_Y to startY,
                    MtbShaderSources.UNIFORM_MEDIAN_VALUE to medianValue,
                ),
            )
            extractMtb(rgbaOut, outWidth, outHeight, MtbRoute.GPU_GLES31)
        }
    }

    /** Port of forEach_create_greyscale over the same window semantics. */
    fun createGreyscale(
        bitmap: Bitmap,
        startX: Int,
        startY: Int,
        outWidth: Int,
        outHeight: Int,
    ): MtbResult {
        require(bitmap.config == Bitmap.Config.ARGB_8888) {
            "create_greyscale expects ARGB_8888 like the RS uchar4 allocation, got ${bitmap.config}"
        }
        val cpu = {
            val argb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            MtbResult(
                CpuMtbKernels.createGreyscale(
                    argb, bitmap.width, bitmap.height,
                    startX, startY, outWidth, outHeight,
                ),
                outWidth, outHeight, MtbRoute.CPU_FALLBACK,
            )
        }
        return gpuOrCpu(outWidth, outHeight, bitmap.width, bitmap.height, startX, startY, cpu) { runtime ->
            val rgba = bitmap.copyToRgba8Buffer()
            val rgbaOut = runtime.runComputeProgram(
                MtbShaderSources.createGreyscale(),
                inputRgba8 = rgba,
                inputRgba32f = null,
                inputWidth = bitmap.width,
                inputHeight = bitmap.height,
                outWidth = outWidth,
                outHeight = outHeight,
                uniformInts = mapOf(
                    MtbShaderSources.UNIFORM_START_X to startX,
                    MtbShaderSources.UNIFORM_START_Y to startY,
                ),
            )
            extractMtb(rgbaOut, outWidth, outHeight, MtbRoute.GPU_GLES31)
        }
    }

    /**
     * Port of forEach_create_greyscale_f — the noise-reduction float path
     * (RS F32_3 average allocation, rgb triplets in [rgb]).
     */
    fun createGreyscaleFloat(
        rgb: FloatArray,
        inputWidth: Int,
        inputHeight: Int,
        startX: Int,
        startY: Int,
        outWidth: Int,
        outHeight: Int,
    ): MtbResult {
        val cpu = {
            MtbResult(
                CpuMtbKernels.createGreyscaleFloat(
                    rgb, inputWidth, inputHeight,
                    startX, startY, outWidth, outHeight,
                ),
                outWidth, outHeight, MtbRoute.CPU_FALLBACK,
            )
        }
        return gpuOrCpu(outWidth, outHeight, inputWidth, inputHeight, startX, startY, cpu) { runtime ->
            val rgbaOut = runtime.runComputeProgram(
                MtbShaderSources.createGreyscaleFloat(),
                inputRgba8 = null,
                inputRgba32f = rgbToRgba32f(rgb),
                inputWidth = inputWidth,
                inputHeight = inputHeight,
                outWidth = outWidth,
                outHeight = outHeight,
                uniformInts = mapOf(
                    MtbShaderSources.UNIFORM_START_X to startX,
                    MtbShaderSources.UNIFORM_START_Y to startY,
                ),
            )
            extractMtb(rgbaOut, outWidth, outHeight, MtbRoute.GPU_GLES31)
        }
    }

    /** GPU-first with total fallback: only capability/transport failures
     *  route to CPU; caller-coordinate bugs throw before either path runs
     *  (the CPU kernels' own validation runs in the fallback lambda). */
    private inline fun gpuOrCpu(
        outWidth: Int,
        outHeight: Int,
        inputWidth: Int,
        inputHeight: Int,
        startX: Int,
        startY: Int,
        cpu: () -> MtbResult,
        gpu: (Gles31ComputeRuntime) -> MtbResult,
    ): MtbResult {
        // Window validity is a caller contract shared by both routes —
        // validate eagerly so a bug fails identically regardless of route.
        require(startX >= 0 && startY >= 0) { "start must be >= 0, got ($startX, $startY)" }
        require(outWidth > 0 && outHeight > 0) { "output must be non-empty" }
        require(startX + outWidth <= inputWidth && startY + outHeight <= inputHeight) {
            "window ($startX, $startY) + ($outWidth, $outHeight) exceeds input ($inputWidth, $inputHeight)"
        }
        synchronized(lock) {
            val rt = ensureRuntime() ?: return cpu()
            return try {
                gpu(rt)
            } catch (t: GpuComputeException) {
                cpu()
            } catch (t: OutOfMemoryError) {
                cpu()
            }
        }
    }

    private fun ensureRuntime(): Gles31ComputeRuntime? {
        val existing = runtime
        if (existing != null && !existing.isClosed) return existing
        existing?.let { runCatching { it.close() } }
        val created = Gles31ComputeRuntime.create()
        runtime = created
        return created
    }

    /** rgba8ui readback -> single-byte MTB (every 4th byte, the R channel
     *  the shaders replicate into all four components). */
    private fun extractMtb(rgba: ByteArray, width: Int, height: Int, route: MtbRoute): MtbResult {
        val mtb = ByteArray(width * height)
        for (i in mtb.indices) mtb[i] = rgba[i * 4]
        return MtbResult(mtb, width, height, route)
    }

    private fun rgbToRgba32f(rgb: FloatArray): FloatArray {
        val pxCount = rgb.size / 3
        val out = FloatArray(pxCount * 4)
        for (i in 0 until pxCount) {
            out[i * 4] = rgb[i * 3]
            out[i * 4 + 1] = rgb[i * 3 + 1]
            out[i * 4 + 2] = rgb[i * 3 + 2]
            out[i * 4 + 3] = 0f
        }
        return out
    }
}
