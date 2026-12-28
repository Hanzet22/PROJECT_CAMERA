package net.sourceforge.opencamera.tools

import android.Manifest
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import net.sourceforge.opencamera.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * PROJECT_CAMERA Phase 9: vendor extensions studio — OEM camera pipelines
 * (Night / Bokeh / HDR / Auto) through CameraX ExtensionsManager.
 *
 * The mode list is built from tools.ExtensionModeCatalog (the JVM-tested
 * catalog; the UI can never drift from it), and every tap rebinds Preview
 * + ImageCapture through
 * extensionsManager.getExtensionEnabledCameraSelector so the vendor
 * pipeline renders in the viewfinder AND lands in the saved JPEG.
 *
 * Fallback policy (TECHNOLOGY_ANALYSIS.md §11 item 6): a mode the vendor
 * does not provide is never disabled — tapping it binds the baseline
 * camera selector with an explicit notice, so the studio stays fully
 * usable on devices without OEM extensions. A vendor selector that fails
 * at bind time (availability raced against capability) degrades to the
 * baseline selector with the reason in a toast.
 *
 * Entry points: launcher shortcut ("Vendor extensions") or the intent
 * action com.hanzet22.projectcamera.action.EXTENSIONS. Reuses the existing
 * android.permission.CAMERA — no new permission.
 */
class ExtensionsStudioActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var cardsContainer: LinearLayout
    private lateinit var captureButton: Button
    private lateinit var shareButton: Button

    private val cardViews = mutableMapOf<Int, LinearLayout>()
    private val statusViews = mutableMapOf<Int, TextView>()

    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var imageCapture: ImageCapture? = null
    private var selectedMode: Int = ExtensionModeCatalog.DEFAULT_MODE
    private var oemAvailableModes: Set<Int> = emptySet()
    private var availabilityResolved = false
    private var extensionActive = false
    private var lastSavedUri: Uri? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startExtensions()
        } else {
            statusText.text = getString(R.string.pc_ext_permission_denied)
            captureButton.isEnabled = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_extensions)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title = getString(R.string.pc_ext_title)

        previewView = findViewById(R.id.preview_view)
        statusText = findViewById(R.id.ext_status_text)
        cardsContainer = findViewById(R.id.ext_mode_cards)
        captureButton = findViewById(R.id.btn_capture)
        shareButton = findViewById(R.id.btn_share)

        buildModeCards()

        captureButton.setOnClickListener { capture() }
        captureButton.isEnabled = false
        shareButton.setOnClickListener { shareResult() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startExtensions()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            cameraProvider?.unbindAll()
        } catch (ignored: Exception) {
        }
    }

    // ------------------------------------------------------------------
    // ExtensionsManager plumbing
    // ------------------------------------------------------------------

    private fun startExtensions() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
            } catch (e: Exception) {
                statusText.text = getString(R.string.pc_ext_no_camera)
                return@addListener
            }
            val provider = cameraProvider ?: return@addListener
            // ExtensionsManager rides on the already-initialized
            // ProcessCameraProvider; without it every mode degrades to the
            // baseline selector (the Phase 9 fallback policy).
            val extFuture = ExtensionsManager.getInstanceAsync(this, provider)
            extFuture.addListener({
                extensionsManager = try {
                    extFuture.get()
                } catch (e: Exception) {
                    null
                }
                resolveAvailability()
            }, ContextCompat.getMainExecutor(this))
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * Per-mode vendor availability query
     * (ExtensionsManager.isExtensionAvailable), then render + bind the
     * default mode. Four quick queries on the main thread — the same
     * pattern as the official CameraX extensions sample.
     */
    private fun resolveAvailability() {
        val manager = extensionsManager
        if (manager == null) {
            oemAvailableModes = emptySet()
            availabilityResolved = true
            renderStatus()
            renderCards()
            bindSelectedMode(announceFallback = false)
            return
        }
        val available = mutableSetOf<Int>()
        ExtensionModeCatalog.modes.forEach { info ->
            try {
                if (manager.isExtensionAvailable(
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        info.mode
                    )
                ) {
                    available.add(info.mode)
                }
            } catch (ignored: Exception) {
                // vendor query failed for this mode: treat the mode as missing
            }
        }
        oemAvailableModes = available
        availabilityResolved = true
        renderStatus()
        renderCards()
        bindSelectedMode(announceFallback = false)
    }

    // ------------------------------------------------------------------
    // Mode cards (built from the catalog)
    // ------------------------------------------------------------------

    private fun buildModeCards() {
        ExtensionModeCatalog.modes.forEach { info ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            val title = TextView(this).apply {
                text = getString(titleRes(info.key))
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.pc_tools_text_primary))
                setTypeface(typeface, Typeface.BOLD)
            }
            val subtitle = TextView(this).apply {
                text = getString(descRes(info.key))
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.pc_tools_text_secondary))
            }
            val status = TextView(this).apply {
                text = getString(R.string.pc_ext_status_querying)
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.pc_tools_text_secondary))
            }
            card.addView(title)
            card.addView(subtitle)
            card.addView(status)
            card.setOnClickListener { onModeTapped(info.mode) }
            cardsContainer.addView(card)
            cardViews[info.mode] = card
            statusViews[info.mode] = status
        }
        renderCards()
    }

    private fun onModeTapped(mode: Int) {
        if (mode == selectedMode && imageCapture != null) return
        selectedMode = mode
        renderCards()
        bindSelectedMode()
    }

    private fun renderCards() {
        ExtensionModeCatalog.modes.forEach { info ->
            val card = cardViews[info.mode] ?: return@forEach
            val status = statusViews[info.mode]
            if (availabilityResolved) {
                val plan = ExtensionModeCatalog.selectorPlan(info.mode, oemAvailableModes)
                status?.setText(
                    if (plan == ExtensionModeCatalog.SelectorPlan.EXTENSION_SELECTOR) {
                        R.string.pc_ext_available
                    } else {
                        R.string.pc_ext_unavailable
                    }
                )
            }
            card.setBackgroundColor(
                if (info.mode == selectedMode) SELECTED_CARD_BG else UNSELECTED_CARD_BG
            )
        }
    }

    // ------------------------------------------------------------------
    // Binding
    // ------------------------------------------------------------------

    private fun bindSelectedMode(announceFallback: Boolean = true) {
        val provider = cameraProvider ?: return
        val info = ExtensionModeCatalog.modeInfo(selectedMode) ?: return
        try {
            provider.unbindAll()
        } catch (ignored: Exception) {
        }

        var selector: CameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
        extensionActive = false
        if (extensionsManager != null &&
            ExtensionModeCatalog.selectorPlan(selectedMode, oemAvailableModes) ==
            ExtensionModeCatalog.SelectorPlan.EXTENSION_SELECTOR
        ) {
            try {
                selector = extensionsManager!!.getExtensionEnabledCameraSelector(
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    selectedMode
                )
                extensionActive = true
            } catch (e: Exception) {
                // Availability raced against capability: degrade to the
                // baseline selector with the reason in a toast.
                selector = CameraSelector.DEFAULT_BACK_CAMERA
                Toast.makeText(
                    this,
                    getString(
                        R.string.pc_ext_bind_failed_fmt,
                        getString(titleRes(info.key)),
                        e.message ?: ""
                    ),
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else if (announceFallback && availabilityResolved && extensionsManager != null) {
            // Explicit fallback notice — the Phase 9 acceptance criterion
            // ("fallback jelas di perangkat tanpa OEM extensions").
            Toast.makeText(
                this,
                getString(R.string.pc_ext_fallback_notice_fmt, getString(titleRes(info.key))),
                Toast.LENGTH_SHORT
            ).show()
        }

        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(previewView.surfaceProvider)
        val capture = ImageCapture.Builder()
            .setJpegQuality(95)
            .build()

        try {
            provider.bindToLifecycle(this, selector, preview, capture)
            imageCapture = capture
            captureButton.isEnabled = true
        } catch (e: Exception) {
            imageCapture = null
            captureButton.isEnabled = false
            statusText.text = getString(R.string.pc_ext_no_camera)
            return
        }
        renderStatus()
    }

    private fun renderStatus() {
        if (!availabilityResolved) {
            statusText.text = getString(R.string.pc_ext_status_querying)
            return
        }
        if (extensionsManager == null) {
            statusText.text = getString(R.string.pc_ext_status_no_extensions)
            return
        }
        val info = ExtensionModeCatalog.modeInfo(selectedMode)
        val modeTitle = info?.let { getString(titleRes(it.key)) } ?: "?"
        val activeLabel = getString(
            if (extensionActive) R.string.pc_ext_active_extension
            else R.string.pc_ext_active_baseline
        )
        statusText.text = getString(
            R.string.pc_ext_status_ready_fmt,
            oemAvailableModes.size,
            ExtensionModeCatalog.modes.size,
            modeTitle,
            activeLabel
        )
    }

    // ------------------------------------------------------------------
    // Capture (MediaStore Pictures/ProjectCamera, EXT_ prefix)
    // ------------------------------------------------------------------

    private fun capture() {
        val capture = imageCapture ?: return
        captureButton.isEnabled = false
        captureButton.text = getString(R.string.pc_ext_capturing)
        val name = "EXT_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/ProjectCamera")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                    lastSavedUri = results.savedUri
                    captureButton.isEnabled = true
                    captureButton.setText(R.string.pc_ext_capture)
                    if (lastSavedUri != null) shareButton.visibility = View.VISIBLE
                    Toast.makeText(
                        this@ExtensionsStudioActivity,
                        R.string.pc_ext_saved,
                        Toast.LENGTH_SHORT
                    ).show()
                }

                override fun onError(exception: ImageCaptureException) {
                    captureButton.isEnabled = true
                    captureButton.setText(R.string.pc_ext_capture)
                    Toast.makeText(
                        this@ExtensionsStudioActivity,
                        getString(R.string.pc_ext_error_fmt, exception.message ?: ""),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }

    private fun shareResult() {
        val uri = lastSavedUri
        if (uri == null) {
            Toast.makeText(this, R.string.pc_ext_no_input, Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("result", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.pc_ext_share)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.pc_ext_no_input, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------
    // Catalog key -> resource mapping (resources stay out of the catalog
    // so it stays JVM-pure)
    // ------------------------------------------------------------------

    private fun titleRes(key: String): Int = when (key) {
        "auto" -> R.string.pc_ext_mode_auto
        "night" -> R.string.pc_ext_mode_night
        "hdr" -> R.string.pc_ext_mode_hdr
        "bokeh" -> R.string.pc_ext_mode_bokeh
        else -> R.string.pc_ext_title
    }

    private fun descRes(key: String): Int = when (key) {
        "auto" -> R.string.pc_ext_desc_auto
        "night" -> R.string.pc_ext_desc_night
        "hdr" -> R.string.pc_ext_desc_hdr
        "bokeh" -> R.string.pc_ext_desc_bokeh
        else -> R.string.pc_ext_title
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        /** Accent-tinted highlight for the selected mode card. */
        const val SELECTED_CARD_BG = 0x337C4DFF
        const val UNSELECTED_CARD_BG = 0x00000000
    }
}
