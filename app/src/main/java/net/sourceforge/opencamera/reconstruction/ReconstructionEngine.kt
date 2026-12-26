package net.sourceforge.opencamera.reconstruction

import android.graphics.Bitmap

/**
 * PROJECT_CAMERA Phase 3b: operating modes of the reconstruction pipeline.
 *
 * The default mode is deliberately **reconstruction, not upscale**: the
 * HG-ESR-NET model pass runs over the capture and its output is resampled
 * back to the capture resolution with the selected classical kernel, so the
 * network contributes restored detail (denoise / deblur / artifact
 * recovery) at native resolution instead of enlarging the image. Keeping
 * the model's native output size is an explicit, separate mode.
 */
enum class PipelineMode {
    /** Model pass + resample back to input resolution (reconstruction). */
    MODEL_RECONSTRUCT,

    /** Optional: keep the model output at its native scale (real SR). */
    MODEL_REFINE_UPSCALE,

    /** Classical resampling only (Lanczos family), no model involved. */
    CLASSICAL_RESAMPLE
}

data class ReconstructionOptions(
    val mode: PipelineMode = PipelineMode.MODEL_RECONSTRUCT,
    val kernel: ResampleKernel = ResampleKernel.LANCZOS3,
    /** Model tile size (0 = single whole-image pass). */
    val tileSize: Int = 256,
    /** Overlap between tiles; edges are feathered over this many pixels. */
    val tileOverlap: Int = 16,
    /** Inputs larger than this dimension are pre-resampled with [kernel]. */
    val maxInputDimension: Int = 768,
    /** 0..1 blend between the original capture and the reconstruction. */
    val fidelity: Float = 1f,
    /** Target scale for [PipelineMode.CLASSICAL_RESAMPLE]. */
    val targetScale: Float = 1f
)

/** Introspection of the loaded HG-ESR-NET ONNX model. */
data class EngineStatus(
    val available: Boolean,
    val modelFileName: String? = null,
    val arch: String? = null,
    val source: String? = null,
    val declaredScale: Int? = null,
    val inputLayout: String? = null,
    val fixedInputWidth: Int? = null,
    val fixedInputHeight: Int? = null,
    val detail: String? = null
)

/** Outcome metadata for one pipeline run. */
data class ReconstructionResult(
    val bitmap: Bitmap,
    val modeUsed: PipelineMode,
    val kernelUsed: ResampleKernel,
    /** Native scale of the model output relative to the (capped) input. */
    val modelScale: Int,
    val engineName: String,
    val tileCount: Int,
    val elapsedMs: Long
)

/**
 * Abstraction over the on-device HG-ESR-NET reconstruction engine. The
 * production implementation runs exported ONNX models through ONNX Runtime
 * ([HgesrOnnxEngine]); the pipeline degrades to the classical resampler
 * when no model is installed.
 */
interface ReconstructionEngine {
    val name: String
    val status: EngineStatus

    /** Loads the model session. Safe to call repeatedly; throws on failure. */
    suspend fun prepare()

    /**
     * Runs the model over the whole input and returns the raw model output
     * (input size x model scale). Tiling with overlap feathering and
     * automatic OOM recovery mirror HG-ESR-NET's `inference_realesrgan.py`
     * behavior.
     */
    suspend fun reconstruct(
        input: Bitmap,
        options: ReconstructionOptions,
        onProgress: (tilesDone: Int, tilesTotal: Int) -> Unit
    ): Bitmap

    /** Releases the session. The engine may be prepared again afterwards. */
    fun close()
}

/** Thrown when a model mode is requested but no model is installed. */
class ModelUnavailableException(message: String) : IllegalStateException(message)
