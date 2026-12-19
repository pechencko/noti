package com.example.customnotistar

import android.app.PendingIntent
import android.graphics.drawable.Drawable

data class NotificationEntry(
    val key: String,
    val packageName: String,
    val appName: String,
    val appIcon: Drawable,
    val title: String,
    val text: String,
    val postedAt: Long,
    val contentIntent: PendingIntent?,
    val visibility: Int
)

data class AppNotiStack(
    val packageName: String,
    val appName: String,
    val notifications: List<NotificationEntry>
)
