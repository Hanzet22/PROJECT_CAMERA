package net.sourceforge.opencamera.tools

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/**
 * PROJECT_CAMERA Phase 2a: quick settings tile that launches the QR / barcode
 * scanner. The tile is a pure launcher (no on/off state), so onClick simply
 * opens tools.ScannerActivity.
 */
class ScanCodeTileService : TileService() {

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ScannerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14+ requires the PendingIntent overload.
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val REQUEST_CODE = 1001
    }
}
