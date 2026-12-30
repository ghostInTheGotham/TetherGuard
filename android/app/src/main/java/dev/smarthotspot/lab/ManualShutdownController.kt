package dev.smarthotspot.lab

import android.app.KeyguardManager
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle

/**
 * Consumer action boundary. Never changes tethering, launches Settings from a service,
 * uses screen automation, or grants authority. Only a visible user's explicit tap
 * with a still-current recommendation may open ordinary wireless Settings.
 */
internal object ManualShutdownController {
    fun openSettings(activity: ComponentActivity): Boolean {
        val visible = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val lock = activity.getSystemService(KeyguardManager::class.java)
        val unlocked = activity.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            lock != null && !lock.isKeyguardLocked && !lock.isDeviceLocked
        // The service rechecks live hotspot, notification, session and receiver evidence.
        val current = BackgroundPresenceService.currentRecommendation(activity)
        if (!ConsumerRecommendationPolicy.mayOpenSettings(
                BackgroundPresenceService.phase == "RUNNING",
                BackgroundPresenceService.previewOnly, current,
                visible, unlocked)) return false
        return runCatching {
            activity.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            true
        }.getOrDefault(false)
    }
}
