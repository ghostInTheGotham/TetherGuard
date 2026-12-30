package dev.smarthotspot.lab

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Stage 19.3: compact presentation of typed receiver state. No service calls,
 * Settings intents, keystore access, or interpretation of heartbeat text.
 * The monitored actions still execute through MainActivity's existing guards.
 */
@Composable
internal fun MonochromeDashboard(
    hotspotStatus: String,
    phase: String,
    idle: Boolean,
    serviceStatus: String,
    liveSession: LiveSessionFrame?,
    recommended: Boolean,
    previewOnly: Boolean,
    primary: TrustedKeyState,
    ready: Boolean,
    previewReady: Boolean,
    saved: SavedHybridPreferences,
    onStart: () -> Unit,
    onPreview: () -> Unit,
    onStop: () -> Unit,
    onReview: () -> Unit,
    onEditTiming: () -> Unit,
    onSetup: () -> Unit
) {
    val on = hotspotStatus == "Wi-Fi tethering active"
    val off = hotspotStatus == "Wi-Fi tethering inactive"
    val checking = hotspotStatus == "Waiting for hotspot status…"
    val frame = liveSession?.takeIf { !idle && phase == "RUNNING" && it.freshNow() }
    val stage = frame?.snapshot?.stage
    val paired = primary == TrustedKeyState.PAIRED
    val normalEnabled = idle && on && ready && paired
    val previewEnabled = idle && on && previewReady && paired
    val heading = when {
        !idle && phase == "STOPPING" -> "Stopping monitoring"
        !idle && phase == "STARTING" -> "Starting monitoring"
        !idle && recommended && previewOnly -> "Preview recommendation"
        !idle && recommended -> "Review your connection"
        !idle && stage == LiveSessionSnapshot.Stage.WAITING -> "Waiting for a device"
        !idle && stage == LiveSessionSnapshot.Stage.DISCOVERING -> "Discovering devices"
        !idle && stage == LiveSessionSnapshot.Stage.GRACE -> "Trusted devices quiet"
        !idle && stage == LiveSessionSnapshot.Stage.ELIGIBLE -> "Checking recommendation"
        !idle && (frame == null || stage == LiveSessionSnapshot.Stage.UNAVAILABLE) -> "Checking session"
        !idle -> "Monitoring active"
        off -> "Hotspot is off"
        checking -> "Checking hotspot"
        !on -> "Hotspot status unavailable"
        normalEnabled -> "Ready to monitor"
        else -> "Complete setup"
    }
    val supporting = when {
        !idle && phase == "STOPPING" -> "Ending the session safely."
        !idle && phase == "STARTING" -> "Preparing to monitor your trusted devices."
        !idle && recommended && previewOnly -> "Simulation only. No hotspot action."
        !idle && recommended -> "Check whether anyone still needs the hotspot."
        !idle && previewOnly -> "Safe Preview is running. No hotspot action."
        !idle && stage == LiveSessionSnapshot.Stage.WAITING -> "Start your Windows companion. No recommendation until a trusted device verifies."
        !idle && stage == LiveSessionSnapshot.Stage.ELIGIBLE -> "Checking current evidence before showing a reminder."
        !idle && (frame == null || stage == LiveSessionSnapshot.Stage.UNAVAILABLE) -> "Waiting for fresh session evidence."
        !idle && stage == LiveSessionSnapshot.Stage.GRACE -> "All enrolled trusted devices are quiet."
        !idle -> "Watching your trusted devices."
        off -> "Turn on your hotspot in Android Settings."
        checking -> "Waiting for Android to report your hotspot status."
        !on -> "Monitoring is unavailable until your hotspot can be verified."
        normalEnabled -> "Get a reminder when your trusted devices are quiet."
        !paired && !ready -> "Pair your laptop and allow notifications."
        !paired -> "Pair your primary laptop to continue."
        else -> "Allow notifications to receive reminders."
    }
    val hotspotLabel = when {
        on -> "Hotspot on"
        off -> "Hotspot off"
        checking -> "Checking hotspot"
        else -> "Hotspot unverified"
    }
    val serviceLabel = when (phase) {
        "IDLE" -> "Idle"
        "STARTING" -> "Starting"
        "RUNNING" -> "Running"
        "STOPPING" -> "Stopping"
        else -> phase
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painter = painterResource(R.drawable.ic_tetherguard_mark),
                contentDescription = null, modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurface)
            Text("TetherGuard", style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold)
        }

        // Surface follows the theme. Dark mode stays charcoal, rather than using
        // inverseSurface (which is bright white in the dark scheme).
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape)
                        .background(if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline))
                    Text(hotspotLabel, style = MaterialTheme.typography.labelLarge)
                }
                Text(heading, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold)
                Text(supporting, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!on && !off && !checking) {
                    Text(hotspotStatus, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(if (!idle && previewOnly) "$serviceLabel · Safe Preview"
                    else "$serviceLabel · Manual shutdown only",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (frame != null) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    LiveSessionSummary(frame, recommended)
                }
            }
        }

        if (idle) {
            Button(onClick = onStart, enabled = normalEnabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                shape = RoundedCornerShape(12.dp)) { Text("Start monitoring") }
            OutlinedButton(onClick = onPreview, enabled = previewEnabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp)) { Text("Run safe preview") }
            Text("Preview: 5 min · 10s silence · 20s grace. No shutdown or Settings navigation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (!paired || !ready) {
                OutlinedCard(Modifier.fillMaxWidth(),
                    colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Setup checklist", style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                        ReadinessLine("Primary laptop", when (primary) {
                            TrustedKeyState.PAIRED -> "Paired"
                            TrustedKeyState.NOT_PAIRED -> "Not paired"
                            TrustedKeyState.CHECKING -> "Checking"
                            TrustedKeyState.UNAVAILABLE -> "Key unavailable"
                        }, paired)
                        ReadinessLine("Notifications", when {
                            ready -> "Ready"
                            previewReady -> "Preview only"
                            else -> "Not ready"
                        }, ready)
                        TextButton(onClick = onSetup,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("Setup & permissions")
                        }
                    }
                }
            } else {
                // No large readiness panel once setup is complete. Pairing is
                // explicitly not claimed to be live presence.
                Text("Laptop paired · Notifications ready",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            CompactTimingSettings(saved, onEditTiming)
            // Never hide a prior expiry, failure, stop reason or verified OFF.
            // Only the redundant initial idle prose is omitted.
            if (serviceStatus != "No active monitoring session.") {
                OutlinedCard(Modifier.fillMaxWidth(),
                    colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Last session", style = MaterialTheme.typography.titleMedium)
                        Text(serviceStatus, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        } else {
            if (recommended && !previewOnly) {
                Text("Opening network settings does not turn off the hotspot. Switch it off yourself only if appropriate.",
                    style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onReview, enabled = phase == "RUNNING" && on,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                    Text("Open network settings")
                }
            }
            Button(onClick = onStop, enabled = phase != "STOPPING",
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                shape = RoundedCornerShape(12.dp)) {
                Text("Stop monitoring")
            }
            Text("Stop monitoring before changing devices or settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (frame != null && frame.snapshot.stage != LiveSessionSnapshot.Stage.UNAVAILABLE) {
                LiveParticipantCards(frame)
            } else {
                Text(if (phase == "STOPPING") serviceStatus
                    else "Participant status unavailable until fresh evidence arrives.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            // Keep the existing diagnostic evidence accessible, rather than parsing it.
            SessionDiagnostics(serviceStatus)
        }
        DashboardLimitations()
        Text(BuildConfig.VERSION_NAME, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ReadinessLine(label: String, value: String, verified: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape)
            .background(if (verified) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline))
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun CompactTimingSettings(saved: SavedHybridPreferences, onEditTiming: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Session timing", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = onEditTiming, modifier = Modifier.heightIn(min = 48.dp)) { Text("Edit") }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                if (maxWidth >= 280.dp && LocalDensity.current.fontScale <= 1.25f) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimingValue(if (saved.minutes >= 60 && saved.minutes % 60 == 0) "${saved.minutes / 60} h" else "${saved.minutes} min",
                            "Duration", Modifier.weight(1f))
                        TimingValue("${saved.silence}s", "Silence", Modifier.weight(1f))
                        TimingValue("${saved.grace}s", "Grace", Modifier.weight(1f))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        TimingValue(AutomaticConsent.durationLabel(saved.minutes), "Duration")
                        TimingValue("${saved.silence} seconds", "Silence")
                        TimingValue("${saved.grace} seconds", "Grace")
                    }
                }
            }
        }
    }
}

@Composable
private fun TimingValue(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun DashboardLimitations() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Protection limitations", style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface)
            Text("TetherGuard recommends shutdown only. Turning off your hotspot disconnects every client.",
                style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (expanded) "Show less" else "Learn more")
            }
            if (expanded) {
                Text("You must switch off the hotspot yourself, even while unlocked. No Accessibility access is needed. When locked, a notification may show a current recommendation. Only trusted devices verified in this session affect the recommendation; a late verified device can join. Android 16+ required. Hotspot status depends on your phone's system APIs.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
