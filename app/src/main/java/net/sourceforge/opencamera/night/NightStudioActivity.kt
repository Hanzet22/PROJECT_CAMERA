package net.sourceforge.opencamera.night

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
import android.widget.SeekBar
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
import kotlin.math.abs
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
import net.sourceforge.opencamera.hdrplus.HdrPlusPipeline
import net.sourceforge.opencamera.hdrplus.ImageLuma

/**
 * PROJECT_CAMERA Phase 8 (TECHNOLOGY_ANALYSIS.md §3 "Night Mode"): night
 * studio - the UI for the Night Sight-style merge of
 * [net.sourceforge.opencamera.night], running on the Phase 7 HDR+ engine.
 *
 * Flow (same studio patterns as the Phase 3-7 screens):
 *  - [MIN_MERGE_FRAMES]-[MAX_PICK_FRAMES] burst frames are picked through
 *    the Android photo picker (zero storage permission) and staged as
 *    private copies under filesDir/night/inbox; an optional dark frame
 *    (lens-cap shot of the same burst) stages under filesDir/night/dark.
 *    Originals are only ever read (§36), never overwritten.
 *  - After staging, the planner meters the burst on the IO thread: a
 *    [MAX_METER_DIMENSION]-capped decode of every frame feeds
 *    [NightPlanner.measureScene] / [NightPlanner.measureMotion], and the
 *    plan (positive gain, stack length, dark-frame decision) renders as a
 *    readout. The target brightness SeekBar (20-60% display luma) replans
 *    instantly from the same stats.
 *  - Merge runs the [NightPipeline] on Dispatchers.Default with progress
 *    and cooperative cancellation; the result is previewed, saved to
 *    MediaStore (Pictures/ProjectCamera, JPEG q95) or shared.
 *
 * EXIF exposure time + ISO derive each frame's EV offset relative to the
 * median gain and its relative noise sigma exactly as in the Phase 7
 * studio, so mixed-exposure bursts normalize correctly. Entry points:
 * launcher shortcut or the NIGHT_MODE intent action.
 */
class NightStudioActivity : AppCompatActivity() {

    /** One staged burst frame plus its derived exposure metadata. */
    private data class StagedFrame(
        val file: File,
        val displayName: String,
        val exposureLabel: String,
        val isoLabel: String,
        /** log2(gain / median gain) when EXIF data is available, else null. */
        val evOffsetStops: Double?,
        /** Relative noise sigma 2^(-ev/2), or 1.0 when unknown. */
        val noiseSigma: Double,
    )

    private lateinit var statusText: TextView
    private lateinit var framesText: TextView
    private lateinit var planText: TextView
    private lateinit var statsText: TextView
    private lateinit var preview: ImageView
    private lateinit var pickButton: Button
    private lateinit var pickDarkButton: Button
    private lateinit var clearDarkButton: Button
    private lateinit var targetLabel: TextView
    private lateinit var targetSeek: SeekBar
    private lateinit var mergeButton: Button
    private lateinit var cancelButton: Button
    private lateinit var saveButton: Button
    private lateinit var shareButton: Button

    private var staged: List<StagedFrame> = emptyList()
    private var darkFile: File? = null
    private var darkLabel: String? = null
    private var sceneStats: NightPlanner.SceneStats? = null
    private var motionStats: NightPlanner.MotionStats? = null
    private var resultBitmap: Bitmap? = null
    private var savedUri: Uri? = null
    private var mergeJob: Job? = null

    private val pickFramesLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK_FRAMES)
    ) { uris ->
        if (uris.isNotEmpty()) stageFrames(uris)
    }

    private val pickDarkLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) stageDarkFrame(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_night)
        title = getString(R.string.pc_night_title)

        statusText = findViewById(R.id.text_night_status)
        framesText = findViewById(R.id.text_night_frames)
        planText = findViewById(R.id.text_night_plan)
        statsText = findViewById(R.id.text_night_stats)
        preview = findViewById(R.id.image_night_preview)
        pickButton = findViewById(R.id.btn_night_pick)
        pickDarkButton = findViewById(R.id.btn_night_pick_dark)
        clearDarkButton = findViewById(R.id.btn_night_clear_dark)
        targetLabel = findViewById(R.id.label_night_target)
        targetSeek = findViewById(R.id.seek_night_target)
        mergeButton = findViewById(R.id.btn_night_merge)
        cancelButton = findViewById(R.id.btn_night_cancel)
        saveButton = findViewById(R.id.btn_night_save)
        shareButton = findViewById(R.id.btn_night_share)

        pickButton.setOnClickListener {
            pickFramesLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
        pickDarkButton.setOnClickListener {
            pickDarkLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
        clearDarkButton.setOnClickListener {
            darkFile = null
            darkLabel = null
            renderStatus()
            renderPlan()
        }
        targetSeek.max = TARGET_MAX_PERCENT - TARGET_MIN_PERCENT
        targetSeek.progress = DEFAULT_TARGET_PERCENT - TARGET_MIN_PERCENT
        targetLabel.text = getString(R.string.pc_night_target_label, DEFAULT_TARGET_PERCENT)
        targetSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                targetLabel.text = getString(R.string.pc_night_target_label, progress + TARGET_MIN_PERCENT)
                if (fromUser) renderPlan()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        mergeButton.setOnClickListener { mergeNight() }
        cancelButton.setOnClickListener {
            mergeJob?.cancel()
        }
        saveButton.setOnClickListener { saveResult() }
        shareButton.setOnClickListener { shareResult() }

        setBusy(false)
        renderStatus()
        renderPlan()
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
                remeter()
                renderFrames()
                renderStatus()
                renderPlan()
            } catch (e: Exception) {
                staged = emptyList()
                sceneStats = null
                motionStats = null
                renderFrames()
                renderStatus()
                renderPlan()
                showError(e)
            }
        }
    }

    /** Copies the picked frames into the private inbox and reads their EXIF gain. */
    private fun stageAll(uris: List<Uri>): List<StagedFrame> {
        val dir = File(filesDir, "night/inbox").apply { mkdirs() }
        val stagedWithGain = ArrayList<Pair<StagedFrame, Double>>(uris.size)
        for (uri in uris.take(MAX_PICK_FRAMES)) {
            val displayName = queryDisplayName(uri) ?: "night_${System.currentTimeMillis()}.jpg"
            val safe = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(dir, "${System.currentTimeMillis()}_$safe")
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException(getString(R.string.pc_night_not_an_image, displayName))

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

        // EV offsets relative to the MEDIAN gain (same convention as the
        // Phase 7 studio): the median frame sits at 0 EV and the pipeline's
        // reference selection keeps it.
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

    private fun stageDarkFrame(uri: Uri) {
        lifecycleScope.launch {
            try {
                val (file, name) = withContext(Dispatchers.IO) { stageDark(uri) }
                darkFile = file
                darkLabel = name
                remeter()
                renderStatus()
                renderPlan()
            } catch (e: Exception) {
                darkFile = null
                darkLabel = null
                renderStatus()
                renderPlan()
                showError(e)
            }
        }
    }

    private fun stageDark(uri: Uri): Pair<File, String> {
        val dir = File(filesDir, "night/dark").apply { mkdirs() }
        val displayName = queryDisplayName(uri) ?: "dark_${System.currentTimeMillis()}.jpg"
        val safe = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(dir, "${System.currentTimeMillis()}_$safe")
        contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: throw IOException(getString(R.string.pc_night_not_an_image, displayName))
        return target to displayName
    }

    /**
     * Meters the staged burst on the IO thread: capped decodes feed the
     * planner's scene and motion statistics. The reference for the scene
     * stats is the frame closest to 0 EV (the pipeline's reference).
     */
    private fun remeter() {
        if (staged.size < 2) {
            sceneStats = null
            motionStats = null
            return
        }
        val lumas = staged.map { meterLuma(it.file) }
        var refIndex = 0
        for (i in staged.indices) {
            val ev = staged[i].evOffsetStops ?: 0.0
            val refEv = staged[refIndex].evOffsetStops ?: 0.0
            if (abs(ev) < abs(refEv)) refIndex = i
        }
        sceneStats = NightPlanner.measureScene(lumas[refIndex])
        motionStats = NightPlanner.measureMotion(lumas)
    }

    /** Decodes capped at [MAX_METER_DIMENSION] and downsamples to a metering luma. */
    private fun meterLuma(file: File): ImageLuma {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException(getString(R.string.pc_night_not_an_image, file.name))
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_METER_DIMENSION) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException(getString(R.string.pc_night_not_an_image, file.name))
        val pixels = IntArray(decoded.width * decoded.height)
        decoded.getPixels(pixels, 0, decoded.width, 0, 0, decoded.width, decoded.height)
        decoded.recycle()
        var luma = ImageLuma.fromArgb(pixels, decoded.width, decoded.height)
        while (maxOf(luma.width, luma.height) > METER_LUMA_SIDE && luma.width / 2 > 0 && luma.height / 2 > 0) {
            luma = luma.downsample()
        }
        return luma
    }

    // ------------------------------------------------------------------
    // Plan rendering
    // ------------------------------------------------------------------

    private fun currentPlan(): NightPlanner.NightPlan? {
        val scene = sceneStats ?: return null
        val motion = motionStats ?: return null
        val targetPercent = targetSeek.progress + TARGET_MIN_PERCENT
        return NightPlanner(targetMidLuma = targetPercent / 100.0)
            .plan(scene, motion, staged.size, darkFile != null)
    }

    private fun renderPlan() {
        val plan = currentPlan()
        planText.text = if (plan == null) {
            ""
        } else {
            val motionLabel = when (plan.motionAdvisory) {
                NightPlanner.MotionAdvisory.LOW -> getString(R.string.pc_night_motion_low)
                NightPlanner.MotionAdvisory.MODERATE -> getString(R.string.pc_night_motion_moderate)
                NightPlanner.MotionAdvisory.HIGH -> getString(R.string.pc_night_motion_high)
            }
            val darkLabelState = if (plan.useDarkFrame) {
                getString(R.string.pc_night_dark_on)
            } else {
                getString(R.string.pc_night_dark_off)
            }
            val builder = StringBuilder(
                getString(
                    R.string.pc_night_plan_fmt,
                    fmt(plan.targetGainStops),
                    plan.useFrameCount,
                    staged.size,
                    motionLabel,
                    darkLabelState,
                )
            )
            if (plan.highlightLimited) {
                builder.append('\n').append(getString(R.string.pc_night_highlight_limited))
            }
            builder.toString()
        }
    }

    private fun renderFrames() {
        framesText.text = if (staged.isEmpty()) {
            ""
        } else {
            getString(R.string.pc_night_frames_fmt, staged.size) + "\n" + staged.joinToString("\n") { frame ->
                val ev = if (frame.evOffsetStops == null) {
                    getString(R.string.pc_night_frame_unknown)
                } else {
                    getString(R.string.pc_night_frame_gain, fmt(frame.evOffsetStops))
                }
                getString(
                    R.string.pc_night_frame_line,
                    frame.displayName,
                    frame.exposureLabel,
                    frame.isoLabel,
                    ev,
                )
            }
        }
    }

    private fun renderStatus() {
        val darkState = if (darkFile != null) {
            getString(R.string.pc_night_dark_on)
        } else {
            getString(R.string.pc_night_dark_off)
        }
        statusText.text = getString(R.string.pc_night_status_fmt, staged.size, darkState)
        darkLabel?.let {
            statusText.append("\n")
            statusText.append(getString(R.string.pc_night_dark_loaded, it))
        }
    }

    // ------------------------------------------------------------------
    // Merge
    // ------------------------------------------------------------------

    private fun mergeNight() {
        if (mergeJob?.isActive == true) return
        if (staged.size < MIN_MERGE_FRAMES) {
            Toast.makeText(this, getString(R.string.pc_night_need_more, MIN_MERGE_FRAMES), Toast.LENGTH_SHORT).show()
            return
        }
        val plan = currentPlan() ?: run {
            Toast.makeText(this, R.string.pc_night_no_plan, Toast.LENGTH_SHORT).show()
            return
        }
        setBusy(true)
        statsText.text = ""
        savedUri = null
        val startedAt = System.currentTimeMillis()
        mergeJob = lifecycleScope.launch {
            try {
                val frames = withContext(Dispatchers.IO) { buildFrameInputs() }
                val dark = withContext(Dispatchers.IO) {
                    darkFile?.let { decodeDark(it) }
                }
                val result = NightPipeline().process(
                    frames,
                    dark,
                    plan,
                    isCancelled = { !isActive },
                    onProgress = { fraction ->
                        val percent = (fraction.coerceIn(0f, 1f) * 100).toInt()
                        runOnUiThread { statusText.text = getString(R.string.pc_night_running, percent) }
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
                    statusText.text = getString(R.string.pc_night_done, result.framesUsed, width, height, durationMs)
                }
            } catch (e: CancellationException) {
                withContext(Dispatchers.Main + NonCancellable) {
                    statusText.text = getString(R.string.pc_night_cancelled)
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

    private fun decodeDark(file: File): NightPipeline.DarkFrame {
        val bitmap = decodeUpright(file)
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        bitmap.recycle()
        return NightPipeline.DarkFrame(pixels, width, height)
    }

    /** Decodes with a two-pass sample-size cap, then applies EXIF orientation. */
    private fun decodeUpright(file: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException(getString(R.string.pc_night_not_an_image, file.name))
        }
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / sample > MAX_BURST_DIMENSION) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, options)
            ?: throw IOException(getString(R.string.pc_night_not_an_image, file.name))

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
            // night burst frames share one orientation, so the merge stays consistent.
        }
        if (transform.isIdentity) return decoded
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, transform, true)
        if (upright != decoded) decoded.recycle()
        return upright
    }

    private fun buildStatsText(result: NightPipeline.NightResult, durationMs: Long): String {
        val builder = StringBuilder(
            getString(
                R.string.pc_night_result_caption,
                durationMs,
                fmt(result.plan.targetGainStops),
                fmt(result.tone.meanLumaBefore),
                fmt(result.tone.meanLumaAfter),
            )
        )
        if (result.darkApplied) {
            builder.append('\n').append(getString(R.string.pc_night_dark_applied))
        }
        for (stat in result.frameStats) {
            builder.append('\n').append(
                getString(
                    R.string.pc_night_stat_line,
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
            Toast.makeText(this, R.string.pc_night_no_input, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            try {
                val uri = withContext(Dispatchers.IO) { saveToMediaStore(bitmap) }
                    ?: throw IOException("MediaStore rejected the insert")
                savedUri = uri
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@NightStudioActivity, R.string.pc_night_saved, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showError(e) }
            }
        }
    }

    /** MediaStore insert under Pictures/ProjectCamera; JPEG q95 (API 29+). */
    private fun saveToMediaStore(bitmap: Bitmap): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "NIGHT_${System.currentTimeMillis()}.jpg")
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
            Toast.makeText(this, R.string.pc_night_no_input, Toast.LENGTH_SHORT).show()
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
                    startActivity(Intent.createChooser(send, getString(R.string.pc_night_share)))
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
        pickDarkButton.isEnabled = !busy
        clearDarkButton.isEnabled = !busy
        targetSeek.isEnabled = !busy
        mergeButton.isEnabled = !busy
        cancelButton.isEnabled = busy
        saveButton.isEnabled = !busy && resultBitmap != null
        shareButton.isEnabled = !busy && resultBitmap != null
    }

    private fun showError(e: Exception) {
        setBusy(false)
        Toast.makeText(
            this,
            getString(R.string.pc_night_error, e.message ?: e.javaClass.simpleName),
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
        /** Photo picker batch cap (night stacks tolerate up to 8 frames). */
        const val MAX_PICK_FRAMES = 8

        /** Minimum frames for a meaningful merge. */
        const val MIN_MERGE_FRAMES = 2

        /** Decode cap on the longest side, mirroring the Phase 7 policy. */
        const val MAX_BURST_DIMENSION = 2048

        /** Metering decode cap (plan stats run on small planes). */
        const val MAX_METER_DIMENSION = 512

        /** Metering luma target side after downsampling. */
        const val METER_LUMA_SIDE = 128

        /** Target-brightness SeekBar range, in display-luma percent. */
        const val TARGET_MIN_PERCENT = 20
        const val TARGET_MAX_PERCENT = 60
        const val DEFAULT_TARGET_PERCENT = 35

        const val JPEG_QUALITY = 95
    }
}
