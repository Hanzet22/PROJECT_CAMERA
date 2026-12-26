package net.sourceforge.opencamera.live

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer

/**
 * PROJECT_CAMERA Phase 5b: on-device scene classification powered by
 * **LiteRT** (Google AI Edge, `com.google.ai.edge.litert:litert`) through
 * the official **CompiledModel** Kotlin API — the modern inference surface
 * of the 2.x artifacts (the legacy `org.tensorflow.lite.Interpreter` is
 * deprecated upstream; the support library itself migrated to CompiledModel).
 *
 * Model-optional by design, following the Phase 3/4 pattern: when no
 * `pc_scene_*.tflite` file is installed under `app/src/main/assets/models/`
 * (or the assets root), [open] reports [State.NoModel] and the live
 * intelligence system runs purely on the heuristic advisor — nothing else
 * in the pipeline depends on this class.
 *
 * Drop-in model contract:
 * - float32 input tensor (any of NHWC `[1,H,W,3]` or NCHW `[1,3,H,W]`;
 *   pixel values normalized to 0..1 by this class);
 * - the input geometry is read from the model via
 *   `getInputTensorType("args_0")` (the AI Edge converter's default input
 *   name, as used by Google's own samples) and falls back to the filename
 *   convention `pc_scene_<size>.tflite` (e.g. `pc_scene_224.tflite` =
 *   224x224x3 NHWC) when introspection is unavailable;
 * - one output tensor whose flattened values are logits or already-
 *   normalized probabilities (auto-detected, top-k reported);
 * - an optional labels file next to the model with the same basename
 *   (`pc_scene_x.tflite` + `pc_scene_x.txt`) or a generic `labels.txt`,
 *   one label per line.
 *
 * Threading: LiteRT mandates single-thread confinement — [open],
 * [classify] and [close] must all run on the same background executor
 * (the live intelligence analyzer thread; the activity routes closing
 * through it).
 */
class SceneClassifier(private val context: Context) {

    sealed class State {
        object NoModel : State()
        data class Ready(
            val modelName: String,
            val labels: List<String>,
            val inputSize: Int,
            val inputElements: Int
        ) : State()
        data class Failed(val reason: String) : State()
    }

    data class TopLabel(val label: String, val score: Float)

    private var environment: Environment? = null
    private var model: CompiledModel? = null
    private var inputBuffers: List<TensorBuffer> = emptyList()
    private var outputBuffers: List<TensorBuffer> = emptyList()
    private var labels: List<String> = emptyList()
    private var inputSize = 0
    private var inputElements = 0
    private var channelFirst = false

    /** Discovers, compiles and warms up the first compatible model. */
    fun open(): State {
        close()
        val found = discoverModel() ?: return State.NoModel
        val env = try {
            Environment.create()
        } catch (e: Throwable) {
            return State.Failed("LiteRT environment: ${e.message ?: e.javaClass.simpleName}")
        }
        environment = env
        return try {
            val options = CompiledModel.Options(Accelerator.CPU)
            options.cpuOptions = CompiledModel.CpuOptions(numThreads = CLASSIFIER_THREADS)
            val compiled = CompiledModel.create(context.assets, found.modelAsset, options, env)
            model = compiled
            // Buffers are allocated once and reused across inferences
            // (LiteRT buffer-lifecycle mandate); closed before the model.
            inputBuffers = compiled.createInputBuffers()
            outputBuffers = compiled.createOutputBuffers()
            if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
                close()
                return State.Failed("model exposes no default-signature inputs/outputs")
            }

            // Input geometry: introspect the default input tensor, fall
            // back to the pc_scene_<size>.tflite filename convention.
            val dims = try {
                compiled.getInputTensorType(FIRST_INPUT_NAME).layout?.dimensions
            } catch (e: Throwable) {
                null
            }
            val geometry = resolveGeometry(dims, found.modelAsset)
            if (geometry.second <= 0 || geometry.first <= 0) {
                close()
                return State.Failed(
                    "cannot resolve input geometry (layout=$dims, " +
                        "expected pc_scene_<size>.tflite naming)"
                )
            }
            inputSize = geometry.first
            inputElements = geometry.second
            channelFirst = geometry.third
            labels = found.labelsAsset?.let { loadLabels(it) } ?: emptyList()

            // Warm-up inference (LiteRT mandate: first run pays for graph
            // compilation/fusion; keep it out of the first analyzed frame).
            try {
                inputBuffers[0].writeFloat(FloatArray(inputElements))
                compiled.run(inputBuffers, outputBuffers)
            } catch (e: Throwable) {
                close()
                return State.Failed("warm-up inference: ${e.message ?: e.javaClass.simpleName}")
            }
            State.Ready(found.modelAsset, labels, inputSize, inputElements)
        } catch (e: Throwable) {
            close()
            State.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Classifies one ARGB frame ([argb] is `width * height` pixels, the
     * upright orientation). Returns the top labels, or null when the
     * classifier is not open or the frame is unusable. A single failure
     * never closes the engine — the next frame simply retries.
     */
    fun classify(argb: IntArray, width: Int, height: Int): List<TopLabel>? {
        val compiled = model ?: return null
        val input = inputBuffers.getOrNull(0) ?: return null
        val output = outputBuffers.getOrNull(0) ?: return null
        if (width <= 0 || height <= 0 || argb.size < width * height) return null
        return try {
            input.writeFloat(preprocess(argb, width, height))
            compiled.run(inputBuffers, outputBuffers)
            val scores = softmaxIfNeeded(output.readFloat())
            scores.mapIndexed { index, score -> TopLabel(labelFor(index), score) }
                .sortedByDescending { it.score }
                .take(TOP_K)
        } catch (e: Throwable) {
            null
        }
    }

    /** Releases buffers, model and environment (same thread as open). */
    fun close() {
        inputBuffers.forEach { runCatching { it.close() } }
        outputBuffers.forEach { runCatching { it.close() } }
        inputBuffers = emptyList()
        outputBuffers = emptyList()
        runCatching { model?.close() }
        model = null
        runCatching { environment?.close() }
        environment = null
        labels = emptyList()
        inputSize = 0
        inputElements = 0
        channelFirst = false
    }

    // ------------------------------------------------------------------
    // Model discovery
    // ------------------------------------------------------------------

    private class Found(val modelAsset: String, val labelsAsset: String?)

    private fun discoverModel(): Found? {
        val assets = context.assets
        for (dir in listOf(MODELS_DIR, "")) {
            val entries = try {
                assets.list(dir)?.toList() ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            val model = entries.firstOrNull {
                it.startsWith(MODEL_PREFIX) && it.endsWith(".tflite")
            } ?: continue
            val base = model.removeSuffix(".tflite")
            val labels = entries.firstOrNull { it.startsWith(base) && it.endsWith(".txt") }
                ?: entries.firstOrNull { it.equals("labels.txt", ignoreCase = true) }
            val modelPath = if (dir.isEmpty()) model else "$dir/$model"
            val labelsPath = when {
                labels == null -> null
                dir.isEmpty() -> labels
                else -> "$dir/$labels"
            }
            return Found(modelPath, labelsPath)
        }
        return null
    }

    private fun loadLabels(assetPath: String): List<String> {
        return try {
            context.assets.open(assetPath).bufferedReader().readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Resolves (edge, elementCount, channelFirst) from the introspected
     * layout, or from the `pc_scene_<size>.tflite` filename (NHWC assumed)
     * when the model does not expose the default input name.
     */
    private fun resolveGeometry(dims: List<Int>?, modelAsset: String): Triple<Int, Int, Boolean> {
        if (dims != null && dims.size == 4) {
            val elements = dims.fold(1) { acc, d -> acc * d.coerceAtLeast(1) }
            return when {
                dims[3] == 3 -> Triple(dims[2], elements, false) // NHWC [1, H, W, 3]
                dims[1] == 3 -> Triple(dims[3], elements, true) // NCHW [1, 3, H, W]
                else -> Triple(0, 0, false)
            }
        }
        val size = FILE_SIZE_REGEX.findAll(modelAsset.substringAfterLast('/'))
            .lastOrNull()?.value?.toIntOrNull() ?: 0
        return if (size > 0) Triple(size, size * size * 3, false) else Triple(0, 0, false)
    }

    // ------------------------------------------------------------------
    // Preprocessing / postprocessing
    // ------------------------------------------------------------------

    /**
     * Nearest-neighbor resample of the upright ARGB frame into the model's
     * square input, normalized to 0..1. The returned array is exactly
     * [inputElements] floats — `TensorBuffer.writeFloat` throws on longer
     * arrays and silently truncates shorter ones.
     */
    private fun preprocess(argb: IntArray, width: Int, height: Int): FloatArray {
        val out = FloatArray(inputElements)
        if (inputSize <= 0) return out
        val plane = inputSize * inputSize
        for (ty in 0 until inputSize) {
            val sy = (ty * height) / inputSize
            for (tx in 0 until inputSize) {
                val sx = (tx * width) / inputSize
                val px = argb[sy * width + sx]
                val r = ((px shr 16) and 0xFF) / 255.0f
                val g = ((px shr 8) and 0xFF) / 255.0f
                val b = (px and 0xFF) / 255.0f
                val base = ty * inputSize + tx
                if (channelFirst) {
                    out[base] = r
                    out[plane + base] = g
                    out[2 * plane + base] = b
                } else {
                    out[base * 3] = r
                    out[base * 3 + 1] = g
                    out[base * 3 + 2] = b
                }
            }
        }
        return out
    }

    private fun softmaxIfNeeded(values: FloatArray): FloatArray {
        var sum = 0.0
        for (v in values) sum += v
        if (sum > 0.98 && sum < 1.02) return values
        val max = (values.maxOrNull() ?: 0f)
        val exp = FloatArray(values.size) {
            Math.exp((values[it] - max).toDouble()).toFloat()
        }
        val expSum = exp.sum()
        if (expSum <= 0f) return values
        return FloatArray(exp.size) { exp[it] / expSum }
    }

    private fun labelFor(index: Int): String {
        return labels.getOrNull(index) ?: "class $index"
    }

    companion object {
        private const val MODELS_DIR = "models"
        private const val MODEL_PREFIX = "pc_scene_"
        private const val CLASSIFIER_THREADS = 2
        private const val TOP_K = 3

        /** AI Edge converter's default first-input name (Google samples). */
        private const val FIRST_INPUT_NAME = "args_0"
        private val FILE_SIZE_REGEX = Regex("\\d+")
    }
}
