package com.lusansapkota.phonecam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context

private const val CHANNEL_ID = "camera_in_use"
private const val NOTIFICATION_ID = 1

fun showCameraNotification(context: Context, front: Boolean) {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
    )
    val openApp = PendingIntent.getActivity(
        context,
        0,
        context.packageManager.getLaunchIntentForPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE,
    )
    manager.notify(
        NOTIFICATION_ID,
        Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(
                context.getString(if (front) R.string.front_in_use else R.string.back_in_use)
            )
            .setContentIntent(openApp)
            .setOngoing(true)
            .build(),
    )
}

fun hideCameraNotification(context: Context) {
    context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
}
