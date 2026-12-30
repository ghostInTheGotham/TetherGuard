package dev.smarthotspot.lab

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.crypto.SecretKey

/** Step 14.1: inventory only, separate from live authenticated presence. */
internal enum class TrustedKeyState {
    CHECKING, PAIRED, NOT_PAIRED, UNAVAILABLE
}

internal object TrustedDeviceRegistry {
    const val LEGACY_DEVICE_ID = "laptop01"
    private const val LEGACY_ALIAS = "tg.hmac.v1.laptop01"

    // Read the existing key handle only. Never export or log a key, alter the
    // Keystore, start a receiver, or grant shutdown authority.
    fun legacyKeyState(): TrustedKeyState {
        return try {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!store.containsAlias(LEGACY_ALIAS)) {
                TrustedKeyState.NOT_PAIRED
            } else {
                val key = store.getKey(LEGACY_ALIAS, null)
                if (key is SecretKey && key.algorithm.equals("HmacSHA256", ignoreCase = true)) {
                    TrustedKeyState.PAIRED
                } else {
                    TrustedKeyState.UNAVAILABLE
                }
            }
        } catch (_: Exception) {
            TrustedKeyState.UNAVAILABLE
        }
    }
}

// Public demo format only. This parser cannot import, stage or authorize a key.
internal object DeviceDemoCode {
    private val DEVICE_ID = Regex("[a-z][a-z0-9]{2,7}")
    private const val PUBLIC_DEMO =
        "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"

    fun readId(raw: String?): String? {
        if (raw == null || raw.length !in 76..81) return null
        val fields = raw.split('|', limit = 4)
        if (fields.size != 3 || fields[0] != "TGDEMO1" ||
            !DEVICE_ID.matches(fields[1]) || fields[2] != PUBLIC_DEMO) return null
        return fields[1]
    }
}

/** Staging is deliberately separate from the legacy active trust namespace. */
private class StagedPairingCandidate(val id: String, val key: ByteArray, val deadline: Long) {
    fun fresh(): Boolean = SystemClock.elapsedRealtime() < deadline
    fun clear() { key.fill(0) }
}

private object StagedPairingCode {
    private val idFormat = Regex("[a-z][a-z0-9]{2,7}")
    private val reserved = Regex("con|prn|aux|nul|com[1-9]|lpt[1-9]")
    private const val HEX = "0123456789abcdef"
    private const val PUBLIC_DEMO =
        "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"

    fun supportedId(id: String): Boolean =
        idFormat.matches(id) && id != TrustedDeviceRegistry.LEGACY_DEVICE_ID &&
                !reserved.matches(id)

    fun read(raw: String?): StagedPairingCandidate? {
        if (raw == null || raw.length !in 76..81) return null
        val fields = raw.split('|', limit = 4)
        if (fields.size != 3 || fields[0] != "TGPAIR1" || !supportedId(fields[1])) return null
        val hex = fields[2]
        if (hex.length != 64 || hex == PUBLIC_DEMO || hex.any { it !in HEX }) return null
        val bytes = ByteArray(32) { i ->
            ((HEX.indexOf(hex[i * 2]) shl 4) or HEX.indexOf(hex[i * 2 + 1])).toByte()
        }
        if (bytes.all { it == bytes[0] }) {
            bytes.fill(0)
            return null
        }
        return StagedPairingCandidate(fields[1], bytes, SystemClock.elapsedRealtime() + 30_000L)
    }
}

private data class StagedRemovalTicket(val id: String, val deadline: Long) {
    fun fresh(): Boolean = SystemClock.elapsedRealtime() < deadline
}

private object StagedDeviceKeys {
    private const val STAGED = "tg.staged.hmac.v1."
    private const val ACTIVE = "tg.hmac.v1."
    private const val ALG = "HmacSHA256"
    private const val LIMIT = 8

    private fun open() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun tag(key: SecretKey, challenge: ByteArray): ByteArray =
        Mac.getInstance(ALG).run { init(key); doFinal(challenge) }

    @Synchronized
    fun ids(): List<String>? = try {
        val store = open()
        Collections.list(store.aliases())
            .filter { it.startsWith(STAGED) }
            .map { it.removePrefix(STAGED) }
            .filter { StagedPairingCode.supportedId(it) }
            .sorted()
    } catch (_: Exception) {
        null
    }

    // Local revocation of a staged key only. Never delete from ACTIVE.
    // Serialize with import and inventory; recheck authorization before deletion.
    @Synchronized
    fun remove(ticket: StagedRemovalTicket, context: Context): String {
        if (!StagedPairingCode.supportedId(ticket.id) || !ticket.fresh()) {
            return "Removal confirmation invalid or expired. No key removed."
        }
        val alias = STAGED + ticket.id
        val store = open()
        if (!store.containsAlias(alias)) return "${ticket.id} is no longer staged."
        if (!ticket.fresh() || !canStageNow(context)) {
            return "Removal confirmation expired or device not ready. No key removed."
        }
        store.deleteEntry(alias)
        check(!open().containsAlias(alias))
        return "${ticket.id} staged key removed and verified. Windows key unchanged."
    }

    @Synchronized
    fun stage(candidate: StagedPairingCandidate): String {
        check(StagedPairingCode.supportedId(candidate.id) && candidate.key.size == 32)
        if (!candidate.fresh()) return "Pairing confirmation expired. No key saved."
        val store = open()
        val alias = STAGED + candidate.id
        val aliases = Collections.list(store.aliases())
        if (store.containsAlias(alias) || store.containsAlias(ACTIVE + candidate.id)) {
            return "This ID already has a stored key. The existing key was preserved."
        }
        if (aliases.count { it.startsWith(STAGED) } >= LIMIT) {
            return "Additional staged device limit reached. No key saved."
        }
        val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val input = SecretKeySpec(candidate.key, ALG)
        val expected = tag(input, challenge)
        try {
            // Reject reuse of another device's credential without exporting any existing key.
            for (existing in aliases.filter { it.startsWith(ACTIVE) || it.startsWith(STAGED) }) {
                val other = store.getKey(existing, null) as? SecretKey
                    ?: error("Existing device key unavailable")
                val otherTag = tag(other, challenge)
                try {
                    if (MessageDigest.isEqual(expected, otherTag)) {
                        return "This secret belongs to another stored device. No key saved."
                    }
                } finally {
                    otherTag.fill(0)
                }
            }
            if (!candidate.fresh()) return "Pairing confirmation expired. No key saved."
            val protection = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_SHA256).build()
            var keep = false
            try {
                store.setEntry(alias, KeyStore.SecretKeyEntry(input), protection)
                val handle = open().getKey(alias, null) as SecretKey
                val actual = tag(handle, challenge)
                try {
                    check(MessageDigest.isEqual(expected, actual))
                    keep = true
                } finally { actual.fill(0) }
            } finally {
                // Only the new staged alias can be removed on failed import.
                if (!keep && store.containsAlias(alias)) store.deleteEntry(alias)
            }
            return "${candidate.id} key staged and checked. Not yet monitored."
        } finally {
            expected.fill(0)
            challenge.fill(0)
        }
    }
}

private fun canStageNow(context: Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java)
    val lock = context.getSystemService(KeyguardManager::class.java)
    return power?.isInteractive == true && lock?.isKeyguardLocked == false &&
            !BackgroundPresenceService.sessionActive
}

private class DemoScanOwner { var active = true }

@Composable
internal fun TrustedDeviceInventory(
    onOpenMulti: () -> Unit,
    onBack: (() -> Unit)? = null,
    onOpenPrimaryPairing: (() -> Unit)? = null,
    developerMode: Boolean = false,
    navigationGate: InventoryNavigationGate? = null
) {
    val diagnosticsEnabled = false
    var state by remember { mutableStateOf(TrustedKeyState.CHECKING) }
    var refresh by remember { mutableStateOf(0) }

    val context = LocalContext.current
    val owner = remember { DemoScanOwner() }
    var scanning by remember { mutableStateOf(false) }
    var demoReport by remember { mutableStateOf("Demo only. No key will be saved.") }
    var showDiagnostics by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var stagedIds by remember { mutableStateOf<List<String>?>(null) }
    var candidate by remember { mutableStateOf<StagedPairingCandidate?>(null) }
    var importing by remember { mutableStateOf(false) }
    var removalTicket by remember { mutableStateOf<StagedRemovalTicket?>(null) }
    var removing by remember { mutableStateOf(false) }
    val mutating = importing || removing
    var privateReport by remember { mutableStateOf("") }
    DisposableEffect(owner) {
        onDispose {
            owner.active = false
            candidate?.clear()
        }
    }

    fun discardCandidate(message: String) {
        candidate?.clear()
        candidate = null
        privateReport = message
    }

    fun scanPrivate() {
        if (scanning || importing || removing || candidate != null || removalTicket != null ||
            !canStageNow(context)) return
        scanning = true
        privateReport = "Opening private pairing scanner…"
        try {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
            GmsBarcodeScanning.getClient(context, options).startScan()
                .addOnCompleteListener { task ->
                    if (!owner.active) return@addOnCompleteListener
                    scanning = false
                    if (task.isCanceled) {
                        privateReport = "Private scan canceled. No key saved."
                    } else if (!task.isSuccessful || !canStageNow(context)) {
                        privateReport = "Scanner or pairing readiness unavailable. No key saved."
                    } else {
                        // The scanner's raw result is never displayed or persisted.
                        val parsed = StagedPairingCode.read(task.result?.rawValue)
                        if (parsed == null) {
                            privateReport = "Invalid additional-device private QR. No key saved."
                        } else {
                            candidate = parsed
                            privateReport = "Confirm the source of this private QR."
                        }
                    }
                }
        } catch (_: Exception) {
            scanning = false
            privateReport = "Scanner failed to open. No key saved."
        }
    }

    fun scanDemo() {
        if (!diagnosticsEnabled) return
        if (scanning || importing || removing || candidate != null || removalTicket != null ||
            BackgroundPresenceService.sessionActive) return
        scanning = true
        demoReport = "Opening demo scanner…"
        try {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
            GmsBarcodeScanning.getClient(context, options).startScan()
                .addOnCompleteListener { task ->
                    if (!owner.active) return@addOnCompleteListener
                    scanning = false
                    demoReport = when {
                        task.isCanceled -> "Demo scan canceled. No key saved."
                        !task.isSuccessful -> "Scanner unavailable. Check Google Play services."
                        BackgroundPresenceService.sessionActive ->
                            "Monitoring is active. Demo discarded. No key saved."
                        else -> {
                            // Inspect only the local scanner result. Never print or store raw data.
                            val id = DeviceDemoCode.readId(task.result?.rawValue)
                            if (id == null) "Invalid demo QR rejected. No key saved."
                            else "Demo recognized: $id. No key saved."
                        }
                    }
                }
        } catch (_: Exception) {
            scanning = false
            demoReport = "Scanner failed to open. No key saved."
        }
    }

    // Initial read and refresh operate off the UI thread. Leaving this panel
    // cancels its UI coroutine; the Keystore operation has no side effects.
    LaunchedEffect(refresh) {
        state = TrustedKeyState.CHECKING
        val snapshot = withContext(Dispatchers.IO) {
            TrustedDeviceRegistry.legacyKeyState() to StagedDeviceKeys.ids()
        }
        state = snapshot.first
        stagedIds = snapshot.second
    }

    // Do not offer another page while key import/removal or a dialog is live.
    // The existing scan owner and cancellation code still own secret cleanup.
    fun canLeaveInventory(): Boolean =
        !scanning && !importing && !removing && candidate == null && removalTicket == null &&
                !BackgroundPresenceService.sessionActive

    // Share only the existing UI navigation predicate with the tab bar.
    // A click rechecks it directly, including an in-progress scanner or key write.
    DisposableEffect(navigationGate) {
        navigationGate?.attach { canLeaveInventory() }
        onDispose { navigationGate?.detach() }
    }
    SideEffect { navigationGate?.refresh() }

    BackHandler(enabled = onBack != null) {
        if (canLeaveInventory()) onBack?.invoke()
    }
    if (onBack != null && navigationGate == null) {
        TextButton(
            onClick = { if (canLeaveInventory()) onBack.invoke() },
            enabled = canLeaveInventory(),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Back to dashboard") }
    }
    val ids = stagedIds
    val checking = state == TrustedKeyState.CHECKING
    val canManage = !scanning && !mutating && candidate == null && removalTicket == null &&
            !checking && !BackgroundPresenceService.sessionActive
    val paired = state == TrustedKeyState.PAIRED
    Text(when {
        checking -> "Checking saved devices…"
        ids == null || state == TrustedKeyState.UNAVAILABLE -> "Saved device status incomplete"
        else -> {
            val count = ids.size + if (paired) 1 else 0
            if (count == 1) "1 trusted device" else "$count trusted devices"
        }
    }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

    val canOpenPrimary = onOpenPrimaryPairing != null && !paired && !checking
    TrustedDeviceCard(
        id = TrustedDeviceRegistry.LEGACY_DEVICE_ID,
        role = "Primary Windows device",
        status = when (state) {
            TrustedKeyState.CHECKING -> "Checking"
            TrustedKeyState.PAIRED -> "Paired"
            TrustedKeyState.NOT_PAIRED -> "Not paired"
            TrustedKeyState.UNAVAILABLE -> "Status unavailable"
        },
        detail = when (state) {
            TrustedKeyState.CHECKING -> "Checking the saved key."
            TrustedKeyState.PAIRED -> "Saved key available. Presence verified during monitoring."
            TrustedKeyState.NOT_PAIRED -> "Pair this laptop before starting monitoring."
            TrustedKeyState.UNAVAILABLE -> "Existing key will not be replaced."
        },
        ready = paired,
        primaryAction = if (canOpenPrimary) {
            { if (canLeaveInventory()) onOpenPrimaryPairing?.invoke() }
        } else null,
        primaryActionLabel = if (state == TrustedKeyState.UNAVAILABLE) "Open primary setup" else "Pair primary device",
        actionEnabled = canManage && canLeaveInventory()
    )

    Text("Additional devices", style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold)
    when {
        checking -> Text("Checking additional devices…",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ids == null -> Text("Additional device inventory unavailable. Refresh before managing devices.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ids.isEmpty() -> Text("No additional devices saved.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> ids.forEach { id ->
            androidx.compose.runtime.key(id) {
                TrustedDeviceCard(id = id, role = "Additional Windows device",
                    status = "Saved", detail = "Will join a session after a verified heartbeat.",
                    ready = true, actionEnabled = canManage,
                    onRemove = {
                        if (!scanning && !importing && !removing && candidate == null &&
                            removalTicket == null && state != TrustedKeyState.CHECKING &&
                            stagedIds?.contains(id) == true && canStageNow(context)) {
                            removalTicket = StagedRemovalTicket(id, SystemClock.elapsedRealtime() + 30_000L)
                        } else {
                            privateReport = "Stop other tests and unlock before removing a staged device."
                        }
                    }
                )
            }
        }
    }
    if (!paired && !checking) {
        Text("Pair the primary laptop first to add another device.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (paired && ids != null) {
        Text("Use the private pairing QR from your own Windows companion.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Button(
        onClick = {
            if (state == TrustedKeyState.PAIRED && stagedIds != null) scanPrivate()
        },
        enabled = paired && ids != null && canManage,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    ) { Text("Pair another device") }
    if (privateReport.isNotEmpty()) {
        Text(privateReport, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    TextButton(
        onClick = {
            state = TrustedKeyState.CHECKING
            refresh += 1
        },
        enabled = canManage,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    ) { Text("Refresh pairing status") }
    Text("Saved pairing is not live presence. Only active enrolled trusted devices can prevent a shutdown recommendation. Turning off the hotspot disconnects every client.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (diagnosticsEnabled) {
        TextButton(
            onClick = { if (diagnosticsEnabled && canLeaveInventory()) showDiagnostics = !showDiagnostics },
            enabled = canLeaveInventory(),
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (showDiagnostics) "Hide pairing diagnostics" else "Pairing diagnostics") }
    }
    if (diagnosticsEnabled && showDiagnostics) {
        Text(demoReport)
        OutlinedButton(
            onClick = { scanDemo() },
            enabled = !scanning && !mutating && candidate == null && removalTicket == null &&
                    !BackgroundPresenceService.sessionActive,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Scan additional device demo QR") }
        OutlinedButton(
            onClick = {
                if (diagnosticsEnabled && !scanning && !importing && !removing && candidate == null &&
                    removalTicket == null && state != TrustedKeyState.CHECKING &&
                    canStageNow(context)) onOpenMulti()
            },
            enabled = !scanning && !mutating && candidate == null && removalTicket == null &&
                    state != TrustedKeyState.CHECKING &&
                    !BackgroundPresenceService.sessionActive,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Open multi-device lab (14.5F)") }
    }

    val pending = candidate
    if (pending != null) {
        LaunchedEffect(pending) {
            delay((pending.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (candidate === pending) discardCandidate("Pairing confirmation expired. No key saved.")
        }
        AlertDialog(
            onDismissRequest = { discardCandidate("Pairing canceled. No key saved.") },
            title = { Text("Pair ${pending.id}?") },
            text = {
                Text("Only approve a private QR you opened yourself on your own device. " +
                        "This saves a key for future multi-device sessions. The device is not considered Active until it sends verified heartbeats. " +
                        "The confirmation expires in 30 seconds.")
            },
            confirmButton = {
                Button(onClick = {
                    if (candidate !== pending || !pending.fresh() || !canStageNow(context)) {
                        discardCandidate("Confirmation invalid or expired. No key saved.")
                    } else {
                        candidate = null
                        importing = true
                        // Start immediately so the finally block owns and clears the buffer.
                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                privateReport = withContext(Dispatchers.IO) { StagedDeviceKeys.stage(pending) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                privateReport = "Key staging not verified. Refresh the staged inventory."
                            } finally {
                                pending.clear()
                                importing = false
                                refresh += 1
                            }
                        }
                    }
                }) { Text("Save device") }
            },
            dismissButton = {
                TextButton(onClick = { discardCandidate("Pairing canceled. No key saved.") }) {
                    Text("Cancel")
                }
            }
        )
    }

    val removal = removalTicket
    if (removal != null) {
        fun cancelRemoval(message: String) {
            if (removalTicket === removal) {
                removalTicket = null
                privateReport = message
            }
        }
        LaunchedEffect(removal) {
            delay((removal.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            cancelRemoval("Removal confirmation expired. No key removed.")
        }
        AlertDialog(
            onDismissRequest = { cancelRemoval("Removal canceled. No key removed.") },
            title = { Text("Remove ${removal.id}?") },
            text = {
                Text("Delete only this staged key from TetherGuard on this phone? " +
                        "The Windows key file and laptop01 pairing remain unchanged. " +
                        "This device will require pairing again before a future multi-device session. " +
                        "The confirmation expires in 30 seconds.")
            },
            confirmButton = {
                Button(onClick = {
                    if (removalTicket === removal) {
                        if (!removal.fresh() || !canStageNow(context) ||
                            importing || removing || scanning || candidate != null) {
                            cancelRemoval("Removal confirmation invalid or expired. No key removed.")
                        } else {
                            removalTicket = null
                            removing = true
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                try {
                                    privateReport = withContext(Dispatchers.IO) {
                                        StagedDeviceKeys.remove(removal, context.applicationContext)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    privateReport = "Removal not verified. Refresh the staged inventory."
                                } finally {
                                    state = TrustedKeyState.CHECKING
                                    stagedIds = null
                                    removing = false
                                    refresh += 1
                                }
                            }
                        }
                    }
                }) { Text("Remove key") }
            },
            dismissButton = {
                TextButton(onClick = { cancelRemoval("Removal canceled. No key removed.") }) {
                    Text("Cancel")
                }
            }
        )
    }
}