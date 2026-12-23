package com.pechencko.notistar

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }

        column.addView(TextView(this).apply {
            text = "NotiStar"
            textSize = 26f
            setTextColor(Color.WHITE)
        })

        column.addView(TextView(this).apply {
            text = "Приложение использует штатные системные уведомления Samsung. Оно не запускает собственный экран блокировки, не рисует поверх него и не запрашивает доступ «поверх других окон»."
            textSize = 16f
            setTextColor(0xFFE0E4EF.toInt())
            setPadding(0, dp(16), 0, dp(12))
        })

        status = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFC8D2F5.toInt())
            setPadding(0, dp(4), 0, dp(8))
        }
        column.addView(status)

        fun button(label: String, action: () -> Unit) {
            val view = Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { action() }
            }
            val layout = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            layout.topMargin = dp(10)
            column.addView(view, layout)
        }

        button("Разрешить уведомления") {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        button("Настройки уведомлений Samsung") {
            try {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                })
            } catch (exception: Exception) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_SETTINGS))
            }
        }
        button("Отправить тестовые уведомления") {
            sendTestNotifications()
        }

        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(0xFF0F1115.toInt())
                addView(column)
            }
        )
    }

    override fun onResume() {
        super.onResume()
        val allowed = checkSelfPermission(
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        status.text = "Разрешение уведомлений: " + if (allowed) "✅" else "❌"
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun sendTestNotifications() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }

        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            "lockscreen",
            "Уведомления экрана блокировки",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Краткие системные карточки на экране блокировки"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            enableLights(true)
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)

        val samples = listOf(
            Triple("telegram", "Полина", "Это да, но в данном случае особого резонанса не случилось"),
            Triple("telegram", "ДР?!: vess Амням", "Чуть не придавило жимом ногами"),
            Triple("telegram", "Yellow Arrow", "Ты кстати как? Сдал?")
        )

        samples.forEachIndexed { index, (group, title, text) ->
            val intent = PendingIntent.getActivity(
                this,
                index,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(this, channel.id)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setGroup("notistar-$group")
                .setContentIntent(intent)
                .setStyle(
                    Notification.MessagingStyle(
                        Notification.MessagingStyle.Person.Builder("Я").build()
                    )
                        .setConversationTitle(title)
                        .addMessage(
                            text,
                            System.currentTimeMillis() - index * 1000L,
                            Notification.MessagingStyle.Person.Builder(title).build()
                        )
                )
                .build()
            manager.notify(100 + index, notification)
        }
    }
}
