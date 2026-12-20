package io.github.leaenojqdo.kiwacapture.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.github.leaenojqdo.kiwacapture.MainActivity
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.service.RecordingForegroundService

object RecordingNotificationManager {
    const val CHANNEL_SERVICE_ID = "kiwacapture_service"
    const val CHANNEL_ALERTS_ID = "kiwacapture_alerts"
    const val SERVICE_NOTIFICATION_ID = 1001
    private var nextAlertId = 2000

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE_ID,
            context.getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS_ID,
            context.getString(R.string.notif_alerts_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.notif_alerts_channel_desc)
        }
        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(alertsChannel)
    }

    fun buildServiceNotification(
        context: Context,
        monitoringCount: Int,
        recordingCount: Int,
        isStopping: Boolean,
        statusOverride: String? = null
    ): Notification {
        ensureChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(context, RecordingForegroundService::class.java).apply {
            action = RecordingForegroundService.ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            context,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isStopping) {
            context.getString(R.string.notif_title_stopping)
        } else {
            context.getString(R.string.notif_title_active)
        }
        val body = statusOverride ?: context.getString(
            R.string.notif_body_summary,
            monitoringCount,
            recordingCount
        )

        return NotificationCompat.Builder(context, CHANNEL_SERVICE_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.notif_action_stop),
                stopPending
            )
            .build()
    }

    fun updateServiceNotification(
        context: Context,
        monitoringCount: Int,
        recordingCount: Int,
        isStopping: Boolean,
        statusOverride: String? = null
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            SERVICE_NOTIFICATION_ID,
            buildServiceNotification(context, monitoringCount, recordingCount, isStopping, statusOverride)
        )
    }

    fun postAlert(context: Context, title: String, message: String) {
        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .build()
        manager.notify(nextAlertId++, notification)
    }
}
