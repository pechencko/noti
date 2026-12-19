package com.example.customnotistar

import android.app.Activity
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

class NotificationOpenActivity : Activity() {
    private var launchHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        window.setDimAmount(0f)

        val pendingIntent = getPendingIntent(intent)
        val key = intent.getStringExtra(EXTRA_NOTIFICATION_KEY)
        if (pendingIntent == null || key == null) {
            finish()
            return
        }

        val prompt = TextView(this).apply {
            text = getString(R.string.unlock_to_open)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.argb(230, 38, 40, 47))
                cornerRadius = 24 * resources.displayMetrics.density
            }
            textSize = 16f
            val padding = (24 * resources.displayMetrics.density).toInt()
            val verticalPadding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, verticalPadding, padding, verticalPadding)
        }
        val promptFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(prompt, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = (36 * resources.displayMetrics.density).toInt()
            })
        }
        setContentView(promptFrame)

        val keyguardManager = getSystemService(KeyguardManager::class.java)
        if (!keyguardManager.isKeyguardLocked) {
            openNotification(pendingIntent, key)
        } else {
            keyguardManager.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        openNotification(pendingIntent, key)
                    }

                    override fun onDismissCancelled() {
                        finish()
                    }

                    override fun onDismissError() {
                        finish()
                    }
                }
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun getPendingIntent(source: Intent): PendingIntent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            source.getParcelableExtra(EXTRA_PENDING_INTENT, PendingIntent::class.java)
        } else {
            source.getParcelableExtra(EXTRA_PENDING_INTENT)
        }

    private fun openNotification(pendingIntent: PendingIntent, key: String) {
        if (launchHandled || isFinishing) return
        launchHandled = true
        try {
            pendingIntent.send()
            sendBroadcast(
                Intent(ACTION_REMOVE_NOTIFICATION)
                    .setPackage(packageName)
                    .putExtra(EXTRA_NOTIFICATION_KEY, key)
            )
        } catch (exception: PendingIntent.CanceledException) {
            Log.w(TAG, "Notification content intent is no longer available: $key", exception)
        } catch (exception: SecurityException) {
            Log.e(TAG, "Could not open notification content: $key", exception)
        } finally {
            finish()
        }
    }

    companion object {
        const val EXTRA_PENDING_INTENT = "pending_intent"
        const val EXTRA_NOTIFICATION_KEY = "notification_key"
        private const val TAG = "NotificationOpen"
        private const val ACTION_REMOVE_NOTIFICATION = "com.example.customnotistar.REMOVE_NOTIFICATION"
    }
}
