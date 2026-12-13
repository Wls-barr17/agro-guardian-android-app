package fpv.agroguardian.data

import android.content.ContentValues

/**
 * Append-only log of security-relevant actions: logins, failed attempts, lockouts, password
 * changes, report exports and data resets. Kept to the last [MAX_ROWS] entries.
 */
class AuditLog(private val database: AppDatabase) {

    fun record(userId: Long?, action: String, detail: String?) {
        val db = database.writableDatabase
        db.insert(
            "audit_log",
            null,
            ContentValues().apply {
                if (userId == null) putNull("user_id") else put("user_id", userId)
                put("action", action)
                if (detail == null) putNull("detail") else put("detail", detail.take(200))
                put("created_at", System.currentTimeMillis())
            },
        )
        db.delete(
            "audit_log",
            "id NOT IN (SELECT id FROM audit_log ORDER BY id DESC LIMIT $MAX_ROWS)",
            emptyArray<String>(),
        )
    }

    fun recent(userId: Long, limit: Int = 20): List<AuditEntry> =
        database.readableDatabase.rawQuery(
            "SELECT action, detail, created_at FROM audit_log WHERE user_id = ? ORDER BY id DESC LIMIT ?",
            arrayOf(userId.toString(), limit.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(AuditEntry(cursor.getString(0), cursor.getStringOrNull(1), cursor.getLong(2)))
                }
            }
        }

    private companion object {
        const val MAX_ROWS = 1000
    }
}
