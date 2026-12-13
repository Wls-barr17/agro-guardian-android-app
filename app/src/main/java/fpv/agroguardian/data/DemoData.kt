package fpv.agroguardian.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream

/**
 * Optional sample flights and detections, so the screens and reports can be tried without a drone.
 * Every row is flagged `is_demo = 1`, labelled "DEMO" in the UI, and removed by "Limpiar datos de ejemplo".
 */
class DemoData(private val events: EventRepository, private val flights: FlightRepository) {

    fun load(userId: Long) {
        val now = System.currentTimeMillis()
        val hour = 60 * 60 * 1000L
        val first = flights.start(userId, VideoSource.ANALYZER_ANNOTATED, "192.168.1.50", isDemo = true, startedAt = now - 26 * hour)
        flights.recordCounts(first.id, 34, 1)
        flights.finish(first.id, first.startedAt + 9 * 60_000 + 42_000)
        val second = flights.start(userId, VideoSource.USB_RECEIVER, null, isDemo = true, startedAt = now - 2 * hour)
        flights.recordCounts(second.id, 41, 2)
        flights.finish(second.id, second.startedAt + 8 * 60_000 + 42_000)

        val samples = listOf(
            Sample(second.id, EventCategory.PERSON, "person", "Persona no autorizada", "Persona cerca del acceso norte", Severity.CRITICAL, 0.91, 1, ReviewStatus.PENDING, 33),
            Sample(second.id, EventCategory.ANIMAL, "cow", "Conteo: 41 bovinos", "Conteo máximo del vuelo en potrero 2", Severity.LOW, 0.88, 41, ReviewStatus.REVIEWED, 30),
            Sample(second.id, EventCategory.VEHICLE, "truck", "Vehículo en camino oeste", "Camioneta detenida junto a la cerca", Severity.HIGH, 0.84, 1, ReviewStatus.PENDING, 25),
            Sample(first.id, EventCategory.PERSON, "person", "Trabajador en corral", "Persona identificada como trabajador", Severity.MEDIUM, 0.79, 1, ReviewStatus.REVIEWED, 60 * 25),
            Sample(first.id, EventCategory.ANIMAL, "cow", "Bovino fuera del potrero", "Animal separado del grupo", Severity.MEDIUM, 0.82, 1, ReviewStatus.PENDING, 60 * 24),
        )
        samples.forEachIndexed { index, sample ->
            val id = events.insert(
                NewEvent(
                    remoteId = "demo-$now-$index",
                    flightId = sample.flightId,
                    source = EventSource.DEMO,
                    category = sample.category,
                    label = sample.label,
                    title = sample.title,
                    description = sample.description,
                    severity = sample.severity,
                    confidence = sample.confidence,
                    objectCount = sample.count,
                    latitude = 6.2340 - index * 0.0015,
                    longitude = -72.3460 + index * 0.0012,
                    createdAt = now - sample.minutesAgo * 60_000L,
                    snapshot = renderSnapshot(sample),
                    reviewStatus = sample.review,
                    isDemo = true,
                ),
            )
            if (id != null && sample.severity.isAlert) flights.incrementAlerts(sample.flightId)
        }
    }

    fun clear() {
        events.deleteDemo()
        flights.deleteDemo()
    }

    /** Draws a simple field-and-box picture so demo events have a snapshot to show and export. */
    private fun renderSnapshot(sample: Sample): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(46, 74, 40))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(70, 104, 52)
        canvas.drawRect(0f, 150f, 320f, 240f, paint)
        val color = when {
            sample.severity.isAlert -> Color.rgb(243, 38, 54)
            sample.category == EventCategory.ANIMAL -> Color.rgb(0, 214, 57)
            else -> Color.rgb(255, 194, 71)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        paint.color = color
        canvas.drawRect(RectF(110f, 80f, 210f, 180f), paint)
        paint.style = Paint.Style.FILL
        canvas.drawRect(110f, 58f, 210f, 80f, paint)
        paint.color = Color.WHITE
        paint.textSize = 15f
        canvas.drawText("${sample.label} ${(sample.confidence * 100).toInt()}%", 116f, 75f, paint)
        canvas.drawText("DEMO", 10f, 230f, paint)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private data class Sample(
        val flightId: Long,
        val category: EventCategory,
        val label: String,
        val title: String,
        val description: String,
        val severity: Severity,
        val confidence: Double,
        val count: Int,
        val review: ReviewStatus,
        val minutesAgo: Int,
    )
}
