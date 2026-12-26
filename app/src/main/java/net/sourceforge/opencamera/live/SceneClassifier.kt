package net.sourceforge.opencamera.live

import android.content.Context
import com.google.ai.edge.litert.DataType
import com.google.ai.edge.litert.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * PROJECT_CAMERA Phase 5b: on-device scene classification powered by
 * **LiteRT** (Google AI Edge, `com.google.ai.edge.litert:litert`) — the
 * rebranded, actively developed successor of TensorFlow Lite.
 *
 * Model-optional by design, following the Phase 3/4 pattern: when no
 * `pc_scene_*.tflite` file is installed under `app/src/main/assets/models/`
 * (or the assets root), [open] reports [State.NoModel] and the live
 * intelligence system runs purely on the heuristic advisor — nothing else
 * in the pipeline depends on this class.
 *
 * Contract for drop-in models:
 * - float32 input, rank 4, NHWC `[1, H, W, 3]` (standard TFLite vision
 *   layout) or NCHW `[1, 3, H, W]`; pixel values normalized to 0..1;
 * - one output tensor whose flattened values are logits or already-
 *   normalized probabilities (auto-detected);
 * - an optional labels file next to the model with the same basename
 *   (`pc_scene_x.tflite` + `pc_scene_x.txt`) or a generic `labels.txt`,
 *   one label per line.
 */
class SceneClassifier(private val context: Context) {

    sealed class State {
        object NoModel : State()
        data class Ready(
            val modelName: String,
            val labels: List<String>,
            val inputWidth: Int,
            val inputHeight: Int,
            val inputChannels: Int
        ) : State()
        data class Failed(val reason: String) : State()
    }

    data class TopLabel(val label: String, val score: Float)

    private var interpreter: Interpreter? = null
    private var labels: List<String> = emptyList()
    private var inputWidth = 0
    private var inputHeight = 0
    private var inputChannels = 3
    private var channelFirst = false

    /** Discovers, memory-maps and opens the first compatible model. */
    fun open(): State {
        close()
        val found = discoverModel() ?: return State.NoModel
        return try {
            val options = Interpreter.Options()
            options.setNumThreads(CLASSIFIER_THREADS)
            val itp = Interpreter(loadModel(found.modelAsset), options)
            val shape = itp.getInputTensor(0).shape()
            val nhwc = shape.size == 4 && shape[3] == 3
            val nchw = shape.size == 4 && shape[1] == 3
            if (!nhwc && !nchw) {
                itp.close()
                return State.Failed("unsupported input shape ${shape.contentToString()}")
            }
            val dtype = itp.getInputTensor(0).dataType()
            if (dtype != DataType.FLOAT32) {
                itp.close()
                return State.Failed("unsupported input dtype $dtype")
            }
            channelFirst = nchw
            inputChannels = 3
            inputHeight = if (nchw) shape[2] else shape[1]
            inputWidth = if (nchw) shape[3] else shape[2]
            interpreter = itp
            labels = found.labelsAsset?.let { loadLabels(it) } ?: emptyList()
            State.Ready(found.modelAsset, labels, inputWidth, inputHeight, inputChannels)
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
        val itp = interpreter ?: return null
        if (width <= 0 || height <= 0 || argb.size < width * height) return null
        return try {
            val input = preprocess(argb, width, height)
            val outputSize = itp.getOutputTensor(0).shape()
                .fold(1) { acc, d -> acc * d.coerceAtLeast(1) }
            val output = FloatArray(outputSize)
            itp.run(input, output)
            val scores = softmaxIfNeeded(output)
            scores.mapIndexed { index, score -> TopLabel(labelFor(index), score) }
                .sortedByDescending { it.score }
                .take(TOP_K)
        } catch (e: Throwable) {
            null
        }
    }

    fun close() {
        try {
            interpreter?.close()
        } catch (ignored: Throwable) {
        }
        interpreter = null
    }

    // ------------------------------------------------------------------
    // Model discovery / loading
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

    private fun loadModel(assetPath: String): ByteBuffer {
        // Uncompressed assets (noCompress 'tflite') can be memory-mapped
        // straight out of the APK; compressed ones fall back to a full read
        // into a direct buffer so every install path works.
        return try {
            context.assets.openFd(assetPath).use { fd ->
                FileInputStream(fd.fileDescriptor).use { stream ->
                    stream.channel.map(
                        FileChannel.MapMode.READ_ONLY,
                        fd.startOffset,
                        fd.declaredLength
                    )
                }
            }
        } catch (e: Exception) {
            context.assets.open(assetPath).use { input ->
                val bytes = input.readBytes()
                val direct = ByteBuffer.allocateDirect(bytes.size)
                direct.put(bytes)
                direct.rewind()
                direct
            }
        }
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

    // ------------------------------------------------------------------
    // Preprocessing / postprocessing
    // ------------------------------------------------------------------

    private fun preprocess(argb: IntArray, width: Int, height: Int): FloatArray {
        val planeSize = inputWidth * inputHeight
        val out = FloatArray(planeSize * inputChannels)
        for (ty in 0 until inputHeight) {
            val sy = (ty * height) / inputHeight
            for (tx in 0 until inputWidth) {
                val sx = (tx * width) / inputWidth
                val px = argb[sy * width + sx]
                val r = ((px shr 16) and 0xFF) / 255.0f
                val g = ((px shr 8) and 0xFF) / 255.0f
                val b = (px and 0xFF) / 255.0f
                val base = ty * inputWidth + tx
                if (channelFirst) {
                    out[base] = r
                    out[planeSize + base] = g
                    out[2 * planeSize + base] = b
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
    }
}
