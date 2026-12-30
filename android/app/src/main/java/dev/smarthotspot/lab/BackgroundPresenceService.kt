package dev.smarthotspot.lab

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** User-started, read-only monitoring. No shutdown authority exists in this service. */
class BackgroundPresenceService : Service() {
    companion object {
        private const val CHANNEL = "tg_presence_lab_121"
        private const val ALERT_CHANNEL = "tg_recommendations_v1"
        private const val MONITOR_ID = 12101
        private const val ALERT_ID = 12103
        private const val START = "dev.smarthotspot.lab.CONSUMER_START"
        private const val STOP = "dev.smarthotspot.lab.CONSUMER_STOP"
        private const val TOKEN = "session_token"
        private var pending: Request? = null
        private var current: BackgroundPresenceService? = null

        var phase by mutableStateOf("IDLE")
            private set
        var status by mutableStateOf("No active monitoring session.")
            private set
        var recommended by mutableStateOf(false)
            private set
        var previewOnly by mutableStateOf(false)
            private set
        // Display only; ticket and shutdown controls never consult this snapshot.
        internal var liveSession by mutableStateOf<LiveSessionFrame?>(null)
            private set
        val sessionActive: Boolean get() = phase != "IDLE"

        private fun nm(context: Context) = context.getSystemService(NotificationManager::class.java)!!
        internal fun prepareNotificationsForSetup(context: Context): Boolean = runCatching {
            nm(context).createNotificationChannel(NotificationChannel(
                CHANNEL, "TetherGuard monitoring", NotificationManager.IMPORTANCE_LOW))
            nm(context).createNotificationChannel(NotificationChannel(
                ALERT_CHANNEL, "Shutdown recommendations", NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "A reminder to review and manually turn off your own hotspot." })
            true
        }.getOrDefault(false)

        internal fun setupNotificationsReady(context: Context, preview: Boolean = false): Boolean = runCatching {
            val manager = nm(context)
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
                manager.areNotificationsEnabled() &&
                (manager.getNotificationChannel(CHANNEL)?.importance ?: 0) > 0 &&
                (preview || (manager.getNotificationChannel(ALERT_CHANNEL)?.importance ?: 0) > 0)
        }.getOrDefault(false)

        internal fun start(context: Context, preview: Boolean, minutes: Int, timing: DecisionMonitor.Timing) {
            check(Looper.myLooper() == Looper.getMainLooper())
            if (sessionActive || !setupNotificationsReady(context, preview) ||
                !AutomaticConsent.supportedMinutes(minutes)) return
            val request = Request(java.util.UUID.randomUUID().toString(), preview, minutes, timing)
            pending = request
            liveSession = null
            phase = "STARTING"
            status = "Starting authenticated monitoring…"
            recommended = false
            previewOnly = preview
            try {
                context.startForegroundService(Intent(context, BackgroundPresenceService::class.java)
                    .setAction(START).putExtra(TOKEN, request.token))
            } catch (_: RuntimeException) {
                pending = null
                phase = "IDLE"
                status = "Could not start monitoring. Open TetherGuard and try again."
            }
        }

        internal fun stop() {
            if (phase == "STARTING" && current == null) {
                pending?.canceled = true
                phase = "STOPPING"
                status = "Canceling startup…"
            } else current?.finish("Stopped. Presence unknown.")
        }

        /** Recheck the typed, fresh receiver evidence at the actual user tap. */
        internal fun currentRecommendation(context: Context): Boolean =
            current?.let { service ->
                val run = service.run
                phase == "RUNNING" && run != null && !run.request.preview &&
                    service.hotspot == true && setupNotificationsReady(context) &&
                    run.receiver.currentRecommendation(SystemClock.elapsedRealtime()) != null
            } == true
    }

    private data class Request(val token: String, val preview: Boolean, val minutes: Int,
                               val timing: DecisionMonitor.Timing, var canceled: Boolean = false)
    private data class Sample(val message: String, val at: Long,
                              val snapshot: LiveSessionSnapshot? = null)
    private class Run(val request: Request, val deadline: Long, val started: Long) {
        // Existing review gate supplies a typed, revocable recommendation; no claim is ever used.
        val receiver = ConsumerPresenceMonitor(request.minutes, request.timing)
        val latest = AtomicReference<Sample?>(null)
        var closing = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var run: Run? = null
    private var hotspot: Boolean? = null
    private var stopProbe: (() -> Unit)? = null
    private var shownTicket: MultiDeviceMonitor.ReviewTicket? = null
    private var foreground = false
    private var lastNotice = ""
    private var workerStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getStringExtra(TOKEN)
        if (intent?.action == STOP) {
            if (run != null && run?.request?.token == token) finish("Stopped from notification. Presence unknown.")
            else if (run == null && pending == null) stopSelf()
            return START_NOT_STICKY
        }
        if (run != null) return START_NOT_STICKY
        val request = pending
        if (intent?.action != START || request == null || request.token != token) {
            stopSelf()
            return START_NOT_STICKY
        }
        pending = null
        current = this
        val now = SystemClock.elapsedRealtime()
        val live = Run(request, now + request.minutes * 60_000L, now)
        lastNotice = ""
        run = live
        try {
            startForeground(MONITOR_ID, ongoing(live, "Starting monitoring…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            foreground = true
            if (request.canceled || !setupNotificationsReady(this, request.preview)) {
                finish("Monitoring canceled or notifications unavailable.")
                return START_NOT_STICKY
            }
            phase = "RUNNING"
            hotspot = null
            stopProbe = startHotspotProbe(this) { message ->
                if (run === live && !live.closing) {
                    hotspot = when (message) {
                        "Wi-Fi tethering active" -> true
                        "Wi-Fi tethering inactive" -> false
                        else -> null
                    }
                    if (hotspot == false) finish("Wi-Fi hotspot OFF observed. Monitoring ended.")
                }
            }
            if (live.closing || run !== live) {
                stopProbe?.invoke()
                stopProbe = null
                return START_NOT_STICKY
            }
            workerStarted = true
            thread(name = "TetherGuard-Presence") {
                val result = try {
                    live.receiver.runUntil({ SystemClock.elapsedRealtime() },
                        object : MultiDeviceMonitor.Progress {
                            override fun show(message: String) {
                                live.latest.set(Sample(message, SystemClock.elapsedRealtime()))
                            }
                            override fun show(message: String, snapshot: LiveSessionSnapshot) {
                                live.latest.set(Sample(message, SystemClock.elapsedRealtime(), snapshot))
                            }
                        }, live.deadline)
                } catch (e: LinkageError) {
                    "Receiver unavailable: ${e.javaClass.simpleName}."
                }
                main.post {
                    if (run === live) {
                        workerStarted = false
                        if (!live.closing) finish(result) else complete()
                    }
                }
            }
            main.post(tick)
        } catch (e: Exception) {
            workerStarted = false
            finish("Start failed: ${e.javaClass.simpleName}.")
        }
        return START_NOT_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            val live = this@BackgroundPresenceService.run ?: return
            if (live.closing) return
            val sample = live.latest.get()
            val now = SystemClock.elapsedRealtime()
            val fail = when {
                now >= live.deadline -> "Session expired. No current recommendation."
                !foreground || !setupNotificationsReady(this@BackgroundPresenceService, live.request.preview) ->
                    "Notifications unavailable. Monitoring stopped."
                now - live.started >= 5000L &&
                    !runCatching { nm(this@BackgroundPresenceService).activeNotifications.any { it.id == MONITOR_ID } }
                        .getOrDefault(false) -> "Monitoring notification missing. Monitoring stopped."
                hotspot == false -> "Wi-Fi hotspot OFF observed. Monitoring ended."
                hotspot == null && now - live.started >= 5000L ->
                    "Hotspot status unavailable. Monitoring stopped."
                sample == null && now - live.started >= 5000L -> "Receiver not ready. Monitoring stopped."
                sample != null && (now < sample.at || now - sample.at > 3000L) ->
                    "Receiver evidence stale. Monitoring stopped."
                else -> null
            }
            if (fail != null) { finish(fail); return }
            val ticket = if (hotspot == true) live.receiver.currentRecommendation(now) else null
            val isRecommended = ticket != null
            recommended = isRecommended
            // The same sample used for the legacy status supplies immutable UI rows.
            // If the display copy is stale, hide it; existing fail-closed service checks
            // and the independently revalidated recommendation ticket remain unchanged.
            val display = sample?.snapshot
            liveSession = if (display != null && display.freshAt(now))
                LiveSessionFrame(display, now, live.request.minutes * 60_000L) else null
            if (sample != null) {
                val details = sample.message.substringAfter("\n\n", sample.message)
                val decision = if (isRecommended) {
                    if (live.request.preview) "DRY RUN — shutdown recommended (no action)"
                    else "Shutdown recommended — turn off your hotspot manually if appropriate."
                } else if (sample.message.startsWith("Shutdown recommended")) {
                    "Waiting for fresh recommendation evidence."
                } else sample.message.substringBefore("\n\n")
                status = decision + "\n\n" + details
            }
            try {
                val manager = nm(this@BackgroundPresenceService)
                val notice = when {
                    isRecommended && live.request.preview -> "Dry run: shutdown recommended. No action."
                    isRecommended -> "Trusted devices quiet. Review before turning off hotspot."
                    else -> "Monitoring trusted devices. No current recommendation."
                }
                if (notice != lastNotice) {
                    manager.notify(MONITOR_ID, ongoing(live, notice))
                    lastNotice = notice
                }
                when (ConsumerRecommendationPolicy.transition(live.request.preview, shownTicket, ticket)) {
                    ConsumerRecommendationPolicy.Alert.SHOW -> {
                        manager.notify(ALERT_ID, recommendation(live))
                        shownTicket = ticket
                    }
                    ConsumerRecommendationPolicy.Alert.WITHDRAW -> {
                        manager.cancel(ALERT_ID)
                        shownTicket = null
                    }
                    ConsumerRecommendationPolicy.Alert.NONE -> Unit
                }
            } catch (_: RuntimeException) {
                finish("Notification update failed. Monitoring stopped.")
                return
            }
            if (run === live && !live.closing) main.postDelayed(this, 500L)
        }
    }

    private fun openApp() = PendingIntent.getActivity(this, 12101,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun stopIntent(live: Run) = PendingIntent.getService(this, 12102,
        Intent(this, BackgroundPresenceService::class.java).setAction(STOP)
            .setData(android.net.Uri.parse("tetherguard://session/${live.request.token}"))
            .putExtra(TOKEN, live.request.token),
        PendingIntent.FLAG_IMMUTABLE)

    private fun ongoing(live: Run, message: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tetherguard_notification)
            .setContentTitle(if (live.request.preview) "TetherGuard • Safe preview" else "TetherGuard • Monitoring")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(openApp())
            .setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setDeleteIntent(stopIntent(live))
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,
                "Stop monitoring", stopIntent(live)).build())
            .build()

    private fun recommendation(live: Run): Notification =
        Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_tetherguard_notification)
            .setContentTitle("Review hotspot shutdown")
            .setContentText("Enrolled trusted devices are quiet. Open TetherGuard to review.")
            .setStyle(Notification.BigTextStyle().bigText(
                "Enrolled trusted devices are quiet. Open TetherGuard to review. Only you can turn off the hotspot."))
            .setContentIntent(openApp())
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_view, "Review", openApp()).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,
                "Stop monitoring", stopIntent(live)).build())
            .build()

    private fun finish(reason: String) {
        val live = this@BackgroundPresenceService.run ?: return
        if (live.closing) return
        live.closing = true
        liveSession = null
        recommended = false
        phase = "STOPPING"
        status = reason
        main.removeCallbacks(tick)
        stopProbe?.invoke(); stopProbe = null
        live.receiver.stop()
        runCatching { nm(this).cancel(ALERT_ID) }
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        if (!workerStarted) complete()
    }

    private fun complete() {
        liveSession = null
        run = null
        shownTicket = null
        hotspot = null
        lastNotice = ""
        phase = "IDLE"
        current = null
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        finish("App removed from recent tasks. Monitoring stopped.")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        run?.receiver?.stop()
        stopProbe?.invoke(); stopProbe = null
        if (current === this) {
            runCatching { nm(this).cancel(ALERT_ID); nm(this).cancel(MONITOR_ID) }
            current = null
            liveSession = null
            recommended = false
            phase = "IDLE"
            status = "Monitoring stopped. Presence unknown."
        }
        run = null
        super.onDestroy()
    }
}
