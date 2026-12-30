package dev.smarthotspot.lab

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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Presentation-only controls. Callers retain all permission and key-operation guards. */
@Composable
internal fun TrustedDeviceCard(
    id: String,
    role: String,
    status: String,
    detail: String,
    ready: Boolean,
    primaryAction: (() -> Unit)? = null,
    primaryActionLabel: String = "Pair device",
    actionEnabled: Boolean = false,
    onRemove: (() -> Unit)? = null
) {
    var menuOpen by remember(id) { mutableStateOf(false) }
    LaunchedEffect(actionEnabled) {
        if (!actionEnabled) menuOpen = false
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DeviceLaptopSymbol()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(id, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold)
                    Text(role, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (onRemove != null) {
                    Box {
                        IconButton(onClick = { if (actionEnabled) menuOpen = true },
                            enabled = actionEnabled,
                            modifier = Modifier.semantics { contentDescription = "Manage $id" }) {
                            val ink = if (actionEnabled) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.outline
                            Canvas(Modifier.size(24.dp)) {
                                listOf(.26f, .5f, .74f).forEach {
                                    drawCircle(ink, 1.7.dp.toPx(), Offset(size.width * .5f, size.height * it))
                                }
                            }
                        }
                        DropdownMenu(expanded = menuOpen && actionEnabled,
                            onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("Remove device") },
                                enabled = actionEnabled,
                                onClick = {
                                    menuOpen = false
                                    // This callback must still validate current inventory and lock state.
                                    if (actionEnabled) onRemove.invoke()
                                })
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusDot(ready)
                Text(status, style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface)
            }
            Text(detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (primaryAction != null) {
                Button(onClick = primaryAction, enabled = actionEnabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text(primaryActionLabel) }
            }
        }
    }
}

@Composable
private fun DeviceLaptopSymbol() {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Canvas(Modifier.size(42.dp).padding(10.dp)) {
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

@Composable
private fun StatusDot(ready: Boolean) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(
        if (ready) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline))
}

@Composable
private fun SetupItem(label: String, description: String, ready: Boolean) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(top = 7.dp)) { StatusDot(ready) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Uses live readiness supplied by the existing Activity; never requests anything on entry. */
@Composable
internal fun RefinedSettings(
    primary: TrustedKeyState,
    ready: Boolean,
    previewReady: Boolean,
    idle: Boolean,
    hotspotStatus: String,
    saved: SavedHybridPreferences,
    androidVersion: String,
    statusMessage: String,
    onEnableNotifications: () -> Unit,
    onNotificationSettings: () -> Unit,
    onDevices: () -> Unit,
    onPrimarySetup: () -> Unit,
    onOverview: () -> Unit,
    onEditTiming: () -> Unit
) {
    val paired = primary == TrustedKeyState.PAIRED
    val complete = paired && ready
    val checking = primary == TrustedKeyState.CHECKING
    val hotspotOn = hotspotStatus == "Wi-Fi tethering active"
    val hotspotOff = hotspotStatus == "Wi-Fi tethering inactive"
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(when {
                checking -> "Checking setup"
                complete -> "Setup complete"
                else -> "Set up TetherGuard"
            }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (!complete) {
                Text("Pair your primary laptop and allow notifications before monitoring.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!checking && !complete) {
                val completed = (if (paired) 1 else 0) + (if (ready) 1 else 0)
                Text("$completed of 2 requirements ready", style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(progress = { completed / 2f },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SetupItem("Primary Windows device", when (primary) {
                TrustedKeyState.PAIRED -> "laptop01 paired"
                TrustedKeyState.NOT_PAIRED -> "Scan laptop01's private QR from your Windows companion."
                TrustedKeyState.CHECKING -> "Checking saved pairing…"
                TrustedKeyState.UNAVAILABLE -> "Saved key unavailable. No key will be replaced."
            }, paired)
            if (!paired && !checking) {
                OutlinedButton(onClick = {
                    if (primary == TrustedKeyState.NOT_PAIRED) onPrimarySetup() else onDevices()
                }, enabled = idle, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (primary == TrustedKeyState.NOT_PAIRED) "Pair primary device" else "Check saved devices")
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SetupItem("Notifications", when {
                ready -> "Monitoring and reminder channels ready."
                previewReady -> "Monitoring channel ready. Enable shutdown reminders for normal monitoring."
                else -> "Allow TetherGuard notifications and both notification channels."
            }, ready)
            if (!ready) {
                Button(onClick = onEnableNotifications, enabled = idle,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text("Enable / check notifications") }
            }
            OutlinedButton(onClick = onNotificationSettings, enabled = idle,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Notification settings") }
            if (statusMessage.isNotEmpty()) {
                Text(statusMessage, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (complete) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SetupItem("Wi-Fi hotspot", when {
                    hotspotOn -> "On — verified by Android."
                    hotspotOff -> "Off. Turn it on manually to start monitoring."
                    else -> "Status not verified. Monitoring cannot start yet."
                }, hotspotOn)
                Button(onClick = onOverview, enabled = idle,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text("Go to Overview") }
            }
        }
    }

    CompactTimingSettings(saved, onEditTiming)
    DashboardLimitations()

    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("About TetherGuard", style = MaterialTheme.typography.titleMedium)
            Text(BuildConfig.VERSION_NAME + " • Android " + androidVersion,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
