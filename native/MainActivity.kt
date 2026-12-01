package `in`.fastpos.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.getcapacitor.BridgeActivity

class MainActivity : BridgeActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Register our native plugin BEFORE Capacitor boots the WebView.
        registerPlugin(FastPosPrintPlugin::class.java)
        super.onCreate(savedInstanceState)

        // Ask for what the POS actually needs:
        //  CAMERA           -> attendance photos + the menu photo import. Without
        //                      this, two features that work fine in Chrome would
        //                      silently break inside the app -- an easy trap.
        //  POST_NOTIFICATIONS (Android 13+) -> the foreground service's status
        //                      notification. Denying it doesn't stop printing, but
        //                      Android needs to be asked.
        //  BLUETOOTH_CONNECT (Android 12+) -> talking to a paired Bluetooth
        //                      printer. Without it the paired-device list comes
        //                      back empty and the owner sees "no printers" with
        //                      no explanation.
        val want = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            want += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            want += Manifest.permission.BLUETOOTH_CONNECT
        }
        val missing = want.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 9001)
        }

        // This tablet was printing before the app closed? Carry on printing.
        PrintAgentService.resumeIfEnabled(this)
    }
}
