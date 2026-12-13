package fpv.agroguardian

import android.app.Application
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import fpv.agroguardian.data.AppDatabase
import fpv.agroguardian.data.ThemeMode
import fpv.agroguardian.flight.Notifications
import fpv.agroguardian.security.SecretStore

class AgroGuardianApp : Application() {

    @Volatile private var _container: AppContainer? = null

    /** The open container. Screens reach it through [fpv.agroguardian.ui.base.SecureActivity]. */
    val container: AppContainer
        get() = _container ?: openContainer()

    /** The reason the encrypted database could not be opened, if it could not. */
    @Volatile var startupError: Throwable? = null
        private set

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        AppDatabase.loadNativeLibrary()
        removeLegacyPlaintextDatabase()
        runCatching { openContainer() }
    }

    @Synchronized
    private fun openContainer(): AppContainer {
        _container?.let { return it }
        return try {
            AppContainer(this, SecretStore(this)).also { container ->
                _container = container
                startupError = null
                applyTheme(container.settings.theme)
                container.flights.closeOrphans()
                container.sessions.purgeExpired()
            }
        } catch (error: Exception) {
            startupError = error
            if (BuildConfig.DEBUG) Log.e("AgroGuardian", "Could not open the encrypted database", error)
            throw error
        }
    }

    /**
     * Last resort when the database key is gone (for example the Keystore was reset): delete the
     * unreadable database and every wrapped secret, then start empty. Only runs after the user
     * confirms it on the splash screen.
     */
    @Synchronized
    fun resetLocalData() {
        _container?.database?.close()
        _container = null
        SecretStore(this).wipe()
        deleteDatabase(AppDatabase.NAME)
        openContainer()
    }

    fun applyTheme(mode: ThemeMode) {
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
                ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            },
        )
    }

    /** Version 1.x stored accounts in plain SQLite. Nothing from it is migrated; the file is removed. */
    private fun removeLegacyPlaintextDatabase() {
        if (getDatabasePath(AppDatabase.LEGACY_PLAINTEXT_NAME).exists()) {
            deleteDatabase(AppDatabase.LEGACY_PLAINTEXT_NAME)
        }
        getSharedPreferences("agro_session", MODE_PRIVATE).edit().clear().apply()
        getSharedPreferences("agro_reports", MODE_PRIVATE).edit().clear().apply()
        getSharedPreferences("agro_profile", MODE_PRIVATE).edit().clear().apply()
    }
}
