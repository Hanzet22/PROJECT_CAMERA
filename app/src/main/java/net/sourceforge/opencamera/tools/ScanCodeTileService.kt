package net.sourceforge.opencamera.tools

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.util.Log

/**
 * PROJECT_CAMERA Phase 2a: quick settings tile that launches the QR /
 * barcode scanner directly, no camera-app round trip.
 *
 * Registered in AndroidManifest.xml with the BIND_QUICK_SETTINGS_TILE
 * permission, following the same pattern as the legacy MyTileService
 * family (net.sourceforge.opencamera.MyTileService etc.).
 */
class ScanCodeTileService : TileService() {

    override fun onClick() {
        super.onClick()
        Log.d(TAG, "Launch scanner from quick settings tile")
        val intent = Intent(this, ScannerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // API 34+: collapse the tile with a PendingIntent; the Intent
            // overload of startActivityAndCollapse is deprecated.
            val pendingIntent = PendingIntent.getActivity(
                this, REQUEST_CODE, intent, PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val TAG = "ScanCodeTileService"
        private const val REQUEST_CODE = 4002
    }
}
