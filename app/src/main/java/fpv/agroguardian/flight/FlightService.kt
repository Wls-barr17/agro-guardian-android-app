package fpv.agroguardian.flight

import android.content.pm.PackageManager
import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import fpv.agroguardian.AgroGuardianApp
import fpv.agroguardian.analyzer.AnalyzerClient
import fpv.agroguardian.analyzer.AnalyzerMessage
import fpv.agroguardian.analyzer.LinkEvent
import fpv.agroguardian.data.AnalyzerConfig
import fpv.agroguardian.data.EventSource
import fpv.agroguardian.data.Flight
import fpv.agroguardian.data.NewEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * Foreground service that represents one flight, from "Iniciar vuelo" to "Finalizar vuelo".
 *
 * While it runs it keeps the WebSocket to the PC analyzer open (reconnecting with backoff), stores
 * every detection in the encrypted database with its snapshot, updates the flight's peak counts,
 * and raises a notification for HIGH/CRITICAL alerts. Running as a foreground service keeps all of
 * this alive while the pilot switches apps or the screen turns off.
 */
class FlightService : LifecycleService() {
    private val container get() = (application as AgroGuardianApp).container
    private var flight: Flight? = null
    private var linkJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> finishFlight()
            ACTION_START -> if (flight == null) beginFlight()
        }
        return START_NOT_STICKY
    }

    private fun beginFlight() {
        val app = container
        val userId = app.sessions.currentUserId()
        if (userId == null) {
            stopSelf()
            return
        }
        val config = app.settings.analyzer
        val started = app.flights.start(userId, app.settings.videoSource, config.host.takeIf { config.isConfigured })
        flight = started
        app.live.setFlight(started)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, Notifications.FLIGHT_NOTIFICATION_ID, notification(), type)

        if (config.isConfigured) {
            linkJob = lifecycleScope.launch { keepAnalyzerLink(config) }
        } else {
            app.live.updateAnalyzer { AnalyzerLive(link = LinkState.OFF, message = "Analizador no configurado") }
        }
    }

    /** Connects, consumes messages, and on any drop waits 1 s, 2 s, 4 s… (max 15 s) before retrying. */
    private suspend fun keepAnalyzerLink(config: AnalyzerConfig) {
        val live = container.live
        var backoff = 1_000L
        while (lifecycleScope.coroutineContext.isActive) {
            live.updateAnalyzer { it.copy(link = LinkState.CONNECTING, message = null) }
            try {
                container.analyzer.events(config).collect { event ->
                    when (event) {
                        LinkEvent.Open -> {
                            backoff = 1_000L
                            live.updateAnalyzer { it.copy(link = LinkState.ONLINE, message = null) }
                            refreshNotification()
                        }
                        is LinkEvent.Message -> handle(config, event.message)
                        is LinkEvent.Closed -> live.updateAnalyzer { it.copy(link = LinkState.ERROR, message = event.reason) }
                    }
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                live.updateAnalyzer { it.copy(link = LinkState.ERROR, message = AnalyzerClient.describe(error)) }
            }
            refreshNotification()
            delay(backoff)
            backoff = min(backoff * 2, 15_000L)
        }
    }

    private suspend fun handle(config: AnalyzerConfig, message: AnalyzerMessage) {
        val app = container
        val current = flight ?: return
        when (message) {
            is AnalyzerMessage.Hello -> app.live.updateAnalyzer {
                it.copy(model = message.model, serverVersion = message.serverVersion)
            }
            is AnalyzerMessage.Stats -> {
                app.live.updateAnalyzer {
                    it.copy(
                        serverFps = message.fps,
                        inferenceMs = message.inferenceMs,
                        animals = message.animals,
                        people = message.people,
                        vehicles = message.vehicles,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
                withContext(Dispatchers.IO) { app.flights.recordCounts(current.id, message.animals, message.people) }
            }
            is AnalyzerMessage.Pong -> {
                val rtt = System.currentTimeMillis() - message.sentAtMillis
                if (rtt in 0..60_000) app.live.updateAnalyzer { it.copy(roundTripMs = rtt) }
            }
            is AnalyzerMessage.Alert -> storeAlert(config, current, message)
        }
    }

    private suspend fun storeAlert(config: AnalyzerConfig, current: Flight, alert: AnalyzerMessage.Alert) {
        val app = container
        val id = withContext(Dispatchers.IO) {
            app.events.insert(
                NewEvent(
                    remoteId = alert.id,
                    flightId = current.id,
                    source = EventSource.ANALYZER,
                    category = alert.category,
                    label = alert.label,
                    title = alert.title,
                    description = alert.description,
                    severity = alert.severity,
                    confidence = alert.confidence,
                    objectCount = alert.count,
                    latitude = alert.latitude,
                    longitude = alert.longitude,
                    createdAt = alert.timestampMillis,
                    snapshot = null,
                ),
            )
        } ?: return // Duplicate (already stored).

        if (alert.severity.isAlert) {
            withContext(Dispatchers.IO) { app.flights.incrementAlerts(current.id) }
            val stored = withContext(Dispatchers.IO) { app.events.get(id) }
            if (stored != null) {
                app.live.onAlert(stored)
                if (app.settings.alertNotifications) Notifications.alert(this, stored)
            }
            refreshNotification()
        }
        alert.snapshotPath?.let { path ->
            lifecycleScope.launch {
                val jpeg = app.analyzer.snapshot(config, path) ?: return@launch
                withContext(Dispatchers.IO) { app.events.attachSnapshot(id, jpeg) }
            }
        }
    }

    private fun finishFlight() {
        linkJob?.cancel()
        linkJob = null
        flight?.let { container.flights.finish(it.id) }
        flight = null
        container.live.setFlight(null)
        container.live.updateAnalyzer { AnalyzerLive() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun refreshNotification() {
        if (flight == null) return
        // Updating the ongoing notification needs POST_NOTIFICATIONS on Android 13+; the user may have denied it.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            NotificationManagerCompat.from(this).notify(Notifications.FLIGHT_NOTIFICATION_ID, notification())
        } catch (denied: SecurityException) {
            // Revoked between the check and the call: nothing to update.
        }
    }

    private fun notification() = Notifications.flight(
        this,
        flight?.code.orEmpty(),
        flight?.startedAt ?: System.currentTimeMillis(),
        container.live.alertsThisFlight.value,
        container.live.analyzer.value.link,
    )

    override fun onDestroy() {
        // The system or the user stopped the service: never leave a flight open in the database.
        flight?.let { runCatching { container.flights.finish(it.id) } }
        if (flight != null) container.live.setFlight(null)
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "fpv.agroguardian.action.START_FLIGHT"
        private const val ACTION_STOP = "fpv.agroguardian.action.STOP_FLIGHT"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, FlightService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FlightService::class.java).setAction(ACTION_STOP))
        }

        fun stopIntent(context: Context): PendingIntent = PendingIntent.getService(
            context,
            30,
            Intent(context, FlightService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
