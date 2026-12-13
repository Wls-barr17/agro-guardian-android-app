package fpv.agroguardian.analyzer

import fpv.agroguardian.data.EventCategory
import fpv.agroguardian.data.Severity
import org.json.JSONException
import org.json.JSONObject

/**
 * Messages the PC analyzer sends over the `/api/v1/events` WebSocket (see `analyzer-bridge/PROTOCOL.md`).
 *
 * Everything coming from the network is treated as untrusted: unknown types are ignored, sizes and
 * lengths are capped, numbers are range-checked, and a snapshot path is accepted only if it points
 * to the analyzer's own snapshot endpoint.
 */
sealed interface AnalyzerMessage {
    data class Hello(val serverVersion: String, val model: String, val source: String) : AnalyzerMessage

    data class Stats(
        val fps: Double,
        val inferenceMs: Double,
        val animals: Int,
        val people: Int,
        val vehicles: Int,
    ) : AnalyzerMessage

    data class Alert(
        val id: String,
        val timestampMillis: Long,
        val category: EventCategory,
        val label: String,
        val confidence: Double,
        val severity: Severity,
        val title: String,
        val description: String?,
        val count: Int?,
        val latitude: Double?,
        val longitude: Double?,
        /** Path on the analyzer, e.g. `/api/v1/snapshots/<id>.jpg`, or null. */
        val snapshotPath: String?,
    ) : AnalyzerMessage

    data class Pong(val sentAtMillis: Long) : AnalyzerMessage
}

object AnalyzerProtocol {
    const val MAX_MESSAGE_CHARS = 16 * 1024
    private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val SNAPSHOT_PATTERN = Regex("^/api/v1/snapshots/[A-Za-z0-9_-]{1,64}\\.jpg$")

    /** Returns null for anything malformed, oversized or unknown. Never throws. */
    fun parse(text: String): AnalyzerMessage? {
        if (text.length > MAX_MESSAGE_CHARS) return null
        return try {
            val json = JSONObject(text)
            when (json.optString("type")) {
                "hello" -> AnalyzerMessage.Hello(
                    serverVersion = json.safeString("server_version", 32) ?: "?",
                    model = json.safeString("model", 64) ?: "?",
                    source = json.safeString("source", 64) ?: "?",
                )
                "stats" -> AnalyzerMessage.Stats(
                    fps = json.optDouble("fps", 0.0).clamp(0.0, 1000.0),
                    inferenceMs = json.optDouble("inference_ms", 0.0).clamp(0.0, 60_000.0),
                    animals = json.optInt("animals", 0).coerceIn(0, 100_000),
                    people = json.optInt("people", 0).coerceIn(0, 100_000),
                    vehicles = json.optInt("vehicles", 0).coerceIn(0, 100_000),
                )
                "alert" -> parseAlert(json)
                "pong" -> AnalyzerMessage.Pong(json.optLong("t", 0L))
                else -> null
            }
        } catch (error: JSONException) {
            null
        }
    }

    private fun parseAlert(json: JSONObject): AnalyzerMessage.Alert? {
        val id = json.optString("id")
        if (!ID_PATTERN.matches(id)) return null
        val seconds = json.optDouble("ts", Double.NaN)
        val now = System.currentTimeMillis()
        // Accept the analyzer's clock only when it is plausible; otherwise use the phone's.
        val timestamp = if (seconds.isFinite()) (seconds * 1000).toLong().takeIf { it in (now - DAY_MS)..(now + 5 * 60_000) } ?: now else now
        val confidence = json.optDouble("confidence", Double.NaN)
        val latitude = json.optDouble("lat", Double.NaN).takeIf { it.isFinite() && it in -90.0..90.0 }
        val longitude = json.optDouble("lon", Double.NaN).takeIf { it.isFinite() && it in -180.0..180.0 }
        val snapshot = json.safeString("snapshot", 128)?.takeIf { SNAPSHOT_PATTERN.matches(it) }
        val category = EventCategory.parse(json.optString("category")).let {
            // A remote analyzer cannot create "manual capture" events.
            if (it == EventCategory.CAPTURE) EventCategory.OTHER else it
        }
        return AnalyzerMessage.Alert(
            id = id,
            timestampMillis = timestamp,
            category = category,
            label = json.safeString("label", 40) ?: category.label,
            confidence = if (confidence.isFinite()) confidence.coerceIn(0.0, 1.0) else 0.0,
            severity = Severity.parse(json.optString("severity")),
            title = json.safeString("title", 120) ?: "Detección: ${category.label}",
            description = json.safeString("description", 500),
            count = if (json.has("count")) json.optInt("count", 0).coerceIn(0, 100_000) else null,
            latitude = if (latitude != null && longitude != null) latitude else null,
            longitude = if (latitude != null && longitude != null) longitude else null,
            snapshotPath = snapshot,
        )
    }

    /** Reads a string, drops control characters and caps its length. */
    private fun JSONObject.safeString(key: String, maxLength: Int): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key).filter { !it.isISOControl() || it == '\n' }.trim()
        return value.take(maxLength).ifEmpty { null }
    }

    private fun Double.clamp(min: Double, max: Double): Double = if (isFinite()) coerceIn(min, max) else min

    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun ping(nowMillis: Long): String = JSONObject().put("type", "ping").put("t", nowMillis).toString()
}
