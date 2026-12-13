package fpv.agroguardian.report

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import fpv.agroguardian.data.DetectionEvent
import fpv.agroguardian.data.EventRepository
import fpv.agroguardian.data.Flight
import fpv.agroguardian.data.ReviewStatus
import fpv.agroguardian.data.Severity
import fpv.agroguardian.util.Formats
import java.io.OutputStream

/** Everything a report covers: one date range, its flights and its events. */
data class ReportData(
    val from: Long,
    val to: Long,
    val generatedBy: String,
    val flights: List<Flight>,
    val events: List<DetectionEvent>,
)

/** Writes [ReportData] as CSV or as an A4 PDF (with optional detection snapshots). */
class ReportGenerator(private val eventRepository: EventRepository) {

    fun writeCsv(data: ReportData, output: OutputStream) {
        val writer = output.bufferedWriter(Charsets.UTF_8)
        // UTF-8 byte order mark so Excel shows accents correctly.
        writer.write("\uFEFF")
        writer.write(
            CsvWriter.row(
                listOf(
                    "id", "fecha", "vuelo_id", "categoria", "clase", "titulo", "descripcion", "severidad",
                    "confianza", "cantidad", "estado_revision", "latitud", "longitud", "origen", "demo",
                ),
            ),
        )
        data.events.forEach { event ->
            writer.write(
                CsvWriter.row(
                    listOf(
                        event.id, Formats.isoDateTime(event.createdAt), event.flightId, event.category.name, event.label,
                        event.title, event.description, event.severity.name, event.confidence, event.objectCount,
                        event.reviewStatus.name, event.latitude, event.longitude, event.source.name, if (event.isDemo) 1 else 0,
                    ),
                ),
            )
        }
        writer.write("\r\n")
        writer.write(CsvWriter.row(listOf("vuelo_id", "codigo", "inicio", "fin", "duracion_s", "fuente_video", "max_bovinos", "max_personas", "alertas", "demo")))
        data.flights.forEach { flight ->
            writer.write(
                CsvWriter.row(
                    listOf(
                        flight.id, flight.code, Formats.isoDateTime(flight.startedAt), flight.endedAt?.let(Formats::isoDateTime),
                        flight.durationMillis() / 1000, flight.videoSource.name, flight.maxAnimals, flight.maxPeople,
                        flight.alertCount, if (flight.isDemo) 1 else 0,
                    ),
                ),
            )
        }
        writer.flush()
    }

    fun writePdf(data: ReportData, includeSnapshots: Boolean, output: OutputStream) {
        val document = PdfDocument()
        try {
            PdfPages(document, data).apply {
                header()
                summary()
                flightsTable()
                eventsTable()
                if (includeSnapshots) snapshots()
                finish()
            }
            document.writeTo(output)
        } finally {
            document.close()
        }
    }

    /** Lays out A4 pages (595 × 842 pt) top to bottom, starting a new page when one fills up. */
    private inner class PdfPages(private val document: PdfDocument, private val data: ReportData) {
        private val width = 595
        private val height = 842
        private val margin = 40f
        private val contentWidth = width - 2 * margin
        private var pageNumber = 0
        private lateinit var page: PdfDocument.Page
        private lateinit var canvas: Canvas
        private var y = 0f

        private val green = Color.rgb(0, 143, 32)
        private val dark = Color.rgb(23, 32, 25)
        private val muted = Color.rgb(95, 107, 97)
        private val border = Color.rgb(220, 227, 220)
        private val tint = Color.rgb(228, 243, 231)

        private val title = text(20f, dark, bold = true)
        private val h2 = text(13f, dark, bold = true)
        private val body = text(9.5f, dark)
        private val small = text(8.5f, muted)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        init { newPage() }

        fun header() {
            fill.color = green
            canvas.drawRect(0f, 0f, width.toFloat(), 6f, fill)
            canvas.drawText("Agro Guardian · Reporte de monitoreo", margin, y + 20f, title)
            y += 34f
            canvas.drawText(
                "Periodo: ${Formats.date(data.from)} – ${Formats.date(data.to)}   ·   Generado: ${Formats.dateTime(System.currentTimeMillis())} por ${data.generatedBy}",
                margin, y, small,
            )
            y += 22f
        }

        fun summary() {
            val alerts = data.events.count { it.severity.isAlert }
            val pending = data.events.count { it.severity.isAlert && it.reviewStatus == ReviewStatus.PENDING }
            val peakAnimals = data.flights.maxOfOrNull { it.maxAnimals } ?: 0
            val flightMinutes = data.flights.sumOf { it.durationMillis() } / 60_000
            val boxes = listOf(
                "Vuelos" to data.flights.size.toString(),
                "Minutos de vuelo" to flightMinutes.toString(),
                "Detecciones" to data.events.size.toString(),
                "Alertas (pend.)" to "$alerts ($pending)",
                "Máx. bovinos" to peakAnimals.toString(),
            )
            val gap = 8f
            val boxWidth = (contentWidth - gap * (boxes.size - 1)) / boxes.size
            boxes.forEachIndexed { index, (label, value) ->
                val left = margin + index * (boxWidth + gap)
                fill.color = tint
                canvas.drawRoundRect(RectF(left, y, left + boxWidth, y + 52f), 8f, 8f, fill)
                canvas.drawText(label, left + 8f, y + 16f, small)
                canvas.drawText(value, left + 8f, y + 40f, text(17f, dark, bold = true))
            }
            y += 70f
            if (data.events.any { it.isDemo } || data.flights.any { it.isDemo }) {
                canvas.drawText("Incluye datos de ejemplo (DEMO).", margin, y, small)
                y += 16f
            }
        }

        fun flightsTable() {
            section("Vuelos")
            if (data.flights.isEmpty()) return emptyLine("No hay vuelos en el periodo.")
            val columns = listOf(0.26f, 0.2f, 0.12f, 0.2f, 0.11f, 0.11f)
            tableRow(columns, listOf("Código", "Inicio", "Duración", "Fuente", "Bovinos", "Alertas"), header = true)
            data.flights.forEach { flight ->
                tableRow(
                    columns,
                    listOf(
                        flight.code + if (flight.isDemo) " (DEMO)" else "",
                        Formats.dateTime(flight.startedAt),
                        Formats.duration(flight.durationMillis()),
                        if (flight.videoSource.usesAnalyzerStream) "Analizador" else "Receptor USB",
                        flight.maxAnimals.toString(),
                        flight.alertCount.toString(),
                    ),
                )
            }
            y += 12f
        }

        fun eventsTable() {
            section("Detecciones y alertas")
            if (data.events.isEmpty()) return emptyLine("No hay detecciones en el periodo.")
            val columns = listOf(0.17f, 0.37f, 0.13f, 0.11f, 0.22f)
            tableRow(columns, listOf("Fecha", "Detección", "Severidad", "Confianza", "Estado"), header = true)
            data.events.sortedBy { it.createdAt }.forEach { event ->
                tableRow(
                    columns,
                    listOf(
                        Formats.dateTime(event.createdAt),
                        event.title + (event.description?.let { "\n$it" } ?: "") + if (event.isDemo) " (DEMO)" else "",
                        event.severity.label,
                        event.confidence?.let { "${(it * 100).toInt()} %" } ?: "—",
                        event.reviewStatus.label,
                    ),
                    severity = event.severity,
                )
            }
            y += 12f
        }

        /** Adds up to 12 snapshots of alerts (newest first), two per row, decoded one at a time. */
        fun snapshots() {
            val withImages = data.events.filter { it.hasSnapshot }.sortedByDescending { it.severity.rank * 1e13 + it.createdAt }.take(12)
            if (withImages.isEmpty()) return
            section("Capturas de detecciones")
            val cellWidth = (contentWidth - 12f) / 2
            val imageHeight = cellWidth * 0.75f
            withImages.chunked(2).forEach { pair ->
                ensureSpace(imageHeight + 30f)
                pair.forEachIndexed { index, event ->
                    val left = margin + index * (cellWidth + 12f)
                    val jpeg = eventRepository.snapshot(event.id) ?: return@forEachIndexed
                    val bitmap = decodeScaled(jpeg, 640) ?: return@forEachIndexed
                    canvas.drawBitmap(bitmap, null, RectF(left, y, left + cellWidth, y + imageHeight), null)
                    bitmap.recycle()
                    canvas.drawText(event.title.take(48), left, y + imageHeight + 12f, body)
                    canvas.drawText("${Formats.dateTime(event.createdAt)} · ${event.severity.label}", left, y + imageHeight + 23f, small)
                }
                y += imageHeight + 34f
            }
        }

        fun finish() {
            footer()
            document.finishPage(page)
        }

        private fun section(name: String) {
            ensureSpace(48f)
            canvas.drawText(name, margin, y + 12f, h2)
            y += 22f
        }

        private fun emptyLine(message: String) {
            canvas.drawText(message, margin, y + 10f, small)
            y += 26f
        }

        private fun tableRow(columns: List<Float>, cells: List<String>, header: Boolean = false, severity: Severity? = null) {
            val paint = if (header) text(9f, muted, bold = true) else body
            val layouts = cells.mapIndexed { index, value ->
                staticLayout(value, paint, (columns[index] * contentWidth - 8f).toInt())
            }
            val rowHeight = (layouts.maxOf { it.height } + 10f).coerceAtLeast(20f)
            ensureSpace(rowHeight)
            if (header) {
                fill.color = tint
                canvas.drawRect(margin, y, margin + contentWidth, y + rowHeight, fill)
            }
            var x = margin
            layouts.forEachIndexed { index, layout ->
                if (index == 2 && severity != null) {
                    fill.color = severityColor(severity)
                    canvas.drawCircle(x + 3f, y + 10f, 3f, fill)
                    canvas.save()
                    canvas.translate(x + 10f, y + 5f)
                } else {
                    canvas.save()
                    canvas.translate(x + 2f, y + 5f)
                }
                layout.draw(canvas)
                canvas.restore()
                x += columns[index] * contentWidth
            }
            fill.color = border
            canvas.drawRect(margin, y + rowHeight - 0.5f, margin + contentWidth, y + rowHeight, fill)
            y += rowHeight
        }

        /** Starts a new page when [needed] points do not fit. Returns true if it did. */
        private fun ensureSpace(needed: Float): Boolean {
            if (y + needed <= height - margin - 20f) return false
            footer()
            document.finishPage(page)
            newPage()
            return true
        }

        private fun newPage() {
            pageNumber++
            page = document.startPage(PdfDocument.PageInfo.Builder(width, height, pageNumber).create())
            canvas = page.canvas
            y = margin
        }

        private fun footer() {
            canvas.drawText("Agro Guardian · Documento generado localmente · Página $pageNumber", margin, height - 24f, small)
        }

        private fun severityColor(severity: Severity) = when (severity) {
            Severity.CRITICAL -> Color.rgb(201, 31, 50)
            Severity.HIGH -> Color.rgb(230, 81, 0)
            Severity.MEDIUM -> Color.rgb(196, 140, 0)
            Severity.LOW -> green
        }

        private fun text(size: Float, color: Int, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

        @Suppress("DEPRECATION")
        private fun staticLayout(value: String, paint: TextPaint, width: Int): StaticLayout =
            StaticLayout.Builder.obtain(value, 0, value.length, paint, width.coerceAtLeast(10))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(4)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .build()
    }

    private fun decodeScaled(jpeg: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide || bounds.outHeight / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
