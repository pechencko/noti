package com.example.customnotistar

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.util.TypedValue
import android.text.format.DateFormat
import java.util.Date

class LockscreenOverlayManager(
    private val context: Context,
    private val onNotificationClick: (NotificationEntry) -> Unit
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val keyguardManager = context.getSystemService(KeyguardManager::class.java)
    private var activeStacks: List<AppNotiStack> = emptyList()
    private var root: FrameLayout? = null
    private var isExpanded = false
    private var screenIsOn = context.getSystemService(PowerManager::class.java).isInteractive
    private val expandedPackages = mutableSetOf<String>()
    private val keyguardHandler = Handler(Looper.getMainLooper())
    private var keyguardPollRunning = false
    private var keyguardWasLocked = false
    private var keyguardPollCount = 0
    private val keyguardPoll = object : Runnable {
        override fun run() {
            if (!keyguardPollRunning) return
            if (!screenIsOn) {
                stopKeyguardPolling()
                return
            }
            if (keyguardManager.isKeyguardLocked) {
                if (!keyguardWasLocked) {
                    keyguardWasLocked = true
                    render()
                }
                keyguardHandler.postDelayed(this, KEYGUARD_POLL_INTERVAL_MS)
            } else if (keyguardWasLocked) {
                isExpanded = false
                removeWindow()
                stopKeyguardPolling()
            } else if (++keyguardPollCount < MAX_KEYGUARD_POLL_COUNT) {
                keyguardHandler.postDelayed(this, KEYGUARD_POLL_INTERVAL_MS)
            } else {
                stopKeyguardPolling()
            }
        }
    }

    fun showStacks(stacks: List<AppNotiStack>) {
        activeStacks = stacks
        val presentPackages = stacks.mapTo(mutableSetOf()) { it.packageName }
        expandedPackages.retainAll(presentPackages)
        render()
    }

    fun onScreenOff() {
        screenIsOn = false
        stopKeyguardPolling()
        removeWindow()
    }

    fun onScreenOn() {
        screenIsOn = true
        startKeyguardPolling()
    }

    fun onUserPresent() {
        isExpanded = false
        stopKeyguardPolling()
        removeWindow()
    }

    fun destroy() {
        stopKeyguardPolling()
        removeWindow()
    }

    private fun render() {
        if (!screenIsOn || !keyguardManager.isKeyguardLocked ||
            activeStacks.isEmpty()
        ) {
            removeWindow()
            return
        }

        val view = if (isExpanded) createExpandedView() else createCompactView()
        val params = createLayoutParams(isExpanded)
        removeWindow()
        root = view
        try {
            windowManager.addView(view, params)
        } catch (exception: WindowManager.BadTokenException) {
            root = null
            Log.w(TAG, "Overlay window is no longer available", exception)
        } catch (exception: SecurityException) {
            root = null
            Log.e(TAG, "Overlay permission was revoked", exception)
        }
    }

    private fun startKeyguardPolling() {
        if (keyguardPollRunning) return
        keyguardPollRunning = true
        keyguardWasLocked = keyguardManager.isKeyguardLocked
        keyguardPollCount = 0
        keyguardHandler.removeCallbacks(keyguardPoll)
        if (keyguardWasLocked) render()
        keyguardHandler.post(keyguardPoll)
    }

    private fun stopKeyguardPolling() {
        keyguardPollRunning = false
        keyguardHandler.removeCallbacks(keyguardPoll)
    }

    private fun createLayoutParams(expanded: Boolean) = WindowManager.LayoutParams(
        if (expanded) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.MATCH_PARENT,
        if (expanded) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = if (expanded) Gravity.TOP or Gravity.START else Gravity.BOTTOM
        if (expanded && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            blurBehindRadius = 80
        }
    }

    private fun createCompactView(): FrameLayout {
        val frame = FrameLayout(context)
        val latest = activeStacks.first().notifications.first()
        val card = notificationCard(latest, compact = true)
        val count = activeStacks.sumOf { it.notifications.size } - 1
        if (count > 0) {
            val badge = TextView(context).apply {
                text = context.getString(R.string.more_notifications, count)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = rounded(Color.rgb(77, 93, 250), dp(14))
            }
            card.addView(badge, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        card.setOnTouchListener(object : View.OnTouchListener {
            private var downY = 0f
            private var dragged = false

            override fun onTouch(view: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downY = event.rawY
                        dragged = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (downY - event.rawY > dp(48)) dragged = true
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (dragged || downY - event.rawY > dp(48)) {
                            isExpanded = true
                            render()
                        } else {
                            onNotificationClick(latest)
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> return true
                }
                return true
            }
        })
        val cardParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            setMargins(dp(18), 0, dp(18), dp(24))
        }
        frame.addView(card, cardParams)
        frame.setOnClickListener { onNotificationClick(latest) }
        return frame
    }

    private fun createExpandedView(): FrameLayout {
        val frame = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(175, 12, 14, 20))
            setOnClickListener {
                isExpanded = false
                render()
            }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(34), dp(18), dp(20))
            setOnClickListener { }
        }
        panel.addView(TextView(context).apply {
            text = context.getString(R.string.overlay_title)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(dp(4), dp(0), dp(4), dp(16))
        })
        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        activeStacks.forEach { stack ->
            val stackView = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(Color.argb(215, 36, 39, 48), dp(18))
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val isStackExpanded = stack.packageName in expandedPackages
            val latest = stack.notifications.first()
            val heading = if (isStackExpanded) {
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    addView(TextView(context).apply {
                        text = stack.appName
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(context).apply {
                        text = context.getString(R.string.more_notifications, stack.notifications.size)
                        setTextColor(Color.LTGRAY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                }
            } else {
                notificationCard(latest, compact = false).apply {
                    if (stack.notifications.size > 1) {
                        addView(TextView(context).apply {
                            text = context.getString(R.string.more_notifications, stack.notifications.size - 1)
                            setTextColor(Color.WHITE)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        })
                    }
                }
            }.apply {
                setOnClickListener {
                    if (stack.notifications.size > 1) {
                        if (isStackExpanded) expandedPackages.remove(stack.packageName)
                        else expandedPackages.add(stack.packageName)
                        render()
                    } else {
                        onNotificationClick(latest)
                    }
                }
            }
            stackView.addView(heading)

            if (isStackExpanded) {
                stack.notifications.forEachIndexed { index, entry ->
                    val row = notificationCard(entry, compact = false).apply {
                        alpha = 0f
                        translationY = dp(14).toFloat()
                        setOnClickListener { onNotificationClick(entry) }
                    }
                    stackView.addView(row, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(5) })
                    row.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setStartDelay(index * 45L)
                        .setDuration(220)
                        .start()
                }
            }
            list.addView(stackView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })
        }
        scroll.addView(list)
        panel.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
        frame.addView(panel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        return frame
    }

    private fun notificationCard(entry: NotificationEntry, compact: Boolean): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(
                if (compact) Color.argb(238, 35, 38, 48) else Color.TRANSPARENT,
                dp(18)
            )
        }
        val icon = ImageView(context).apply {
            setImageDrawable(entry.appIcon)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        card.addView(icon, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            rightMargin = dp(12)
        })
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        textColumn.addView(TextView(context).apply {
            text = "${entry.appName}  ${DateFormat.getTimeFormat(context).format(Date(entry.postedAt))}"
            setTextColor(Color.LTGRAY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
        })
        if (entry.title.isNotBlank()) {
            textColumn.addView(TextView(context).apply {
                text = entry.title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                maxLines = 1
            })
        }
        if (entry.text.isNotBlank()) {
            textColumn.addView(TextView(context).apply {
                text = entry.text
                setTextColor(Color.LTGRAY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = if (compact) 2 else 3
            })
        }
        card.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    private fun removeWindow() {
        root?.let {
            if (it.isAttachedToWindow) windowManager.removeView(it)
        }
        root = null
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int) =
        (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "LockscreenOverlay"
        const val KEYGUARD_POLL_INTERVAL_MS = 250L
        const val MAX_KEYGUARD_POLL_COUNT = 40
    }
}
