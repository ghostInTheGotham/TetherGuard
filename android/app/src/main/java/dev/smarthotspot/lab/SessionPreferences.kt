package dev.smarthotspot.lab

import android.content.SharedPreferences

internal data class SavedHybridPreferences(
    val minutes: Int = AutomaticConsent.DEFAULT_MINUTES,
    val silence: Int = DecisionMonitor.Timing.DEFAULT_SILENCE_SECONDS,
    val grace: Int = DecisionMonitor.Timing.DEFAULT_GRACE_SECONDS
) {
    fun valid(): Boolean =
        AutomaticConsent.supportedMinutes(minutes) &&
                DecisionMonitor.Timing.supportsSilence(silence) &&
                DecisionMonitor.Timing.supportsGrace(grace)
}

internal object HybridPreferenceStore {
    const val FILE_NAME = "tetherguard_hybrid_preferences_v1"
    private const val MINUTES = "duration_minutes"
    private const val SILENCE = "silence_seconds"
    private const val GRACE = "grace_seconds"

    private fun readInt(
        store: SharedPreferences, key: String, fallback: Int, valid: (Int) -> Boolean
    ): Int {
        // Corrupt, unsupported or wrong-type values fall back independently.
        return try {
            val value = store.getInt(key, fallback)
            if (valid(value)) value else fallback
        } catch (_: ClassCastException) {
            fallback
        }
    }

    fun load(store: SharedPreferences): SavedHybridPreferences {
        val defaults = SavedHybridPreferences()
        return SavedHybridPreferences(
            readInt(store, MINUTES, defaults.minutes) { AutomaticConsent.supportedMinutes(it) },
            readInt(store, SILENCE, defaults.silence) { DecisionMonitor.Timing.supportsSilence(it) },
            readInt(store, GRACE, defaults.grace) { DecisionMonitor.Timing.supportsGrace(it) }
        )
    }

    fun save(store: SharedPreferences, values: SavedHybridPreferences) {
        require(values.valid())
        // One editor updates all three preferences as a group.
        // apply() updates memory immediately and writes to disk asynchronously.
        store.edit()
            .putInt(MINUTES, values.minutes)
            .putInt(SILENCE, values.silence)
            .putInt(GRACE, values.grace)
            .apply()
    }
}

