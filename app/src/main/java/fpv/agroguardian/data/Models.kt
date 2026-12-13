package fpv.agroguardian.data

/** What a detection is about. The analyzer sends the English name; the UI shows [label]. */
enum class EventCategory(val label: String) {
    ANIMAL("Bovinos"),
    PERSON("Persona"),
    VEHICLE("Vehículo"),
    INTRUSION("Intrusión"),
    CAPTURE("Captura"),
    OTHER("Otro");

    companion object {
        fun parse(value: String?): EventCategory =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: OTHER
    }
}

enum class Severity(val label: String, val rank: Int) {
    LOW("BAJO", 0),
    MEDIUM("MEDIO", 1),
    HIGH("ALTO", 2),
    CRITICAL("CRÍTICO", 3);

    /** HIGH and CRITICAL detections count as alerts: they are notified and shown as "active alerts". */
    val isAlert: Boolean get() = rank >= HIGH.rank

    companion object {
        fun parse(value: String?): Severity =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: LOW
    }
}

enum class ReviewStatus(val label: String) {
    PENDING("PENDIENTE"),
    REVIEWED("REVISADO"),
    DISMISSED("DESCARTADO");

    companion object {
        fun parse(value: String?): ReviewStatus =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: PENDING
    }
}

/** Where a stored event came from. */
enum class EventSource { ANALYZER, MANUAL, DEMO }

/** Where the live video on the video screen comes from. */
enum class VideoSource(val label: String) {
    USB_RECEIVER("Receptor USB (UVC)"),
    ANALYZER_ANNOTATED("Analizador IA · vídeo analizado"),
    ANALYZER_RAW("Analizador IA · vídeo original");

    val usesAnalyzerStream: Boolean get() = this != USB_RECEIVER

    companion object {
        fun parse(value: String?): VideoSource =
            entries.firstOrNull { it.name == value } ?: USB_RECEIVER
    }
}

enum class ThemeMode { LIGHT, DARK, SYSTEM }

data class UserProfile(
    val id: Long,
    val fullName: String,
    val username: String,
    val email: String,
    val photo: ByteArray?,
)

data class DetectionEvent(
    val id: Long,
    val remoteId: String?,
    val flightId: Long?,
    val source: EventSource,
    val category: EventCategory,
    val label: String?,
    val title: String,
    val description: String?,
    val severity: Severity,
    val confidence: Double?,
    val objectCount: Int?,
    val reviewStatus: ReviewStatus,
    val latitude: Double?,
    val longitude: Double?,
    val createdAt: Long,
    val reviewedAt: Long?,
    val hasSnapshot: Boolean,
    val isDemo: Boolean,
)

/** A detection that has not been stored yet (from the analyzer, a manual capture or demo data). */
data class NewEvent(
    val remoteId: String?,
    val flightId: Long?,
    val source: EventSource,
    val category: EventCategory,
    val label: String?,
    val title: String,
    val description: String?,
    val severity: Severity,
    val confidence: Double?,
    val objectCount: Int?,
    val latitude: Double?,
    val longitude: Double?,
    val createdAt: Long,
    val snapshot: ByteArray?,
    val reviewStatus: ReviewStatus = ReviewStatus.PENDING,
    val isDemo: Boolean = false,
)

data class Flight(
    val id: Long,
    val code: String,
    val videoSource: VideoSource,
    val analyzerHost: String?,
    val startedAt: Long,
    val endedAt: Long?,
    val maxAnimals: Int,
    val maxPeople: Int,
    val alertCount: Int,
    val isDemo: Boolean,
) {
    val isActive: Boolean get() = endedAt == null
    fun durationMillis(now: Long = System.currentTimeMillis()): Long = (endedAt ?: now) - startedAt
}

data class ReportRecord(
    val id: Long,
    val format: String,
    val rangeStart: Long,
    val rangeEnd: Long,
    val eventCount: Int,
    val flightCount: Int,
    val uri: String,
    val createdAt: Long,
)

data class AuditEntry(val action: String, val detail: String?, val createdAt: Long)

/** Filters of the event history screen. */
data class EventFilter(
    val category: CategoryFilter = CategoryFilter.ALL,
    val review: ReviewStatus? = null,
    val search: String = "",
    val from: Long? = null,
    val to: Long? = null,
    val limit: Int = 500,
)

enum class CategoryFilter(val label: String) {
    ALL("Todos"),
    ALERTS("Alertas"),
    ANIMALS("Bovinos"),
    PEOPLE("Personas"),
    VEHICLES("Vehículos"),
    CAPTURES("Capturas"),
}
