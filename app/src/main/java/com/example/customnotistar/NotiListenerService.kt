package com.example.customnotistar

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class NotiListenerService : NotificationListenerService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var overlayManager: LockscreenOverlayManager
    private var screenReceiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> overlayManager.onScreenOff()
                Intent.ACTION_SCREEN_ON -> overlayManager.onScreenOn()
                Intent.ACTION_USER_PRESENT -> overlayManager.onUserPresent()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        overlayManager = LockscreenOverlayManager(this, ::openNotification)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
        serviceScope.launch {
            NotiRepository.stacks.collect { overlayManager.showStacks(it) }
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
            return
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
                contentIntent = notification.contentIntent
            )
        )
    }

    private fun openNotification(entry: NotificationEntry) {
        try {
            entry.contentIntent?.send()
        } catch (exception: android.app.PendingIntent.CanceledException) {
            Log.w(TAG, "Notification content intent is no longer available: ${entry.key}", exception)
        }
        try {
            cancelNotification(entry.key)
        } catch (exception: RuntimeException) {
            Log.e(TAG, "Could not cancel notification: ${entry.key}", exception)
        } finally {
            NotiRepository.remove(entry.key)
        }
    }

    override fun onDestroy() {
        if (screenReceiverRegistered) unregisterReceiver(screenReceiver)
        overlayManager.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "NotiListenerService"
    }
}
