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
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import net.sourceforge.opencamera.R
import org.json.JSONArray
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * PROJECT_CAMERA Phase 2a: standalone QR / barcode scanner tool.
 *
 * Built on the modern stack added in Phase 1: CameraX 1.7 for the preview
 * + frame analysis pipeline and ZXing core 3.5 for on-device decoding.
 * This activity is intentionally self-contained so the legacy camera code
 * path (Preview/CameraController2) stays untouched.
 *
 * Entry points:
 * - launcher shortcut (res/xml/shortcuts.xml)
 * - quick settings tile (ScanCodeTileService)
 * - explicit intent with action com.hanzet22.projectcamera.action.SCAN_CODE
 */
class ScannerActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var hintText: TextView
    private lateinit var resultText: TextView
    private lateinit var historyText: TextView
    private lateinit var openButton: Button
    private lateinit var torchButton: Button

    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var analysisExecutor: ExecutorService? = null
    private var torchOn = false
    @Volatile
    private var currentResult: String? = null
    private var lastDecodeTime = 0L
    private val recentScans = mutableListOf<String>()
    private val reader = MultiFormatReader()
    private val preferences by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val analyzer = ImageAnalysis.Analyzer { image ->
        val text = tryDecode(image)
        image.close()
        if (text != null && text != currentResult) {
            onBarcodeDetected(text)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scanner)

        previewView = findViewById(R.id.preview_view)
        hintText = findViewById(R.id.scan_hint_text)
        resultText = findViewById(R.id.scan_result_text)
        historyText = findViewById(R.id.scan_history_text)
        openButton = findViewById(R.id.btn_open_url)
        torchButton = findViewById(R.id.btn_torch)

        reader.setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.EAN_8,
                    BarcodeFormat.UPC_A,
                    BarcodeFormat.UPC_E,
                    BarcodeFormat.CODE_128,
                    BarcodeFormat.CODE_39,
                    BarcodeFormat.CODE_93,
                    BarcodeFormat.ITF,
                    BarcodeFormat.CODABAR,
                    BarcodeFormat.DATA_MATRIX,
                    BarcodeFormat.AZTEC,
                    BarcodeFormat.PDF_417
                ),
                DecodeHintType.TRY_HARDER to true
            )
        )

        findViewById<Button>(R.id.btn_copy_result).setOnClickListener {
            currentResult?.let { copyToClipboard(it) }
        }
        findViewById<Button>(R.id.btn_share_result).setOnClickListener {
            currentResult?.let { shareResult(it) }
        }
        openButton.setOnClickListener {
            currentResult?.let { openResult(it) }
        }
        torchButton.setOnClickListener { toggleTorch() }
        findViewById<Button>(R.id.btn_rescan).setOnClickListener { resetResult() }

        loadHistory()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_PERMISSION
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                hintText.text = getString(R.string.pc_scanner_permission_denied)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraProvider?.unbindAll()
        analysisExecutor?.shutdown()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                bindCamera(provider)
            } catch (e: Exception) {
                Log.e(TAG, "CameraX provider unavailable", e)
                hintText.text = getString(R.string.pc_scanner_no_camera)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera(provider: ProcessCameraProvider) {
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }
        analysisExecutor?.shutdown()
        val executor = Executors.newSingleThreadExecutor()
        analysisExecutor = executor
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(executor, analyzer) }
        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
            )
            camera?.cameraControl?.enableTorch(torchOn)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to bind camera use cases", e)
            hintText.text = getString(R.string.pc_scanner_no_camera)
        }
    }

    private fun toggleTorch() {
        torchOn = !torchOn
        camera?.cameraControl?.enableTorch(torchOn)
        torchButton.setText(
            if (torchOn) R.string.pc_scanner_torch_off else R.string.pc_scanner_torch_on
        )
    }

    private fun tryDecode(image: ImageProxy): String? {
        val now = System.currentTimeMillis()
        if (now - lastDecodeTime < DECODE_INTERVAL_MS) {
            return null
        }
        lastDecodeTime = now
        val data = yuv420ToLuminance(image) ?: return null
        val width = image.width
        val height = image.height
        val rotation = image.imageInfo.rotationDegrees
        var result = decode(data, width, height)
        if (result == null && (rotation == 90 || rotation == 270)) {
            // CameraX delivers sensor-oriented frames; give 1D barcodes a
            // second chance with the luminance plane rotated upright.
            val rotated = rotate90(data, width, height, clockwise = rotation == 90)
            result = decode(rotated.first, rotated.second, width)
        }
        return result?.text
    }

    private fun decode(data: ByteArray, width: Int, height: Int): Result? {
        return try {
            val source = PlanarYUVLuminanceSource(
                data, width, height, 0, 0, width, height, false
            )
            reader.decode(BinaryBitmap(HybridBinarizer(source)))
        } catch (e: NotFoundException) {
            null
        } catch (e: Exception) {
            null
        }
    }

    /** Extracts the Y (luminance) plane of a YUV_420_888 frame. */
    private fun yuv420ToLuminance(image: ImageProxy): ByteArray? {
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val width = image.width
            val height = image.height
            val out = ByteArray(width * height)
            if (pixelStride == 1 && rowStride == width) {
                buffer.get(out)
            } else if (pixelStride == 1) {
                var outIndex = 0
                for (row in 0 until height) {
                    buffer.position(row * rowStride)
                    buffer.get(out, outIndex, width)
                    outIndex += width
                }
            } else {
                var outIndex = 0
                for (row in 0 until height) {
                    for (col in 0 until width) {
                        out[outIndex++] = buffer.get(row * rowStride + col * pixelStride)
                    }
                }
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    /** Rotates the luminance plane 90 degrees; returns (data, new width). */
    private fun rotate90(
        data: ByteArray,
        width: Int,
        height: Int,
        clockwise: Boolean
    ): Pair<ByteArray, Int> {
        val newWidth = height
        val out = ByteArray(data.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = data[y * width + x]
                val nx: Int
                val ny: Int
                if (clockwise) {
                    nx = height - 1 - y
                    ny = x
                } else {
                    nx = y
                    ny = width - 1 - x
                }
                out[ny * newWidth + nx] = value
            }
        }
        return out to newWidth
    }

    private fun onBarcodeDetected(text: String) {
        runOnUiThread {
            if (text == currentResult) return@runOnUiThread
            currentResult = text
            resultText.text = text
            hintText.visibility = View.GONE
            openButton.visibility =
                if (text.startsWith("http://") || text.startsWith("https://"))
                    View.VISIBLE
                else
                    View.GONE
            addToHistory(text)
            vibrate()
        }
    }

    private fun resetResult() {
        currentResult = null
        resultText.text = ""
        hintText.visibility = View.VISIBLE
        openButton.visibility = View.GONE
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText(getString(R.string.pc_scanner_title), text)
        )
        Toast.makeText(this, R.string.pc_scanner_copied, Toast.LENGTH_SHORT).show()
    }

    private fun shareResult(text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, getString(R.string.pc_scanner_share)))
    }

    private fun openResult(text: String) {
        if (!text.startsWith("http://") && !text.startsWith("https://")) {
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.pc_scanner_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadHistory() {
        recentScans.clear()
        try {
            val json = preferences.getString(KEY_HISTORY, null)
            if (json != null) {
                val array = JSONArray(json)
                for (i in 0 until array.length()) {
                    recentScans.add(array.getString(i))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Corrupt scan history ignored", e)
        }
        renderHistory()
    }

    private fun addToHistory(text: String) {
        recentScans.removeAll { it == text }
        recentScans.add(0, text)
        while (recentScans.size > HISTORY_LIMIT) {
            recentScans.removeAt(recentScans.size - 1)
        }
        try {
            val array = JSONArray()
            recentScans.forEach { array.put(it) }
            preferences.edit().putString(KEY_HISTORY, array.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist scan history", e)
        }
        renderHistory()
    }

    private fun renderHistory() {
        if (recentScans.isEmpty()) {
            historyText.visibility = View.GONE
            historyText.text = ""
        } else {
            historyText.visibility = View.VISIBLE
            historyText.text = getString(R.string.pc_scanner_history_caption) + "\n" +
                recentScans.map { "\u2022 $it" }.joinToString("\n")
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator
        } else {
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    companion object {
        private const val TAG = "ScannerActivity"
        private const val REQUEST_CAMERA_PERMISSION = 4001
        private const val DECODE_INTERVAL_MS = 200L
        private const val PREFS_NAME = "pc_tools_prefs"
        private const val KEY_HISTORY = "pc_scanner_history"
        private const val HISTORY_LIMIT = 5
    }
}
