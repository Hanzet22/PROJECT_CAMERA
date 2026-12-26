package net.sourceforge.opencamera.tools

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import net.sourceforge.opencamera.R
import org.json.JSONArray
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * PROJECT_CAMERA Phase 2a: standalone QR / barcode scanner screen.
 *
 * CameraX Preview + ImageAnalysis feed a ZXing MultiFormatReader running on
 * a dedicated single-thread executor. Frames are tried in both the upright
 * (rotated) orientation and the native sensor orientation, so portrait and
 * landscape codes are both detected without depending on the preview buffer
 * transform.
 *
 * Entry points: launcher shortcut, quick settings tile
 * (tools.ScanCodeTileService), or the intent action
 * com.hanzet22.projectcamera.action.SCAN_CODE.
 */
class ScannerActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var hintText: TextView
    private lateinit var resultText: TextView
    private lateinit var historyText: TextView
    private var torchButton: View? = null
    private var copyButton: View? = null
    private var openButton: View? = null
    private var shareButton: View? = null
    private var rescanButton: View? = null

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var torchOn = false
    private var scanning = false
    private var lastResult: String? = null

    private val reader = MultiFormatReader()
    private lateinit var analyzerExecutor: ExecutorService

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCamera()
        } else {
            hintText.text = getString(R.string.pc_scanner_permission_denied)
            torchButton?.isEnabled = false
            rescanButton?.isEnabled = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scanner)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title = getString(R.string.pc_scanner_title)

        previewView = findViewById(R.id.preview_view)
        hintText = findViewById(R.id.scan_hint_text)
        resultText = findViewById(R.id.scan_result_text)
        historyText = findViewById(R.id.scan_history_text)
        torchButton = findViewById(R.id.btn_torch)
        copyButton = findViewById(R.id.btn_copy_result)
        openButton = findViewById(R.id.btn_open_url)
        shareButton = findViewById(R.id.btn_share_result)
        rescanButton = findViewById(R.id.btn_rescan)

        analyzerExecutor = Executors.newSingleThreadExecutor()
        reader.setHints(hints())

        torchButton?.setOnClickListener { toggleTorch() }
        copyButton?.setOnClickListener { copyResult() }
        openButton?.setOnClickListener { openResult() }
        shareButton?.setOnClickListener { shareResult() }
        rescanButton?.setOnClickListener { startScanning() }

        showHistory()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scanning = false
        try {
            cameraProvider?.unbindAll()
        } catch (ignored: Exception) {
        }
        analyzerExecutor.shutdown()
    }

    // ------------------------------------------------------------------
    // CameraX plumbing
    // ------------------------------------------------------------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                startScanning()
            } catch (e: Exception) {
                hintText.text = getString(R.string.pc_scanner_no_camera)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startScanning() {
        val provider = cameraProvider ?: return
        try {
            provider.unbindAll()
        } catch (ignored: Exception) {
        }

        scanning = true
        lastResult = null
        torchOn = false
        hintText.text = getString(R.string.pc_scanner_hint)
        hintText.visibility = View.VISIBLE
        resultText.text = ""
        copyButton?.visibility = View.INVISIBLE
        openButton?.visibility = View.GONE
        shareButton?.visibility = View.INVISIBLE
        rescanButton?.visibility = View.INVISIBLE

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
            camera = provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis
            )
            torchButton?.isEnabled = camera?.cameraInfo?.hasFlashUnit() == true
            updateTorchLabel()
        } catch (e: Exception) {
            scanning = false
            hintText.text = getString(R.string.pc_scanner_no_camera)
        }
    }

    private fun processFrame(image: ImageProxy) {
        if (!scanning) {
            image.close()
            return
        }
        val rotationDegrees = image.imageInfo.rotationDegrees
        val luma = extractLuminance(image)
        val width = image.width
        val height = image.height
        image.close()

        val text = decode(luma, width, height, rotationDegrees)
        if (text != null) {
            scanning = false
            runOnUiThread { showResult(text) }
        }
    }

    private fun decode(data: ByteArray, width: Int, height: Int, rotationDegrees: Int): String? {
        // Try the upright orientation first for 90/270 degree sensor rotation
        // (portrait scanning), then fall back to the raw sensor orientation.
        val rotated = rotate90(data, width, height)
        val attempts = if (rotationDegrees == 90 || rotationDegrees == 270) {
            listOf(rotated, Triple(data, width, height))
        } else {
            listOf(Triple(data, width, height), rotated)
        }
        for ((bytes, w, h) in attempts) {
            val source = PlanarYUVLuminanceSource(bytes, w, h, 0, 0, w, h, false)
            try {
                // decodeWithState keeps the hints set in onCreate; decode()
                // would call setHints(null) and silently drop TRY_HARDER and
                // POSSIBLE_FORMATS after the first frame.
                return reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            } catch (e: NotFoundException) {
                // not found in this orientation, try the next one
            } catch (e: Exception) {
                // malformed frame, try the next orientation
            }
        }
        return null
    }

    /** Extracts the packed Y (luminance) plane out of a YUV_420_888 frame. */
    private fun extractLuminance(image: ImageProxy): ByteArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val result = ByteArray(width * height)
        if (pixelStride == 1) {
            var offset = 0
            for (row in 0 until height) {
                buffer.position(row * rowStride)
                buffer.get(result, offset, width)
                offset += width
            }
        } else {
            var offset = 0
            for (row in 0 until height) {
                buffer.position(row * rowStride)
                for (col in 0 until width) {
                    result[offset++] = buffer.get()
                    buffer.position(buffer.position() + pixelStride - 1)
                }
            }
        }
        return result
    }

    /** Rotates a packed luminance buffer 90 degrees clockwise. */
    private fun rotate90(data: ByteArray, width: Int, height: Int): Triple<ByteArray, Int, Int> {
        val out = ByteArray(data.size)
        for (y in 0 until height) {
            val rowStart = y * width
            for (x in 0 until width) {
                out[x * height + (height - 1 - y)] = data[rowStart + x]
            }
        }
        return Triple(out, height, width)
    }

    private fun hints(): Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to SUPPORTED_FORMATS
    )

    // ------------------------------------------------------------------
    // Result UI
    // ------------------------------------------------------------------

    private fun showResult(text: String) {
        lastResult = text
        buzz()
        hintText.visibility = View.GONE
        resultText.text = text
        copyButton?.visibility = View.VISIBLE
        shareButton?.visibility = View.VISIBLE
        rescanButton?.visibility = View.VISIBLE
        val isUrl = text.startsWith("http://") || text.startsWith("https://")
        openButton?.visibility = if (isUrl) View.VISIBLE else View.GONE
        saveHistory(text)
        showHistory()
    }

    private fun copyResult() {
        val text = lastResult ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Project Camera", text))
        Toast.makeText(this, R.string.pc_scanner_copied, Toast.LENGTH_SHORT).show()
    }

    private fun openResult() {
        val text = lastResult ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.pc_scanner_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareResult() {
        val text = lastResult ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.pc_scanner_share)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.pc_scanner_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------
    // Torch
    // ------------------------------------------------------------------

    private fun toggleTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) return
        torchOn = !torchOn
        cam.cameraControl.enableTorch(torchOn)
        updateTorchLabel()
    }

    private fun updateTorchLabel() {
        val button = torchButton ?: return
        val res = if (torchOn) R.string.pc_scanner_torch_off else R.string.pc_scanner_torch_on
        if (button is TextView) {
            button.setText(res)
        } else {
            button.contentDescription = getString(res)
        }
    }

    // ------------------------------------------------------------------
    // Haptics (android.permission.VIBRATE is declared in the manifest)
    // ------------------------------------------------------------------

    private fun buzz() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    // ------------------------------------------------------------------
    // Scan history (most recent first, persisted in SharedPreferences)
    // ------------------------------------------------------------------

    private fun loadHistory(): MutableList<String> {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_HISTORY, null) ?: return mutableListOf()
        return try {
            val array = JSONArray(raw)
            val list = mutableListOf<String>()
            for (i in 0 until array.length()) {
                val value = array.optString(i)
                if (value.isNotEmpty()) {
                    list.add(value)
                }
            }
            list
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun saveHistory(entry: String) {
        val history = loadHistory()
        history.remove(entry)
        history.add(0, entry)
        val trimmed = history.take(HISTORY_LIMIT)
        val array = JSONArray()
        trimmed.forEach { array.put(it) }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, array.toString())
            .apply()
    }

    private fun showHistory() {
        val history = loadHistory()
        if (history.isEmpty()) {
            historyText.text = ""
            historyText.visibility = View.GONE
            return
        }
        val builder = StringBuilder(getString(R.string.pc_scanner_history_caption))
        builder.append('\n')
        history.forEachIndexed { _, entry ->
            builder.append("- ").append(entry).append('\n')
        }
        historyText.text = builder.toString().trimEnd()
        historyText.visibility = View.VISIBLE
    }

    companion object {
        private const val PREFS_NAME = "pc_tools_prefs"
        private const val KEY_HISTORY = "pc_scan_history"
        private const val HISTORY_LIMIT = 5

        private val SUPPORTED_FORMATS = listOf(
            BarcodeFormat.QR_CODE,
            BarcodeFormat.DATA_MATRIX,
            BarcodeFormat.AZTEC,
            BarcodeFormat.PDF_417,
            BarcodeFormat.EAN_13,
            BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A,
            BarcodeFormat.UPC_E,
            BarcodeFormat.CODE_128,
            BarcodeFormat.CODE_39,
            BarcodeFormat.CODE_93,
            BarcodeFormat.CODABAR,
            BarcodeFormat.ITF
        )
    }
}
