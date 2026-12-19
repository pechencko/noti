package com.example.customnotistar

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24.dp, 24.dp, 24.dp, 24.dp)
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.settings_title)
            textSize = 28f
            setTextColor(getColor(R.color.noti_text))
        }, fullWidthWrap())
        content.addView(TextView(this).apply {
            text = getString(R.string.settings_description)
            textSize = 16f
            setTextColor(getColor(R.color.noti_muted))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = 8.dp
            bottomMargin = 24.dp
        })

        content.addView(permissionButton(R.string.permission_notifications) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        content.addView(permissionButton(R.string.permission_overlay) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        })
        content.addView(permissionButton(R.string.permission_battery) {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        })

        setContentView(content)
    }

    private fun permissionButton(label: Int, action: () -> Unit) =
        Button(this).apply {
            text = getString(label)
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 12.dp
            }
        }

    private fun fullWidthWrap() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()
}
