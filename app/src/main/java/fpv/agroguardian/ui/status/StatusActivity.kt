package fpv.agroguardian.ui.status

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import fpv.agroguardian.R
import fpv.agroguardian.analyzer.AnalyzerClient
import fpv.agroguardian.data.AppDatabase
import fpv.agroguardian.databinding.ActivityStatusBinding
import fpv.agroguardian.flight.LinkState
import fpv.agroguardian.ui.base.SecureActivity
import fpv.agroguardian.ui.settings.ConnectionActivity
import fpv.agroguardian.usb.UvcReceiver
import fpv.agroguardian.util.Formats
import fpv.agroguardian.util.applySystemBarPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Real status of every link in the chain: USB receiver, PC analyzer, current flight and encrypted storage. */
class StatusActivity : SecureActivity() {
    private lateinit var binding: ActivityStatusBinding
    private var testMessage: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isReady) return
        binding = ActivityStatusBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()
        bindBottomNavigation(StatusActivity::class.java)

        binding.btnConfigure.setOnClickListener { startActivity(Intent(this, ConnectionActivity::class.java)) }
        binding.btnTestAnalyzer.setOnClickListener { withLocalNetwork(::testAnalyzer) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    refresh()
                    delay(2_000)
                }
            }
        }
    }

    private suspend fun refresh() {
        val snapshot = withContext(Dispatchers.IO) {
            Snapshot(
                config = container.settings.analyzer,
                events = container.events.count(),
                flights = container.flights.count(),
                reports = container.reports.count(),
                // Write-ahead logging keeps recent pages in the -wal file until a checkpoint.
                dbBytes = listOf("", "-wal", "-shm").sumOf { getDatabasePath(AppDatabase.NAME + it).length() },
                usbName = runCatching { UvcReceiver(this@StatusActivity).findVideoDevice() }.getOrNull()
                    ?.let { it.productName ?: it.deviceName },
            )
        }
        binding.tvUpdated.text = "Actualizado ${Formats.time(System.currentTimeMillis())}"

        // USB receiver (only detection here; the video screen opens it).
        badge(binding.tvUsbBadge, if (snapshot.usbName != null) "● CONECTADO" else "● SIN RECEPTOR", snapshot.usbName != null)
        binding.tvUsbDevice.text = snapshot.usbName ?: "No detectado"
        binding.tvUsbFormat.text = if (snapshot.usbName != null) "Se negocia al abrir el vídeo" else "—"

        // Analyzer
        val config = snapshot.config
        val live = container.live.analyzer.value
        val flight = container.live.flight.value
        when {
            !config.isConfigured -> badge(binding.tvAnalyzerBadge, "● NO CONFIGURADO", false)
            flight == null -> badge(binding.tvAnalyzerBadge, "● EN ESPERA", null)
            else -> badge(binding.tvAnalyzerBadge, "● ${live.link.label}", live.link == LinkState.ONLINE)
        }
        binding.tvAnalyzerAddress.text = if (config.host.isBlank()) "—" else "${config.host}:${config.port}"
        binding.tvAnalyzerTls.text = when {
            config.host.isBlank() -> "—"
            config.useTls -> "HTTPS · certificado fijado (SHA-256)"
            else -> "HTTP sin cifrar"
        }
        binding.tvAnalyzerTls.setTextColor(getColor(if (config.useTls || config.host.isBlank()) R.color.text_primary else R.color.pending_orange))
        binding.tvAnalyzerModel.text = live.model ?: "—"
        binding.tvAnalyzerPerf.text = if (live.link == LinkState.ONLINE) "%.1f fps · %.0f ms".format(live.serverFps, live.inferenceMs) else "—"
        binding.tvAnalyzerLatency.text = live.roundTripMs?.let { "$it ms" } ?: "—"
        val message = testMessage ?: live.message ?: if (flight == null && config.isConfigured) "Se conecta automáticamente al iniciar un vuelo." else null
        binding.tvAnalyzerMessage.text = message
        binding.tvAnalyzerMessage.visibility = if (message == null) View.GONE else View.VISIBLE

        // Flight
        badge(binding.tvFlightBadge, if (flight != null) "● EN VUELO" else "● EN TIERRA", flight != null)
        binding.tvFlightCode.text = flight?.code ?: "—"
        binding.tvFlightDuration.text = flight?.let { Formats.duration(it.durationMillis()) } ?: "—"
        binding.tvFlightAlerts.text = if (flight != null) container.live.alertsThisFlight.value.toString() else "—"
        binding.tvFlightCounts.text = if (flight != null && live.link == LinkState.ONLINE) "${live.animals} · ${live.people} · ${live.vehicles}" else "—"

        // Storage
        badge(binding.tvStorageBadge, "● CIFRADO", true)
        binding.tvStorageCipher.text = "SQLCipher · AES-256"
        binding.tvStorageKey.text = "Android Keystore"
        binding.tvStorageCounts.text = "${snapshot.events} · ${snapshot.flights} · ${snapshot.reports}"
        binding.tvStorageSize.text = "%.1f MB".format(snapshot.dbBytes / 1_048_576.0)
    }

    private fun testAnalyzer() {
        val config = container.settings.analyzer
        if (!config.isConfigured) {
            startActivity(Intent(this, ConnectionActivity::class.java))
            return
        }
        binding.btnTestAnalyzer.isEnabled = false
        testMessage = "Probando conexión…"
        lifecycleScope.launch {
            testMessage = try {
                val health = container.analyzer.health(config)
                "✓ ${health.name} ${health.version} · ${health.model} · ${health.roundTripMs} ms"
            } catch (error: Exception) {
                "✕ " + AnalyzerClient.describe(error)
            }
            binding.btnTestAnalyzer.isEnabled = true
            refresh()
        }
    }

    /** @param ok true = green, false = orange, null = neutral grey. */
    private fun badge(view: TextView, text: String, ok: Boolean?) {
        view.text = text
        view.setTextColor(getColor(when (ok) { true -> R.color.accent_green; false -> R.color.pending_orange; null -> R.color.text_secondary }))
    }

    private data class Snapshot(
        val config: fpv.agroguardian.data.AnalyzerConfig,
        val events: Int,
        val flights: Int,
        val reports: Int,
        val dbBytes: Long,
        val usbName: String?,
    )
}
