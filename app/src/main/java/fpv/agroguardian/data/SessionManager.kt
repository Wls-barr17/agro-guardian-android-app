package fpv.agroguardian.data

import android.content.ContentValues
import fpv.agroguardian.security.Hex
import fpv.agroguardian.security.SecretStore
import java.security.MessageDigest

/**
 * Login sessions backed by random tokens.
 *
 * The device keeps the 256-bit token wrapped by the Keystore ([SecretStore]); the database keeps
 * only its SHA-256. A session ends after [IDLE_TIMEOUT_MS] without use or [ABSOLUTE_TIMEOUT_MS]
 * after login, whichever comes first, and every session of an account is revoked when its
 * password changes.
 */
class SessionManager(
    private val database: AppDatabase,
    private val secrets: SecretStore,
    private val audit: AuditLog,
) {
    @Volatile private var cachedUserId: Long? = null
    @Volatile private var lastTouch = 0L

    fun start(userId: Long) {
        val token = secrets.newRandomBytes(32)
        val now = System.currentTimeMillis()
        database.writableDatabase.insertOrThrow(
            "sessions",
            null,
            ContentValues().apply {
                put("user_id", userId)
                put("token_hash", digest(token))
                put("created_at", now)
                put("last_seen_at", now)
                put("expires_at", now + ABSOLUTE_TIMEOUT_MS)
            },
        )
        secrets.saveSessionToken(token)
        token.fill(0)
        cachedUserId = userId
        lastTouch = now
    }

    /** Returns the logged-in user, or null when there is no valid session. Also refreshes the idle timer. */
    fun currentUserId(): Long? {
        val now = System.currentTimeMillis()
        cachedUserId?.let { cached ->
            // Avoid a database write on every screen: refresh the idle timer at most once a minute.
            if (now - lastTouch < 60_000L) return cached
        }
        val token = secrets.sessionToken() ?: return null.also { cachedUserId = null }
        val hash = digest(token)
        token.fill(0)
        val session = database.readableDatabase.rawQuery(
            "SELECT id, user_id, last_seen_at, expires_at FROM sessions WHERE token_hash = ?",
            arrayOf(hash),
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else SessionRow(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2), cursor.getLong(3))
        }
        if (session == null || session.expiresAt <= now || now - session.lastSeenAt > IDLE_TIMEOUT_MS) {
            session?.let { deleteSession(it.id) }
            secrets.clearSessionToken()
            cachedUserId = null
            return null
        }
        database.writableDatabase.update(
            "sessions",
            ContentValues().apply { put("last_seen_at", now) },
            "id = ?",
            arrayOf(session.id.toString()),
        )
        cachedUserId = session.userId
        lastTouch = now
        return session.userId
    }

    fun logout() {
        val token = secrets.sessionToken()
        if (token != null) {
            val hash = digest(token)
            token.fill(0)
            database.writableDatabase.delete("sessions", "token_hash = ?", arrayOf(hash))
        }
        cachedUserId?.let { audit.record(it, "LOGOUT", null) }
        secrets.clearSessionToken()
        cachedUserId = null
    }

    /** Ends every session of the account except the one on this device. */
    fun revokeOtherSessions(userId: Long) {
        val token = secrets.sessionToken() ?: return
        val hash = digest(token)
        token.fill(0)
        database.writableDatabase.delete(
            "sessions",
            "user_id = ? AND token_hash != ?",
            arrayOf(userId.toString(), hash),
        )
    }

    /** Deletes sessions that can never be valid again. */
    fun purgeExpired() {
        val now = System.currentTimeMillis()
        database.writableDatabase.delete(
            "sessions",
            "expires_at <= ? OR last_seen_at < ?",
            arrayOf(now.toString(), (now - IDLE_TIMEOUT_MS).toString()),
        )
    }

    private fun deleteSession(id: Long) {
        database.writableDatabase.delete("sessions", "id = ?", arrayOf(id.toString()))
    }

    private fun digest(token: ByteArray): String =
        Hex.encode(MessageDigest.getInstance("SHA-256").digest(token))

    private data class SessionRow(val id: Long, val userId: Long, val lastSeenAt: Long, val expiresAt: Long)

    companion object {
        const val IDLE_TIMEOUT_MS = 7L * 24 * 60 * 60 * 1000
        const val ABSOLUTE_TIMEOUT_MS = 30L * 24 * 60 * 60 * 1000
    }
}
