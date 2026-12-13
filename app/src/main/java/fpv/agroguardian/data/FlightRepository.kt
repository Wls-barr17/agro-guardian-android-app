package fpv.agroguardian.data

import android.content.ContentValues
import android.database.Cursor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Flight sessions: one row from "Iniciar vuelo" to "Finalizar vuelo". */
class FlightRepository(private val database: AppDatabase) {

    fun start(userId: Long?, source: VideoSource, analyzerHost: String?, isDemo: Boolean = false, startedAt: Long = System.currentTimeMillis()): Flight {
        val code = "VUELO-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(startedAt))
        val id = database.writableDatabase.insertOrThrow(
            "flights",
            null,
            ContentValues().apply {
                put("code", code)
                putNullable("user_id", userId)
                put("video_source", source.name)
                putNullable("analyzer_host", analyzerHost)
                put("started_at", startedAt)
                put("is_demo", if (isDemo) 1 else 0)
            },
        )
        return requireNotNull(get(id))
    }

    fun finish(id: Long, endedAt: Long = System.currentTimeMillis()) {
        database.writableDatabase.update(
            "flights",
            ContentValues().apply { put("ended_at", endedAt) },
            "id = ? AND ended_at IS NULL",
            arrayOf(id.toString()),
        )
    }

    /** Keeps the peak number of animals and people seen at once during the flight. */
    fun recordCounts(id: Long, animals: Int, people: Int) {
        database.writableDatabase.execSQL(
            "UPDATE flights SET max_animals = MAX(max_animals, ?), max_people = MAX(max_people, ?) WHERE id = ?",
            arrayOf<Any>(animals, people, id),
        )
    }

    fun incrementAlerts(id: Long) {
        database.writableDatabase.execSQL(
            "UPDATE flights SET alert_count = alert_count + 1 WHERE id = ?",
            arrayOf<Any>(id),
        )
    }

    /**
     * Closes flights left open by a crash or a killed process, so they do not count as "in flight"
     * forever. Their end time is the last event recorded, or the start time.
     */
    fun closeOrphans() {
        database.writableDatabase.execSQL(
            "UPDATE flights SET ended_at = COALESCE((SELECT MAX(created_at) FROM events WHERE flight_id = flights.id), started_at) " +
                "WHERE ended_at IS NULL",
        )
    }

    fun get(id: Long): Flight? =
        database.readableDatabase.rawQuery("SELECT $COLUMNS FROM flights WHERE id = ?", arrayOf(id.toString()))
            .use { it.toFlights().firstOrNull() }

    fun latest(): Flight? =
        database.readableDatabase.rawQuery("SELECT $COLUMNS FROM flights ORDER BY started_at DESC LIMIT 1", emptyArray<String>())
            .use { it.toFlights().firstOrNull() }

    fun between(from: Long, to: Long): List<Flight> =
        database.readableDatabase.rawQuery(
            "SELECT $COLUMNS FROM flights WHERE started_at >= ? AND started_at <= ? ORDER BY started_at ASC",
            arrayOf(from.toString(), to.toString()),
        ).use { it.toFlights() }

    fun count(): Int =
        database.readableDatabase.rawQuery("SELECT COUNT(*) FROM flights", emptyArray<String>())
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun deleteDemo() {
        database.writableDatabase.delete("flights", "is_demo = 1", emptyArray<String>())
    }

    private fun Cursor.toFlights(): List<Flight> = buildList {
        while (moveToNext()) {
            add(
                Flight(
                    id = getLong(0),
                    code = getString(1),
                    videoSource = VideoSource.parse(getString(2)),
                    analyzerHost = getStringOrNull(3),
                    startedAt = getLong(4),
                    endedAt = getLongOrNull(5),
                    maxAnimals = getInt(6),
                    maxPeople = getInt(7),
                    alertCount = getInt(8),
                    isDemo = getInt(9) == 1,
                ),
            )
        }
    }

    private companion object {
        const val COLUMNS = "id, code, video_source, analyzer_host, started_at, ended_at, max_animals, max_people, alert_count, is_demo"
    }
}
