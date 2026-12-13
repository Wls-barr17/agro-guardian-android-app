package fpv.agroguardian.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE

/** Detections and alerts, with their snapshot JPEGs stored as BLOBs in the encrypted database. */
class EventRepository(private val database: AppDatabase) {

    /**
     * Inserts an event. Analyzer events carry a `remoteId`; inserting the same one twice (for
     * example after a reconnect replays recent alerts) is ignored and returns null.
     */
    fun insert(event: NewEvent): Long? {
        val values = ContentValues().apply {
            putNullable("remote_id", event.remoteId)
            putNullable("flight_id", event.flightId)
            put("source", event.source.name)
            put("category", event.category.name)
            putNullable("label", event.label)
            put("title", event.title)
            putNullable("description", event.description)
            put("severity", event.severity.name)
            putNullable("confidence", event.confidence)
            putNullable("object_count", event.objectCount)
            put("review_status", event.reviewStatus.name)
            putNullable("latitude", event.latitude)
            putNullable("longitude", event.longitude)
            put("created_at", event.createdAt)
            if (event.snapshot == null) putNull("snapshot") else put("snapshot", event.snapshot)
            put("is_demo", if (event.isDemo) 1 else 0)
        }
        val id = database.writableDatabase.insertWithOnConflict("events", null, values, CONFLICT_IGNORE)
        return id.takeIf { it > 0 }
    }

    fun attachSnapshot(eventId: Long, jpeg: ByteArray) {
        database.writableDatabase.update(
            "events",
            ContentValues().apply { put("snapshot", jpeg) },
            "id = ?",
            arrayOf(eventId.toString()),
        )
    }

    fun find(filter: EventFilter): List<DetectionEvent> {
        val where = StringBuilder("1 = 1")
        val args = mutableListOf<String>()
        when (filter.category) {
            CategoryFilter.ALL -> Unit
            CategoryFilter.ALERTS -> where.append(" AND severity IN ('HIGH', 'CRITICAL')")
            CategoryFilter.ANIMALS -> where.append(" AND category = 'ANIMAL'")
            CategoryFilter.PEOPLE -> where.append(" AND category IN ('PERSON', 'INTRUSION')")
            CategoryFilter.VEHICLES -> where.append(" AND category = 'VEHICLE'")
            CategoryFilter.CAPTURES -> where.append(" AND category = 'CAPTURE'")
        }
        filter.review?.let {
            where.append(" AND review_status = ?")
            args += it.name
        }
        if (filter.search.isNotBlank()) {
            // LIKE wildcards typed by the user are escaped so they match literally.
            where.append(" AND (title LIKE ? ESCAPE '\\' OR label LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\')")
            val pattern = "%" + filter.search.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            repeat(3) { args += pattern }
        }
        filter.from?.let {
            where.append(" AND created_at >= ?")
            args += it.toString()
        }
        filter.to?.let {
            where.append(" AND created_at <= ?")
            args += it.toString()
        }
        args += filter.limit.toString()
        return database.readableDatabase.rawQuery(
            "SELECT $COLUMNS FROM events WHERE $where ORDER BY created_at DESC, id DESC LIMIT ?",
            args.toTypedArray(),
        ).use { it.toEvents() }
    }

    fun recent(limit: Int): List<DetectionEvent> = find(EventFilter(limit = limit))

    fun get(id: Long): DetectionEvent? =
        database.readableDatabase.rawQuery("SELECT $COLUMNS FROM events WHERE id = ?", arrayOf(id.toString()))
            .use { it.toEvents().firstOrNull() }

    fun snapshot(id: Long): ByteArray? =
        database.readableDatabase.rawQuery("SELECT snapshot FROM events WHERE id = ?", arrayOf(id.toString()))
            .use { if (it.moveToFirst() && !it.isNull(0)) it.getBlob(0) else null }

    fun setReview(id: Long, status: ReviewStatus): Boolean =
        database.writableDatabase.update(
            "events",
            ContentValues().apply {
                put("review_status", status.name)
                if (status == ReviewStatus.PENDING) putNull("reviewed_at") else put("reviewed_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(id.toString()),
        ) > 0

    fun delete(id: Long): Boolean =
        database.writableDatabase.delete("events", "id = ?", arrayOf(id.toString())) > 0

    /** Pending HIGH/CRITICAL detections: the dashboard's "active alerts". */
    fun pendingAlertCount(): Int = scalar(
        "SELECT COUNT(*) FROM events WHERE review_status = 'PENDING' AND severity IN ('HIGH', 'CRITICAL')",
    )

    fun count(): Int = scalar("SELECT COUNT(*) FROM events")

    fun countForFlight(flightId: Long): Int = database.readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM events WHERE flight_id = ?",
        arrayOf(flightId.toString()),
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun deleteDemo() {
        database.writableDatabase.delete("events", "is_demo = 1", emptyArray<String>())
    }

    private fun scalar(sql: String): Int =
        database.readableDatabase.rawQuery(sql, emptyArray<String>()).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun Cursor.toEvents(): List<DetectionEvent> = buildList {
        while (moveToNext()) {
            add(
                DetectionEvent(
                    id = getLong(0),
                    remoteId = getStringOrNull(1),
                    flightId = getLongOrNull(2),
                    source = runCatching { EventSource.valueOf(getString(3)) }.getOrDefault(EventSource.ANALYZER),
                    category = EventCategory.parse(getString(4)),
                    label = getStringOrNull(5),
                    title = getString(6),
                    description = getStringOrNull(7),
                    severity = Severity.parse(getString(8)),
                    confidence = getDoubleOrNull(9),
                    objectCount = getIntOrNull(10),
                    reviewStatus = ReviewStatus.parse(getString(11)),
                    latitude = getDoubleOrNull(12),
                    longitude = getDoubleOrNull(13),
                    createdAt = getLong(14),
                    reviewedAt = getLongOrNull(15),
                    hasSnapshot = getInt(16) == 1,
                    isDemo = getInt(17) == 1,
                ),
            )
        }
    }

    private companion object {
        /** The snapshot BLOB is never loaded in lists; only a flag saying whether it exists. */
        const val COLUMNS = "id, remote_id, flight_id, source, category, label, title, description, severity, " +
            "confidence, object_count, review_status, latitude, longitude, created_at, reviewed_at, " +
            "snapshot IS NOT NULL, is_demo"
    }
}

internal fun ContentValues.putNullable(key: String, value: Any?) {
    when (value) {
        null -> putNull(key)
        is String -> put(key, value)
        is Int -> put(key, value)
        is Long -> put(key, value)
        is Double -> put(key, value)
        else -> error("Unsupported type for $key")
    }
}
