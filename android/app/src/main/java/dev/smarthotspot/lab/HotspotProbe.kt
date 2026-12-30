package dev.smarthotspot.lab

import android.content.Context
import android.net.TetheringInterface
import android.net.TetheringManager
import android.util.Log
import androidx.annotation.RequiresApi

@RequiresApi(36)
fun startHotspotProbe(
    context: Context,
    onStatus: (String) -> Unit
): () -> Unit {

    val manager = context.getSystemService(
        TetheringManager::class.java
    ) ?: run {
        onStatus("Tethering service unavailable")
        return {}
    }

    var active = true

    val callback =
        object : TetheringManager.TetheringEventCallback {

            override fun onTetheredInterfacesChanged(
                interfaces: MutableSet<TetheringInterface>
            ) {
                if (!active) return

                val wifiActive = interfaces.any {
                    it.type == TetheringManager.TETHERING_WIFI
                }

                val status = if (wifiActive) {
                    "Wi-Fi tethering active"
                } else {
                    "Wi-Fi tethering inactive"
                }

                Log.d("TetherGuard", status)
                onStatus(status)
            }
        }

    try {
        manager.registerTetheringEventCallback(
            context.mainExecutor,
            callback
        )
    } catch (e: RuntimeException) {
        active = false
        onStatus("Probe unavailable: ${e.javaClass.simpleName}")
        return {}
    }

    return {
        active = false

        try {
            manager.unregisterTetheringEventCallback(callback)
        } catch (e: RuntimeException) {
            Log.w("TetherGuard", "Unable to unregister", e)
        }
    }
}
