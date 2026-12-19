package com.example.customnotistar

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.drawable.ColorDrawable
import android.graphics.Color
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

class NotiListenerService : NotificationListenerService() {
    private val removeNotificationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val key = intent.getStringExtra(EXTRA_NOTIFICATION_KEY) ?: return
            try {
                cancelNotification(key)
            } catch (exception: RuntimeException) {
                Log.e(TAG, "Could not cancel notification: $key", exception)
            } finally {
                NotiRepository.remove(key)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(ACTION_REMOVE_NOTIFICATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(removeNotificationReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(removeNotificationReceiver, filter)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeNotifications?.forEach(::ingest)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        ingest(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        NotiRepository.remove(sbn.key)
    }

    private fun ingest(sbn: StatusBarNotification) {
        if (sbn.isOngoing || sbn.packageName == packageName) return

        val notification = sbn.notification
        val extras = notification.extras
        val appInfo = try {
            packageManager.getApplicationInfo(sbn.packageName, 0)
        } catch (exception: PackageManager.NameNotFoundException) {
            Log.w(TAG, "Notification package is no longer installed: ${sbn.packageName}", exception)
            return
        }
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val icon = try {
            packageManager.getApplicationIcon(appInfo)
        } catch (exception: PackageManager.NameNotFoundException) {
            Log.w(TAG, "Could not load notification app icon: ${sbn.packageName}", exception)
            ColorDrawable(Color.GRAY)
        }

        NotiRepository.put(
            NotificationEntry(
                key = sbn.key,
                packageName = sbn.packageName,
                appName = packageManager.getApplicationLabel(appInfo).toString(),
                appIcon = icon,
                title = title,
                text = text,
                postedAt = sbn.postTime,
                contentIntent = notification.contentIntent,
                visibility = notification.visibility
            )
        )
    }

    override fun onDestroy() {
        unregisterReceiver(removeNotificationReceiver)
        super.onDestroy()
    }

    private companion object {
        const val TAG = "NotiListenerService"
        const val ACTION_REMOVE_NOTIFICATION = "com.example.customnotistar.REMOVE_NOTIFICATION"
        const val EXTRA_NOTIFICATION_KEY = "notification_key"
    }
}
