package fpv.agroguardian.data

import android.content.ContentValues
import android.database.sqlite.SQLiteConstraintException
import fpv.agroguardian.security.PasswordHasher
import java.util.Locale
import kotlin.math.min

/**
 * Local accounts: registration, login with brute-force protection, profile and password changes.
 *
 * Every method blocks (password hashing takes ~0.3 s on purpose), so call them from
 * `Dispatchers.IO`, never from the main thread.
 */
class UserRepository(private val database: AppDatabase, private val audit: AuditLog) {

    sealed interface LoginResult {
        data class Success(val userId: Long) : LoginResult
        /** Same answer for "no such user" and "wrong password", so accounts cannot be enumerated. */
        data object InvalidCredentials : LoginResult
        data class Locked(val untilMillis: Long) : LoginResult
    }

    sealed interface RegisterResult {
        data class Success(val userId: Long) : RegisterResult
        data object Duplicate : RegisterResult
    }

    fun hasAnyUser(): Boolean =
        database.readableDatabase.rawQuery("SELECT 1 FROM users LIMIT 1", emptyArray<String>())
            .use { it.moveToFirst() }

    fun register(fullName: String, username: String, email: String, password: CharArray): RegisterResult {
        val hash = PasswordHasher.hash(password)
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("full_name", fullName.trim())
            put("username", username.trim())
            put("email", email.trim().lowercase(Locale.ROOT))
            put("password_hash", hash.hashHex)
            put("password_salt", hash.saltHex)
            put("password_iterations", hash.iterations)
            put("created_at", now)
            put("updated_at", now)
        }
        return try {
            val id = database.writableDatabase.insertOrThrow("users", null, values)
            audit.record(id, "ACCOUNT_CREATED", null)
            RegisterResult.Success(id)
        } catch (duplicate: SQLiteConstraintException) {
            RegisterResult.Duplicate
        } catch (duplicate: android.database.SQLException) {
            // SQLCipher reports constraint failures with its own exception type on some versions.
            if (duplicate.message?.contains("UNIQUE", ignoreCase = true) == true) RegisterResult.Duplicate
            else throw duplicate
        }
    }

    fun login(login: String, password: CharArray): LoginResult {
        val now = System.currentTimeMillis()
        val row = database.readableDatabase.rawQuery(
            "SELECT id, password_hash, password_salt, password_iterations, failed_attempts, locked_until " +
                "FROM users WHERE username = ? OR email = ?",
            arrayOf(login.trim(), login.trim().lowercase(Locale.ROOT)),
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else StoredCredential(
                id = cursor.getLong(0),
                hash = PasswordHasher.Hash(cursor.getString(1), cursor.getString(2), cursor.getInt(3)),
                failedAttempts = cursor.getInt(4),
                lockedUntil = cursor.getLong(5),
            )
        }

        if (row == null) {
            PasswordHasher.burnTime(password)
            return LoginResult.InvalidCredentials
        }
        if (row.lockedUntil > now) {
            audit.record(row.id, "LOGIN_BLOCKED", null)
            return LoginResult.Locked(row.lockedUntil)
        }

        if (!PasswordHasher.verify(password, row.hash)) {
            val failures = row.failedAttempts + 1
            val lockedUntil = lockoutUntil(failures, now)
            database.writableDatabase.update(
                "users",
                ContentValues().apply {
                    put("failed_attempts", failures)
                    put("locked_until", lockedUntil)
                },
                "id = ?",
                arrayOf(row.id.toString()),
            )
            audit.record(row.id, if (lockedUntil > now) "ACCOUNT_LOCKED" else "LOGIN_FAILED", "intento $failures")
            return if (lockedUntil > now) LoginResult.Locked(lockedUntil) else LoginResult.InvalidCredentials
        }

        val update = ContentValues().apply {
            put("failed_attempts", 0)
            put("locked_until", 0)
        }
        if (PasswordHasher.needsRehash(row.hash)) {
            val fresh = PasswordHasher.hash(password)
            update.put("password_hash", fresh.hashHex)
            update.put("password_salt", fresh.saltHex)
            update.put("password_iterations", fresh.iterations)
        }
        database.writableDatabase.update("users", update, "id = ?", arrayOf(row.id.toString()))
        audit.record(row.id, "LOGIN_OK", null)
        return LoginResult.Success(row.id)
    }

    fun exists(userId: Long): Boolean =
        database.readableDatabase.rawQuery("SELECT 1 FROM users WHERE id = ?", arrayOf(userId.toString()))
            .use { it.moveToFirst() }

    fun profile(userId: Long): UserProfile? =
        database.readableDatabase.rawQuery(
            "SELECT id, full_name, username, email, photo FROM users WHERE id = ?",
            arrayOf(userId.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else UserProfile(
                id = cursor.getLong(0),
                fullName = cursor.getString(1),
                username = cursor.getString(2),
                email = cursor.getString(3),
                photo = if (cursor.isNull(4)) null else cursor.getBlob(4),
            )
        }

    /** Returns false when the new username or email already belongs to another account. */
    fun updateProfile(userId: Long, fullName: String, username: String, email: String): Boolean {
        val values = ContentValues().apply {
            put("full_name", fullName.trim())
            put("username", username.trim())
            put("email", email.trim().lowercase(Locale.ROOT))
            put("updated_at", System.currentTimeMillis())
        }
        return try {
            val changed = database.writableDatabase.update("users", values, "id = ?", arrayOf(userId.toString())) > 0
            if (changed) audit.record(userId, "PROFILE_UPDATED", null)
            changed
        } catch (duplicate: android.database.SQLException) {
            if (duplicate.message?.contains("UNIQUE", ignoreCase = true) == true) false else throw duplicate
        }
    }

    /** Stores the profile photo inside the encrypted database (already downscaled JPEG bytes). */
    fun updatePhoto(userId: Long, jpeg: ByteArray?) {
        database.writableDatabase.update(
            "users",
            ContentValues().apply {
                if (jpeg == null) putNull("photo") else put("photo", jpeg)
                put("updated_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(userId.toString()),
        )
    }

    /** Verifies the current password before setting a new one. */
    fun changePassword(userId: Long, current: CharArray, newPassword: CharArray): Boolean {
        val stored = database.readableDatabase.rawQuery(
            "SELECT password_hash, password_salt, password_iterations FROM users WHERE id = ?",
            arrayOf(userId.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return false
            PasswordHasher.Hash(cursor.getString(0), cursor.getString(1), cursor.getInt(2))
        }
        if (!PasswordHasher.verify(current, stored)) {
            audit.record(userId, "PASSWORD_CHANGE_FAILED", null)
            return false
        }
        val fresh = PasswordHasher.hash(newPassword)
        database.writableDatabase.update(
            "users",
            ContentValues().apply {
                put("password_hash", fresh.hashHex)
                put("password_salt", fresh.saltHex)
                put("password_iterations", fresh.iterations)
                put("updated_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(userId.toString()),
        )
        audit.record(userId, "PASSWORD_CHANGED", null)
        return true
    }

    private data class StoredCredential(
        val id: Long,
        val hash: PasswordHasher.Hash,
        val failedAttempts: Int,
        val lockedUntil: Long,
    )

    companion object {
        const val FREE_ATTEMPTS = 5
        private const val BASE_LOCK_MS = 30_000L
        private const val MAX_LOCK_MS = 15 * 60_000L

        /**
         * After [FREE_ATTEMPTS] consecutive failures the account locks for 30 s, and the lock doubles
         * with every further failure, up to 15 minutes.
         */
        fun lockoutUntil(failures: Int, now: Long): Long {
            if (failures < FREE_ATTEMPTS) return 0
            val exponent = min(failures - FREE_ATTEMPTS, 10)
            return now + min(MAX_LOCK_MS, BASE_LOCK_MS shl exponent)
        }
    }
}
