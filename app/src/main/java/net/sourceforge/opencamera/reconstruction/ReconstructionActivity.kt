package net.sourceforge.opencamera.reconstruction

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import net.sourceforge.opencamera.R

/**
 * PROJECT_CAMERA Phase 3c: reconstruction studio screen.
 *
 * Picks an image through the system photo picker (no storage permission),
 * runs it through [ReconstructionPipeline] - HG-ESR-NET model
 * reconstruction (output resampled back to the capture resolution, not
 * upscaled) or the classical Lanczos-family resampler - and saves/shares
 * the result via MediaStore.
 *
 * Entry points: launcher shortcut, the
 * com.hanzet22.projectcamera.action.RECONSTRUCT intent action, or sharing
 * an image into the app through ACTION_SEND with an image attached.
 */
class ReconstructionActivity : AppCompatActivity() {

    private lateinit var pipeline: ReconstructionPipeline
    private lateinit var statusText: TextView
    private lateinit var progressText: TextView
    private lateinit var beforeImage: ImageView
    private lateinit var afterImage: ImageView
    private lateinit var beforeCaption: TextView
    private lateinit var afterCaption: TextView
    private lateinit var modeSpinner: Spinner
    private lateinit var kernelSpinner: Spinner
    private lateinit var tileSpinner: Spinner
    private lateinit var capSpinner: Spinner
    private lateinit var scaleSpinner: Spinner
    private lateinit var fidelityBar: SeekBar
    private lateinit var fidelityLabel: TextView
    private lateinit var pickButton: Button
    private lateinit var runButton: Button
    private lateinit var saveButton: Button
    private lateinit var shareButton: Button

    private var pickedUri: Uri? = null
    private var resultBitmap: Bitmap? = null
    private var resultUri: Uri? = null
    private var running = false

    private val pickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            setPickedImage(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reconstruction)
        title = getString(R.string.pc_recon_title)

        pipeline = ReconstructionPipeline(applicationContext)

        statusText = findViewById(R.id.text_engine_status)
        progressText = findViewById(R.id.text_progress)
        beforeImage = findViewById(R.id.image_before)
        afterImage = findViewById(R.id.image_after)
        beforeCaption = findViewById(R.id.caption_before)
        afterCaption = findViewById(R.id.caption_after)
        modeSpinner = findViewById(R.id.spinner_mode)
        kernelSpinner = findViewById(R.id.spinner_kernel)
        tileSpinner = findViewById(R.id.spinner_tile)
        capSpinner = findViewById(R.id.spinner_cap)
        scaleSpinner = findViewById(R.id.spinner_scale)
        fidelityBar = findViewById(R.id.seek_fidelity)
        fidelityLabel = findViewById(R.id.text_fidelity)
        pickButton = findViewById(R.id.btn_pick)
        runButton = findViewById(R.id.btn_run)
        saveButton = findViewById(R.id.btn_save)
        shareButton = findViewById(R.id.btn_share)

        setupSpinners()
        setupFidelity()

        pickButton.setOnClickListener { launchPicker() }
        runButton.setOnClickListener { runReconstruction() }
        saveButton.setOnClickListener { saveResult() }
        shareButton.setOnClickListener { shareResult() }

        // A share-in target delivers the image through EXTRA_STREAM.
        if (intent?.action == Intent.ACTION_SEND) {
            val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            if (uri != null) {
                setPickedImage(uri)
            }
        }

        refreshEngineStatus()
        updateControls()
    }

    // ------------------------------------------------------------------
    // Controls
    // ------------------------------------------------------------------

    private fun setupSpinners() {
        bindSpinner(
            modeSpinner,
            listOf(
                getString(R.string.pc_recon_mode_model),
                getString(R.string.pc_recon_mode_upscale),
                getString(R.string.pc_recon_mode_classical)
            )
        )
        modeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateControls()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        bindSpinner(kernelSpinner, ResampleKernel.entries.map { it.displayName })
        bindSpinner(
            tileSpinner,
            listOf(
                getString(R.string.pc_recon_tile_128),
                getString(R.string.pc_recon_tile_256),
                getString(R.string.pc_recon_tile_512),
                getString(R.string.pc_recon_tile_1024),
                getString(R.string.pc_recon_tile_whole)
            )
        )
        tileSpinner.setSelection(1) // 256 default
        bindSpinner(
            capSpinner,
            listOf(
                getString(R.string.pc_recon_cap_512),
                getString(R.string.pc_recon_cap_768),
                getString(R.string.pc_recon_cap_1024),
                getString(R.string.pc_recon_cap_1536)
            )
        )
        capSpinner.setSelection(1) // 768 default
        bindSpinner(
            scaleSpinner,
            listOf(
                "x0.25", "x0.5", "x0.75", "x1.0", "x1.5", "x2.0", "x3.0", "x4.0"
            )
        )
        scaleSpinner.setSelection(3) // x1.0 default
    }

    private fun bindSpinner(spinner: Spinner, entries: List<String>) {
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, entries)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
    }

    private fun setupFidelity() {
        fidelityBar.max = 100
        fidelityBar.progress = 100
        fidelityLabel.text = getString(R.string.pc_recon_fidelity_label, 100)
        fidelityBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                fidelityLabel.text = getString(R.string.pc_recon_fidelity_label, progress)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })
    }

    private fun updateControls() {
        val mode = selectedMode()
        fidelityBar.isEnabled = mode == PipelineMode.MODEL_RECONSTRUCT
        fidelityLabel.isEnabled = fidelityBar.isEnabled
        scaleSpinner.isEnabled = mode == PipelineMode.CLASSICAL_RESAMPLE
        tileSpinner.isEnabled = mode != PipelineMode.CLASSICAL_RESAMPLE
        capSpinner.isEnabled = mode != PipelineMode.CLASSICAL_RESAMPLE
        runButton.isEnabled = pickedUri != null && !running
        saveButton.isEnabled = resultBitmap != null && !running
        shareButton.isEnabled = resultBitmap != null && !running
    }

    private fun selectedMode(): PipelineMode = when (modeSpinner.selectedItemPosition) {
        1 -> PipelineMode.MODEL_REFINE_UPSCALE
        2 -> PipelineMode.CLASSICAL_RESAMPLE
        else -> PipelineMode.MODEL_RECONSTRUCT
    }

    private fun buildOptions(): ReconstructionOptions {
        val kernel = ResampleKernel.entries[kernelSpinner.selectedItemPosition
            .coerceIn(0, ResampleKernel.entries.size - 1)]
        val tile = when (tileSpinner.selectedItemPosition) {
            0 -> 128
            2 -> 512
            3 -> 1024
            4 -> 0
            else -> 256
        }
        val cap = when (capSpinner.selectedItemPosition) {
            0 -> 512
            2 -> 1024
            3 -> 1536
            else -> 768
        }
        val scale = when (scaleSpinner.selectedItemPosition) {
            0 -> 0.25f
            1 -> 0.5f
            2 -> 0.75f
            3 -> 1.0f
            4 -> 1.5f
            5 -> 2.0f
            6 -> 3.0f
            else -> 4.0f
        }
        return ReconstructionOptions(
            mode = selectedMode(),
            kernel = kernel,
            tileSize = tile,
            tileOverlap = 16,
            maxInputDimension = cap,
            fidelity = fidelityBar.progress / 100f,
            targetScale = scale
        )
    }

    // ------------------------------------------------------------------
    // Image flow
    // ------------------------------------------------------------------

    private fun launchPicker() {
        pickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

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
                    this@ReconstructionActivity,
                    getString(R.string.pc_recon_error, e.message ?: "decode"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun runReconstruction() {
        val uri = pickedUri ?: run {
            Toast.makeText(this, R.string.pc_recon_no_image, Toast.LENGTH_SHORT).show()
            return
        }
        if (running) return
        val options = buildOptions()
        running = true
        updateControls()
        progressText.text = getString(R.string.pc_recon_running, "0%")

        lifecycleScope.launch {
            try {
                val source = pipeline.loadBitmap(uri, options.maxInputDimension)
                // onProgress fires on the pipeline's worker thread; marshal
                // UI updates back to the main thread via View.post.
                val result = pipeline.run(source, options) { done, total ->
                    val percent = if (total <= 0) 100 else done * 100 / total
                    val label = getString(R.string.pc_recon_running, "$percent%")
                    progressText.post { progressText.text = label }
                }
                resultBitmap = result.bitmap
                showResult(result)
            } catch (e: ModelUnavailableException) {
                Toast.makeText(this@ReconstructionActivity, e.message ?: "no model", Toast.LENGTH_LONG).show()
                progressText.text = ""
            } catch (e: Exception) {
                Toast.makeText(
                    this@ReconstructionActivity,
                    getString(R.string.pc_recon_error, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
                progressText.text = ""
            } finally {
                running = false
                updateControls()
                refreshEngineStatus()
            }
        }
    }

    private fun showResult(result: ReconstructionResult) {
        afterImage.setImageBitmap(result.bitmap)
        afterCaption.text = getString(
            R.string.pc_recon_done,
            result.engineName,
            "${result.bitmap.width}x${result.bitmap.height}",
            result.tileCount,
            result.elapsedMs
        )
        afterCaption.visibility = View.VISIBLE
        progressText.text = ""
    }

    private fun saveResult() {
        val bitmap = resultBitmap ?: return
        lifecycleScope.launch {
            try {
                val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    pipeline.saveToGallery(bitmap)
                }
                resultUri = uri
                Toast.makeText(this@ReconstructionActivity, R.string.pc_recon_saved, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@ReconstructionActivity,
                    getString(R.string.pc_recon_error, e.message ?: "save"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun shareResult() {
        val bitmap = resultBitmap ?: return
        lifecycleScope.launch {
            try {
                val uri = resultUri ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    pipeline.saveToGallery(bitmap).also { resultUri = it }
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, getString(R.string.pc_recon_share)))
            } catch (e: Exception) {
                Toast.makeText(
                    this@ReconstructionActivity,
                    getString(R.string.pc_recon_error, e.message ?: "share"),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun refreshEngineStatus() {
        val status = pipeline.engine.status
        statusText.text = if (status.available) {
            val file = status.modelFileName ?: "?"
            val detail = buildString {
                append(status.detail ?: "")
                status.inputLayout?.let { append("  ·  ").append(it) }
                status.arch?.let { append("  ·  ").append(it) }
                status.declaredScale?.let { append("  ·  ").append(it).append("x") }
            }
            getString(R.string.pc_recon_engine_ready, file, detail)
        } else {
            getString(
                R.string.pc_recon_engine_missing,
                status.detail ?: getString(R.string.pc_recon_engine_missing_generic)
            )
        }
    }

    companion object {
        /** Preview decode bound only (processing uses its own cap). */
        private const val PREVIEW_DIMENSION = 2048
    }
}
