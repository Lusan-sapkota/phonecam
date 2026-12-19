package com.lusansapkota.phonecam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

private const val CHANNEL_ID = "camera_in_use"

fun cameraNotification(context: Context, front: Boolean): Notification {
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(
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
    val stop = PendingIntent.getService(
        context,
        0,
        Intent(context, CameraService::class.java).setAction(CameraService.ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE,
    )
    return Notification.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(if (front) R.string.front_in_use else R.string.back_in_use))
        .setContentText(context.getString(R.string.idle_stop_hint))
        .setContentIntent(openApp)
        .addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_notification),
                context.getString(R.string.stop),
                stop,
            ).build()
        )
        .setOngoing(true)
        .build()
}
