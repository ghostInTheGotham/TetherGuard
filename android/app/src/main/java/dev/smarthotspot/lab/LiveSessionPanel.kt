package dev.smarthotspot.lab

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Main-thread display frame. All times come from the original elapsed-realtime run. */
internal data class LiveSessionFrame(
    val snapshot: LiveSessionSnapshot,
    val observedAt: Long,
    val durationMs: Long
) {
    fun freshNow(): Boolean = snapshot.freshAt(maxOf(observedAt, SystemClock.elapsedRealtime()))
}

@Composable
internal fun LiveSessionSummary(frame: LiveSessionFrame, recommended: Boolean) {
    val snapshot = frame.snapshot
    val now = frame.observedAt
    val phaseRemaining = snapshot.stageRemainingSeconds(now)
    Text("Session time remaining", style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(LiveSessionSnapshot.formatSeconds(snapshot.remainingSeconds(now)),
        style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
    LinearProgressIndicator(
        progress = { snapshot.fractionRemaining(now, frame.durationMs) },
        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant
    )
    if (snapshot.stage != LiveSessionSnapshot.Stage.UNAVAILABLE) {
        Text("${snapshot.activeCount} active · ${snapshot.enrolledCount}/${snapshot.devices.size} enrolled",
            style = MaterialTheme.typography.bodyMedium)
    }
    // Eligibility is not a recommendation. Show a reminder only when the existing
    // service gate has published it; reaching zero never triggers an action here.
    if (!recommended) {
        when (snapshot.stage) {
            LiveSessionSnapshot.Stage.DISCOVERING, LiveSessionSnapshot.Stage.GRACE -> {
                val label = if (snapshot.stage == LiveSessionSnapshot.Stage.DISCOVERING)
                    "Discovery" else "Grace period"
                Surface(color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(label, style = MaterialTheme.typography.labelLarge)
                        Text(if (phaseRemaining > 0) LiveSessionSnapshot.formatSeconds(phaseRemaining)
                            else "Checking…",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold)
                        Text(when {
                            snapshot.stageDeadline > snapshot.deadline ->
                                "This session will end before the countdown completes."
                            snapshot.stage == LiveSessionSnapshot.Stage.DISCOVERING ->
                                "Looking for trusted devices. Late arrivals can still join."
                            else -> "Waiting before a reminder. A verified heartbeat cancels this countdown."
                        },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            else -> Unit
        }
    }
}

@Composable
internal fun LiveParticipantCards(frame: LiveSessionFrame) {
    val snapshot = frame.snapshot
    Text("Session participants", style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold)
    // Fixed session inventory; devices never duplicate or disappear after quiet/recovery.
    snapshot.devices.forEach { device ->
        key(device.id) {
            val state = device.presence
            val label = when (state) {
                LiveSessionSnapshot.Presence.ACTIVE -> "Active"
                LiveSessionSnapshot.Presence.QUIET -> "Quiet"
                LiveSessionSnapshot.Presence.NOT_ENROLLED -> "Not enrolled"
                else -> "Unknown"
            }
            val age = snapshot.secondsSinceVerified(device)
            val detail = when {
                state == LiveSessionSnapshot.Presence.UNKNOWN -> "Current presence unavailable."
                state == LiveSessionSnapshot.Presence.NOT_ENROLLED -> "No verified heartbeat this session."
                age == 0L -> "Last verified just now."
                age > 0L -> "Last verified ${age}s ago."
                else -> "Heartbeat age unavailable."
            }
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top) {
                    LaptopSymbol()
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(device.id, style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(
                                if (state == LiveSessionSnapshot.Presence.ACTIVE)
                                    MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.outline))
                            Text(label, style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                        Text(detail, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    Text("Only devices verified during this session affect recommendations.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SessionDiagnostics(status: String) {
    var expanded by remember { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            TextButton(onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (expanded) "Hide session details" else "Show session details")
            }
            if (expanded) Text(status, modifier = Modifier.padding(bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LaptopSymbol() {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Canvas(Modifier.size(40.dp).padding(9.dp)) {
            val w = size.width
            val h = size.height
            val stroke = 1.6.dp.toPx()
            drawRoundRect(ink, Offset(w * .16f, h * .12f), Size(w * .68f, h * .58f),
                CornerRadius(stroke), style = Stroke(stroke))
            drawLine(ink, Offset(w * .06f, h * .86f), Offset(w * .94f, h * .86f), stroke, StrokeCap.Round)
            drawLine(ink, Offset(w * .16f, h * .70f), Offset(w * .06f, h * .86f), stroke, StrokeCap.Round)
            drawLine(ink, Offset(w * .84f, h * .70f), Offset(w * .94f, h * .86f), stroke, StrokeCap.Round)
        }
    }
}
