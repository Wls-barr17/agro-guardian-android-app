package fpv.agroguardian.ui.dashboard

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import fpv.agroguardian.R
import fpv.agroguardian.data.DetectionEvent
import fpv.agroguardian.data.Flight
import fpv.agroguardian.databinding.ActivityDashboardBinding
import fpv.agroguardian.databinding.ItemEventCompactBinding
import fpv.agroguardian.flight.AnalyzerLive
import fpv.agroguardian.flight.LinkState
import fpv.agroguardian.ui.base.SecureActivity
import fpv.agroguardian.ui.events.EventDetailSheet
import fpv.agroguardian.ui.events.EventStyle
import fpv.agroguardian.ui.events.EventsActivity
import fpv.agroguardian.ui.settings.SettingsActivity
import fpv.agroguardian.ui.status.StatusActivity
import fpv.agroguardian.ui.video.VideoActivity
import fpv.agroguardian.util.Formats
import fpv.agroguardian.util.applySystemBarPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Home screen: four live metrics, the active video source and the latest events. */
class DashboardActivity : SecureActivity() {
    private lateinit var binding: ActivityDashboardBinding

    /** Values loaded from the database; live values from the flight service are layered on top. */
    private data class Stored(
        val name: String,
        val pendingAlerts: Int,
        val latestFlight: Flight?,
        val recent: List<DetectionEvent>,
        val sourceLabel: String,
        val analyzerConfigured: Boolean,
    )

    private var stored: Stored? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isReady) return
        binding = ActivityDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()
        bindBottomNavigation(DashboardActivity::class.java)

        binding.btnMenu.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.cardCattle.setOnClickListener { open(EventsActivity::class.java) }
        binding.cardAlerts.setOnClickListener { open(EventsActivity::class.java) }
        binding.cardFlight.setOnClickListener { open(VideoActivity::class.java) }
        binding.cardDuration.setOnClickListener { open(StatusActivity::class.java) }
        binding.btnOpenVideo.setOnClickListener { open(VideoActivity::class.java) }
        binding.btnSeeAll.setOnClickListener { open(EventsActivity::class.java) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    // A flight starting/ending or a new alert changes stored data: reload it.
                    combine(container.live.flight, container.live.alertsThisFlight) { flight, alerts -> flight?.id to alerts }
                        .collect { reload() }
                }
                launch {
                    // Live counts and the flight timer only need a redraw, once per second at most.
                    while (isActive) {
                        render(container.live.flight.value, container.live.analyzer.value)
                        delay(1_000)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isReady) lifecycleScope.launch { reload() }
    }

    private suspend fun reload() {
        stored = withContext(Dispatchers.IO) {
            val settings = container.settings
            Stored(
                name = container.users.profile(userId)?.fullName.orEmpty(),
                pendingAlerts = container.events.pendingAlertCount(),
                latestFlight = container.flights.latest(),
                recent = container.events.recent(3),
                sourceLabel = settings.videoSource.label,
                analyzerConfigured = settings.analyzer.isConfigured,
            )
        }
        render(container.live.flight.value, container.live.analyzer.value)
        renderRecent()
    }

    private fun render(activeFlight: Flight?, live: AnalyzerLive) {
        val data = stored ?: return
        binding.tvWelcome.text = "Hola, ${data.name.substringBefore(' ')}"

        // Animals: live count while flying with the analyzer, otherwise the peak of the last flight.
        val flying = activeFlight != null
        val liveCounts = flying && live.link == LinkState.ONLINE
        binding.tvCattleCount.text = when {
            liveCounts -> live.animals.toString()
            data.latestFlight != null -> data.latestFlight.maxAnimals.toString()
            else -> "—"
        }
        binding.tvCattleHint.text = when {
            liveCounts -> "en cámara ahora"
            data.latestFlight != null -> "máximo del último vuelo"
            else -> "sin vuelos"
        }

        binding.tvFlightStatus.text = if (flying) "● EN VUELO" else "● EN TIERRA"
        binding.tvFlightStatus.setTextColor(getColor(if (flying) R.color.accent_green else R.color.text_secondary))
        binding.tvFlightStatus.setBackgroundResource(if (flying) R.drawable.bg_status_flying else R.drawable.bg_circle_alert)
        binding.tvFlightHint.text = when {
            !flying -> "Toca para abrir el vídeo"
            !data.analyzerConfigured -> "Analizador no configurado"
            else -> "Analizador: ${live.link.label.lowercase()}"
        }

        binding.tvAlerts.text = data.pendingAlerts.toString()
        binding.tvAlertsHint.text = if (data.pendingAlerts == 0) "nada pendiente" else "por revisar"

        val shownFlight = activeFlight ?: data.latestFlight
        binding.tvDuration.text = shownFlight?.let { Formats.duration(it.durationMillis()) } ?: "—"
        binding.tvDurationHint.text = when {
            activeFlight != null -> "vuelo en curso"
            shownFlight != null -> "último vuelo · ${Formats.relative(shownFlight.startedAt)}"
            else -> "sin vuelos"
        }

        binding.tvSourceNote.text = "Fuente de vídeo: ${data.sourceLabel}" +
            if (data.analyzerConfigured) " · Analizador configurado" else " · Analizador sin configurar"

        val linkColor = when (live.link) {
            LinkState.ONLINE -> R.color.accent_green
            LinkState.CONNECTING -> R.color.pending_orange
            LinkState.ERROR -> R.color.alert_red
            LinkState.OFF -> R.color.text_muted
        }
        binding.ivLink.setColorFilter(getColor(linkColor))
        binding.tvBattery.text = phoneBattery()
    }

    private fun renderRecent() {
        val events = stored?.recent.orEmpty()
        binding.recentEvents.removeAllViews()
        binding.tvNoEvents.visibility = if (events.isEmpty()) View.VISIBLE else View.GONE
        events.forEach { event ->
            val row = ItemEventCompactBinding.inflate(layoutInflater, binding.recentEvents, true)
            row.title.text = event.title
            row.subtitle.text = Formats.relative(event.createdAt) + if (event.isDemo) " · DEMO" else ""
            EventStyle.applyIcon(this, event, row.iconFrame, row.icon)
            EventStyle.applyBadge(this, event, row.badge)
            row.root.setOnClickListener {
                EventDetailSheet.show(this, container, event.id) { lifecycleScope.launch { reload() } }
            }
        }
    }

    /** Phone battery, useful in the field: the analog video link carries no drone telemetry. */
    private fun phoneBattery(): String {
        val status = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return "—"
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level < 0 || scale <= 0) "—" else "${level * 100 / scale}%"
    }

    private fun open(target: Class<*>) {
        startActivity(Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }
}
