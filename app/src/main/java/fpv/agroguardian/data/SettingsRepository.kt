package fpv.agroguardian.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE

/** Connection details of the PC analyzer. The token is a secret: it never leaves the encrypted database except in the Authorization header. */
data class AnalyzerConfig(
    val host: String = "",
    val port: Int = DEFAULT_PORT,
    val token: String = "",
    val useTls: Boolean = true,
    /** SHA-256 of the analyzer's TLS certificate, hex. Required when [useTls] is on. */
    val certSha256: String = "",
) {
    val isConfigured: Boolean get() = host.isNotBlank() && token.isNotBlank() && (!useTls || certSha256.isNotBlank())

    companion object {
        const val DEFAULT_PORT = 8443
    }
}

/** App settings stored as key/value rows in the encrypted database. */
class SettingsRepository(private val database: AppDatabase) {

    var theme: ThemeMode
        get() = runCatching { ThemeMode.valueOf(get(KEY_THEME) ?: "") }.getOrDefault(ThemeMode.DARK)
        set(value) = put(KEY_THEME, value.name)

    var videoSource: VideoSource
        get() = VideoSource.parse(get(KEY_VIDEO_SOURCE))
        set(value) = put(KEY_VIDEO_SOURCE, value.name)

    /** Notify HIGH/CRITICAL detections received during a flight. */
    var alertNotifications: Boolean
        get() = get(KEY_NOTIFICATIONS) != "0"
        set(value) = put(KEY_NOTIFICATIONS, if (value) "1" else "0")

    /** Applies FLAG_SECURE: no screenshots, screen recording or previews in the recent apps list. */
    var blockScreenshots: Boolean
        get() = get(KEY_BLOCK_SCREENSHOTS) != "0"
        set(value) = put(KEY_BLOCK_SCREENSHOTS, if (value) "1" else "0")

    var analyzer: AnalyzerConfig
        get() = AnalyzerConfig(
            host = get(KEY_HOST).orEmpty(),
            port = get(KEY_PORT)?.toIntOrNull() ?: AnalyzerConfig.DEFAULT_PORT,
            token = get(KEY_TOKEN).orEmpty(),
            useTls = get(KEY_TLS) != "0",
            certSha256 = get(KEY_CERT).orEmpty(),
        )
        set(value) {
            val db = database.writableDatabase
            db.beginTransaction()
            try {
                put(KEY_HOST, value.host)
                put(KEY_PORT, value.port.toString())
                put(KEY_TOKEN, value.token)
                put(KEY_TLS, if (value.useTls) "1" else "0")
                put(KEY_CERT, value.certSha256)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

    private fun get(key: String): String? =
        database.readableDatabase.rawQuery("SELECT value FROM settings WHERE key = ?", arrayOf(key))
            .use { if (it.moveToFirst()) it.getString(0) else null }

    private fun put(key: String, value: String) {
        database.writableDatabase.insertWithOnConflict(
            "settings",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            CONFLICT_REPLACE,
        )
    }

    private companion object {
        const val KEY_THEME = "theme"
        const val KEY_VIDEO_SOURCE = "video_source"
        const val KEY_NOTIFICATIONS = "alert_notifications"
        const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"
        const val KEY_HOST = "analyzer_host"
        const val KEY_PORT = "analyzer_port"
        const val KEY_TOKEN = "analyzer_token"
        const val KEY_TLS = "analyzer_tls"
        const val KEY_CERT = "analyzer_cert_sha256"
    }
}
