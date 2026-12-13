package fpv.agroguardian.flight

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import fpv.agroguardian.R
import fpv.agroguardian.data.DetectionEvent
import fpv.agroguardian.ui.events.EventsActivity
import fpv.agroguardian.ui.video.VideoActivity

/** Notification channels and builders for the ongoing flight and for detection alerts. */
object Notifications {
    const val CHANNEL_FLIGHT = "flight"
    const val CHANNEL_ALERTS = "alerts"
    const val FLIGHT_NOTIFICATION_ID = 1

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_FLIGHT, "Vuelo en curso", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Mantiene la conexión con el analizador durante el vuelo"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Alertas de detección", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Personas, vehículos o intrusiones detectadas por el analizador IA"
                // Details stay hidden on the lock screen; see publicVersion below.
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                enableVibration(true)
            },
        )
    }

    fun flight(context: Context, flightCode: String, startedAt: Long, alerts: Int, link: LinkState): Notification =
        NotificationCompat.Builder(context, CHANNEL_FLIGHT)
            .setSmallIcon(R.drawable.ic_drone)
            .setContentTitle("Vuelo en curso · $flightCode")
            .setContentText("Analizador: ${link.label.lowercase()} · Alertas: $alerts")
            .setWhen(startedAt)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openActivity(context, VideoActivity::class.java, 10))
            .addAction(0, "Finalizar vuelo", FlightService.stopIntent(context))
            .build()

    fun alert(context: Context, event: DetectionEvent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_warning)
            .setContentTitle("Agro Guardian: nueva alerta")
            .setContentText("Desbloquea para ver los detalles")
            .build()
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_warning)
            .setContentTitle("${event.severity.label} · ${event.title}")
            .setContentText(event.description ?: event.category.label)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setContentIntent(openActivity(context, EventsActivity::class.java, 20))
            .build()
        // Notification ids derived from the event id; collisions only replace an older alert.
        NotificationManagerCompat.from(context).notify(1000 + (event.id % 100_000).toInt(), notification)
    }

    private fun openActivity(context: Context, target: Class<*>, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}
