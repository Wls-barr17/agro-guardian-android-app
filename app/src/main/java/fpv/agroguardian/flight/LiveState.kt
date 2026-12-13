package fpv.agroguardian.flight

import fpv.agroguardian.data.DetectionEvent
import fpv.agroguardian.data.Flight
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class LinkState(val label: String) {
    OFF("SIN CONEXIÓN"),
    CONNECTING("CONECTANDO"),
    ONLINE("EN LÍNEA"),
    ERROR("ERROR"),
}

/** Live numbers from the analyzer, as last reported over the WebSocket. */
data class AnalyzerLive(
    val link: LinkState = LinkState.OFF,
    val message: String? = null,
    val model: String? = null,
    val serverVersion: String? = null,
    val serverFps: Double = 0.0,
    val inferenceMs: Double = 0.0,
    val roundTripMs: Long? = null,
    val animals: Int = 0,
    val people: Int = 0,
    val vehicles: Int = 0,
    val updatedAt: Long = 0,
)

/**
 * In-memory state shared between the flight service and the screens. Nothing here is persisted:
 * the database is the record; this is only what is happening right now.
 */
class LiveState {
    private val _analyzer = MutableStateFlow(AnalyzerLive())
    val analyzer: StateFlow<AnalyzerLive> = _analyzer.asStateFlow()

    private val _flight = MutableStateFlow<Flight?>(null)
    /** The flight in progress, or null when on the ground. */
    val flight: StateFlow<Flight?> = _flight.asStateFlow()

    private val _alertsThisFlight = MutableStateFlow(0)
    val alertsThisFlight: StateFlow<Int> = _alertsThisFlight.asStateFlow()

    private val _alerts = MutableSharedFlow<DetectionEvent>(extraBufferCapacity = 16)
    /** Each new HIGH/CRITICAL detection, for the overlay banner on the video screen. */
    val alerts: SharedFlow<DetectionEvent> = _alerts.asSharedFlow()

    fun updateAnalyzer(transform: (AnalyzerLive) -> AnalyzerLive) = _analyzer.update(transform)

    fun setFlight(flight: Flight?) {
        _flight.value = flight
        if (flight == null) _alertsThisFlight.value = 0
    }

    fun onAlert(event: DetectionEvent) {
        _alertsThisFlight.update { it + 1 }
        _alerts.tryEmit(event)
    }
}
