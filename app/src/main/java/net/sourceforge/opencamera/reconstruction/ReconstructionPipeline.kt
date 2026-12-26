package net.sourceforge.opencamera.reconstruction

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * PROJECT_CAMERA Phase 3b/3c: orchestrates a full reconstruction run.
 *
 * Flow: decode (EXIF-corrected via ImageDecoder) -> cap the input dimension
 * with the selected kernel -> HG-ESR-NET model pass **or** classical
 * resample -> (model modes) resample the model output back to the capture
 * resolution (reconstruction semantics, not upscale) -> optional fidelity
 * blend against the original capture.
 *
 * The pipeline is UI-agnostic; the Phase 3c activity only binds it to
 * coroutines and views.
 */
class ReconstructionPipeline(context: Context) {

    /** Process-wide ONNX engine (asset discovery is immediate and cheap). */
    val engine: ReconstructionEngine = HgesrOnnxEngine.get(context)

    private val appContext: Context = context.applicationContext

    /**
     * Decodes [uri] as a software bitmap, EXIF rotation applied by
     * ImageDecoder. Sources far larger than [maxDimension] are downsampled
     * in the decoder first so the pixel copy stays bounded.
     */
    suspend fun loadBitmap(uri: Uri, maxDimension: Int): Bitmap = withContext(Dispatchers.IO) {
        val source = ImageDecoder.createSource(appContext.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            val maxDim = max(info.size.width, info.size.height)
            if (maxDim > maxDimension * 4) {
                decoder.setTargetSampleSize((maxDim / (maxDimension * 4)).coerceAtLeast(1))
            }
        }
    }

    /**
     * Runs one reconstruction pass and returns the result bitmap plus run
     * metadata. Progress callbacks report model tiles (model modes) or a
     * single synthetic step (classical mode).
     */
    suspend fun run(
        source: Bitmap,
        options: ReconstructionOptions,
        onProgress: (tilesDone: Int, tilesTotal: Int) -> Unit = { _, _ -> }
    ): ReconstructionResult = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis()

        // 1. Cap the input dimension with the selected kernel.
        val capped = if (max(source.width, source.height) > options.maxInputDimension) {
            val (w, h) = fitWithin(source.width, source.height, options.maxInputDimension)
            BitmapResampler.resample(source, w, h, options.kernel)
        } else {
            source
        }

        var tileCount = 0

        // 2. Produce the reconstruction / resample.
        if (options.mode == PipelineMode.CLASSICAL_RESAMPLE) {
            onProgress(0, 1)
            val tw = (capped.width * options.targetScale).roundToInt().coerceAtLeast(1)
            val th = (capped.height * options.targetScale).roundToInt().coerceAtLeast(1)
            val out = BitmapResampler.resample(capped, tw, th, options.kernel)
            onProgress(1, 1)
            return@withContext ReconstructionResult(
                bitmap = out,
                modeUsed = PipelineMode.CLASSICAL_RESAMPLE,
                kernelUsed = options.kernel,
                modelScale = 1,
                engineName = "Classical resampler",
                tileCount = 1,
                elapsedMs = System.currentTimeMillis() - started
            )
        }

        if (!engine.status.available) {
            throw ModelUnavailableException(
                engine.status.detail ?: "no ONNX model installed under assets/models/"
            )
        }
        engine.prepare()
        var lastTotal = 1
        val modelOut = engine.reconstruct(capped, options) { done, total ->
            lastTotal = total
            onProgress(done, total)
        }
        tileCount = lastTotal
        val modelScale = max(1, modelOut.width / capped.width)

        // 3. Reconstruction semantics: bring the model output back to the
        //    capture resolution with the selected kernel. Only the explicit
        //    refine-upscale mode keeps the enlarged image.
        val staged = if (options.mode == PipelineMode.MODEL_RECONSTRUCT) {
            BitmapResampler.resample(modelOut, capped.width, capped.height, options.kernel)
        } else {
            modelOut
        }

        // 4. Fidelity blend against the (capped) original.
        val output = if (options.mode == PipelineMode.MODEL_RECONSTRUCT &&
            options.fidelity < 0.999f
        ) {
            blend(staged, capped, options.fidelity)
        } else {
            staged
        }

        ReconstructionResult(
            bitmap = output,
            modeUsed = options.mode,
            kernelUsed = options.kernel,
            modelScale = modelScale,
            engineName = engine.name,
            tileCount = tileCount,
            elapsedMs = System.currentTimeMillis() - started
        )
    }

    /** Saves a result into MediaStore (Pictures/ProjectCamera); no permission needed at minSdk 29. */
    fun saveToGallery(bitmap: Bitmap): Uri {
        val name = "PC_RECON_${System.currentTimeMillis()}.jpg"
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ProjectCamera")
        }
        val collection = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = appContext.contentResolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore rejected the insert")
        appContext.contentResolver.openOutputStream(uri)?.use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)) {
                throw IllegalStateException("JPEG compression failed")
            }
        } ?: throw IllegalStateException("could not open output stream")
        return uri
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun fitWithin(w: Int, h: Int, maxDim: Int): Pair<Int, Int> {
        val scale = maxDim.toDouble() / max(w, h)
        return (w * scale).roundToInt().coerceAtLeast(1) to
            (h * scale).roundToInt().coerceAtLeast(1)
    }

    /** Linear per-pixel blend; fidelity 0 keeps the original, 1 the reconstruction. */
    private fun blend(reconstructed: Bitmap, original: Bitmap, fidelity: Float): Bitmap {
        val w = reconstructed.width
        val h = reconstructed.height
        if (w != original.width || h != original.height) return reconstructed
        if (fidelity <= 0.001f) return original.copy(Bitmap.Config.ARGB_8888, false)
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        reconstructed.getPixels(a, 0, w, 0, 0, w, h)
        original.getPixels(b, 0, w, 0, 0, w, h)
        val f = fidelity.coerceIn(0f, 1f)
        for (i in a.indices) {
            val p = a[i]
            val q = b[i]
            val pr = p ushr 16 and 0xFF
            val pg = p ushr 8 and 0xFF
            val pb = p and 0xFF
            val qr = q ushr 16 and 0xFF
            val qg = q ushr 8 and 0xFF
            val qb = q and 0xFF
            a[i] = (p and 0xFF000000.toInt()) or
                ((pr * f + qr * (1f - f) + 0.5f).toInt().coerceIn(0, 255) shl 16) or
                ((pg * f + qg * (1f - f) + 0.5f).toInt().coerceIn(0, 255) shl 8) or
                ((pb * f + qb * (1f - f) + 0.5f).toInt().coerceIn(0, 255))
        }
        reconstructed.setPixels(a, 0, w, 0, 0, w, h)
        return reconstructed
    }
}
