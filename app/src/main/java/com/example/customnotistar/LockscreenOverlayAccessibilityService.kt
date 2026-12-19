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
        overlayManager = LockscreenOverlayManager(this) { entry ->
            try {
                entry.contentIntent?.send()
            } catch (exception: android.app.PendingIntent.CanceledException) {
                Log.w(TAG, "Notification content intent is no longer available: ${entry.key}", exception)
            } finally {
                NotiRepository.remove(entry.key)
                sendBroadcast(
                    Intent(ACTION_OPEN_NOTIFICATION)
                        .setPackage(packageName)
                        .putExtra(EXTRA_NOTIFICATION_KEY, entry.key)
                )
            }
        }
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

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (screenReceiverRegistered) unregisterReceiver(screenReceiver)
        if (::overlayManager.isInitialized) overlayManager.destroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "LockscreenOverlayService"
        const val ACTION_OPEN_NOTIFICATION = "com.example.customnotistar.OPEN_NOTIFICATION"
        const val EXTRA_NOTIFICATION_KEY = "notification_key"
    }
}
