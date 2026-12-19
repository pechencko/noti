package com.example.customnotistar

import android.app.KeyguardManager
import android.app.Notification
import android.content.Context
import android.content.res.Configuration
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
    private val onNotificationClick: (NotificationEntry) -> Unit,
    private val onNotificationDismiss: (NotificationEntry) -> Unit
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
    private var visibleNotificationLimit = INITIAL_VISIBLE_NOTIFICATIONS
    private var screenIsOn = context.getSystemService(PowerManager::class.java).isInteractive
    private var keyguardWaitCount = 0
    private var lastNewestPostedAt = Long.MIN_VALUE
    private var lastNewestKey: String? = null
    private var pendingStacks: List<AppNotiStack>? = null
    private val applyPendingStacks = Runnable {
        val stacks = pendingStacks ?: return@Runnable
        pendingStacks = null
        applyStacks(stacks)
    }

    private val waitForKeyguard = object : Runnable {
        override fun run() {
            if (!screenIsOn) return
            if (isLockscreenVisible()) {
                if (activeStacks.isNotEmpty()) showWindow()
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
        activeStacks = stacks.mapNotNull { stack ->
            val visibleNotifications = stack.notifications.filter {
                it.visibility != android.app.Notification.VISIBILITY_SECRET
            }
            if (visibleNotifications.isEmpty()) null else {
                stack.copy(notifications = visibleNotifications)
            }
        }
        val latest = latestNotification()
        val isNewNotification = latest != null &&
            latest.key != lastNewestKey &&
            latest.postedAt >= lastNewestPostedAt
        if (latest != null && latest.postedAt >= lastNewestPostedAt) {
            lastNewestPostedAt = latest.postedAt
            lastNewestKey = latest.key
        }
        val presentPackages = activeStacks.mapTo(mutableSetOf()) { it.packageName }
        expandedPackages.retainAll(presentPackages)
        if (!isLockscreenVisible() || activeStacks.isEmpty()) {
            removeWindow()
            return
        }

        if (root == null) {
            showWindow()
        } else {
            updateCompactCard()
            if (isExpanded) {
                updateExpandedContent(
                    animateKeys = latest?.key?.takeIf { isNewNotification }?.let { setOf(it) } ?: emptySet(),
                    scrollToBottom = isNewNotification
                )
            }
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
        if (isLockscreenVisible()) {
            if (activeStacks.isNotEmpty()) showWindow()
        } else {
            keyguardHandler.post(waitForKeyguard)
        }
    }

    fun onWindowStateChanged() {
        if (!isLockscreenVisible()) {
            removeWindow()
        } else if (activeStacks.isNotEmpty()) {
            keyguardHandler.removeCallbacks(waitForKeyguard)
            showWindow()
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
        if (!isLockscreenVisible() || activeStacks.isEmpty()) return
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
                    bottomMargin = 0
                }
            )
        }
        scrim = View(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            alpha = 0f
            visibility = View.GONE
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
        if (expanded) (screenHeightPx().toInt() - dp(FINGERPRINT_SAFE_AREA_DP)).coerceAtLeast(dp(240))
        else ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.START
        y = dp(FINGERPRINT_SAFE_AREA_DP)
        if (expanded && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            blurBehindRadius = BLUR_BEHIND_RADIUS
        }
    }

    private fun createCompactCard(): View {
        val latest = latestNotification() ?: return View(context)
        val remaining = activeStacks.sumOf { it.notifications.size } - 1
        return notificationRow(latest, compact = true, remainingCount = remaining)
    }

    private fun notificationRow(
        entry: NotificationEntry,
        compact: Boolean = false,
        remainingCount: Int = 0
    ): FrameLayout {
        val frame = FrameLayout(context)
        fun actions(alignment: Int, clearFirst: Boolean) = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or alignment
            val manage = {
                actionButton(R.string.manage_notification, Color.rgb(92, 102, 122)) {
                    manageNotifications(entry.packageName)
                }
            }
            val clear = {
                actionButton(R.string.clear_notification, Color.rgb(235, 65, 75)) {
                    dismissRow(entry, frame)
                }
            }
            if (clearFirst) {
                addView(clear())
                addView(manage())
            } else {
                addView(manage())
                addView(clear())
            }
        }
        frame.addView(actions(Gravity.START, clearFirst = true), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        frame.addView(actions(Gravity.END, clearFirst = false), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val foreground = notificationContent(entry, compact).apply {
            setPadding(dp(if (compact) 13 else 8), dp(if (compact) 12 else 9), dp(8), dp(if (compact) 12 else 9))
            background = rounded(cardBackground(), dp(if (compact) 24 else 18))
            elevation = dp(2).toFloat()
        }
        frame.addView(foreground, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        if (remainingCount > 0) {
            frame.addView(TextView(context).apply {
                text = context.getString(R.string.more_notifications, remainingCount)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                background = rounded(accentColor(), dp(14))
                isClickable = false
            }, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(5)
                rightMargin = dp(7)
            })
        }
        installRowSwipe(frame, foreground, entry, compact)
        return frame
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
            background = rounded(sheetBackground(), dp(28))
        }
        installCollapseSwipe(panel)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(0), dp(4), dp(16))
        }
        header.addView(TextView(context).apply {
            text = context.getString(R.string.overlay_title)
            setTextColor(primaryTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 27f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(header)
        installCollapseSwipe(header)
        val scroll = object : ScrollView(context) {
            private var downX = 0f
            private var downY = 0f
            private var revealGesture = false
            private var closeGesture = false

            override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        revealGesture = false
                        closeGesture = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        if (kotlin.math.abs(dy) > kotlin.math.abs(dx) && dy > dp(COLLAPSE_SWIPE_THRESHOLD_DP)) {
                            closeGesture = true
                            return true
                        }
                        if (dy < -dp(REVEAL_SWIPE_THRESHOLD_DP) &&
                            kotlin.math.abs(dy) > kotlin.math.abs(dx) &&
                            isAtBottom() && hasHiddenNotifications()
                        ) {
                            revealGesture = true
                            return true
                        }
                    }
                }
                return super.onInterceptTouchEvent(event)
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (revealGesture || closeGesture) {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (closeGesture) collapse()
                        else revealMoreNotifications()
                        revealGesture = false
                        closeGesture = false
                    } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        revealGesture = false
                        closeGesture = false
                    }
                    return true
                }
                return super.onTouchEvent(event)
            }

            private fun isAtBottom(): Boolean {
                val content = getChildAt(0) ?: return true
                return scrollY >= (content.height - height - dp(4)).coerceAtLeast(0)
            }
        }.apply {
            clipToPadding = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_ALWAYS
        }
        expandedScrollView = scroll
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            clipChildren = false
            clipToPadding = false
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

    private fun updateExpandedContent(
        animateAll: Boolean = false,
        animatePackage: String? = null,
        animateKeys: Set<String> = emptySet(),
        scrollToBottom: Boolean = false
    ) {
        val list = expandedPanel?.tag as? LinearLayout ?: return
        val scrollY = expandedScrollView?.scrollY ?: 0
        var animatedRows = 0
        for (index in 0 until list.childCount) {
            cancelAnimations(list.getChildAt(index))
        }
        list.removeAllViews()
        val visibleKeys = visibleNotificationKeys()
        activeStacks.forEach { stack ->
            val visibleNotifications = stack.notifications.filter { it.key in visibleKeys }
            if (visibleNotifications.isEmpty()) return@forEach
            val visibleStack = stack.copy(notifications = visibleNotifications)
            val expanded = stack.packageName in expandedPackages
            val group = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(groupBackground(), dp(22))
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            group.addView(createGroupHeader(visibleStack, expanded))
            if (expanded) {
                visibleStack.notifications.forEach { entry ->
                    val row = notificationRow(entry)
                    group.addView(row, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(4) })
                    if ((animateAll || animatePackage == stack.packageName || entry.key in animateKeys) &&
                        animatedRows < ANIMATED_STACK_LIMIT
                    ) {
                        animatedRows++
                        row.alpha = 0f
                        row.translationY = dp(12).toFloat()
                        row.scaleY = 0.96f
                        row.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .scaleY(1f)
                            .setStartDelay((animatedRows - 1) * CASCADE_DELAY_MS)
                            .setDuration(CARD_ANIMATION_MS)
                            .setInterpolator(DecelerateInterpolator(1.4f))
                            .start()
                    }
                }
            } else {
                group.addView(createStackPreview(visibleStack))
            }

            if (expanded && visibleStack.notifications.size > 1) {
                group.addView(TextView(context).apply {
                    text = context.getString(R.string.show_less)
                    setTextColor(accentColor())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(dp(50), dp(10), dp(8), dp(6))
                    setOnClickListener {
                        performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                        expandedPackages.remove(stack.packageName)
                        updateExpandedContent()
                    }
                })
            }

            val animatePreview = !expanded &&
                (animateAll || animatePackage == stack.packageName ||
                    visibleStack.notifications.any { it.key in animateKeys })
            if (animatePreview) {
                group.alpha = 0f
                group.translationY = dp(24).toFloat()
                group.scaleY = 0.98f
            }
            list.addView(group, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })
            if (animatePreview) {
                group.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleY(1f)
                    .setDuration(CARD_ANIMATION_MS)
                    .setInterpolator(DecelerateInterpolator(1.4f))
                    .start()
            }
        }
        expandedScrollView?.post {
            if (scrollToBottom) expandedScrollView?.fullScroll(View.FOCUS_DOWN)
            else expandedScrollView?.scrollTo(0, scrollY)
        }
    }

    private fun visibleNotificationKeys(): Set<String> =
        activeStacks
            .flatMap { it.notifications }
            .sortedBy { it.postedAt }
            .takeLast(visibleNotificationLimit)
            .mapTo(mutableSetOf()) { it.key }

    private fun hasHiddenNotifications() =
        activeStacks.sumOf { it.notifications.size } > visibleNotificationLimit

    private fun revealMoreNotifications() {
        if (!isExpanded || !isLockscreenVisible()) {
            onWindowStateChanged()
            return
        }
        val previouslyVisible = visibleNotificationKeys()
        val total = activeStacks.sumOf { it.notifications.size }
        visibleNotificationLimit = (visibleNotificationLimit + REVEAL_BATCH_SIZE).coerceAtMost(total)
        val newlyVisible = visibleNotificationKeys() - previouslyVisible
        if (newlyVisible.isEmpty()) return
        expandedPanel?.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        updateExpandedContent(animateKeys = newlyVisible, scrollToBottom = true)
    }

    private fun createGroupHeader(stack: AppNotiStack, expanded: Boolean): View {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(10))
            isClickable = stack.notifications.size > 1
            if (isClickable) setOnClickListener {
                if (expanded) expandedPackages.remove(stack.packageName)
                else expandedPackages.add(stack.packageName)
                performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                updateExpandedContent(animatePackage = if (!expanded) stack.packageName else null)
            }
        }
        val icon = ImageView(context).apply {
            setImageDrawable(stack.notifications.first().appIcon)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(if (isNightMode()) Color.WHITE else Color.rgb(235, 236, 241), dp(9))
            clipToOutline = true
        }
        header.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            rightMargin = dp(10)
        })
        header.addView(TextView(context).apply {
            text = stack.appName
            setTextColor(primaryTextColor())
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
            setTextColor(secondaryTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        return header
    }

    private fun installRowSwipe(frame: FrameLayout, foreground: View, entry: NotificationEntry, compact: Boolean) {
        frame.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startTranslation = 0f
            private var swiping = false
            private var draggingExpand = false

            override fun onTouch(view: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startTranslation = foreground.translationX
                        swiping = false
                        draggingExpand = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!isLockscreenVisible()) {
                            removeWindow()
                            return true
                        }
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (compact && -dy > dp(12) && kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
                            swiping = false
                            if (!draggingExpand) draggingExpand = beginExpandDrag()
                            if (draggingExpand) updateExpandDrag(-dy)
                        } else if (kotlin.math.abs(dx) > dp(8) && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                            swiping = true
                        }
                        if (swiping) foreground.translationX =
                            (startTranslation + dx).coerceIn(-frame.width.toFloat(), frame.width.toFloat())
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!isLockscreenVisible()) {
                            removeWindow()
                            return true
                        }
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (draggingExpand) {
                            finishExpandDrag(-dy)
                        } else if (compact && kotlin.math.abs(dy) > dp(8) &&
                            kotlin.math.abs(dy) > kotlin.math.abs(dx)
                        ) {
                            return true
                        } else if (kotlin.math.abs(dx) > frame.width * FULL_SWIPE_FRACTION) {
                            dismissRow(entry, frame, direction = if (dx > 0) 1 else -1)
                        } else if (startTranslation < 0 && event.x > frame.width - dp(ACTION_REVEAL_DP)) {
                            if (event.x > frame.width - dp(CLEAR_ACTION_WIDTH_DP)) dismissRow(entry, frame)
                            else manageNotifications(entry.packageName)
                        } else if (startTranslation > 0 && event.x < dp(ACTION_REVEAL_DP)) {
                            if (event.x < dp(CLEAR_ACTION_WIDTH_DP)) dismissRow(entry, frame)
                            else manageNotifications(entry.packageName)
                        } else if (kotlin.math.abs(dy) > dp(8) &&
                            kotlin.math.abs(dy) > kotlin.math.abs(dx)
                        ) {
                            return true
                        } else if (startTranslation > 0 && dx < -dp(SWIPE_REVEAL_THRESHOLD_DP)) {
                            foreground.animate().translationX(0f)
                                .setDuration(SWIPE_SETTLE_MS).setInterpolator(DecelerateInterpolator()).start()
                        } else if (startTranslation < 0 && dx > dp(SWIPE_REVEAL_THRESHOLD_DP)) {
                            foreground.animate().translationX(0f)
                                .setDuration(SWIPE_SETTLE_MS).setInterpolator(DecelerateInterpolator()).start()
                        } else if (dx < -dp(SWIPE_REVEAL_THRESHOLD_DP)) {
                            foreground.animate().translationX(-dp(ACTION_REVEAL_DP).toFloat())
                                .setDuration(SWIPE_SETTLE_MS).setInterpolator(DecelerateInterpolator()).start()
                        } else if (dx > dp(SWIPE_REVEAL_THRESHOLD_DP)) {
                            foreground.animate().translationX(dp(ACTION_REVEAL_DP).toFloat())
                                .setDuration(SWIPE_SETTLE_MS).setInterpolator(DecelerateInterpolator()).start()
                        } else if (!swiping) {
                            onNotificationClick(entry)
                        } else {
                            foreground.animate().translationX(startTranslation)
                                .setDuration(SWIPE_SETTLE_MS).setInterpolator(DecelerateInterpolator()).start()
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (draggingExpand) settleExpanded()
                        else foreground.animate().translationX(startTranslation)
                            .setDuration(SWIPE_SETTLE_MS).start()
                        return true
                    }
                }
                return true
            }
        })
    }

    private fun createStackPreview(stack: AppNotiStack): FrameLayout {
        val preview = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val entries = stack.notifications.takeLast(PREVIEW_STACK_SIZE + 1)
        entries.dropLast(1).forEachIndexed { index, entry ->
            val layer = notificationContent(entry, compact = false).apply {
                setPadding(dp(8), dp(9), dp(8), dp(9))
                background = rounded(cardBackground(), dp(18))
                alpha = if (index == 0) 0.58f else 0.78f
                scaleX = if (index == 0) 0.90f else 0.95f
                scaleY = scaleX
                translationY = dp(if (index == 0) 20 else 11).toFloat()
                elevation = dp(index + 1).toFloat()
            }
            preview.addView(layer, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        entries.lastOrNull()?.let { entry ->
            preview.addView(notificationRow(entry), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        preview.setPadding(0, 0, 0, dp(if (entries.size > 1) 25 else 0))
        return preview
    }

    private fun actionButton(label: Int, background: Int, action: () -> Unit) =
        TextView(context).apply {
            text = context.getString(label)
            setTextColor(primaryTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(background)
            setOnClickListener { action() }
        }

    private fun dismissRow(entry: NotificationEntry, row: View, direction: Int = -1) {
        row.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        row.animate()
            .translationX(row.width.toFloat() * direction)
            .alpha(0f)
            .scaleY(0.85f)
            .setDuration(DELETE_ANIMATION_MS)
            .withEndAction { onNotificationDismiss(entry) }
            .start()
    }

    private fun manageNotifications(packageName: String) {
        context.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun notificationContent(entry: NotificationEntry, compact: Boolean): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = ImageView(context).apply {
            setImageDrawable(entry.appIcon)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(if (isNightMode()) Color.WHITE else Color.rgb(235, 236, 241), dp(10))
            clipToOutline = true
        }
        val iconSize = if (compact) dp(44) else dp(36)
        card.addView(icon, LinearLayout.LayoutParams(iconSize, iconSize).apply {
            rightMargin = dp(12)
        })
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val isPrivate = entry.visibility != Notification.VISIBILITY_PUBLIC
        val displayedTitle = if (isPrivate) entry.appName else entry.title
        val displayedText = if (isPrivate) {
            context.getString(R.string.private_notification)
        } else {
            entry.text
        }
        if (compact) {
            textColumn.addView(TextView(context).apply {
                text = entry.appName
                setTextColor(secondaryTextColor())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
            })
        }
        if (displayedTitle.isNotBlank()) {
            textColumn.addView(TextView(context).apply {
                text = displayedTitle
                setTextColor(primaryTextColor())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 16f else 15f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
            })
        }
        if (displayedText.isNotBlank()) {
            textColumn.addView(TextView(context).apply {
                text = displayedText
                setTextColor(secondaryTextColor())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                maxLines = 3
            })
        }
        if (displayedTitle.isBlank() && displayedText.isBlank()) {
            textColumn.addView(TextView(context).apply {
                text = entry.appName
                setTextColor(primaryTextColor())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            })
        }
        card.addView(textColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(TextView(context).apply {
            text = DateFormat.getTimeFormat(context).format(Date(entry.postedAt))
            setTextColor(secondaryTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), 0, 0, 0)
        })
        return card
    }

    private fun beginExpandDrag(): Boolean {
        val frame = root ?: return false
        if (isExpanded || !isLockscreenVisible()) return false
        compactCard?.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        isExpanded = true
        visibleNotificationLimit = INITIAL_VISIBLE_NOTIFICATIONS
        updateExpandedContent(animateAll = true, scrollToBottom = true)
        try {
            windowManager.updateViewLayout(frame, createLayoutParams(expanded = true))
        } catch (exception: WindowManager.BadTokenException) {
            isExpanded = false
            Log.w(TAG, "Could not expand lockscreen notifications", exception)
            return false
        } catch (exception: SecurityException) {
            isExpanded = false
            Log.e(TAG, "Could not expand lockscreen notifications", exception)
            return false
        }
        scrim?.apply {
            visibility = View.VISIBLE
            alpha = 0f
        }
        expandedPanel?.apply {
            visibility = View.VISIBLE
            translationY = expandedWindowHeightPx().toFloat()
            alpha = 0f
        }
        return true
    }

    private fun updateExpandDrag(distance: Float) {
        if (!isExpanded || !isLockscreenVisible()) {
            onWindowStateChanged()
            return
        }
        val height = expandedWindowHeightPx().toFloat()
        val progress = (distance / height).coerceIn(0f, 1f)
        expandedPanel?.apply {
            translationY = height - distance.coerceIn(0f, height)
            alpha = progress
        }
        scrim?.alpha = maxScrimAlpha() * progress
    }

    private fun finishExpandDrag(distance: Float) {
        if (!isLockscreenVisible()) {
            removeWindow()
        } else if (distance / expandedWindowHeightPx() >= EXPAND_SETTLE_FRACTION) {
            settleExpanded()
        } else {
            collapse()
        }
    }

    private fun settleExpanded() {
        if (!isLockscreenVisible()) {
            removeWindow()
            return
        }
        expandedPanel?.animate()
            ?.translationY(0f)
            ?.alpha(1f)
            ?.setDuration(OVERLAY_ANIMATION_MS)
            ?.setInterpolator(DecelerateInterpolator(1.5f))
            ?.withEndAction { compactCard?.visibility = View.GONE }
            ?.start()
        scrim?.animate()
            ?.alpha(maxScrimAlpha())
            ?.setDuration(OVERLAY_ANIMATION_MS)
            ?.setInterpolator(DecelerateInterpolator())
            ?.start()
    }

    private fun installCollapseSwipe(view: View) {
        var downY = 0f
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (event.rawY - downY > dp(COLLAPSE_SWIPE_THRESHOLD_DP)) collapse()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    private fun collapse() {
        val frame = root ?: return
        if (!isExpanded) return
        if (!isLockscreenVisible()) {
            removeWindow()
            return
        }
        expandedPanel?.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        isExpanded = false
        expandedPanel?.animate()
            ?.translationY(expandedWindowHeightPx().toFloat())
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
        } catch (exception: SecurityException) {
            Log.e(TAG, "Could not update lockscreen overlay layout", exception)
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

    private fun latestNotification(): NotificationEntry? =
        activeStacks.asSequence()
            .flatMap { it.notifications.asSequence() }
            .maxByOrNull { it.postedAt }

    private fun isLockscreenVisible() =
        screenIsOn && keyguardManager.isKeyguardLocked && keyguardManager.isDeviceLocked

    private fun screenHeightPx() = context.resources.displayMetrics.heightPixels.toFloat()

    private fun expandedWindowHeightPx() =
        (screenHeightPx().toInt() - dp(FINGERPRINT_SAFE_AREA_DP)).coerceAtLeast(dp(240))

    private fun maxScrimAlpha() =
        if (isNightMode()) 165f / 255f else 118f / 255f

    private fun isNightMode() =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun cardBackground() =
        if (isNightMode()) Color.argb(214, 38, 40, 47) else Color.argb(214, 248, 248, 252)

    private fun sheetBackground() =
        if (isNightMode()) Color.argb(198, 22, 23, 28) else Color.argb(198, 238, 239, 244)

    private fun groupBackground() =
        if (isNightMode()) Color.argb(205, 39, 41, 48) else Color.argb(210, 255, 255, 255)

    private fun primaryTextColor() = if (isNightMode()) Color.WHITE else Color.rgb(27, 28, 32)

    private fun secondaryTextColor() = if (isNightMode()) Color.LTGRAY else Color.rgb(93, 95, 102)

    private fun accentColor() = if (isNightMode()) Color.rgb(175, 184, 255) else Color.rgb(66, 78, 210)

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
        const val BLUR_BEHIND_RADIUS = 80
        const val FINGERPRINT_SAFE_AREA_DP = 144
        const val INITIAL_VISIBLE_NOTIFICATIONS = 2
        const val REVEAL_BATCH_SIZE = 2
        const val REVEAL_SWIPE_THRESHOLD_DP = 28
        const val ANIMATED_STACK_LIMIT = 6
        const val CASCADE_DELAY_MS = 45L
        const val CARD_ANIMATION_MS = 260L
        const val OVERLAY_ANIMATION_MS = 360L
        const val COLLAPSE_ANIMATION_MS = 280L
        const val EXPAND_SETTLE_FRACTION = 0.14f
        const val COLLAPSE_SWIPE_THRESHOLD_DP = 56
        const val STACK_UPDATE_DEBOUNCE_MS = 60L
        const val PREVIEW_STACK_SIZE = 2
        const val ACTION_REVEAL_DP = 176
        const val CLEAR_ACTION_WIDTH_DP = 80
        const val SWIPE_REVEAL_THRESHOLD_DP = 36
        const val FULL_SWIPE_FRACTION = 0.42f
        const val SWIPE_SETTLE_MS = 190L
        const val DELETE_ANIMATION_MS = 200L
    }
}
