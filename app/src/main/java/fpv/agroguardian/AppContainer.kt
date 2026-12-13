package fpv.agroguardian

import android.content.Context
import fpv.agroguardian.analyzer.AnalyzerClient
import fpv.agroguardian.data.AppDatabase
import fpv.agroguardian.data.AuditLog
import fpv.agroguardian.data.EventRepository
import fpv.agroguardian.data.FlightRepository
import fpv.agroguardian.data.ReportRepository
import fpv.agroguardian.data.SessionManager
import fpv.agroguardian.data.SettingsRepository
import fpv.agroguardian.data.UserRepository
import fpv.agroguardian.flight.LiveState
import fpv.agroguardian.security.SecretStore

/**
 * Creates the app's long-lived objects once and hands them to screens and the service
 * (a small manual dependency-injection container).
 */
class AppContainer(context: Context, val secrets: SecretStore) {
    val database = AppDatabase(context, secrets.databaseKey()).also {
        // Fail here, at startup, if the key does not open the file, instead of on the first query.
        it.writableDatabase
    }
    val audit = AuditLog(database)
    val users = UserRepository(database, audit)
    val sessions = SessionManager(database, secrets, audit)
    val events = EventRepository(database)
    val flights = FlightRepository(database)
    val reports = ReportRepository(database)
    val settings = SettingsRepository(database)
    val analyzer = AnalyzerClient()
    val live = LiveState()
}
