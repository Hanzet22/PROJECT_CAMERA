package net.sourceforge.opencamera.live

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import net.sourceforge.opencamera.R
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * PROJECT_CAMERA Phase 5: standalone live intelligence screen.
 *
 * CameraX Preview + ImageAnalysis feed the live package engines
 * (metering, focus peaking, optional LiteRT scene classifier, capture
 * advisor) on a dedicated single-thread executor. The UI shows the
 * camera preview with the peaking overlay on top, the 64-bin luminance
 * histogram, a metering readout, the scene labels and the advisor card.
 *
 * Threading contract: the SceneClassifier instance is opened, used and
 * closed exclusively on the analyzer executor (LiteRT single-thread
 * confinement); UI state is pushed to the main thread at most every
 * UI_THROTTLE_MS, decoupled from the analyzer frame rate.
 *
 * Entry points: launcher shortcut (pc_shortcut_live) or the intent
 * action com.hanzet22.projectcamera.action.LIVE_INTELLIGENCE.
 */
class LiveIntelligenceActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlayView: ImageView
    private lateinit var histogramView: ImageView
    private lateinit var statusText: TextView
    private lateinit var meteringText: TextView
    private lateinit var sceneText: TextView
    private lateinit var adviceText: TextView
    private lateinit var peakingButton: Button
    private lateinit var pauseButton: Button

    private var cameraProvider: ProcessCameraProvider? = null
    private var running = false
    private var peakingOn = true
    private var lastUiUpdate = 0L

    private lateinit var meter: LiveMeter
    private lateinit var peaking: FocusPeaking
    private lateinit var advisor: CaptureAdvisor
    private var classifier: SceneClassifier? = null
    private var pipeline: LiveAnalysisPipeline? = null
    private lateinit var analyzerExecutor: ExecutorService

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            openClassifierThenCamera()
        } else {
            statusText.text = getString(R.string.pc_live_permission_denied)
            pauseButton.isEnabled = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title = getString(R.string.pc_live_title)

        previewView = findViewById(R.id.preview_view)
        overlayView = findViewById(R.id.overlay_peaking)
        histogramView = findViewById(R.id.image_histogram)
        statusText = findViewById(R.id.text_model_status)
        meteringText = findViewById(R.id.text_metering)
        sceneText = findViewById(R.id.text_scene)
        adviceText = findViewById(R.id.text_advice)
        peakingButton = findViewById(R.id.btn_peaking)
        pauseButton = findViewById(R.id.btn_pause)

        analyzerExecutor = Executors.newSingleThreadExecutor()
        meter = LiveMeter()
        peaking = FocusPeaking()
        advisor = CaptureAdvisor()
        classifier = SceneClassifier(applicationContext)

        peakingButton.setOnClickListener { togglePeaking() }
        pauseButton.setOnClickListener { togglePause() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            openClassifierThenCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        running = false
        try {
            cameraProvider?.unbindAll()
        } catch (ignored: Exception) {
        }
        // LiteRT confinement: close the classifier on the same single
        // thread that opened and ran it; shutdown() still drains this task.
        val cls = classifier
        analyzerExecutor.execute {
            runCatching { cls?.close() }
        }
        analyzerExecutor.shutdown()
    }

    // ------------------------------------------------------------------
    // Startup: LiteRT model open, then CameraX bind
    // ------------------------------------------------------------------

    private fun openClassifierThenCamera() {
        val cls = classifier ?: return
        statusText.text = getString(R.string.pc_live_status_opening)
        analyzerExecutor.execute {
            val state = cls.open()
            runOnUiThread {
                renderModelStatus(state)
                pipeline = LiveAnalysisPipeline(
                    meter,
                    peaking,
                    advisor,
                    if (state is SceneClassifier.State.Ready) cls else null
                )
                startCamera()
            }
        }
    }

    private fun renderModelStatus(state: SceneClassifier.State) {
        when (state) {
            is SceneClassifier.State.Ready -> statusText.text = getString(
                R.string.pc_live_model_ready,
                state.modelName.substringAfterLast('/'),
                state.labels.size,
                state.inputSize,
                state.inputSize
            )
            SceneClassifier.State.NoModel -> {
                statusText.text = getString(R.string.pc_live_model_missing)
            }
            is SceneClassifier.State.Failed -> statusText.text =
                getString(R.string.pc_live_model_failed, state.reason)
        }
    }

    // ------------------------------------------------------------------
    // CameraX plumbing (same pattern as the Phase 2a scanner)
    // ------------------------------------------------------------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                startScanning()
            } catch (e: Exception) {
                statusText.text = getString(R.string.pc_live_no_camera)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startScanning() {
        val provider = cameraProvider ?: return
        try {
            provider.unbindAll()
        } catch (ignored: Exception) {
        }

        running = true
        pauseButton.setText(R.string.pc_live_pause)
        pipeline?.reset()

        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(previewView.surfaceProvider)

        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(
            analyzerExecutor,
            ImageAnalysis.Analyzer { image -> processFrame(image) }
        )

        try {
            provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis
            )
        } catch (e: Exception) {
            running = false
            statusText.text = getString(R.string.pc_live_no_camera)
        }
    }

    private fun processFrame(image: ImageProxy) {
        val active = pipeline
        if (!running || active == null) {
            image.close()
            return
        }
        // the pipeline owns the frame: it closes it exactly once
        active.onFrame(image) { snapshot -> deliver(snapshot) }
    }

    private fun deliver(snapshot: LiveAnalysisPipeline.Snapshot) {
        val now = System.currentTimeMillis()
        if (now - lastUiUpdate < UI_THROTTLE_MS) {
            return
        }
        lastUiUpdate = now
        runOnUiThread { render(snapshot) }
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    private fun render(snapshot: LiveAnalysisPipeline.Snapshot) {
        snapshot.histogram?.let { histogramView.setImageBitmap(it) }
        if (peakingOn) {
            snapshot.peakOverlay?.let { overlayView.setImageBitmap(it) }
        }
        meteringText.text = getString(
            R.string.pc_live_metering,
            snapshot.stats.mean,
            snapshot.stats.p50,
            snapshot.stats.p95,
            fmt(snapshot.stats.highlightClipRatio * 100.0),
            fmt(snapshot.stats.noise),
            fmt(snapshot.motion)
        )
        val scene = snapshot.scene
        if (scene.isNullOrEmpty()) {
            sceneText.text = getString(R.string.pc_live_scene_none)
        } else {
            val joined = scene.joinToString(", ") { label ->
                label.label + " " + fmt(label.score * 100.0) + "%"
            }
            sceneText.text = getString(R.string.pc_live_scene, joined)
        }
        adviceText.text = renderAdvice(snapshot.advice)
    }

    private fun renderAdvice(advice: List<CaptureAdvisor.Recommendation>): String {
        if (advice.isEmpty()) {
            return getString(R.string.pc_live_advice_ok)
        }
        val builder = StringBuilder()
        for (recommendation in advice) {
            builder.append("• ").append(adviceLine(recommendation)).append('\n')
        }
        return builder.toString().trimEnd()
    }

    private fun adviceLine(recommendation: CaptureAdvisor.Recommendation): String {
        val args = recommendation.args
        return when (recommendation.kind) {
            CaptureAdvisor.Kind.NIGHT ->
                if (recommendation.severity >= 3) {
                    getString(R.string.pc_live_advice_night_critical, args[0])
                } else {
                    getString(R.string.pc_live_advice_night, args[0])
                }
            CaptureAdvisor.Kind.HIGHLIGHTS -> getString(R.string.pc_live_advice_highlights, args[0])
            CaptureAdvisor.Kind.HIGH_DYNAMIC_RANGE ->
                getString(R.string.pc_live_advice_hdr, args[0], args[1])
            CaptureAdvisor.Kind.NOISE -> getString(R.string.pc_live_advice_noise, args[0])
            CaptureAdvisor.Kind.MOTION -> getString(R.string.pc_live_advice_motion, args[0])
            CaptureAdvisor.Kind.FLICKER -> getString(R.string.pc_live_advice_flicker)
            CaptureAdvisor.Kind.SCENE -> getString(R.string.pc_live_advice_scene, args[0], args[1])
        }
    }

    // ------------------------------------------------------------------
    // Controls
    // ------------------------------------------------------------------

    private fun togglePeaking() {
        peakingOn = !peakingOn
        pipeline?.peakingEnabled = peakingOn
        peakingButton.setText(
            if (peakingOn) R.string.pc_live_peaking_on else R.string.pc_live_peaking_off
        )
        if (peakingOn) {
            overlayView.visibility = View.VISIBLE
        } else {
            overlayView.visibility = View.GONE
            overlayView.setImageDrawable(null)
        }
    }

    private fun togglePause() {
        running = !running
        pauseButton.setText(if (running) R.string.pc_live_pause else R.string.pc_live_resume)
        if (running) {
            pipeline?.reset()
        } else {
            overlayView.setImageDrawable(null)
        }
    }

    private fun fmt(value: Double): String = String.format(Locale.US, "%.1f", value)

    companion object {
        private const val UI_THROTTLE_MS = 200L
    }
}
