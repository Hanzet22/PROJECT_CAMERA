package net.sourceforge.opencamera.gcam

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.sourceforge.opencamera.R
import net.sourceforge.opencamera.reconstruction.ModelUnavailableException
import net.sourceforge.opencamera.reconstruction.PipelineMode
import net.sourceforge.opencamera.reconstruction.ReconstructionOptions
import net.sourceforge.opencamera.reconstruction.ReconstructionPipeline
import net.sourceforge.opencamera.reconstruction.ResampleKernel
import java.util.Locale

/**
 * PROJECT_CAMERA Phase 4b: GCam studio screen, referencing the systems of
 * the LMC 8.4 and AGC 8.4 mods:
 *
 * - LMC-style config loading: import the community XML configs through
 *   the SAF file picker and load them like LMC 8.4 loads its configs;
 *   the parsed profile (HDR+ level, JAWB / Auto-CT, Leica / Pro / LDR /
 *   golden looks, RES, noise reduction, AGC parameters) is shown as a
 *   card with the unmapped-key count.
 * - AGC: analyze the picked capture (center-weighted metering,
 *   percentiles, noise, scene class) and show the Automatic Gain Control
 *   recommendation (ISO, EV bias, night mode, anti-flicker).
 * - One-tap processing: AGC correction -> GCam color look -> optional
 *   HG-ESR-NET reconstruction pass. The reconstruction always runs in
 *   MODEL_RECONSTRUCT mode at native resolution - the LMC RES toggle is
 *   deliberately mapped to reconstruction, never upscaling.
 *
 * Entry points: launcher shortcut or the GCAM_STUDIO intent action.
 */
class GcamStudioActivity : AppCompatActivity() {

    private lateinit var store: GcamConfigStore
    private lateinit var pipeline: ReconstructionPipeline
    private lateinit var statusText: TextView
    private lateinit var profileText: TextView
    private lateinit var importButton: Button
    private lateinit var configSpinner: Spinner
    private lateinit var configLabel: TextView
    private lateinit var pickButton: Button
    private lateinit var analyzeButton: Button
    private lateinit var agcText: TextView
    private lateinit var runButton: Button
    private lateinit var progressText: TextView
    private lateinit var saveButton: Button
    private lateinit var shareButton: Button
    private lateinit var beforeImage: ImageView
    private lateinit var afterImage: ImageView
    private lateinit var beforeCaption: TextView
    private lateinit var afterCaption: TextView

    private var profile: GcamProfile = GcamProfile.DEFAULT
    private var configCache: List<GcamConfig> = emptyList()
    private var pickedUri: Uri? = null
    private var resultBitmap: Bitmap? = null
    private var resultUri: Uri? = null
    private var running = false

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importConfig(uri)
        }
    }

    private val pickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            setPickedImage(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gcam)
        title = getString(R.string.pc_gcam_title)

        store = GcamConfigStore(applicationContext)
        pipeline = ReconstructionPipeline(applicationContext)

        statusText = findViewById(R.id.text_gcam_status)
        profileText = findViewById(R.id.text_gcam_profile)
        importButton = findViewById(R.id.btn_import_config)
        configSpinner = findViewById(R.id.spinner_config)
        configLabel = findViewById(R.id.label_config)
        pickButton = findViewById(R.id.btn_pick)
        analyzeButton = findViewById(R.id.btn_agc)
        agcText = findViewById(R.id.text_agc)
        runButton = findViewById(R.id.btn_run)
        progressText = findViewById(R.id.text_progress)
        saveButton = findViewById(R.id.btn_save)
        shareButton = findViewById(R.id.btn_share)
        beforeImage = findViewById(R.id.image_before)
        afterImage = findViewById(R.id.image_after)
        beforeCaption = findViewById(R.id.caption_before)
        afterCaption = findViewById(R.id.caption_after)

        importButton.setOnClickListener { importLauncher.launch(CONFIG_MIME_TYPES) }
        pickButton.setOnClickListener {
            pickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
        analyzeButton.setOnClickListener { analyzeAgc() }
        runButton.setOnClickListener { runPipeline() }
        saveButton.setOnClickListener { saveResult() }
        shareButton.setOnClickListener { shareResult() }

        configSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                onConfigSelected(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        refreshConfigList()
        refreshProfileCard()
        updateControls()
    }

    // ------------------------------------------------------------------
    // Config handling (LMC 8.4 style)
    // ------------------------------------------------------------------

    private fun importConfig(uri: Uri) {
        lifecycleScope.launch {
            try {
                val name = withContext(Dispatchers.IO) { queryDisplayName(uri) }
                val config = withContext(Dispatchers.IO) { store.importFrom(uri, name) }
                Toast.makeText(
                    this@GcamStudioActivity,
                    getString(R.string.pc_gcam_imported, config.displayName, config.settings.size),
                    Toast.LENGTH_SHORT
                ).show()
                refreshConfigList()
                refreshProfileCard()
                updateControls()
            } catch (e: Exception) {
                Toast.makeText(
                    this@GcamStudioActivity,
                    getString(R.string.pc_gcam_error, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun onConfigSelected(position: Int) {
        if (position !in configCache.indices) return
        val config = configCache[position]
        if (config.displayName == store.activeName()) return
        store.setActive(config.displayName)
        refreshProfileCard()
        Toast.makeText(
            this,
            getString(R.string.pc_gcam_activated, config.displayName),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun refreshConfigList() {
        configCache = store.list()
        val names = if (configCache.isEmpty()) {
            listOf(getString(R.string.pc_gcam_no_configs))
        } else {
            configCache.map { it.displayName }
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        configSpinner.adapter = adapter
        val active = store.activeName()
        if (active != null) {
            val index = names.indexOf(active)
            if (index >= 0) {
                configSpinner.setSelection(index)
            }
        }
    }

    private fun refreshProfileCard() {
        profile = store.loadActiveProfile()
        val unmapped = (profile.totalKeys - profile.mappedKeys).coerceAtLeast(0)
        profileText.text = buildString {
            append(
                getString(
                    R.string.pc_gcam_profile_active,
                    profile.name,
                    profile.family.displayName
                )
            )
            append('\n')
            append(
                getString(
                    R.string.pc_gcam_features,
                    profile.featureSummary.joinToString(", ")
                        .ifEmpty { getString(R.string.pc_gcam_features_none) }
                )
            )
            if (profile.totalKeys > 0) {
                append('\n')
                append(getString(R.string.pc_gcam_unmapped, unmapped, profile.totalKeys))
            }
        }
        statusText.text = if (pipeline.engine.status.available) {
            getString(
                R.string.pc_gcam_status_model,
                pipeline.engine.status.modelFileName ?: "?"
            )
        } else {
            getString(R.string.pc_gcam_status_model_missing)
        }
    }

    // ------------------------------------------------------------------
    // Image flow
    // ------------------------------------------------------------------

    private fun setPickedImage(uri: Uri) {
        pickedUri = uri
        resultBitmap = null
        resultUri = null
        afterImage.setImageBitmap(null)
        afterCaption.visibility = View.GONE
        progressText.text = ""
        updateControls()
        lifecycleScope.launch {
            try {
                val preview = pipeline.loadBitmap(uri, PREVIEW_DIMENSION)
                beforeImage.setImageBitmap(preview)
            } catch (e: Exception) {
                beforeImage.setImageBitmap(null)
                Toast.makeText(
                    this@GcamStudioActivity,
                    getString(R.string.pc_gcam_error, e.message ?: "decode"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun analyzeAgc() {
        val uri = pickedUri ?: run {
            Toast.makeText(this, R.string.pc_gcam_no_image, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            try {
                val bitmap = pipeline.loadBitmap(uri, ANALYSIS_DIM)
                val stats = withContext(Dispatchers.Default) { GcamAgc.analyze(bitmap) }
                val rec = withContext(Dispatchers.Default) { GcamAgc.recommend(stats, profile.agc) }
                agcText.text = buildString {
                    append(
                        getString(
                            R.string.pc_gcam_agc_scene,
                            stats.scene.displayName,
                            fmt(stats.meanLuma),
                            fmt(stats.p95),
                            fmt(stats.relativeNoise)
                        )
                    )
                    append('\n')
                    append(
                        getString(
                            R.string.pc_gcam_agc_report,
                            rec.gainIso,
                            fmtSigned(rec.evBias),
                            yesNo(rec.nightMode),
                            flickerLabel(rec.antiFlickerHz)
                        )
                    )
                    append('\n')
                    append(rec.explanation.joinToString("\n"))
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@GcamStudioActivity,
                    getString(R.string.pc_gcam_error, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                updateControls()
            }
        }
    }

    private fun runPipeline() {
        val uri = pickedUri ?: run {
            Toast.makeText(this, R.string.pc_gcam_no_image, Toast.LENGTH_SHORT).show()
            return
        }
        if (running) return
        val active = profile
        running = true
        updateControls()
        progress("0%")

        lifecycleScope.launch {
            try {
                val started = System.currentTimeMillis()
                val source = pipeline.loadBitmap(uri, PIPELINE_DIMENSION)

                // 1. AGC (Automatic Gain Control) correction.
                progress(getString(R.string.pc_gcam_stage_agc))
                var stage = withContext(Dispatchers.Default) {
                    val rec = GcamAgc.recommend(GcamAgc.analyze(source), active.agc)
                    GcamAgc.apply(source, rec)
                }

                // 2. GCam color look (Leica / Pro / LDR / golden, JAWB, ...).
                progress(getString(R.string.pc_gcam_stage_look))
                stage = withContext(Dispatchers.Default) {
                    GcamColorPipeline.apply(stage, active)
                }

                // 3. Optional HG-ESR-NET reconstruction pass. Always in
                //    MODEL_RECONSTRUCT mode: the model output is resampled
                //    back to the capture resolution - never an upscale.
                if (active.hasModelStep && pipeline.engine.status.available) {
                    progress(getString(R.string.pc_gcam_stage_model))
                    val result = pipeline.run(stage, modelOptions(active)) { done, total ->
                        val percent = if (total <= 0) 100 else done * 100 / total
                        val label = getString(R.string.pc_gcam_running, "$percent%")
                        progressText.post { progressText.text = label }
                    }
                    stage = result.bitmap
                } else if (active.hasModelStep) {
                    Toast.makeText(
                        this@GcamStudioActivity,
                        R.string.pc_gcam_model_missing,
                        Toast.LENGTH_LONG
                    ).show()
                }

                resultBitmap = stage
                afterImage.setImageBitmap(stage)
                afterCaption.text = getString(
                    R.string.pc_gcam_done,
                    active.name,
                    "${stage.width}x${stage.height}",
                    System.currentTimeMillis() - started
                )
                afterCaption.visibility = View.VISIBLE
                progressText.text = ""
            } catch (e: ModelUnavailableException) {
                Toast.makeText(
                    this@GcamStudioActivity,
                    e.message ?: "no model",
                    Toast.LENGTH_LONG
                ).show()
                progressText.text = ""
            } catch (e: Exception) {
                Toast.makeText(
                    this@GcamStudioActivity,
                    getString(R.string.pc_gcam_error, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
                progressText.text = ""
            } finally {
                running = false
                updateControls()
            }
        }
    }

    private fun modelOptions(active: GcamProfile): ReconstructionOptions = ReconstructionOptions(
        mode = PipelineMode.MODEL_RECONSTRUCT,
        kernel = ResampleKernel.LANCZOS3,
        tileSize = if (active.hdrPlus == HdrPlusMode.HDRP_ENHANCED) 256 else 512,
        tileOverlap = 16,
        maxInputDimension = 768,
        fidelity = if (active.hdrPlus == HdrPlusMode.HDRP_ENHANCED) 1f else 0.75f
    )

    private fun saveResult() {
        val bitmap = resultBitmap ?: return
        lifecycleScope.launch {
            try {
                val uri = withContext(Dispatchers.IO) { pipeline.saveToGallery(bitmap) }
                resultUri = uri
                Toast.makeText(this@GcamStudioActivity, R.string.pc_gcam_saved, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@GcamStudioActivity,
                    getString(R.string.pc_gcam_error, e.message ?: "save"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun shareResult() {
        val bitmap = resultBitmap ?: return
        lifecycleScope.launch {
            try {
                val uri = resultUri ?: withContext(Dispatchers.IO) {
                    pipeline.saveToGallery(bitmap).also { resultUri = it }
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, getString(R.string.pc_gcam_share)))
            } catch (e: Exception) {
                Toast.makeText(
                    this@GcamStudioActivity,
                    getString(R.string.pc_gcam_error, e.message ?: "share"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun updateControls() {
        val hasImage = pickedUri != null
        importButton.isEnabled = !running
        configSpinner.isEnabled = !running && configCache.isNotEmpty()
        configLabel.isEnabled = !running && configCache.isNotEmpty()
        pickButton.isEnabled = !running
        analyzeButton.isEnabled = hasImage && !running
        runButton.isEnabled = hasImage && !running
        saveButton.isEnabled = resultBitmap != null && !running
        shareButton.isEnabled = resultBitmap != null && !running
    }

    private fun progress(stage: String) {
        progressText.text = getString(R.string.pc_gcam_running, stage)
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)

    private fun fmtSigned(v: Float): String = String.format(Locale.US, "%+.2f", v)

    private fun yesNo(v: Boolean): String =
        getString(if (v) R.string.pc_gcam_on else R.string.pc_gcam_off)

    private fun flickerLabel(hz: Int): String =
        if (hz > 0) getString(R.string.pc_gcam_flicker_hz, hz)
        else getString(R.string.pc_gcam_flicker_off)

    companion object {
        /** Preview decode bound only (processing uses its own cap). */
        private const val PREVIEW_DIMENSION = 2048

        /** Decode bound for AGC analysis. */
        private const val ANALYSIS_DIM = 1024

        /** Decode bound for the processing chain. */
        private const val PIPELINE_DIMENSION = 1024

        private val CONFIG_MIME_TYPES = arrayOf(
            "application/xml",
            "text/xml",
            "text/plain",
            "application/octet-stream"
        )
    }
}
