package dev.smarthotspot.lab

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.smarthotspot.lab.ui.theme.TetherGuardMonochromeTheme

/** Consumer entry point. All user controls are advisory or normal Android Settings links. */
class MainActivity : ComponentActivity() {
    private var hotspotStatus by mutableStateOf("Waiting for hotspot status…")
    private var stopProbe: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                if (Build.VERSION.SDK_INT >= 30) {
                    val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
                }
            }
            TetherGuardMonochromeTheme(dark = dark) {
                Surface(modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground) {
                    ConsumerDashboard(this, hotspotStatus)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hotspotStatus = "Waiting for hotspot status…"
        if (Build.VERSION.SDK_INT >= 36) {
            stopProbe = startHotspotProbe(this) { hotspotStatus = it }
        } else hotspotStatus = "Android 16 or newer required."
    }

    override fun onStop() {
        stopProbe?.invoke()
        stopProbe = null
        super.onStop()
    }
}

@Composable
private fun ConsumerDashboard(activity: ComponentActivity, hotspotStatus: String) {
    var page by remember { mutableStateOf("dashboard") }
    var refresh by remember { mutableStateOf(0) }
    var ready by remember { mutableStateOf(false) }
    var previewReady by remember { mutableStateOf(false) }
    var primary by remember { mutableStateOf(TrustedKeyState.CHECKING) }
    var message by remember { mutableStateOf("") }
    var initialized by remember { mutableStateOf(false) }
    var showTiming by remember { mutableStateOf(false) }
    val inventoryNavigationGate = remember { InventoryNavigationGate() }
    val preferences = remember { activity.getSharedPreferences(HybridPreferenceStore.FILE_NAME, Context.MODE_PRIVATE) }
    var saved by remember { mutableStateOf(HybridPreferenceStore.load(preferences)) }
    val phase = BackgroundPresenceService.phase
    val idle = !BackgroundPresenceService.sessionActive
    val hotspotOn = hotspotStatus == "Wi-Fi tethering active"
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh++
        message = if (it) "Notifications allowed." else "Notifications were not allowed. Monitoring remains stopped."
    }

    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(refresh, page, idle) {
        ready = BackgroundPresenceService.setupNotificationsReady(activity)
        previewReady = BackgroundPresenceService.setupNotificationsReady(activity, true)
        primary = withContext(Dispatchers.IO) { TrustedDeviceRegistry.legacyKeyState() }
        if (!initialized) {
            initialized = true
            if (idle && (primary != TrustedKeyState.PAIRED || !ready)) page = "setup"
        }
    }
    fun navigate(to: String) { if (idle) { message = ""; page = to } }
    fun returnHome() { message = ""; page = "dashboard"; refresh++ }
    fun openNotificationSettings() {
        runCatching { activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)) }
            .onFailure { message = "Open TetherGuard notification settings manually." }
    }
    fun start(preview: Boolean) {
        if (!idle || !hotspotOn || primary != TrustedKeyState.PAIRED ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !BackgroundPresenceService.setupNotificationsReady(activity, preview)) return
        message = ""
        BackgroundPresenceService.start(activity, preview,
            if (preview) AutomaticConsent.DEFAULT_MINUTES else saved.minutes,
            if (preview) DecisionMonitor.Timing.DEFAULT else DecisionMonitor.Timing(saved.silence, saved.grace))
    }
    BackHandler(enabled = page in setOf("setup") && idle) { returnHome() }
    // The root owns the fixed tab bar. The inventory owns its leave guard.
    // Primary QR pairing is a focused child route with its own guarded Back.
    fun selectTab(to: String) {
        if (!idle || BackgroundPresenceService.sessionActive || showTiming || page == "primary" || to == page) return
        if (page == "devices" && !inventoryNavigationGate.allowNow()) return
        if (to == "dashboard") returnHome() else navigate(to)
    }
    val canSwitch = idle && !showTiming && (page != "devices" || inventoryNavigationGate.enabled)
    val scroll = key(page) { rememberScrollState() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().fillMaxHeight().verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (page != "dashboard") {
                    Text(when (page) {
                        "devices" -> "Trusted devices"
                        "primary" -> "Pair device"
                        else -> "Settings"
                    }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                }
                if (message.isNotEmpty() && page != "setup") Text(message, color = MaterialTheme.colorScheme.error)
                when (page) {
                    "primary" -> PairingPanel(onBack = { navigate("devices") })
                    "devices" -> TrustedDeviceInventory(onOpenMulti = {}, onBack = { returnHome() },
                        onOpenPrimaryPairing = { navigate("primary") }, developerMode = false,
                        navigationGate = inventoryNavigationGate)
                    "setup" -> RefinedSettings(
                        primary = primary,
                        ready = ready,
                        previewReady = previewReady,
                        idle = idle,
                        hotspotStatus = hotspotStatus,
                        saved = saved,
                        androidVersion = Build.VERSION.RELEASE,
                        statusMessage = message,
                        onEnableNotifications = {
                            if (idle) {
                                if (!BackgroundPresenceService.prepareNotificationsForSetup(activity)) {
                                    message = "Could not prepare notification channels."
                                } else {
                                    refresh++
                                    if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                        android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                        runCatching { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
                                            .onFailure { message = "Open notification settings to allow notifications." }
                                    } else message = "Notification channels checked."
                                }
                            }
                        },
                        onNotificationSettings = { if (idle) openNotificationSettings() },
                        onDevices = { navigate("devices") },
                        onPrimarySetup = {
                            if (idle && !BackgroundPresenceService.sessionActive &&
                                primary == TrustedKeyState.NOT_PAIRED) navigate("primary")
                        },
                        onOverview = { if (idle) returnHome() },
                        onEditTiming = { if (idle) showTiming = true }
                    )
                    else -> MonochromeDashboard(
                        hotspotStatus = hotspotStatus,
                        phase = phase,
                        idle = idle,
                        serviceStatus = BackgroundPresenceService.status,
                        liveSession = BackgroundPresenceService.liveSession,
                        recommended = BackgroundPresenceService.recommended,
                        previewOnly = BackgroundPresenceService.previewOnly,
                        primary = primary,
                        ready = ready,
                        previewReady = previewReady,
                        saved = saved,
                        onStart = { start(false) },
                        onPreview = { start(true) },
                        onStop = { BackgroundPresenceService.stop() },
                        onReview = {
                            message = if (ManualShutdownController.openSettings(activity)) ""
                            else "Recommendation is no longer current or Settings is unavailable. Review the latest status."
                        },
                        onEditTiming = { if (idle) showTiming = true },
                        onSetup = { navigate("setup") }
                    )
                }
            }
        }
        if (page != "primary") {
            OverviewNavigation(page, canSwitch, onSelect = { selectTab(it) })
        }
    }
    if (showTiming && idle) {
        TimingDialog(saved, onDismiss = { showTiming = false }, onSave = {
            if (idle) {
                HybridPreferenceStore.save(preferences, it)
                saved = it
                showTiming = false
            }
        })
    }
}

@Composable
private fun TimingDialog(saved: SavedHybridPreferences, onDismiss: () -> Unit,
                         onSave: (SavedHybridPreferences) -> Unit) {
    var minutes by remember { mutableStateOf(saved.minutes.toString()) }
    var silence by remember { mutableStateOf(saved.silence) }
    var grace by remember { mutableStateOf(saved.grace) }
    val parsed = AutomaticConsent.parseCustomMinutes(minutes)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Session timing") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = minutes, onValueChange = { minutes = it },
                    label = { Text("Duration in minutes (1–1440)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = parsed < 0)
                if (parsed < 0) {
                    Text("Enter a whole number from 1 to 1440.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Text("Quiet after", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold)
                Text("Time since the last verified heartbeat.", style = MaterialTheme.typography.bodySmall)
                TimingChoices(listOf(10, 20, 30, 60), silence) { silence = it }
                Text("Grace period", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold)
                Text("Extra time before a reminder when all enrolled devices are quiet.",
                    style = MaterialTheme.typography.bodySmall)
                TimingChoices(listOf(20, 30, 60, 120), grace) { grace = it }
                Surface(color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Earliest reminder · ${silence + grace}s",
                            style = MaterialTheme.typography.titleSmall)
                        Text("After the last active device's verified heartbeat, subject to discovery and current evidence. Safe Preview keeps its fixed timing.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }, confirmButton = {
            TextButton(onClick = { onSave(SavedHybridPreferences(parsed, silence, grace)) },
                enabled = parsed > 0) { Text("Save") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun TimingChoices(values: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    // Two columns on typical screens; larger text uses full-width choices.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 220.dp &&
            androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.25f) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            values.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { value ->
                        FilterChip(selected = value == selected, onClick = { onSelect(value) },
                            label = { Text("$value s") },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp))
                    }
                }
            }
        }
    }
}
