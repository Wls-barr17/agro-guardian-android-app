package fpv.agroguardian.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Date, time and duration formatting in Spanish for the UI and reports. */
object Formats {
    private val spanish: Locale = Locale.Builder().setLanguage("es").setRegion("CO").build()

    fun date(millis: Long): String = SimpleDateFormat("dd/MM/yyyy", spanish).format(Date(millis))
    fun dateTime(millis: Long): String = SimpleDateFormat("dd MMM yyyy, HH:mm", spanish).format(Date(millis))
    fun time(millis: Long): String = SimpleDateFormat("HH:mm", spanish).format(Date(millis))
    fun fileDate(millis: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

    /** ISO 8601 in UTC, for CSV exports that other tools will parse. */
    fun isoDateTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))

    /** 08:42 or 1:08:42. */
    fun duration(millis: Long): String {
        val total = (millis / 1000).coerceAtLeast(0)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }

    /** "hace 5 min", "hace 3 h", "hace 2 d". */
    fun relative(millis: Long, now: Long = System.currentTimeMillis()): String {
        val minutes = ((now - millis) / 60_000).coerceAtLeast(0)
        return when {
            minutes < 1 -> "ahora"
            minutes < 60 -> "hace $minutes min"
            minutes < 24 * 60 -> "hace ${minutes / 60} h"
            else -> "hace ${minutes / (24 * 60)} d"
        }
    }

    fun coordinates(latitude: Double?, longitude: Double?): String {
        if (latitude == null || longitude == null) return "Coordenadas no disponibles"
        return String.format(
            Locale.US, "%.4f° %s  %.4f° %s",
            kotlin.math.abs(latitude), if (latitude >= 0) "N" else "S",
            kotlin.math.abs(longitude), if (longitude >= 0) "E" else "O",
        )
    }
}
