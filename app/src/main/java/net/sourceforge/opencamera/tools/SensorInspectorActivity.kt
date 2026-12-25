package net.sourceforge.opencamera.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Typeface
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.util.Size
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import net.sourceforge.opencamera.R
import java.util.Locale

/**
 * PROJECT_CAMERA Phase 2b: camera sensor inspector.
 *
 * A zero-permission Camera2 diagnostics screen: it only *queries*
 * CameraManager characteristics (no camera is opened, so the CAMERA
 * permission is not required), and renders one card per camera with the
 * hardware details a camera nerd actually wants to see: hardware level,
 * sensor geometry, lens data, supported capabilities, zoom range and
 * logical/physical multi-camera layout.
 *
 * Self-contained Kotlin + Camera2, same dark Material 3 look as the
 * scanner (Theme.ProjectCamera.Tools). The legacy camera code path is
 * untouched.
 *
 * Entry points:
 * - launcher shortcut (res/xml/shortcuts.xml)
 * - explicit intent with action
 *   com.hanzet22.projectcamera.action.SENSOR_INSPECTOR
 */
class SensorInspectorActivity : AppCompatActivity() {

    private val report = StringBuilder()
    private lateinit var container: LinearLayout
    private lateinit var summaryText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sensor_inspector)

        container = findViewById(R.id.camera_container)
        summaryText = findViewById(R.id.inspector_summary)

        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = try {
            manager.cameraIdList
        } catch (e: Exception) {
            Log.w(TAG, "cameraIdList unavailable", e)
            emptyArray<String>()
        }

        summaryText.text = getString(R.string.pc_inspector_summary, ids.size)

        if (ids.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.pc_inspector_no_cameras)
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.pc_tools_text_secondary))
            }
            container.addView(wrapInCard(empty))
            report.appendLine(getString(R.string.pc_inspector_no_cameras))
        }
        for (id in ids) {
            addCameraCard(manager, id)
        }

        findViewById<Button>(R.id.btn_copy_report).setOnClickListener { copyReport() }
    }

    private fun addCameraCard(manager: CameraManager, id: String) {
        val characteristics = try {
            manager.getCameraCharacteristics(id)
        } catch (e: Exception) {
            Log.w(TAG, "characteristics unavailable for camera $id", e)
            return
        }

        val facing = facingLabel(characteristics.get(CameraCharacteristics.LENS_FACING))
        val level = levelLabel(
            characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
        )
        val title = "Camera $id - $facing ($level)"
        report.appendLine(title)

        val details = StringBuilder()

        characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION)?.let {
            details.appendLine("Sensor orientation: $it deg")
        }

        val pixels: Size? = characteristics.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        if (pixels != null) {
            val mp = pixels.width.toDouble() * pixels.height / 1_000_000.0
            details.appendLine(
                "Pixel array: ${pixels.width} x ${pixels.height} px " +
                    String.format(Locale.US, "(%.1f MP)", mp)
            )
        }

        val physical: SizeF? = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        physical?.let {
            details.appendLine(
                String.format(Locale.US, "Sensor size: %.2f x %.2f mm", it.width, it.height)
            )
        }

        val maxJpeg: Size? = characteristics
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)
            ?.maxByOrNull { it.width * it.height }
        maxJpeg?.let {
            details.appendLine("Max JPEG output: ${it.width} x ${it.height}")
        }

        val focalLengths: FloatArray? =
            characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        if (focalLengths != null && focalLengths.isNotEmpty()) {
            details.appendLine(
                "Focal lengths: " + focalLengths.joinToString(", ") {
                    String.format(Locale.US, "%.1f mm", it)
                }
            )
        }

        val apertures: FloatArray? =
            characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
        if (apertures != null && apertures.isNotEmpty()) {
            details.appendLine(
                "Apertures: " + apertures.joinToString(", ") {
                    String.format(Locale.US, "f/%.1f", it)
                }
            )
        }

        val minFocus: Float? =
            characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
        minFocus?.let {
            details.appendLine(
                String.format(Locale.US, "Min focus distance: %.2f diopters", it)
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val zoom = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zoom != null) {
                details.appendLine(
                    String.format(
                        Locale.US, "Zoom ratio range: %.2fx - %.2fx", zoom.lower, zoom.upper
                    )
                )
            }
        }

        val aeRange = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        if (aeRange != null) {
            val step = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            details.appendLine("AE compensation range: ${aeRange.lower} .. ${aeRange.upper} (step $step)")
        }

        details.appendLine(
            "Sync max latency: " +
                latencyLabel(characteristics.get(CameraCharacteristics.SYNC_MAX_LATENCY))
        )

        val capabilities: IntArray? =
            characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        if (capabilities != null && capabilities.isNotEmpty()) {
            details.appendLine(
                "Capabilities: " + capabilities.joinToString(", ") { capabilityName(it) }
            )
        }

        // getPhysicalCameraIds() (API 29+) returns the physical sub-cameras of a
        // logical multi-camera. The LOGICAL_MULTI_CAMERA_PHYSICAL_IDS metadata key
        // is byte[]-typed and would crash with a ClassCastException if read as a
        // Set<String>, so the typed getter is used instead.
        val physicalIds = characteristics.physicalCameraIds
        if (physicalIds.isNotEmpty()) {
            details.appendLine("Physical cameras: " + physicalIds.sorted().joinToString(", "))
        }

        val detailsText = details.toString().trimEnd()
        report.appendLine(detailsText)
        report.appendLine()

        val titleView = TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.pc_tools_text_primary))
        }
        val bodyView = TextView(this).apply {
            text = detailsText
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(context, R.color.pc_tools_text_secondary))
        }
        container.addView(wrapInCard(titleView, bodyView))
    }

    private fun copyReport() {
        if (report.isEmpty()) {
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText(getString(R.string.pc_inspector_title), report.toString())
        )
        Toast.makeText(this, R.string.pc_inspector_copied, Toast.LENGTH_SHORT).show()
    }

    private fun wrapInCard(vararg children: View): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(ContextCompat.getColor(context, R.color.pc_tools_surface))
        }
        children.forEach { card.addView(it) }
        card.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, dp(10))
        }
        return card
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun facingLabel(facing: Int?): String = when (facing) {
        CameraMetadata.LENS_FACING_BACK -> "BACK"
        CameraMetadata.LENS_FACING_FRONT -> "FRONT"
        CameraMetadata.LENS_FACING_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN"
    }

    private fun levelLabel(level: Int?): String = when (level) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> "UNKNOWN"
    }

    private fun capabilityName(capability: Int): String = when (capability) {
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE -> "BACKWARD_COMPATIBLE"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> "MANUAL_SENSOR"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING -> "MANUAL_POST_PROCESSING"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW -> "RAW"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> "BURST_CAPTURE"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS -> "READ_SENSOR_SETTINGS"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA -> "LOGICAL_MULTI_CAMERA"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING -> "MOTION_TRACKING"
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO -> "HIGH_SPEED_VIDEO"
        else -> "CAP_$capability"
    }

    private fun latencyLabel(latency: Int?): String = when (latency) {
        CameraMetadata.SYNC_MAX_LATENCY_PER_FRAME_CONTROL -> "PER_FRAME_CONTROL"
        // Value 3: 3-frame batching, the default for LIMITED devices. Referenced
        // numerically because the SDK constant name varies across API levels.
        3 -> "PER_3_FRAMES"
        CameraMetadata.SYNC_MAX_LATENCY_UNKNOWN -> "UNKNOWN"
        null -> "UNKNOWN"
        else -> latency.toString()
    }

    companion object {
        private const val TAG = "SensorInspector"
    }
}
