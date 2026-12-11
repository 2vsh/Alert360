package com.alert360.app.alert

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.alert360.app.R
import com.alert360.app.ui.MainActivity

class Notifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    init {
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Heads-up when a police vehicle is recognized"
                // Speech already plays; keep the notification itself silent.
                setSound(null, null)
                enableVibration(true)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    fun serviceNotification(text: String): Notification =
        NotificationCompat.Builder(context, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle("Alert360 is watching")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    fun updateService(text: String) = runCatching { nm.notify(ID_SERVICE, serviceNotification(text)) }

    fun alert(title: String, detail: String) {
        val n = NotificationCompat.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_alert)
            .setContentTitle(title)
            .setContentText(detail)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(30_000)
            .setContentIntent(openApp())
            .build()
        runCatching { nm.notify((System.currentTimeMillis() % 100000).toInt() + 100, n) }
    }

    companion object {
        const val CH_ALERTS = "alerts"
        const val CH_SERVICE = "service"
        const val ID_SERVICE = 1
    }
}
