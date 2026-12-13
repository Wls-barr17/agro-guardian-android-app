package fpv.agroguardian.ui.video

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import fpv.agroguardian.analyzer.AnalyzerClient
import fpv.agroguardian.data.EventCategory
import fpv.agroguardian.data.EventSource
import fpv.agroguardian.data.NewEvent
import fpv.agroguardian.data.ReviewStatus
import fpv.agroguardian.data.Severity
import fpv.agroguardian.data.VideoSource
import fpv.agroguardian.databinding.ActivityVideoBinding
import fpv.agroguardian.flight.FlightService
import fpv.agroguardian.flight.LinkState
import fpv.agroguardian.ui.base.SecureActivity
import fpv.agroguardian.ui.settings.ConnectionActivity
import fpv.agroguardian.usb.UsbVideoState
import fpv.agroguardian.usb.UvcReceiver
import fpv.agroguardian.util.Formats
import fpv.agroguardian.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Full-screen FPV view. Shows either the USB receiver video (UVC) or the analyzer's MJPEG stream
 * (annotated or raw), with a HUD for live counts, link quality, alerts and flight controls.
 */
class VideoActivity : SecureActivity() {
    private lateinit var binding: ActivityVideoBinding
    private lateinit var uvc: UvcReceiver
    private var source = VideoSource.USB_RECEIVER
    private var streamJob: Job? = null
    private var usbFrames = 0
    private var bannerJob: Job? = null
    private var roundTripMs: Long? = null

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Start the flight whether or not notifications were allowed; alerts are still stored.
        FlightService.start(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isReady) return
        binding = ActivityVideoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        uvc = UvcReceiver(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnFlight.setOnClickListener { toggleFlight() }
        binding.btnCapture.setOnClickListener { capture() }
        binding.btnSource.setOnClickListener { chooseSource() }
        binding.placeholder.setOnClickListener {
            when {
                !source.usesAnalyzerStream -> Unit
                !container.settings.analyzer.isConfigured -> startActivity(Intent(this, ConnectionActivity::class.java))
                !hasLocalNetworkPermission() -> withLocalNetwork(::startVideo)
            }
        }
        binding.usbTexture.surfaceTextureListener = textureListener

        observeLiveState()
    }

    override fun onStart() {
        super.onStart()
        if (!isReady) return
        source = container.settings.videoSource
        startVideo()
    }

    override fun onStop() {
        stopVideo()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // ---------------------------------------------------------------- video sources

    private fun startVideo() {
        stopVideo()
        binding.tvPlaceholderDetail.text = ""
        if (!source.usesAnalyzerStream) startUsb()
        else if (hasLocalNetworkPermission()) startAnalyzerStream()
        else {
            showPlaceholder("Permiso de red local necesario", "Toca aquí para permitir la conexión con el PC", progress = false)
            setLiveStatus("● SIN PERMISO", false)
        }
    }

    private fun stopVideo() {
        streamJob?.cancel()
        streamJob = null
        if (::uvc.isInitialized) uvc.stop()
        if (::binding.isInitialized) binding.analyzerView.clear()
    }

    private fun startUsb() {
        binding.analyzerView.visibility = View.GONE
        binding.usbFrame.visibility = View.VISIBLE
        showPlaceholder("Conecta el receptor FPV por USB-OTG", "Compatible con receptores UVC de 5.8 GHz (ROTG01/02, Skydroid…)")
        binding.usbTexture.surfaceTexture?.let { uvc.start(it) }
        streamJob = lifecycleScope.launch {
            uvc.state.collect { state -> renderUsbState(state) }
        }
    }

    private fun renderUsbState(state: UsbVideoState) {
        when (state) {
            UsbVideoState.NoDevice -> {
                showPlaceholder("Conecta el receptor FPV por USB-OTG", "Compatible con receptores UVC de 5.8 GHz (ROTG01/02, Skydroid…)")
                setLiveStatus("● SIN RECEPTOR", false)
            }
            is UsbVideoState.WaitingPermission -> {
                showPlaceholder("Permite el acceso a ${state.deviceName}", "Acepta el diálogo de permiso USB")
                setLiveStatus("● ESPERANDO PERMISO", false)
            }
            is UsbVideoState.Opening -> {
                showPlaceholder("Abriendo ${state.deviceName}…", "")
                setLiveStatus("● CONECTANDO", false)
            }
            is UsbVideoState.Streaming -> {
                binding.usbFrame.setAspectRatio(state.width, state.height)
                binding.placeholder.visibility = View.GONE
                setLiveStatus("● EN VIVO · RECEPTOR USB", true)
            }
            is UsbVideoState.Failed -> {
                showPlaceholder("Sin vídeo del receptor", state.message, progress = false)
                setLiveStatus("● ERROR USB", false)
            }
        }
    }

    private val textureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            if (!source.usesAnalyzerStream && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) uvc.start(surface)
        }

        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
            uvc.stop()
            return true
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
            usbFrames++
        }
    }

    /** Pulls frames from the analyzer and reconnects with backoff when the stream drops. */
    private fun startAnalyzerStream() {
        binding.usbFrame.visibility = View.GONE
        binding.analyzerView.visibility = View.VISIBLE
        val config = container.settings.analyzer
        if (!config.isConfigured) {
            showPlaceholder("Analizador IA sin configurar", "Toca aquí para indicar la IP, el token y la huella del certificado", progress = false)
            setLiveStatus("● SIN CONFIGURAR", false)
            return
        }
        val annotated = source == VideoSource.ANALYZER_ANNOTATED
        streamJob = lifecycleScope.launch {
            var backoff = 1_000L
            while (isActive) {
                showPlaceholder("Conectando con el analizador…", "${config.host}:${config.port}")
                setLiveStatus("● CONECTANDO", false)
                try {
                    container.analyzer.frames(config, annotated).collect { bitmap ->
                        if (!binding.analyzerView.hasFrame()) {
                            binding.placeholder.visibility = View.GONE
                            setLiveStatus(if (annotated) "● EN VIVO · ANALIZADOR IA" else "● EN VIVO · VÍDEO ORIGINAL", true)
                        }
                        binding.analyzerView.setFrame(bitmap)
                        backoff = 1_000L
                    }
                    binding.analyzerView.clear()
                    showPlaceholder("El analizador cerró el vídeo", "Reintentando…")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    binding.analyzerView.clear()
                    showPlaceholder("Sin vídeo del analizador", AnalyzerClient.describe(error), progress = false)
                    setLiveStatus("● SIN SEÑAL", false)
                }
                delay(backoff)
                backoff = min(backoff * 2, 10_000L)
            }
        }
    }

    // ---------------------------------------------------------------- HUD

    private fun observeLiveState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    container.live.analyzer.collect { live -> roundTripMs = live.roundTripMs.takeIf { live.link == LinkState.ONLINE } }
                }
                launch {
                    container.live.alerts.collect { alert ->
                        bannerJob?.cancel()
                        binding.tvAlertBanner.text = "⚠  ${alert.severity.label} · ${alert.title}"
                        binding.tvAlertBanner.visibility = View.VISIBLE
                        bannerJob = launch {
                            delay(6_000)
                            binding.tvAlertBanner.visibility = View.GONE
                        }
                    }
                }
                launch {
                    // Once per second: FPS actually shown on screen, latency, flight timer and counts.
                    while (isActive) {
                        renderHud()
                        delay(1_000)
                    }
                }
            }
        }
    }

    private fun renderHud() {
        val fps = if (source.usesAnalyzerStream) binding.analyzerView.takeFrameCount() else usbFrames.also { usbFrames = 0 }
        val latency = roundTripMs?.let { "$it ms" } ?: "--"
        binding.tvTelemetry.text = "FPS %2d  ·  LAT %s  ·  %s".format(fps, latency, Formats.time(System.currentTimeMillis()))

        val flight = container.live.flight.value
        val live = container.live.analyzer.value
        if (flight == null) {
            binding.tvFlightTimer.visibility = View.GONE
            binding.tvCounts.text = "Vuelo no iniciado"
            binding.btnFlight.text = "Iniciar vuelo"
            binding.btnFlight.setCompoundDrawablesRelativeWithIntrinsicBounds(fpv.agroguardian.R.drawable.ic_play, 0, 0, 0)
        } else {
            binding.tvFlightTimer.visibility = View.VISIBLE
            binding.tvFlightTimer.text = "● REC ${Formats.duration(flight.durationMillis())}"
            binding.tvCounts.text = when (live.link) {
                LinkState.ONLINE -> listOf(
                    plural(live.animals, "bovino", "bovinos"),
                    plural(live.people, "persona", "personas"),
                    plural(live.vehicles, "vehículo", "vehículos"),
                ).joinToString(" · ")
                LinkState.OFF -> live.message ?: "Analizador no configurado"
                else -> "Analizador: ${live.message ?: live.link.label.lowercase()}"
            }
            binding.btnFlight.text = "Finalizar"
            binding.btnFlight.setCompoundDrawablesRelativeWithIntrinsicBounds(fpv.agroguardian.R.drawable.ic_stop, 0, 0, 0)
        }
    }

    private fun plural(count: Int, one: String, many: String) = "$count ${if (count == 1) one else many}"

    private fun showPlaceholder(title: String, detail: String, progress: Boolean = true) {
        binding.placeholder.visibility = View.VISIBLE
        binding.placeholderProgress.visibility = if (progress) View.VISIBLE else View.GONE
        binding.tvPlaceholder.text = title
        binding.tvPlaceholderDetail.text = detail
    }

    private fun setLiveStatus(text: String, live: Boolean) {
        binding.tvLiveStatus.text = text
        binding.tvLiveStatus.setTextColor(if (live) 0xFF39FF88.toInt() else 0xFFFF5555.toInt())
    }

    // ---------------------------------------------------------------- actions

    private fun toggleFlight() {
        if (container.live.flight.value != null) {
            AlertDialog.Builder(this)
                .setTitle("¿Finalizar el vuelo?")
                .setMessage("Se guardará la duración y se dejarán de recibir alertas del analizador.")
                .setNegativeButton("Seguir volando", null)
                .setPositiveButton("Finalizar") { _, _ -> FlightService.stop(this) }
                .show()
            return
        }
        // The flight service connects to the analyzer from the background: ask for LAN access first.
        if (container.settings.analyzer.isConfigured && !hasLocalNetworkPermission()) {
            withLocalNetwork(::toggleFlight)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            FlightService.start(this)
        }
    }

    /** Saves the current frame as a manual capture event (the JPEG is stored in the encrypted database). */
    private fun capture() {
        val bitmap: Bitmap? = if (source.usesAnalyzerStream) binding.analyzerView.snapshot()
        else binding.usbTexture.takeIf { it.isAvailable }?.bitmap
        if (bitmap == null) {
            toast("No hay vídeo que capturar")
            return
        }
        val flightId = container.live.flight.value?.id
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.Default) {
                val jpeg = ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    out.toByteArray()
                }
                bitmap.recycle()
                withContext(Dispatchers.IO) {
                    container.events.insert(
                        NewEvent(
                            remoteId = null,
                            flightId = flightId,
                            source = EventSource.MANUAL,
                            category = EventCategory.CAPTURE,
                            label = null,
                            title = "Captura manual",
                            description = source.label,
                            severity = Severity.LOW,
                            confidence = null,
                            objectCount = null,
                            latitude = null,
                            longitude = null,
                            createdAt = System.currentTimeMillis(),
                            snapshot = jpeg,
                            reviewStatus = ReviewStatus.REVIEWED,
                        ),
                    )
                }
            }
            toast(if (saved != null) "Captura guardada en el historial" else "No se pudo guardar la captura")
        }
    }

    private fun chooseSource() {
        val options = VideoSource.entries
        AlertDialog.Builder(this)
            .setTitle("Fuente de vídeo")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(source)) { dialog, which ->
                source = options[which]
                container.settings.videoSource = source
                dialog.dismiss()
                startVideo()
            }
            .setNeutralButton("Configurar analizador") { _, _ -> startActivity(Intent(this, ConnectionActivity::class.java)) }
            .show()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}
