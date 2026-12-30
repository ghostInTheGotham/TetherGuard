package dev.smarthotspot.lab

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// This first iteration supports laptop01 only. A key import is not a presence event.
private object LaptopKeys {
    private const val ALIAS = "tg.hmac.v1.laptop01"
    private const val ALG = "HmacSHA256"

    private fun openStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun tag(key: SecretKey, challenge: ByteArray): ByteArray =
        Mac.getInstance(ALG).run { init(key); doFinal(challenge) }

    // Calls are serialized, including the existence check and the import.
    @Synchronized
    fun saveAndCheck(bytes: ByteArray, temporary: Boolean): String {
        require(bytes.size == 32)
        val store = openStore()
        val alias = if (temporary) "tg.test." + UUID.randomUUID() else ALIAS
        if (store.containsAlias(alias)) {
            return if (temporary) "Try the temporary test again."
            else "laptop01 already has a key. The existing key was preserved."
        }
        val original = SecretKeySpec(bytes, ALG)
        val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val expected = tag(original, challenge)
        val protection = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256).build()
        var keep = false
        try {
            store.setEntry(alias, KeyStore.SecretKeyEntry(original), protection)
            val handle = openStore().getKey(alias, null) as SecretKey
            check(MessageDigest.isEqual(expected, tag(handle, challenge)))
            keep = !temporary
        } finally {
            if (!keep) {
                store.deleteEntry(alias)
                check(!store.containsAlias(alias))
            }
        }
        return if (temporary) "Keystore passed. Temporary key deleted."
        else "laptop01 key saved and checked. Heartbeat verification is still pending."
    }

    fun test(): String {
        val bytes = ByteArray(32)
        return try {
            SecureRandom().nextBytes(bytes)
            saveAndCheck(bytes, temporary = true)
        } finally {
            bytes.fill(0)
        }
    }
}

private class ScanOwner { @Volatile var active = true }

private fun primaryPairingAllowed(context: Context): Boolean =
    runCatching {
        val power = context.getSystemService(PowerManager::class.java)
        val lock = context.getSystemService(KeyguardManager::class.java)
        power?.isInteractive == true && lock != null && !lock.isKeyguardLocked &&
                !lock.isDeviceLocked && !BackgroundPresenceService.sessionActive
    }.getOrDefault(false)

@Composable
fun PairingPanel(onBack: (() -> Unit)? = null) {
    val productionSetup = true
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = remember { ScanOwner() }
    var status by remember { mutableStateOf(
        if (productionSetup) ""
        else "Start with the laptop's DEMO ONLY window."
    ) }
    var keyState by remember { mutableStateOf(TrustedKeyState.CHECKING) }
    LaunchedEffect(productionSetup) {
        if (productionSetup) {
            keyState = withContext(Dispatchers.IO) { TrustedDeviceRegistry.legacyKeyState() }
        }
    }
    var busy by remember { mutableStateOf(false) }
    // Deliberately not rememberSaveable. Never persist pending QR data in a Bundle.
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    var deadline by remember { mutableStateOf(0L) }

    DisposableEffect(owner) {
        onDispose {
            owner.active = false
            pending?.fill(0)
        }
    }

    fun discard() {
        pending?.fill(0)
        pending = null
        deadline = 0L
        status = "Pairing cancelled. No key saved."
    }

    fun useStore(input: ByteArray?, expiresAt: Long = Long.MAX_VALUE) {
        if (input == null && !BuildConfig.DEBUG) return
        if (!owner.active || !primaryPairingAllowed(context) ||
            (input != null && SystemClock.elapsedRealtime() >= expiresAt)) {
            input?.fill(0)
            status = "Pairing unavailable or expired. No key saved."
            return
        }
        busy = true
        status = "Checking Android Keystore…"
        // Transfer ownership to this coroutine. Only its finally block clears this buffer.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                status = withContext(Dispatchers.IO) {
                    if (!owner.active || !primaryPairingAllowed(context) ||
                        SystemClock.elapsedRealtime() >= expiresAt) {
                        "Pairing unavailable or expired. No key saved."
                    } else if (input == null) LaptopKeys.test()
                    else LaptopKeys.saveAndCheck(input, temporary = false)
                }
                if (productionSetup) {
                    keyState = withContext(Dispatchers.IO) { TrustedDeviceRegistry.legacyKeyState() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Keystore check failed (${e.javaClass.simpleName}). Storage not verified."
            } finally {
                input?.fill(0)
                busy = false
            }
        }
    }

    fun scan(demoOnly: Boolean) {
        if (demoOnly && !BuildConfig.DEBUG) return
        if (busy || pending != null || !primaryPairingAllowed(context)) return
        if (productionSetup && keyState != TrustedKeyState.NOT_PAIRED) return
        busy = true
        status = "Opening scanner…"
        try {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
            GmsBarcodeScanning.getClient(context, options).startScan()
                .addOnCompleteListener { task ->
                    if (!owner.active) return@addOnCompleteListener
                    busy = false
                    when {
                        task.isCanceled -> status = "Scan cancelled."
                        !task.isSuccessful -> {
                            val code = (task.exception as? com.google.mlkit.common.MlKitException)?.errorCode
                            status = "Scanner unavailable (${code ?: "unknown"}). Check Google Play services and retry online."
                        }
                        else -> {
                            val value = task.result.rawValue
                            when {
                                PairingCode.isDemo(value) ->
                                    status = "Demo recognized: laptop01. No key saved."
                                demoOnly ->
                                    status = "Expected the demo QR. No key saved."
                                else -> {
                                    val key = PairingCode.readPrivate(value)
                                    if (key == null) status = "Invalid pairing QR. No key saved."
                                    else if (!primaryPairingAllowed(context)) {
                                        key.fill(0)
                                        status = "Pairing unavailable. No key saved."
                                    } else {
                                        deadline = SystemClock.elapsedRealtime() + 30_000L
                                        pending = key
                                        status = "Confirm the source of the private QR."
                                    }
                                }
                            }
                        }
                    }
                }
        } catch (_: Exception) {
            busy = false
            status = "Scanner failed to open. Check Google Play services."
        }
    }

    val enabled = !busy && pending == null
    BackHandler(enabled = productionSetup) {
        if (enabled) onBack?.invoke()
    }
    OutlinedCard(modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (productionSetup) "laptop01" else "Laptop pairing • 8.8.3C",
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            if (productionSetup) {
                Text("Primary Windows device", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (keyState) {
                    TrustedKeyState.CHECKING -> Text("Checking saved pairing…")
                    TrustedKeyState.PAIRED -> Text("Already paired. Your existing key is preserved.")
                    TrustedKeyState.NOT_PAIRED -> {
                        Text("On your Windows companion", style = MaterialTheme.typography.titleSmall)
                        Text("Create or select laptop01. Open Device pairing and display its private QR.",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("On this phone", style = MaterialTheme.typography.titleSmall)
                        Text("Scan the private QR and confirm that it came from your own laptop.",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    TrustedKeyState.UNAVAILABLE -> Text("Saved key status is unavailable. No key will be replaced.")
                }
                Text("Keep the private QR on your own devices. Pairing alone does not prove active presence.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (status.isNotEmpty()) {
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!productionSetup) {
                Button(onClick = { scan(true) }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth()) { Text("Scan demo QR") }
                OutlinedButton(onClick = { useStore(null) }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth()) { Text("Test Keystore") }
            }
            if (!productionSetup || keyState == TrustedKeyState.NOT_PAIRED || keyState == TrustedKeyState.CHECKING) {
                Button(onClick = { scan(false) },
                    enabled = enabled && (!productionSetup || keyState == TrustedKeyState.NOT_PAIRED),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Scan private pairing QR") }
            }
            if (productionSetup) {
                OutlinedButton(onClick = { if (enabled) onBack?.invoke() },
                    enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Back") }
            }
        }
    }

    val candidate = pending
    if (candidate != null) {
        LaunchedEffect(candidate) {
            delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (pending === candidate) discard()
        }
        AlertDialog(
            onDismissRequest = { discard() },
            title = { Text("Save the key for laptop01?") },
            text = { Text("Only approve a private QR you opened yourself on your own laptop. The device name alone proves nothing. This prompt closes after 30 seconds.") },
            confirmButton = {
                TextButton(onClick = {
                    if (pending === candidate) {
                        val expiresAt = deadline
                        pending = null
                        deadline = 0L
                        useStore(candidate, expiresAt)
                    }
                }) { Text("Save key") }
            },
            dismissButton = { TextButton(onClick = { discard() }) { Text("Cancel") } }
        )
    }
}