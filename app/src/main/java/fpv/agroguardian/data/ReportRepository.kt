package fpv.agroguardian.data

import android.content.ContentValues

/** History of exported reports. Only metadata and the document URI are kept, not the file itself. */
class ReportRepository(private val database: AppDatabase) {

    fun add(userId: Long?, format: String, from: Long, to: Long, events: Int, flights: Int, uri: String): Long =
        database.writableDatabase.insertOrThrow(
            "reports",
            null,
            ContentValues().apply {
                putNullable("user_id", userId)
                put("format", format)
                put("range_start", from)
                put("range_end", to)
                put("event_count", events)
                put("flight_count", flights)
                put("uri", uri)
                put("created_at", System.currentTimeMillis())
            },
        )

    fun recent(limit: Int = 30): List<ReportRecord> =
        database.readableDatabase.rawQuery(
            "SELECT id, format, range_start, range_end, event_count, flight_count, uri, created_at " +
                "FROM reports ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ReportRecord(
                            id = cursor.getLong(0),
                            format = cursor.getString(1),
                            rangeStart = cursor.getLong(2),
                            rangeEnd = cursor.getLong(3),
                            eventCount = cursor.getInt(4),
                            flightCount = cursor.getInt(5),
                            uri = cursor.getString(6),
                            createdAt = cursor.getLong(7),
                        ),
                    )
                }
            }
        }

    fun delete(id: Long) {
        database.writableDatabase.delete("reports", "id = ?", arrayOf(id.toString()))
    }

    fun count(): Int =
        database.readableDatabase.rawQuery("SELECT COUNT(*) FROM reports", emptyArray<String>())
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }
}
