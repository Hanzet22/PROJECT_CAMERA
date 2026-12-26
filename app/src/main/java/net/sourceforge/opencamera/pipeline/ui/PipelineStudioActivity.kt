package net.sourceforge.opencamera.pipeline.ui

import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import net.sourceforge.opencamera.BuildConfig
import net.sourceforge.opencamera.R
import net.sourceforge.opencamera.pipeline.color.parseCubeLut
import net.sourceforge.opencamera.pipeline.profile.ProfileStore
import net.sourceforge.opencamera.pipeline.profile.ProcessingProfile
import net.sourceforge.opencamera.pipeline.queue.JobSpec
import net.sourceforge.opencamera.pipeline.queue.JobStatus
import net.sourceforge.opencamera.pipeline.queue.JobType
import net.sourceforge.opencamera.pipeline.queue.ProcessingEngine
import net.sourceforge.opencamera.pipeline.queue.ProcessingJob
import net.sourceforge.opencamera.pipeline.queue.ProcessingJobQueue
import net.sourceforge.opencamera.pipeline.queue.ProvenanceRecord
import net.sourceforge.opencamera.pipeline.queue.ProvenanceWriter
import java.io.File
import java.util.Locale

/**
 * PROJECT_CAMERA Phase 6: pipeline studio - the UI for the post-capture
 * processing stack of the AGC/LMC roadmap (_docs/ROADMAP_AGC_LMC.md,
 * Tahap 1-5):
 *
 * - Profiles: import versioned .pcprofile documents through the SAF document
 *   picker (ProfileStore.import validates + migrates), browse the store,
 *   export the active profile JSON back out (roadmap Tahap 2: "Logging dan
 *   export konfigurasi").
 * - LUT import: .cube files are parsed (parseCubeLut) for validation at
 *   import time and stored under filesDir/pipeline/luts for the engine.
 * - Lens scope: Global or lens 0-3 - enqueueing resolves the per-lens
 *   override through ProcessingProfile.resolveForLens (roadmap §31).
 * - Job queue: the picked image is staged into filesDir/pipeline/inbox
 *   (original preservation, §36) and enqueued as COLOR_GRADE; the job list
 *   renders live from the queue's StateFlow with cancel/clear controls.
 * - Provenance: the latest ProcessingRecord is decoded and shown (roadmap
 *   §35-36, Tahap 5).
 *
 * Entry points: launcher shortcut or the PIPELINE_STUDIO intent action.
 * Same dark Material 3 tools theme as the Phase 2/3/4/5 studios.
 */
class PipelineStudioActivity : AppCompatActivity() {

    private lateinit var store: ProfileStore
    private lateinit var engine: ProcessingEngine
    private lateinit var queue: ProcessingJobQueue
    private lateinit var statusText: TextView
    private lateinit var profileSpinner: Spinner
    private lateinit var lensSpinner: Spinner
    private lateinit var profileDetail: TextView
    private lateinit var jobsText: TextView
    private lateinit var recordsText: TextView

    private var profiles: List<ProcessingProfile> = emptyList()
    private var stagedInput: File? = null

    private val recordJson = Json { ignoreUnknownKeys = true }

    private val importProfileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) importProfile(uri) }

    private val importLutLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) importLut(uri) }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) stageImage(uri) }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) exportProfile(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pipeline_studio)
        title = getString(R.string.pc_pipe_title)

        store = ProfileStore(filesDir)
        engine = ProcessingEngine(
            filesDir,
            store,
            environment = mapOf(
                "device" to Build.MODEL,
                "sdk_int" to Build.VERSION.SDK_INT.toString(),
                "app_version" to BuildConfig.VERSION_NAME,
            ),
        )
        queue = ProcessingJobQueue(engine)

        statusText = findViewById(R.id.text_pipe_status)
        profileSpinner = findViewById(R.id.spinner_pipe_profile)
        lensSpinner = findViewById(R.id.spinner_pipe_lens)
        profileDetail = findViewById(R.id.text_pipe_profile_detail)
        jobsText = findViewById(R.id.text_pipe_jobs)
        recordsText = findViewById(R.id.text_pipe_records)

        findViewById<Button>(R.id.btn_import_profile).setOnClickListener {
            importProfileLauncher.launch(PROFILE_MIME_TYPES)
        }
        findViewById<Button>(R.id.btn_import_lut).setOnClickListener {
            importLutLauncher.launch(LUT_MIME_TYPES)
        }
        findViewById<Button>(R.id.btn_pipe_pick_input).setOnClickListener {
            pickImageLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
        findViewById<Button>(R.id.btn_pipe_enqueue).setOnClickListener { enqueueColorGrade() }
        findViewById<Button>(R.id.btn_pipe_cancel_active).setOnClickListener { queue.cancelActive() }
        findViewById<Button>(R.id.btn_pipe_clear_finished).setOnClickListener { queue.clearFinished() }
        findViewById<Button>(R.id.btn_pipe_export).setOnClickListener { launchExport() }

        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                renderProfileDetail()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        lensSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                renderProfileDetail()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        store.seedDefaults()
        refreshProfiles()
        refreshLensSpinner()
        renderStatus()
        renderRecords()
        lifecycleScope.launch {
            queue.jobs.collect { jobs -> renderJobs(jobs) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        queue.shutdown()
    }

    // ------------------------------------------------------------------
    // Profiles
    // ------------------------------------------------------------------

    private fun refreshProfiles() {
        lifecycleScope.launch {
            profiles = withContext(Dispatchers.IO) { store.list() }
            val names = if (profiles.isEmpty()) {
                listOf(getString(R.string.pc_pipe_no_profile))
            } else {
                profiles.map { it.name }
            }
            val adapter = ArrayAdapter(this@PipelineStudioActivity, android.R.layout.simple_spinner_item, names)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            profileSpinner.adapter = adapter
            renderStatus()
            renderProfileDetail()
        }
    }

    private fun selectedProfile(): ProcessingProfile? =
        profiles.getOrNull(profileSpinner.selectedItemPosition)

    /** null = global stage, otherwise the Camera2 logical lens id ("0".."3"). */
    private fun selectedLensId(): String? =
        if (lensSpinner.selectedItemPosition <= 0) {
            null
        } else {
            (lensSpinner.selectedItemPosition - 1).toString()
        }

    private fun refreshLensSpinner() {
        val entries = mutableListOf(getString(R.string.pc_pipe_scope_global))
        for (lens in 0 until LENS_SCOPE_COUNT) {
            entries.add(getString(R.string.pc_pipe_scope_lens, lens.toString()))
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, entries)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        lensSpinner.adapter = adapter
    }

    private fun importProfile(uri: Uri) {
        lifecycleScope.launch {
            try {
                val name = withContext(Dispatchers.IO) { queryDisplayName(uri) ?: "profile" }
                val text = withContext(Dispatchers.IO) { readText(uri) }
                val profile = withContext(Dispatchers.IO) { store.import(text) }
                Toast.makeText(
                    this@PipelineStudioActivity,
                    getString(R.string.pc_pipe_imported, name),
                    Toast.LENGTH_SHORT
                ).show()
                refreshProfiles()
                val index = profiles.indexOfFirst { it.id == profile.id }
                if (index >= 0) profileSpinner.setSelection(index)
            } catch (e: Exception) {
                Toast.makeText(
                    this@PipelineStudioActivity,
                    getString(R.string.pc_pipe_import_failed, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun importLut(uri: Uri) {
        lifecycleScope.launch {
            try {
                val name = withContext(Dispatchers.IO) { queryDisplayName(uri) ?: "lut.cube" }
                val content = withContext(Dispatchers.IO) { readText(uri) }
                val parsed = withContext(Dispatchers.IO) { parseCubeLut(content) } // validates
                val safe = name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                val target = withContext(Dispatchers.IO) { saveLut(safe, content) }
                val size = when (parsed) {
                    is net.sourceforge.opencamera.pipeline.color.CubeLut.Lut3d -> "3D ${parsed.size}"
                    else -> "1D"
                }
                Toast.makeText(
                    this@PipelineStudioActivity,
                    getString(R.string.pc_pipe_lut_saved, "${target.name} ($size)"),
                    Toast.LENGTH_SHORT
                ).show()
                renderStatus()
            } catch (e: Exception) {
                Toast.makeText(
                    this@PipelineStudioActivity,
                    getString(R.string.pc_pipe_invalid_cube, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun saveLut(name: String, content: String): File {
        val dir = File(filesDir, "pipeline/luts").apply { mkdirs() }
        val fileName = if (name.endsWith(".cube")) name else "$name.cube"
        val target = File(dir, fileName)
        target.writeText(content)
        return target
    }

    private fun launchExport() {
        val profile = selectedProfile() ?: run {
            Toast.makeText(this, R.string.pc_pipe_no_profile, Toast.LENGTH_SHORT).show()
            return
        }
        exportLauncher.launch("${profile.id}.pcprofile")
    }

    private fun exportProfile(uri: Uri) {
        val profile = selectedProfile() ?: return
        lifecycleScope.launch {
            try {
                val json = withContext(Dispatchers.IO) { store.exportJson(profile.id) }
                    ?: throw IllegalStateException("profile file missing")
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("could not open the output stream")
                }
                Toast.makeText(
                    this@PipelineStudioActivity,
                    getString(R.string.pc_pipe_exported, profile.id),
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@PipelineStudioActivity,
                    getString(R.string.pc_pipe_error, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ------------------------------------------------------------------
    // Job queue
    // ------------------------------------------------------------------

    private fun stageImage(uri: Uri) {
        lifecycleScope.launch {
            try {
                stagedInput = withContext(Dispatchers.IO) { copyToInbox(uri) }
                renderStatus()
            } catch (e: Exception) {
                Toast.makeText(
                    this@PipelineStudioActivity,
                    getString(R.string.pc_pipe_error, e.message ?: e.javaClass.simpleName),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun copyToInbox(uri: Uri): File {
        val dir = File(filesDir, "pipeline/inbox").apply { mkdirs() }
        val original = queryDisplayName(uri) ?: "capture.jpg"
        val safe = original.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(dir, "${System.currentTimeMillis()}_$safe")
        contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("could not read the picked image")
        return target
    }

    private fun enqueueColorGrade() {
        val profile = selectedProfile() ?: run {
            Toast.makeText(this, R.string.pc_pipe_no_profile, Toast.LENGTH_SHORT).show()
            return
        }
        val input = stagedInput ?: run {
            Toast.makeText(this, R.string.pc_pipe_no_input, Toast.LENGTH_SHORT).show()
            return
        }
        val spec = JobSpec(
            type = JobType.COLOR_GRADE,
            inputPath = input.absolutePath,
            profileId = profile.id,
            lensId = selectedLensId() ?: "0",
        )
        val job = queue.enqueue(spec)
        Toast.makeText(this, getString(R.string.pc_pipe_queued, job.id.take(8)), Toast.LENGTH_SHORT).show()
        renderStatus()
    }

    private fun renderJobs(jobs: List<ProcessingJob>) {
        jobsText.text = if (jobs.isEmpty()) {
            getString(R.string.pc_pipe_jobs_empty)
        } else {
            jobs.joinToString("\n") { job ->
                val detail = when (job.status) {
                    JobStatus.QUEUED -> getString(R.string.pc_pipe_state_queued)
                    JobStatus.RUNNING ->
                        getString(R.string.pc_pipe_state_running, (job.progress * 100).toInt(), job.stage)
                    JobStatus.COMPLETED -> job.outputPath.substringAfterLast('/')
                    JobStatus.FAILED -> job.error ?: "failed"
                    JobStatus.CANCELLED -> getString(R.string.pc_pipe_state_cancelled)
                }
                getString(R.string.pc_pipe_job_line, job.id.take(8), job.status.name.lowercase(), detail)
            }
        }
        renderStatus()
    }

    private fun renderRecords() {
        lifecycleScope.launch {
            val record = withContext(Dispatchers.IO) {
                val latest = ProvenanceWriter(filesDir).latest() ?: return@withContext null
                val raw = latest.readText()
                runCatching { recordJson.decodeFromString(ProvenanceRecord.serializer(), raw) }.getOrNull()
            }
            recordsText.text = if (record == null) {
                getString(R.string.pc_pipe_records_empty)
            } else {
                getString(
                    R.string.pc_pipe_record_line,
                    record.jobId.take(8),
                    record.status,
                    record.durationMs,
                    record.outputName
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Shared rendering
    // ------------------------------------------------------------------

    private fun renderStatus() {
        val active = queue.jobs.value.count { it.isActive }
        val luts = File(filesDir, "pipeline/luts")
            .listFiles { f -> f.isFile && f.name.endsWith(".cube") }
            ?.size ?: 0
        statusText.text = getString(R.string.pc_pipe_status_fmt, profiles.size, luts, active)
    }

    private fun renderProfileDetail() {
        val profile = selectedProfile()
        if (profile == null) {
            profileDetail.text = ""
            return
        }
        val lens = selectedLensId()
        val stage = lens?.let { profile.perLens[it]?.color } ?: profile.color
        val base = getString(
            R.string.pc_pipe_profile_detail_fmt,
            profile.id,
            profile.schemaVersion,
            stage.toneCurve.size,
            stage.gammaMode.name,
            stage.lut?.fileName ?: "-",
            fmt(stage.saturation),
        )
        val scope = if (lens == null) {
            getString(
                R.string.pc_pipe_profile_scope_fmt,
                getString(R.string.pc_pipe_scope_global),
                profile.perLens.size,
                profile.perLens.keys.joinToString(", ").ifEmpty { "-" }
            )
        } else if (profile.perLens.containsKey(lens)) {
            getString(
                R.string.pc_pipe_profile_scope_fmt,
                getString(R.string.pc_pipe_scope_lens, lens),
                profile.perLens.size,
                getString(R.string.pc_pipe_scope_overridden)
            )
        } else {
            getString(
                R.string.pc_pipe_profile_scope_fmt,
                getString(R.string.pc_pipe_scope_lens, lens),
                profile.perLens.size,
                getString(R.string.pc_pipe_scope_inherited)
            )
        }
        profileDetail.text = "$base\n$scope"
    }

    private fun readText(uri: Uri): String =
        contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        } ?: throw IllegalStateException("could not read $uri")

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun fmt(value: Float): String = String.format(Locale.US, "%.2f", value)

    companion object {
        /** Lens scopes offered in the spinner: Global + lens 0..3. */
        private const val LENS_SCOPE_COUNT = 4

        private val PROFILE_MIME_TYPES = arrayOf(
            "application/json",
            "application/octet-stream",
            "text/plain",
        )

        private val LUT_MIME_TYPES = arrayOf(
            "application/octet-stream",
            "text/plain",
            "text/*",
        )
    }
}
