package dev.h82.evenrealities.example

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Only the active in-process app session is eligible; broadcasts do not launch one. */
internal object LocalBridgeRegistry {
    @Volatile var active: LocalBleBridge? = null
}

/** The manifest requires the privileged DUMP permission, held by the adb shell. */
class LocalBridgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val bridge = LocalBridgeRegistry.active ?: return
        when (intent.action) {
            "dev.h82.evenrealities.example.DEBUG_BLE_BRIDGE_START" -> {
                val port = intent.getIntExtra("port", 8765)
                if (port in 1..65535) bridge.start(port)
            }
            "dev.h82.evenrealities.example.DEBUG_BLE_BRIDGE_STOP" -> bridge.stop()
        }
    }
}
