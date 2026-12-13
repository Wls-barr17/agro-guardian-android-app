package fpv.agroguardian.data

import android.content.Context
import fpv.agroguardian.security.Hex
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * The single local database of the app: SQLite encrypted page by page by SQLCipher
 * (AES-256-CBC with an HMAC-SHA512 on every page).
 *
 * Accounts, sessions, flights, detections (with their snapshot images), reports, settings and the
 * security audit log all live here, so one encrypted file holds every piece of user data.
 *
 * @param rawKey 32 random bytes from [fpv.agroguardian.security.SecretStore]. They are passed in
 * SQLCipher's raw-key form (`x'…'`), which skips the passphrase KDF: the key is already full-entropy.
 */
class AppDatabase(context: Context, rawKey: ByteArray) : SQLiteOpenHelper(
    context.applicationContext,
    NAME,
    "x'${Hex.encode(rawKey)}'".toByteArray(Charsets.US_ASCII),
    null,
    VERSION,
    0,
    // The default handler deletes the file on "corruption", which is also what a wrong key looks
    // like. Never destroy data silently: let the error surface instead.
    DatabaseErrorHandler { },
    object : SQLiteDatabaseHook {
        override fun preKey(connection: SQLiteConnection) = Unit
        override fun postKey(connection: SQLiteConnection) = Unit
    },
    true,
) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        // Overwrite deleted content instead of only unlinking it from the B-tree.
        db.rawQuery("PRAGMA secure_delete = ON", emptyArray<String>()).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                full_name TEXT NOT NULL,
                username TEXT NOT NULL COLLATE NOCASE UNIQUE,
                email TEXT NOT NULL COLLATE NOCASE UNIQUE,
                password_hash TEXT NOT NULL,
                password_salt TEXT NOT NULL,
                password_iterations INTEGER NOT NULL,
                failed_attempts INTEGER NOT NULL DEFAULT 0,
                locked_until INTEGER NOT NULL DEFAULT 0,
                photo BLOB,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                token_hash TEXT NOT NULL UNIQUE,
                created_at INTEGER NOT NULL,
                last_seen_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE flights (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                code TEXT NOT NULL,
                user_id INTEGER REFERENCES users(id) ON DELETE SET NULL,
                video_source TEXT NOT NULL,
                analyzer_host TEXT,
                started_at INTEGER NOT NULL,
                ended_at INTEGER,
                max_animals INTEGER NOT NULL DEFAULT 0,
                max_people INTEGER NOT NULL DEFAULT 0,
                alert_count INTEGER NOT NULL DEFAULT 0,
                is_demo INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                remote_id TEXT UNIQUE,
                flight_id INTEGER REFERENCES flights(id) ON DELETE SET NULL,
                source TEXT NOT NULL,
                category TEXT NOT NULL,
                label TEXT,
                title TEXT NOT NULL,
                description TEXT,
                severity TEXT NOT NULL,
                confidence REAL,
                object_count INTEGER,
                review_status TEXT NOT NULL,
                latitude REAL,
                longitude REAL,
                created_at INTEGER NOT NULL,
                reviewed_at INTEGER,
                snapshot BLOB,
                is_demo INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_events_created ON events(created_at DESC)")
        db.execSQL("CREATE INDEX idx_events_flight ON events(flight_id)")
        db.execSQL(
            """
            CREATE TABLE reports (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER REFERENCES users(id) ON DELETE SET NULL,
                format TEXT NOT NULL,
                range_start INTEGER NOT NULL,
                range_end INTEGER NOT NULL,
                event_count INTEGER NOT NULL,
                flight_count INTEGER NOT NULL,
                uri TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            """
            CREATE TABLE audit_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER,
                action TEXT NOT NULL,
                detail TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Add one `if (oldVersion < N)` block per schema change so local data is never dropped.
    }

    companion object {
        const val NAME = "agro_guardian_secure.db"
        const val VERSION = 1

        /** The unencrypted database of the 1.x app. It is deleted on first launch of 2.x. */
        const val LEGACY_PLAINTEXT_NAME = "agro_guardian.db"

        @Volatile private var nativeLoaded = false

        fun loadNativeLibrary() {
            if (!nativeLoaded) {
                System.loadLibrary("sqlcipher")
                nativeLoaded = true
            }
        }
    }
}
