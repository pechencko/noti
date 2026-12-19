package com.example.customnotistar

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.format.DateFormat
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Date

class LockscreenOverlayManager(
    private val context: Context,
    private val onNotificationClick: (NotificationEntry) -> Unit
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val keyguardManager = context.getSystemService(KeyguardManager::class.java)
    private val keyguardHandler = Handler(Looper.getMainLooper())
    private val expandedPackages = mutableSetOf<String>()
    private var activeStacks: List<AppNotiStack> = emptyList()
    private var root: FrameLayout? = null
    private var compactCard: View? = null
    private var scrim: View? = null
    private var expandedPanel: View? = null
    private var expandedScrollView: ScrollView? = null
    private var isExpanded = false
    private var screenIsOn = context.getSystemService(PowerManager::class.java).isInteractive
    private var keyguardWaitCount = 0
    private var pendingStacks: List<AppNotiStack>? = null
    private val applyPendingStacks = Runnable {
        val stacks = pendingStacks ?: return@Runnable
        pendingStacks = null
        applyStacks(stacks)
    }

    private val waitForKeyguard = object : Runnable {
        override fun run() {
            if (!screenIsOn || keyguardManager.isKeyguardLocked) {
                if (screenIsOn && activeStacks.isNotEmpty()) showWindow()
                return
            }
            if (++keyguardWaitCount < MAX_KEYGUARD_WAIT_COUNT) {
                keyguardHandler.postDelayed(this, KEYGUARD_POLL_INTERVAL_MS)
            }
        }
    }

    fun showStacks(stacks: List<AppNotiStack>) {
        pendingStacks = stacks
        keyguardHandler.removeCallbacks(applyPendingStacks)
        keyguardHandler.postDelayed(applyPendingStacks, STACK_UPDATE_DEBOUNCE_MS)
    }

    private fun applyStacks(stacks: List<AppNotiStack>) {
        activeStacks = stacks
        val presentPackages = stacks.mapTo(mutableSetOf()) { it.packageName }
        expandedPackages.retainAll(presentPackages)
        if (!screenIsOn || !keyguardManager.isKeyguardLocked || activeStacks.isEmpty()) {
            removeWindow()
            return
        }

        if (root == null) {
            showWindow()
        } else {
            updateCompactCard()
            if (isExpanded) updateExpandedContent()
        }
    }

    fun onScreenOff() {
        screenIsOn = false
        keyguardHandler.removeCallbacks(waitForKeyguard)
        removeWindow()
    }

    fun onScreenOn() {
        screenIsOn = true
        keyguardHandler.removeCallbacks(waitForKeyguard)
        keyguardWaitCount = 0
        if (keyguardManager.isKeyguardLocked) {
            if (activeStacks.isNotEmpty()) showWindow()
        } else {
            keyguardHandler.post(waitForKeyguard)
        }
    }

    fun onUserPresent() {
        isExpanded = false
        keyguardHandler.removeCallbacks(waitForKeyguard)
        removeWindow()
    }

    fun destroy() {
        keyguardHandler.removeCallbacks(waitForKeyguard)
        keyguardHandler.removeCallbacks(applyPendingStacks)
        removeWindow()
    }

    private fun showWindow() {
        if (root != null) return
        if (!screenIsOn || !keyguardManager.isKeyguardLocked || activeStacks.isEmpty()) return
        val overlay = buildOverlay()
        root = overlay
        try {
            windowManager.addView(overlay, createLayoutParams(expanded = false))
        } catch (exception: WindowManager.BadTokenException) {
            root = null
            Log.w(TAG, "Lockscreen overlay window is no longer available", exception)
        } catch (exception: SecurityException) {
            root = null
            Log.e(TAG, "Accessibility overlay could not be attached", exception)
        }
    }

    private fun buildOverlay(): FrameLayout {
        val frame = FrameLayout(context)
        compactCard = createCompactCard().also {
            frame.addView(
                it,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ).apply {
                    leftMargin = dp(18)
                    rightMargin = dp(18)
                    bottomMargin = dp(24)
                }
            )
        }
        scrim = View(context).apply {
            setBackgroundColor(Color.argb(168, 12, 14, 20))
            alpha = 0f
            visibility = View.GONE
            setOnClickListener { collapse() }
        }.also {
            frame.addView(
                it,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        expandedPanel = createExpandedPanel().apply {
            visibility = View.GONE
            setOnClickListener { }
        }.also {
            frame.addView(
                it,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        return frame
    }

    private fun createLayoutParams(expanded: Boolean) = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        if (expanded) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = if (expanded) Gravity.TOP or Gravity.START else Gravity.BOTTOM
        if (expanded && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            blurBehindRadius = BLUR_BEHIND_RADIUS
        }
    }

    private fun createCompactCard(): LinearLayout {
        val latest = activeStacks.first().notifications.first()
        val card = notificationContent(latest, compact = true).apply {
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = rounded(Color.argb(244, 30, 32, 38), dp(24))
            elevation = dp(8).toFloat()
        }
        val remaining = activeStacks.sumOf { it.notifications.size } - 1
        if (remaining > 0) {
            card.addView(TextView(context).apply {
                text = context.getString(R.string.more_notifications, remaining)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = rounded(Color.rgb(77, 93, 250), dp(14))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        installCompactGesture(card, latest)
        return card
    }

    private fun updateCompactCard() {
        val frame = root ?: return
        val oldCard = compactCard ?: return
        val params = oldCard.layoutParams as? FrameLayout.LayoutParams ?: return
        frame.removeView(oldCard)
        compactCard = createCompactCard().also { frame.addView(it, params) }
        frame.requestLayout()
    }

    private fun createExpandedPanel(): LinearLayout {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(34), dp(18), dp(20))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(0), dp(4), dp(16))
        }
        header.addView(TextView(context).apply {
            text = context.getString(R.string.overlay_title)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 27f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = context.getString(R.string.dismiss_overlay)
            setTextColor(Color.LTGRAY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { collapse() }
        })
        panel.addView(header)
        val scroll = ScrollView(context).apply {
            clipToPadding = false
            isFillViewport = false
        }
        expandedScrollView = scroll
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(list)
        panel.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
        panel.tag = list
        return panel
    }

    private fun updateExpandedContent(animateRows: Boolean = false) {
        val list = expandedPanel?.tag as? LinearLayout ?: return
        val scrollY = expandedScrollView?.scrollY ?: 0
        for (index in 0 until list.childCount) {
            cancelAnimations(list.getChildAt(index))
        }
        list.removeAllViews()
        activeStacks.forEach { stack ->
            val expanded = stack.packageName in expandedPackages
            val group = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(Color.argb(225, 35, 38, 45), dp(22))
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            group.addView(createGroupHeader(stack, expanded))

            val visibleCount = if (expanded) {
                stack.notifications.size
            } else {
                minOf(stack.notifications.size, DEFAULT_VISIBLE_PER_APP)
            }
            stack.notifications.take(visibleCount).forEachIndexed { index, entry ->
                val row = notificationRow(entry)
                group.addView(row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(if (index == 0) 4 else 6)
                })
                if (animateRows && index > 0 && index < ANIMATED_STACK_LIMIT) {
                    row.alpha = 0f
                    row.translationY = dp(10).toFloat()
                    row.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setStartDelay(index * CASCADE_DELAY_MS)
                        .setDuration(CARD_ANIMATION_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }

            val hiddenCount = stack.notifications.size - visibleCount
            if (hiddenCount > 0) {
                group.addView(TextView(context).apply {
                    text = context.getString(R.string.more_from_app, hiddenCount)
                    setTextColor(Color.rgb(175, 184, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(dp(54), dp(10), dp(8), dp(6))
                    setOnClickListener {
                        expandedPackages.add(stack.packageName)
                        updateExpandedContent(animateRows = true)
                    }
                })
            } else if (expanded && stack.notifications.size > DEFAULT_VISIBLE_PER_APP) {
                group.addView(TextView(context).apply {
                    text = context.getString(R.string.show_less)
                    setTextColor(Color.rgb(175, 184, 255))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(dp(54), dp(10), dp(8), dp(6))
                    setOnClickListener {
                        expandedPackages.remove(stack.packageName)
                        updateExpandedContent()
                    }
                })
            }

            list.addView(group, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })
        }
        expandedScrollView?.post { expandedScrollView?.scrollTo(0, scrollY) }
    }

    private fun createGroupHeader(stack: AppNotiStack, expanded: Boolean): View {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(10))
            isClickable = stack.notifications.size > DEFAULT_VISIBLE_PER_APP
            if (isClickable) setOnClickListener {
                if (expanded) expandedPackages.remove(stack.packageName)
                else expandedPackages.add(stack.packageName)
                updateExpandedContent(animateRows = !expanded)
            }
        }
        val icon = ImageView(context).apply {
            setImageDrawable(stack.notifications.first().appIcon)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.WHITE, dp(9))
            clipToOutline = true
        }
        header.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            rightMargin = dp(10)
        })
        header.addView(TextView(context).apply {
            text = stack.appName
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = if (stack.notifications.size == 1) {
                DateFormat.getTimeFormat(context).format(Date(stack.notifications.first().postedAt))
            } else {
                context.getString(R.string.notification_count, stack.notifications.size)
            }
            setTextColor(Color.LTGRAY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        return header
    }

    private fun notificationRow(entry: NotificationEntry): LinearLayout =
        notificationContent(entry, compact = false).apply {
            setPadding(dp(4), dp(6), dp(4), dp(6))
            setOnClickListener { onNotificationClick(entry) }
        }

    private fun notificationContent(entry: NotificationEntry, compact: Boolean): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = ImageView(context).apply {
            setImageDrawable(entry.appIcon)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.WHITE, dp(10))
            clipToOutline = true
        }
        val iconSize = if (compact) dp(44) else dp(36)
        card.addView(icon, LinearLayout.LayoutParams(iconSize, iconSize).apply {
            rightMargin = dp(12)
        })
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (entry.title.isNotBlank()) {
            textColumn.addView(TextView(context).apply {
                text = entry.title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 16f else 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
            })
        }
        if (entry.text.isNotBlank()) {
            textColumn.addView(TextView(context).apply {
                text = entry.text
                setTextColor(Color.rgb(221, 222, 226))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                maxLines = if (compact) 2 else 4
            })
        }
        if (entry.title.isBlank() && entry.text.isBlank()) {
            textColumn.addView(TextView(context).apply {
                text = entry.appName
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            })
        }
        card.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!compact) {
            card.addView(TextView(context).apply {
                text = DateFormat.getTimeFormat(context).format(Date(entry.postedAt))
                setTextColor(Color.LTGRAY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(8), 0, 0, 0)
            })
        }
        return card
    }

    private fun installCompactGesture(view: View, latest: NotificationEntry) {
        view.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f

            override fun onTouch(target: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (-dy > dp(44) && kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
                            expand()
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
    }

    private fun expand() {
        val frame = root ?: return
        if (isExpanded || !keyguardManager.isKeyguardLocked) return
        isExpanded = true
        updateExpandedContent(animateRows = true)
        val params = createLayoutParams(expanded = true)
        try {
            windowManager.updateViewLayout(frame, params)
        } catch (exception: WindowManager.BadTokenException) {
            isExpanded = false
            Log.w(TAG, "Could not expand lockscreen notifications", exception)
            return
        }
        compactCard?.visibility = View.GONE
        scrim?.apply {
            visibility = View.VISIBLE
            alpha = 0f
        }?.animate()
            ?.alpha(1f)
            ?.setDuration(OVERLAY_ANIMATION_MS)
            ?.setInterpolator(DecelerateInterpolator())
            ?.start()
        expandedPanel?.apply {
            visibility = View.VISIBLE
            translationY = context.resources.displayMetrics.heightPixels.toFloat()
            alpha = 0f
        }?.animate()
            ?.translationY(0f)
            ?.alpha(1f)
            ?.setDuration(OVERLAY_ANIMATION_MS)
            ?.setInterpolator(DecelerateInterpolator())
            ?.start()
    }

    private fun collapse() {
        val frame = root ?: return
        if (!isExpanded) return
        isExpanded = false
        expandedPanel?.animate()
            ?.translationY(dp(36).toFloat())
            ?.alpha(0f)
            ?.setDuration(COLLAPSE_ANIMATION_MS)
            ?.setInterpolator(DecelerateInterpolator())
            ?.withEndAction {
                if (root !== frame || isExpanded) return@withEndAction
                expandedPanel?.visibility = View.GONE
                scrim?.visibility = View.GONE
                compactCard?.visibility = View.VISIBLE
                updateWindowLayout(expanded = false)
            }
            ?.start()
        scrim?.animate()
            ?.alpha(0f)
            ?.setDuration(COLLAPSE_ANIMATION_MS)
            ?.start()
    }

    private fun updateWindowLayout(expanded: Boolean) {
        val frame = root ?: return
        try {
            windowManager.updateViewLayout(frame, createLayoutParams(expanded))
        } catch (exception: WindowManager.BadTokenException) {
            Log.w(TAG, "Could not update lockscreen overlay layout", exception)
        }
    }

    private fun removeWindow() {
        root?.let { frame ->
            frame.animate().cancel()
            compactCard?.animate()?.cancel()
            expandedPanel?.animate()?.cancel()
            scrim?.animate()?.cancel()
            if (frame.isAttachedToWindow) {
                try {
                    windowManager.removeView(frame)
                } catch (exception: IllegalArgumentException) {
                    Log.w(TAG, "Lockscreen overlay was already removed", exception)
                }
            }
        }
        root = null
        compactCard = null
        expandedPanel = null
        expandedScrollView = null
        scrim = null
        isExpanded = false
    }

    private fun cancelAnimations(view: View) {
        view.animate().cancel()
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                cancelAnimations(view.getChildAt(index))
            }
        }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int) =
        (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "LockscreenOverlay"
        const val KEYGUARD_POLL_INTERVAL_MS = 150L
        const val MAX_KEYGUARD_WAIT_COUNT = 40
        const val BLUR_BEHIND_RADIUS = 32
        const val DEFAULT_VISIBLE_PER_APP = 3
        const val ANIMATED_STACK_LIMIT = 6
        const val CASCADE_DELAY_MS = 35L
        const val CARD_ANIMATION_MS = 180L
        const val OVERLAY_ANIMATION_MS = 300L
        const val COLLAPSE_ANIMATION_MS = 220L
        const val STACK_UPDATE_DEBOUNCE_MS = 60L
    }
}
