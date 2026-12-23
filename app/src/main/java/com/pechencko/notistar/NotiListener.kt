package com.pechencko.notistar

import android.app.KeyguardManager
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NotiListener : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: NotiListener? = null
    }

    private var receiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            launchLock()
        }
    }

    override fun onListenerConnected() {
        instance = this
        if (!receiverRegistered) {
            registerReceiver(
                screenReceiver,
                IntentFilter(Intent.ACTION_SCREEN_ON),
                Context.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
        syncAll()
    }

    override fun onListenerDisconnected() {
        instance = null
        unregister()
    }

    override fun onDestroy() {
        instance = null
        unregister()
        super.onDestroy()
    }

    private fun unregister() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (e: Exception) {
            }
            receiverRegistered = false
        }
    }

    private fun syncAll() {
        NotiStore.initialize(this)
        val list = try {
            activeNotifications?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        NotiStore.replaceAll(list.mapNotNull { build(it) })
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val item = build(sbn)
        if (item != null) NotiStore.put(item) else NotiStore.archive(sbn.key)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        NotiStore.archive(sbn.key)
    }

    fun dismiss(keys: Collection<String>) {
        NotiStore.removeAll(keys)
        try {
            cancelNotifications(keys.toTypedArray())
        } catch (e: Exception) {
        }
    }

    fun dismissAll() {
        NotiStore.removeClearable()
        try {
            cancelAllNotifications()
        } catch (e: Exception) {
        }
    }

    private fun launchLock() {
        if (!Prefs.enabled(this)) return
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) return
        if (!Settings.canDrawOverlays(this)) return
        val i = Intent(this, LockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try {
            startActivity(i)
        } catch (e: Exception) {
        }
    }

    private fun build(sbn: StatusBarNotification): NotiItem? {
        val n = sbn.notification ?: return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return null

        val pm = packageManager
        val app = try {
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            sbn.packageName
        }

        @Suppress("DEPRECATION")
        val pic = ex.get(Notification.EXTRA_PICTURE) as? Bitmap

        @Suppress("DEPRECATION")
        val picIcon = ex.get(Notification.EXTRA_PICTURE_ICON) as? Icon

        return NotiItem(
            key = sbn.key,
            pkg = sbn.packageName,
            appName = app,
            title = title,
            text = text,
            time = sbn.postTime,
            smallIcon = n.smallIcon,
            color = n.color,
            picture = pic,
            pictureIcon = picIcon,
            contentIntent = n.contentIntent,
            clearable = sbn.isClearable,
            autoCancel = n.flags and Notification.FLAG_AUTO_CANCEL != 0
        )
    }
}
