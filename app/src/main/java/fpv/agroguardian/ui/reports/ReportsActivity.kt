package fpv.agroguardian.ui.reports

import android.app.DatePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import fpv.agroguardian.R
import fpv.agroguardian.data.EventFilter
import fpv.agroguardian.databinding.ActivityReportsBinding
import fpv.agroguardian.databinding.ItemReportBinding
import fpv.agroguardian.report.ReportData
import fpv.agroguardian.report.ReportGenerator
import fpv.agroguardian.ui.base.SecureActivity
import fpv.agroguardian.util.Formats
import fpv.agroguardian.util.applySystemBarPadding
import fpv.agroguardian.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Builds PDF or CSV reports for a date range and saves them where the user chooses
 * (Storage Access Framework): the app needs no storage permission and never writes to shared
 * storage on its own.
 */
class ReportsActivity : SecureActivity() {
    private lateinit var binding: ActivityReportsBinding
    private val start = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -30); startOfDay() }
    private val end = Calendar.getInstance().apply { startOfDay() }
    private var pendingFormat = "PDF"

    private val createPdf = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        uri?.let { write(it, "PDF") }
    }
    private val createCsv = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { write(it, "CSV") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isReady) return
        binding = ActivityReportsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarPadding()
        bindBottomNavigation(ReportsActivity::class.java)

        binding.btnStartDate.setOnClickListener { pickDate(start) }
        binding.btnEndDate.setOnClickListener { pickDate(end) }
        binding.reportFormat.setOnCheckedChangeListener { _, _ -> updateSummary() }
        binding.btnGenerateReport.setOnClickListener { requestReport() }
        updateSummary()
    }

    override fun onResume() {
        super.onResume()
        if (isReady) loadHistory()
    }

    private fun pickDate(target: Calendar) {
        DatePickerDialog(this, { _, year, month, day ->
            target.set(year, month, day)
            target.startOfDay()
            updateSummary()
        }, target.get(Calendar.YEAR), target.get(Calendar.MONTH), target.get(Calendar.DAY_OF_MONTH)).show()
    }

    private val rangeFrom get() = start.timeInMillis
    private val rangeTo get() = end.timeInMillis + DAY_MS - 1

    private fun updateSummary() {
        binding.btnStartDate.text = Formats.date(rangeFrom)
        binding.btnEndDate.text = Formats.date(end.timeInMillis)
        val pdf = binding.reportFormat.checkedRadioButtonId == R.id.radioPdf
        binding.switchSnapshots.visibility = if (pdf) View.VISIBLE else View.GONE
        lifecycleScope.launch {
            val (events, flights) = withContext(Dispatchers.IO) {
                container.events.find(EventFilter(from = rangeFrom, to = rangeTo, limit = 100_000)).size to
                    container.flights.between(rangeFrom, rangeTo).size
            }
            binding.reportSummary.text = if (rangeFrom > rangeTo) "La fecha inicial debe ser anterior a la final."
            else "Periodo: ${Formats.date(rangeFrom)} a ${Formats.date(end.timeInMillis)}\n" +
                "Detecciones: $events  ·  Vuelos: $flights  ·  Formato: ${if (pdf) "PDF" else "CSV"}"
        }
    }

    private fun requestReport() {
        if (rangeFrom > rangeTo) {
            toast("La fecha inicial debe ser anterior a la final")
            return
        }
        val pdf = binding.reportFormat.checkedRadioButtonId == R.id.radioPdf
        pendingFormat = if (pdf) "PDF" else "CSV"
        val name = "agro-guardian-${Formats.fileDate(rangeFrom)}_${Formats.fileDate(end.timeInMillis)}"
        if (pdf) createPdf.launch("$name.pdf") else createCsv.launch("$name.csv")
    }

    private fun write(uri: Uri, format: String) {
        val includeSnapshots = binding.switchSnapshots.isChecked
        binding.btnGenerateReport.isEnabled = false
        binding.btnGenerateReport.text = "Generando…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // Keep read access to the chosen file so "Reportes anteriores" can open it later.
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val data = ReportData(
                        from = rangeFrom,
                        to = rangeTo,
                        generatedBy = container.users.profile(userId)?.username.orEmpty(),
                        flights = container.flights.between(rangeFrom, rangeTo),
                        events = container.events.find(EventFilter(from = rangeFrom, to = rangeTo, limit = 100_000)),
                    )
                    val generator = ReportGenerator(container.events)
                    contentResolver.openOutputStream(uri, "wt")?.use { output ->
                        if (format == "PDF") generator.writePdf(data, includeSnapshots, output) else generator.writeCsv(data, output)
                    } ?: error("No se pudo abrir el archivo de destino")
                    container.reports.add(userId, format, rangeFrom, rangeTo, data.events.size, data.flights.size, uri.toString())
                    container.audit.record(userId, "REPORT_EXPORTED", "$format ${data.events.size} eventos")
                }
            }
            binding.btnGenerateReport.isEnabled = true
            binding.btnGenerateReport.text = "Generar y guardar"
            result.onSuccess {
                toast("Reporte guardado")
                loadHistory()
            }.onFailure { toast("No se pudo generar el reporte", long = true) }
        }
    }

    private fun loadHistory() {
        lifecycleScope.launch {
            val reports = withContext(Dispatchers.IO) { container.reports.recent() }
            binding.reportHistory.removeAllViews()
            if (reports.isEmpty()) {
                val row = ItemReportBinding.inflate(layoutInflater, binding.reportHistory, true)
                row.title.text = "Sin reportes"
                row.subtitle.text = "Los reportes generados aparecerán aquí."
                row.btnOpen.visibility = View.GONE
                return@launch
            }
            reports.forEach { report ->
                val row = ItemReportBinding.inflate(layoutInflater, binding.reportHistory, true)
                row.title.text = "Reporte ${report.format} · ${Formats.date(report.rangeStart)} → ${Formats.date(report.rangeEnd)}"
                row.subtitle.text = "${report.eventCount} detecciones · ${report.flightCount} vuelos · ${Formats.dateTime(report.createdAt)}"
                row.icon.setColorFilter(getColor(if (report.format == "PDF") R.color.alert_red else R.color.accent_green))
                row.root.setOnClickListener { open(report.uri, report.format) }
            }
        }
    }

    /** Opens a saved report with another app, granting read access to that one file only. */
    private fun open(uri: String, format: String) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(uri), if (format == "PDF") "application/pdf" else "text/csv")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(intent, "Abrir reporte"))
        } catch (error: ActivityNotFoundException) {
            toast("No hay una aplicación para abrir este archivo")
        } catch (error: SecurityException) {
            toast("El archivo ya no está disponible")
        }
    }

    private fun Calendar.startOfDay() {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
