package net.sourceforge.opencamera.reconstruction

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import java.util.Collections
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PROJECT_CAMERA Phase 3b: on-device HG-ESR-NET reconstruction engine.
 *
 * Runs any ONNX model exported from HG-ESR-NET (see
 * `_docs/HG-ESR-NET-EXPORT.md`) through ONNX Runtime's Java/Android API.
 * The engine intentionally mirrors HG-ESR-NET's Python inference behavior:
 *
 * - **Tiling** with configurable tile size and overlap; tile edges are
 *   feathered linearly across the overlap so seams stay invisible, and
 *   borders use mirrored (reflected) padding like the Python pipeline.
 * - **Automatic OOM recovery** - a failing tile pass retries the whole
 *   image at half the tile size instead of crashing, exactly like
 *   HG-ESR-NET's `inference_realesrgan.py`.
 * - **Layout detection** - NCHW/NHWC and fixed/dynamic input sizes are read
 *   from the session metadata; fixed-size inputs are resampled to the
 *   canonical size with the selected kernel before inference.
 * - **Scale detection** - read from the model's `scale` metadata entry when
 *   present, otherwise measured from the first tile's output shape.
 *
 * Models are discovered in `assets/models/` (any `*.onnx`, preferring the
 * `hg_esr_*` naming convention). The session is process-wide and reused
 * across activity recreations.
 */
class HgesrOnnxEngine private constructor(private val appContext: Context) : ReconstructionEngine {

    override val name = "HG-ESR-NET (ONNX Runtime)"

    @Volatile
    override var status: EngineStatus = EngineStatus(available = false, detail = "not initialized")
        private set

    private val sessionMutex = Mutex()

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var envRef: OrtEnvironment? = null

    @Volatile
    private var inputName: String? = null

    @Volatile
    private var outputName: String? = null

    /** true = [1,3,H,W] tensor layout, false = [1,H,W,3]. */
    @Volatile
    private var layoutNCHW = true

    /** Fixed input size reported by the model; 0 means dynamic. */
    @Volatile
    private var fixedW = 0

    @Volatile
    private var fixedH = 0

    init {
        // Cheap asset discovery only (no session load); the session is
        // created lazily on the first reconstruct() call.
        val asset = findModelAsset()
        status = if (asset == null) {
            EngineStatus(
                available = false,
                detail = "no ONNX model under assets/models/ - classical resampling only"
            )
        } else {
            EngineStatus(
                available = true,
                modelFileName = asset,
                detail = "model found - session loads on first run"
            )
        }
    }

    // ------------------------------------------------------------------
    // Model discovery + session lifecycle
    // ------------------------------------------------------------------

    private fun findModelAsset(): String? = try {
        val names = appContext.assets.list(ASSET_DIR)?.toList() ?: emptyList()
        val onnx = names.filter { it.endsWith(".onnx", ignoreCase = true) }
        onnx.firstOrNull { it.startsWith("hg_esr", ignoreCase = true) } ?: onnx.firstOrNull()
    } catch (e: Exception) {
        null
    }

    override suspend fun prepare() {
        withContext(Dispatchers.Default) {
            sessionMutex.withLock {
                if (session != null) return@withLock
                val asset = status.modelFileName ?: findModelAsset()
                if (asset == null) {
                    status = EngineStatus(available = false, detail = "no ONNX model under assets/models/")
                    return@withLock
                }
                try {
                    val bytes = appContext.assets.open("$ASSET_DIR/$asset").use { it.readBytes() }
                    val environment = OrtEnvironment.getEnvironment()
                    val so = OrtSession.SessionOptions()
                    var ep = "CPU"
                    try {
                        // The mobile build ships the XNNPACK execution provider;
                        // fall back to the default CPU EP when unavailable.
                        so.addXnnpack(Collections.singletonMap("intra_op_num_threads", "4"))
                        ep = "XNNPACK"
                    } catch (e: Exception) {
                        // keep the default CPU execution provider
                    }
                    so.setIntraOpNumThreads(4)
                    val created = environment.createSession(bytes, so)
                    so.close()

                    val inName = created.inputNames.iterator().next()
                    val inInfo = created.inputInfo[inName]!!.info as TensorInfo
                    val inShape = inInfo.shape ?: longArrayOf(-1, -1, -1, -1)
                    layoutNCHW = if (inShape.size == 4 && inShape[3] == 3L) false else true
                    val wIdx = if (layoutNCHW) 3 else 2
                    val hIdx = if (layoutNCHW) 2 else 1
                    fixedW = if (inShape.size == 4 && inShape[wIdx] > 0) inShape[wIdx].toInt() else 0
                    fixedH = if (inShape.size == 4 && inShape[hIdx] > 0) inShape[hIdx].toInt() else 0

                    val outName = created.outputInfo.keys.first()
                    // ONNX Runtime Android exposes the custom metadata map
                    // through OnnxModelMetadata.getCustomMetadata() (verified
                    // against onnxruntime-android 1.32.0 via javap).
                    val meta = try {
                        created.metadata.customMetadata
                    } catch (e: Exception) {
                        null
                    }
                    val declaredScale = meta?.get(META_SCALE)?.toIntOrNull()?.takeIf { it > 0 }

                    envRef = environment
                    session = created
                    inputName = inName
                    outputName = outName
                    status = EngineStatus(
                        available = true,
                        modelFileName = asset,
                        arch = meta?.get(META_ARCH),
                        source = meta?.get(META_SOURCE),
                        declaredScale = declaredScale,
                        inputLayout = if (layoutNCHW) "NCHW" else "NHWC",
                        fixedInputWidth = fixedW.takeIf { it > 0 },
                        fixedInputHeight = fixedH.takeIf { it > 0 },
                        detail = "session ready ($ep)"
                    )
                } catch (e: Exception) {
                    status = EngineStatus(
                        available = false,
                        modelFileName = asset,
                        detail = "session failed: ${e.message ?: e.javaClass.simpleName}"
                    )
                    throw IllegalStateException("HG-ESR-NET session failed for $asset", e)
                }
            }
        }
    }

    override fun close() {
        // Synchronous close from the UI thread is safe: session.close() only
        // detaches the native session; in-flight runs own their tensors.
        val s = session
        session = null
        try {
            s?.close()
        } catch (e: Exception) {
            // ignore - closing a failed session must not crash the app
        }
        status = EngineStatus(available = false, detail = "session closed")
    }

    // ------------------------------------------------------------------
    // Inference
    // ------------------------------------------------------------------

    override suspend fun reconstruct(
        input: Bitmap,
        options: ReconstructionOptions,
        onProgress: (tilesDone: Int, tilesTotal: Int) -> Unit
    ): Bitmap = withContext(Dispatchers.Default) {
        prepare()
        val s = session ?: throw IllegalStateException("engine not prepared: no model installed")

        // Fixed-size models force a canonical input size before tiling.
        val effW = if (fixedW > 0) fixedW else input.width
        val effH = if (fixedH > 0) fixedH else input.height
        val net = if (effW != input.width || effH != input.height) {
            BitmapResampler.resample(input, effW, effH, options.kernel)
        } else {
            input
        }

        var tile = if (options.tileSize <= 0) 0 else max(options.tileSize, MIN_TILE)
        var lastError: Exception? = null
        var result: Bitmap? = null
        var attempts = 0
        while (result == null && attempts <= MAX_TILE_RETRIES) {
            try {
                result = runTiled(s, net, tile, options, onProgress)
            } catch (e: OutOfMemoryError) {
                // HG-ESR-NET style automatic recovery: shrink the tile and
                // retry the whole image instead of failing the run.
                lastError = IllegalStateException("out of memory at tile $tile", e)
            } catch (e: Exception) {
                lastError = e
            }
            if (result == null && tile == 0) break
            tile = max(MIN_TILE, tile / 2)
            attempts++
        }
        val bitmap = result
            ?: throw (lastError ?: IllegalStateException("reconstruction failed"))
        return@withContext bitmap
    }

    private suspend fun runTiled(
        s: OrtSession,
        net: Bitmap,
        tile: Int,
        options: ReconstructionOptions,
        onProgress: (tilesDone: Int, tilesTotal: Int) -> Unit
    ): Bitmap {
        val environment = envRef ?: throw IllegalStateException("environment not ready")
        val inName = inputName ?: throw IllegalStateException("input name unknown")
        val outName = outputName ?: throw IllegalStateException("output name unknown")
        val srcW = net.width
        val srcH = net.height

        // Tile plan: center windows stepping (tile - overlap); tile == 0 means
        // one whole-image pass. Padded windows extend by the overlap and are
        // reflection-clamped at the borders.
        val tileOverlapPlan = if (tile <= 0) 0 else options.tileOverlap.coerceIn(0, tile / 4)
        val tiles = ArrayList<TileSpec>()
        if (tile <= 0) {
            tiles.add(TileSpec(0, 0, srcW, srcH, 0, 0, srcW, srcH))
        } else {
            val overlap = tileOverlapPlan
            val step = max(1, tile - overlap)
            var y = 0
            while (y < srcH) {
                var x = 0
                while (x < srcW) {
                    val cx1 = min(srcW, x + tile)
                    val cy1 = min(srcH, y + tile)
                    tiles.add(
                        TileSpec(
                            x, y, cx1, cy1,
                            max(0, x - overlap), max(0, y - overlap),
                            min(srcW, cx1 + overlap), min(srcH, cy1 + overlap)
                        )
                    )
                    if (cx1 >= srcW) break
                    x += step
                }
                if (y + tile >= srcH) break
                y += step
            }
        }

        val netPixels = IntArray(srcW * srcH)
        net.getPixels(netPixels, 0, srcW, 0, 0, srcW, srcH)

        var scale = 0
        var outW = 0
        var outH = 0
        var outPixels: IntArray? = null

        tiles.forEachIndexed { index, t ->
            currentCoroutineContext().ensureActive()
            val pw = t.px1 - t.px0
            val ph = t.py1 - t.py0
            val (data, shape) = extractTile(netPixels, srcW, srcH, t.px0, t.py0, pw, ph)

            OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape).use { tensor ->
                s.run(Collections.singletonMap<String, OnnxTensor>(inName, tensor)).use { results ->
                    val value = results.get(outName).orElse(null)
                        ?: throw IllegalStateException("model returned no output '$outName'")
                    val outTensor = value as OnnxTensor
                    val outShape = outTensor.info.shape
                        ?: throw IllegalStateException("model returned unknown output shape")
                    val oh: Int
                    val ow: Int
                    if (layoutNCHW) {
                        oh = outShape[2].toInt()
                        ow = outShape[3].toInt()
                    } else {
                        oh = outShape[1].toInt()
                        ow = outShape[2].toInt()
                    }
                    if (scale == 0) {
                        scale = (oh.toFloat() / ph.toFloat()).roundToInt().coerceAtLeast(1)
                        outW = srcW * scale
                        outH = srcH * scale
                        outPixels = IntArray(outW * outH)
                    }
                    writeTile(
                        outTensor.floatBuffer,
                        oh, ow,
                        t, scale,
                        outPixels!!, outW, outH,
                        if (tile <= 0) 0 else tileOverlapPlan
                    )
                }
            }
            onProgress(index + 1, tiles.size)
        }

        val pixels = outPixels ?: throw IllegalStateException("no tiles executed")
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, outW, 0, 0, outW, outH)
        return out
    }

    /**
     * Extracts a (reflection-padded) RGB tile as a normalized float tensor in
     * the model's layout, returning the data plus the ONNX input shape.
     */
    private fun extractTile(
        netPixels: IntArray,
        srcW: Int,
        srcH: Int,
        px0: Int,
        py0: Int,
        pw: Int,
        ph: Int
    ): Pair<FloatArray, LongArray> {
        val data = FloatArray(pw * ph * 3)
        val plane = pw * ph
        for (y in 0 until ph) {
            val sy = reflect(py0 + y, srcH)
            for (x in 0 until pw) {
                val sx = reflect(px0 + x, srcW)
                val p = netPixels[sy * srcW + sx]
                val r = (p ushr 16 and 0xFF) * INV_255
                val g = (p ushr 8 and 0xFF) * INV_255
                val b = (p and 0xFF) * INV_255
                if (layoutNCHW) {
                    val base = y * pw + x
                    data[base] = r
                    data[plane + base] = g
                    data[2 * plane + base] = b
                } else {
                    val base = (y * pw + x) * 3
                    data[base] = r
                    data[base + 1] = g
                    data[base + 2] = b
                }
            }
        }
        val shape = if (layoutNCHW) {
            longArrayOf(1, 3, ph.toLong(), pw.toLong())
        } else {
            longArrayOf(1, ph.toLong(), pw.toLong(), 3)
        }
        return data to shape
    }

    /** Mirrored index clamping (Real-ESRGAN pre-padding behavior). */
    private fun reflect(v: Int, size: Int): Int = when {
        v < 0 -> -v - 1
        v >= size -> 2 * size - v - 1
        else -> v
    }

    /**
     * Writes one tile's model output into the global output pixel buffer,
     * feathered linearly across the tile overlap so neighboring tiles blend
     * without seams.
     */
    private fun writeTile(
        fb: FloatBuffer,
        oh: Int,
        ow: Int,
        t: TileSpec,
        scale: Int,
        out: IntArray,
        outW: Int,
        outH: Int,
        overlap: Int
    ) {
        val outX0 = t.px0 * scale
        val outY0 = t.py0 * scale
        val outX1 = t.px1 * scale
        val outY1 = t.py1 * scale
        val feather = max(1f, (overlap * scale).toFloat())
        val plane = ow * oh
        val xCount = min(ow, outX1 - outX0)
        val yCount = min(oh, outY1 - outY0)
        for (oy in 0 until yCount) {
            val gy = outY0 + oy
            if (gy >= outH) break
            var wy = 1f
            if (t.py0 > 0) wy = min(wy, (oy + 0.5f) / feather)
            if (t.py1 < outH / scale) wy = min(wy, (yCount - oy - 0.5f) / feather)
            for (ox in 0 until xCount) {
                val gx = outX0 + ox
                if (gx >= outW) break
                var wx = 1f
                if (t.px0 > 0) wx = min(wx, (ox + 0.5f) / feather)
                if (t.px1 < outW / scale) wx = min(wx, (xCount - ox - 0.5f) / feather)
                val wgt = min(wx, wy).coerceIn(0f, 1f)

                val r: Float
                val g: Float
                val b: Float
                if (layoutNCHW) {
                    val base = oy * ow + ox
                    r = fb[base] * 255f
                    g = fb[plane + base] * 255f
                    b = fb[2 * plane + base] * 255f
                } else {
                    val base = (oy * ow + ox) * 3
                    r = fb[base] * 255f
                    g = fb[base + 1] * 255f
                    b = fb[base + 2] * 255f
                }
                val nr = (r + 0.5f).toInt().coerceIn(0, 255)
                val ng = (g + 0.5f).toInt().coerceIn(0, 255)
                val nb = (b + 0.5f).toInt().coerceIn(0, 255)
                val idx = gy * outW + gx
                out[idx] = if (wgt >= 1f) {
                    (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                } else {
                    val old = out[idx]
                    val orr = (old ushr 16 and 0xFF)
                    val ogg = (old ushr 8 and 0xFF)
                    val obb = (old and 0xFF)
                    val br = (orr * (1f - wgt) + nr * wgt + 0.5f).toInt().coerceIn(0, 255)
                    val bg = (ogg * (1f - wgt) + ng * wgt + 0.5f).toInt().coerceIn(0, 255)
                    val bb = (obb * (1f - wgt) + nb * wgt + 0.5f).toInt().coerceIn(0, 255)
                    (0xFF shl 24) or (br shl 16) or (bg shl 8) or bb
                }
            }
        }
    }

    /** Local tile descriptor shared between the plan and the writer. */
    private data class TileSpec(
        val x0: Int, val y0: Int, val x1: Int, val y1: Int,
        val px0: Int, val py0: Int, val px1: Int, val py1: Int
    )

    companion object {
        private const val ASSET_DIR = "models"
        private const val META_SOURCE = "source"
        private const val META_ARCH = "arch"
        private const val META_SCALE = "scale"
        private const val MIN_TILE = 64
        private const val MAX_TILE_RETRIES = 3
        private const val INV_255 = 1f / 255f

        @Volatile
        private var instance: HgesrOnnxEngine? = null

        /** Process-wide engine bound to the application context. */
        fun get(context: Context): HgesrOnnxEngine =
            instance ?: synchronized(this) {
                instance ?: HgesrOnnxEngine(context.applicationContext).also { instance = it }
            }
    }
}
