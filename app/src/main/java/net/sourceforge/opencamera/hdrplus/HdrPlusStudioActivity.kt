package net.sourceforge.opencamera.hdrplus

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.log2
import kotlin.math.pow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.sourceforge.opencamera.R

/**
 * PROJECT_CAMERA Phase 7 (TECHNOLOGY_ANALYSIS.md §11 item 3): HDR+ burst
 * studio - the UI for the multi-frame burst merger of
 * [net.sourceforge.opencamera.hdrplus].
 *
 * Flow (mirrors the Phase 3/4/6 studio patterns):
 *  - [MIN_MERGE_FRAMES]-[MAX_PICK_FRAMES] frames are picked through the
 *    Android photo picker (zero storage permission) and staged as private
 *    copies under filesDir/hdrplus/inbox - the originals are only ever read
 *    (§36), never overwritten.
 *  - Per-frame exposure metadata (exposure time + ISO from EXIF, read on the
 *    IO thread during staging) derives the EV offset relative to the MEDIAN
 *    exposure - so the median frame sits at 0 EV and the pipeline's
 *    reference selection keeps it - and the relative noise sigma
 *    sigma = 2^(-ev/2): a frame captured brighter carries more photons, so
 *    after normalization it is less noisy. Frames without metadata merge as
 *    a plain denoise stack.
 *  - Merge runs the [HdrPlusPipeline] on Dispatchers.Default with progress
 *    and cancellation; the result is previewed, saved to MediaStore
 *    (Pictures/ProjectCamera, JPEG q95) or shared.
 *
 * Input frames are decoded with a 2048 px cap and EXIF-uprighted; all burst
 * frames from one capture share the same orientation, so the merge stays
 * consistent. Entry points: launcher shortcut or the HDR_PLUS_BURST intent
 * action. Same dark Material 3 tools theme as the Phase 2-6 studios.
 */
class HdrPlusStudioActivity : AppCompatActivity() {

    /** One staged burst frame plus its derived exposure metadata. */
    private data class StagedFrame(
        val file: File,
        val displayName: String,
        /** "1/120 s"-style label rendered during staging (no main-thread IO). */
        val exposureLabel: String,
        val isoLabel: String,
        /** log2(gain / median gain) when EXIF data is available, else null. */
        val evOffsetStops: Double?,
        /** Relative noise sigma 2^(-ev/2), or 1.0 when unknown. */
        val noiseSigma: Double,
    )

    private lateinit var statusText: TextView
    private lateinit var framesText: TextView
    private lateinit var statsText: TextView
    private lateinit var preview: ImageView
    private lateinit var pickButton: Button
    private lateinit var mergeButton: Button
    private lateinit var cancelButton: Button
    private lateinit var saveButton: Button
    private lateinit var shareButton: Button

    private var staged: List<StagedFrame> = emptyList()
    private var resultBitmap: Bitmap? = null
    private var savedUri: Uri? = null
    private var mergeJob: Job? = null

    private val pickFramesLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK_FRAMES)
    ) { uris ->
        if (uris.isNotEmpty()) stageFrames(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_hdr_plus)
        title = getString(R.string.pc_hdr_title)

        statusText = findViewById(R.id.text_hdr_status)
        framesText = findViewById(R.id.text_hdr_frames)
        statsText = findViewById(R.id.text_hdr_stats)
        preview = findViewById(R.id.image_hdr_preview)
        pickButton = findViewById(R.id.btn_hdr_pick)
        mergeButton = findViewById(R.id.btn_hdr_merge)
        cancelButton = findViewById(R.id.btn_hdr_cancel)
        saveButton = findViewById(R.id.btn_hdr_save)
        shareButton = findViewById(R.id.btn_hdr_share)

        pickButton.setOnClickListener {
            pickFramesLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
        mergeButton.setOnClickListener { mergeBurst() }
        cancelButton.setOnClickListener {
            mergeJob?.cancel()
        }
        saveButton.setOnClickListener { saveResult() }
        shareButton.setOnClickListener { shareResult() }

        setBusy(false)
        renderStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        mergeJob?.cancel()
    }

    // ------------------------------------------------------------------
    // Staging
    // ------------------------------------------------------------------

    private fun stageFrames(uris: List<Uri>) {
        lifecycleScope.launch {
            try {
                staged = withContext(Dispatchers.IO) { stageAll(uris) }
                renderFrames()
                renderStatus()
            } catch (e: Exception) {
                staged = emptyList()
                renderFrames()
                showError(e)
            }
        }
    }

    /** Copies the picked frames into the private inbox and reads their EXIF gain. */
    private fun stageAll(uris: List<Uri>): List<StagedFrame> {
        val dir = File(filesDir, "hdrplus/inbox").apply { mkdirs() }
        val stagedWithGain = ArrayList<Pair<StagedFrame, Double>>(uris.size)
        for (uri in uris.take(MAX_PICK_FRAMES)) {
            val displayName = queryDisplayName(uri) ?: "burst_${System.currentTimeMillis()}.jpg"
            val safe = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(dir, "${System.currentTimeMillis()}_$safe")
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException(getString(R.string.pc_hdr_not_an_image, displayName))

            var gain = -1.0
            var exposureLabel = "-"
            var isoLabel = "-"
            try {
                val exif = ExifInterface(target.absolutePath)
                val exposureSeconds = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, -1.0)
                val iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, -1)
                exposureLabel = when {
                    exposureSeconds <= 0 -> "-"
                    exposureSeconds >= 1.0 -> String.format(Locale.US, "%.1f s", exposureSeconds)
                    else -> String.format(Locale.US, "1/%.0f s", 1.0 / exposureSeconds)
                }
                isoLabel = if (iso > 0) iso.toString() else "-"
                if (exposureSeconds > 0 && iso > 0) gain = exposureSeconds * iso
            } catch (e: Exception) {
                // Unreadable EXIF -> the frame merges with neutral metadata.
            }
            stagedWithGain.add(
                StagedFrame(target, displayName, exposureLabel, isoLabel, null, 1.0) to gain
            )
        }

        // EV offsets relative to the MEDIAN gain so the median frame sits at
        // 0 EV and the pipeline's reference selection keeps it; a frame
        // captured 2^(ev/2) stops brighter is 2^(-ev/2) times less noisy
        // after normalization (more photons per unit of normalized signal).
        val gains = stagedWithGain.map { it.second }.filter { it > 0 }.sorted()
        val median = when {
            gains.isEmpty() -> -1.0
            gains.size % 2 == 1 -> gains[gains.size / 2]
            else -> (gains[gains.size / 2 - 1] + gains[gains.size / 2]) / 2.0
        }
        return stagedWithGain.map { (frame, gain) ->
            if (gain > 0 && median > 0) {
                val ev = log2(gain / median)
                frame.copy(evOffsetStops = ev, noiseSigma = 2.0.pow(-ev / 2.0))
            } else {
                frame
            }
        }
    }

    private fun renderFrames() {
        framesText.text = if (staged.isEmpty()) {
            ""
        } else {
            getString(R.string.pc_hdr_frames_fmt, staged.size) + "\n" + staged.joinToString("\n") { frame ->
                val ev = if (frame.evOffsetStops == null) {
                    getString(R.string.pc_hdr_frame_unknown)
                } else {
                    getString(R.string.pc_hdr_frame_gain, fmt(frame.evOffsetStops))
                }
                getString(
                    R.string.pc_hdr_frame_line,
                    frame.displayName,
                    frame.exposureLabel,
                    frame.isoLabel,
                    ev,
                )
            }
        }
    }

    private fun renderStatus() {
        statusText.text = getString(R.string.pc_hdr_status_fmt, staged.size)
    }

    // ------------------------------------------------------------------
    // Merge
    // ------------------------------------------------------------------

    private fun mergeBurst() {
        if (mergeJob?.isActive == true) return
        if (staged.size < MIN_MERGE_FRAMES) {
            Toast.makeText(this, getString(R.string.pc_hdr_need_more, MIN_MERGE_FRAMES), Toast.LENGTH_SHORT).show()
            return
        }
        setBusy(true)
        statsText.text = ""
        savedUri = null
        val startedAt = System.currentTimeMillis()
        mergeJob = lifecycleScope.launch {
            try {
                val frames = withContext(Dispatchers.IO) { buildFrameInputs() }
                val result = HdrPlusPipeline().process(
                    frames,
                    isCancelled = { !isActive },
                    onProgress = { fraction ->
                        val percent = (fraction.coerceIn(0f, 1f) * 100).toInt()
                        runOnUiThread { statusText.text = getString(R.string.pc_hdr_running, percent) }
                    },
                )
                val width = result.width
                val height = result.height
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.setPixels(result.pixels, 0, width, 0, 0, width, height)
                val durationMs = System.currentTimeMillis() - startedAt
                withContext(Dispatchers.Main + NonCancellable) {
                    resultBitmap = bitmap
                    preview.setImageBitmap(bitmap)
                    statsText.text = buildStatsText(result, durationMs)
                    statusText.text = getString(R.string.pc_hdr_done, frames.size, width, height, durationMs)
                }
            } catch (e: CancellationException) {
                withContext(Dispatchers.Main + NonCancellable) {
                    statusText.text = getString(R.string.pc_hdr_cancelled)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main + NonCancellable) { showError(e) }
            } finally {
                withContext(Dispatchers.Main + NonCancellable) { setBusy(false) }
            }
        }
    }

    /** Decodes every staged frame upright and capped, then extracts pixels. */
    private fun buildFrameInputs(): List<HdrPlusPipeline.FrameInput> {
        val inputs = ArrayList<HdrPlusPipeline.FrameInput>(staged.size)
        for (frame in staged) {
            val bitmap = decodeUpright(frame.file)
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            bitmap.recycle()
            inputs.add(
                HdrPlusPipeline.FrameInput(
                    pixels = pixels,
                    width = width,
                    height = height,
                    evOffsetStops = frame.evOffsetStops ?: 0.0,
                    noiseSigma = frame.noiseSigma,
                )
            )
        }
        return inputs
    }

    /** Decodes with a two-pass sample-size cap, then applies EXIF orientation. */
    private fun decodeUpright(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException(getString(R.string.pc_hdr_not_an_image, file.name))
        }
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / sample > MAX_BURST_DIMENSION) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options)
            ?: throw IOException(getString(R.string.pc_hdr_not_an_image, file.name))

        val transform = Matrix()
        when (
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        ) {
            ExifInterface.ORIENTATION_ROTATE_90 -> transform.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> transform.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> transform.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.postScale(1f, -1f)
            // TRANSPOSE/TRANSVERSE (rare mirror+rotate combos) stay as decoded;
            // burst frames share one orientation, so the merge stays consistent.
        }
        if (transform.isIdentity) return decoded
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, transform, true)
        if (upright != decoded) decoded.recycle()
        return upright
    }

    private fun buildStatsText(result: HdrPlusPipeline.BurstResult, durationMs: Long): String {
        val builder = StringBuilder(getString(R.string.pc_hdr_result_caption, durationMs))
        for (stat in result.stats) {
            builder.append('\n').append(
                getString(
                    R.string.pc_hdr_stat_line,
                    stat.frameIndex + 1,
                    fmt(stat.evOffsetStops),
                    fmt(stat.meanAbsoluteShift),
                    (stat.meanRobustness * 100).toInt(),
                    (stat.droppedTileFraction * 100).toInt(),
                )
            )
        }
        return builder.toString()
    }

    // ------------------------------------------------------------------
    // Save / share
    // ------------------------------------------------------------------

    private fun saveResult() {
        val bitmap = resultBitmap ?: run {
            Toast.makeText(this, R.string.pc_hdr_no_input, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            try {
                val uri = withContext(Dispatchers.IO) { saveToMediaStore(bitmap) }
                    ?: throw IOException("MediaStore rejected the insert")
                savedUri = uri
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@HdrPlusStudioActivity, R.string.pc_hdr_saved, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showError(e) }
            }
        }
    }

    /** MediaStore insert under Pictures/ProjectCamera; JPEG q95 (API 29+). */
    private fun saveToMediaStore(bitmap: Bitmap): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "HDRPLUS_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ProjectCamera")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        contentResolver.openOutputStream(uri)?.use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                throw IOException("JPEG compression failed")
            }
        } ?: throw IOException("could not open the MediaStore output stream")
        return uri
    }

    private fun shareResult() {
        val bitmap = resultBitmap ?: run {
            Toast.makeText(this, R.string.pc_hdr_no_input, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            try {
                val uri = savedUri ?: withContext(Dispatchers.IO) { saveToMediaStore(bitmap) }
                    ?: throw IOException("MediaStore rejected the insert")
                savedUri = uri
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                withContext(Dispatchers.Main) {
                    startActivity(Intent.createChooser(send, getString(R.string.pc_hdr_share)))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showError(e) }
            }
        }
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------

    private fun setBusy(busy: Boolean) {
        pickButton.isEnabled = !busy
        mergeButton.isEnabled = !busy
        cancelButton.isEnabled = busy
        saveButton.isEnabled = !busy && resultBitmap != null
        shareButton.isEnabled = !busy && resultBitmap != null
    }

    private fun showError(e: Exception) {
        setBusy(false)
        Toast.makeText(
            this,
            getString(R.string.pc_hdr_error, e.message ?: e.javaClass.simpleName),
            Toast.LENGTH_LONG,
        ).show()
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)

    companion object {
        /** Photo picker batch cap (HDR+ bursts run 3-7 frames per the roadmap). */
        const val MAX_PICK_FRAMES = 8

        /** Minimum frames for a meaningful merge. */
        const val MIN_MERGE_FRAMES = 2

        /** Decode cap on the longest side, mirroring the Phase 6 engine policy. */
        const val MAX_BURST_DIMENSION = 2048

        const val JPEG_QUALITY = 95
    }
}
