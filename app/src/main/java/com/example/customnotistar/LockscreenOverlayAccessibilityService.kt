package com.example.customnotistar

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class LockscreenOverlayAccessibilityService : AccessibilityService() {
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        overlayManager = LockscreenOverlayManager(
            context = this,
            onNotificationClick = ::openNotification,
            onNotificationDismiss = ::dismissNotification
        )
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
        if (getSystemService(PowerManager::class.java).isInteractive) {
            overlayManager.onScreenOn()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            overlayManager.onWindowStateChanged()
        }
    }

    private fun openNotification(entry: NotificationEntry) {
        val pendingIntent = entry.contentIntent ?: return
        try {
            startActivity(
                Intent(this, NotificationOpenActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(NotificationOpenActivity.EXTRA_PENDING_INTENT, pendingIntent)
                    .putExtra(NotificationOpenActivity.EXTRA_NOTIFICATION_KEY, entry.key)
            )
        } catch (exception: SecurityException) {
            Log.e(TAG, "Could not request unlock to open notification: ${entry.key}", exception)
        } catch (exception: android.content.ActivityNotFoundException) {
            Log.e(TAG, "Notification unlock activity is not available", exception)
        }
    }

    private fun dismissNotification(entry: NotificationEntry) {
        NotiRepository.remove(entry.key)
        sendBroadcast(
            Intent(ACTION_REMOVE_NOTIFICATION)
                .setPackage(packageName)
                .putExtra(EXTRA_NOTIFICATION_KEY, entry.key)
        )
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (screenReceiverRegistered) unregisterReceiver(screenReceiver)
        if (::overlayManager.isInitialized) overlayManager.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "LockscreenOverlayService"
        const val ACTION_REMOVE_NOTIFICATION = "com.example.customnotistar.REMOVE_NOTIFICATION"
        const val EXTRA_NOTIFICATION_KEY = "notification_key"
    }
}
