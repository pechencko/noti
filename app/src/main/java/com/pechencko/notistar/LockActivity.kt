package com.pechencko.notistar

import android.animation.ValueAnimator
import android.app.Activity
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

class LockActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var content: View
    private lateinit var panelContent: View
    private lateinit var bottomArea: View
    private lateinit var capsuleHolder: View
    private lateinit var peek1: View
    private lateinit var peek2: View
    private lateinit var capIcon: ImageView
    private lateinit var capTitle: TextView
    private lateinit var capText: TextView
    private lateinit var capCount: TextView
    private lateinit var panel: View
    private lateinit var todayChip: View
    private lateinit var tabAll: View
    private lateinit var clearAll: View
    private lateinit var list: RecyclerView
    private lateinit var adapter: NotiAdapter

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var topInset = 0
    private var lastTopKey: String? = null
    private var lastBlur = -1
    private var blurOk = true
    private val expanded = mutableSetOf<String>()

    // жесты
    private var downX = 0f
    private var downY = 0f
    private var canDrag = false
    private var dragging = false
    private var startProgress = 0f
    private var dragOriginY = 0f
    private var vt: VelocityTracker? = null
    private val slop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    private val openInterp = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val closeInterp = PathInterpolator(0.65f, 0f, 0.35f, 1f)

    private val storeListener: () -> Unit = { refresh() }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            finish()
        }
    }

    private val swipeCallback = object : ItemTouchHelper.SimpleCallback(
        0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
    ) {
        override fun getSwipeDirs(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder
        ): Int {
            val pos = viewHolder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return 0
            return if (adapter.rowAt(pos).clearable) super.getSwipeDirs(recyclerView, viewHolder) else 0
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean = false

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            val pos = viewHolder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return
            dismissKeys(adapter.rowAt(pos).keys)
        }

        override fun onChildDraw(
            c: Canvas,
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            dX: Float,
            dY: Float,
            actionState: Int,
            isCurrentlyActive: Boolean
        ) {
            val w = viewHolder.itemView.width.coerceAtLeast(1)
            viewHolder.itemView.alpha = 1f - (abs(dX) / w).coerceIn(0f, 1f) * 0.9f
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.alpha = 1f
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        window.setDecorFitsSystemWindows(false)
        setContentView(R.layout.activity_lock)

        root = findViewById(R.id.root)
        content = findViewById(R.id.content)
        panelContent = findViewById(R.id.panelContent)
        bottomArea = findViewById(R.id.bottomArea)
        capsuleHolder = findViewById(R.id.capsuleHolder)
        peek1 = findViewById(R.id.peek1)
        peek2 = findViewById(R.id.peek2)
        capIcon = findViewById(R.id.capIcon)
        capTitle = findViewById(R.id.capTitle)
        capText = findViewById(R.id.capText)
        capCount = findViewById(R.id.capCount)
        panel = findViewById(R.id.panel)
        todayChip = findViewById(R.id.todayChip)
        tabAll = findViewById(R.id.tabAll)
        clearAll = findViewById(R.id.clearAll)
        list = findViewById(R.id.list)

        // ширина капсулы как у пилюли на iPhone (~60% экрана)
        val lp = capsuleHolder.layoutParams
        lp.width = (resources.displayMetrics.widthPixels * 0.6f).toInt()
        capsuleHolder.layoutParams = lp

        blurOk = try {
            windowManager.isCrossWindowBlurEnabled
        } catch (e: Throwable) {
            false
        }
        if (!blurOk) {
            // если блюр отключён системой (например, режим экономии), делаем плотную подложку
            panel.setBackgroundColor(0xE6101216.toInt())
        }

        root.setOnApplyWindowInsetsListener { _, insets ->
            val b = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            topInset = b.top
            content.setPadding(0, b.top, 0, b.bottom)
            panelContent.setPadding(0, b.top, 0, b.bottom)
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (animator?.isRunning != true && !dragging) setProgress(progress)
        }

        adapter = NotiAdapter(
            onOpen = { openNotification(it) },
            onExpand = { pkg ->
                expanded.add(pkg)
                refresh()
            },
            onCollapse = { pkg ->
                expanded.remove(pkg)
                refresh()
            }
        )
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = DefaultItemAnimator().apply {
            addDuration = 500
            removeDuration = 350
            moveDuration = 500
            changeDuration = 300
        }
        list.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State
            ) {
                outRect.set(dp(12), dp(4), dp(12), dp(4))
            }
        })
        ItemTouchHelper(swipeCallback).attachToRecyclerView(list)

        bottomArea.setOnClickListener { animateTo(1f) }
        todayChip.setOnClickListener { animateTo(0f) }
        clearAll.setOnClickListener {
            val l = NotiListener.instance
            if (l != null) l.dismissAll() else NotiStore.removeClearable()
        }

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(systemReceiver, f, Context.RECEIVER_NOT_EXPORTED)

        NotiStore.addListener(storeListener)
        refresh()
        root.post { setProgress(0f) }
    }

    override fun onDestroy() {
        NotiStore.removeListener(storeListener)
        try {
            unregisterReceiver(systemReceiver)
        } catch (e: Exception) {
        }
        animator?.cancel()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (progress > 0.01f) animateTo(0f) else finish()
    }

    // ---------- данные ----------

    private fun refresh() {
        val items = NotiStore.snapshot()
        val counts = items.groupBy { it.pkg }
        expanded.retainAll { (counts[it]?.size ?: 0) > 1 }
        adapter.submit(buildRows(items))
        updateCapsule(items)
        if (items.isEmpty() && progress > 0.5f) {
            root.postDelayed({
                if (NotiStore.snapshot().isEmpty()) animateTo(0f)
            }, 500)
        }
    }

    private fun buildRows(items: List<NotiItem>): List<Row> {
        val groups = LinkedHashMap<String, MutableList<NotiItem>>()
        for (n in items) groups.getOrPut(n.pkg) { mutableListOf() }.add(n)
        val rows = ArrayList<Row>()
        for ((pkg, g) in groups) {
            when {
                g.size == 1 -> rows.add(CardRow(g[0], false))
                pkg in expanded -> {
                    rows.add(HeaderRow(pkg, g[0].appName, g.size))
                    for (n in g) rows.add(CardRow(n, true))
                }
                else -> rows.add(
                    StackRow(pkg, g[0], g.size, g.filter { it.clearable }.map { it.key })
                )
            }
        }
        return rows
    }

    private fun updateCapsule(items: List<NotiItem>) {
        val has = items.isNotEmpty()
        capsuleHolder.visibility = if (has) View.VISIBLE else View.GONE
        if (!has) {
            lastTopKey = null
            return
        }
        val top = items[0]
        capIcon.setImageDrawable(top.iconDrawable(this))
        capTitle.text = if (top.title.isNotEmpty()) top.title else top.appName
        capText.text = if (top.text.isNotEmpty()) top.text else top.appName
        if (items.size > 1) {
            capCount.text = "+" + (items.size - 1)
            capCount.visibility = View.VISIBLE
        } else {
            capCount.visibility = View.GONE
        }
        peek1.visibility = if (items.size > 1) View.VISIBLE else View.GONE
        peek2.visibility = if (items.size > 2) View.VISIBLE else View.GONE

        if (top.key != lastTopKey) {
            lastTopKey = top.key
            capsuleHolder.alpha = 0f
            capsuleHolder.translationY = dp(40).toFloat()
            capsuleHolder.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(700)
                .setInterpolator(openInterp)
                .start()
        }
    }

    private fun dismissKeys(keys: List<String>) {
        if (keys.isEmpty()) return
        val l = NotiListener.instance
        if (l != null) l.dismiss(keys) else NotiStore.removeAll(keys)
    }

    private fun openNotification(item: NotiItem) {
        val go = {
            val opened = try {
                item.contentIntent?.send()
                item.contentIntent != null
            } catch (e: PendingIntent.CanceledException) {
                false
            }
            if (!opened) {
                val launchIntent = packageManager.getLaunchIntentForPackage(item.pkg)
                if (launchIntent == null) {
                    Toast.makeText(this, "Не удалось открыть приложение", Toast.LENGTH_SHORT).show()
                } else {
                    try {
                        startActivity(launchIntent)
                    } catch (e: ActivityNotFoundException) {
                        Toast.makeText(this, "Не удалось открыть приложение", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            if (item.active && item.autoCancel && item.clearable) dismissKeys(listOf(item.key))
            finish()
        }
        unlockThen(go)
    }

    private fun unlockThen(action: () -> Unit) {
        val km = getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    action()
                }
            })
        } else {
            action()
        }
    }

    // ---------- панель и анимации ----------

    private fun setBlur(r: Int) {
        if (r == lastBlur) return
        lastBlur = r
        try {
            window.setBackgroundBlurRadius(r)
        } catch (e: Throwable) {
        }
    }

    private fun setProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
        val h = root.height.toFloat()
        panel.visibility = if (progress <= 0.001f) View.INVISIBLE else View.VISIBLE
        panel.translationY = (1f - progress) * h
        list.translationY = (1f - progress) * dp(90)

        val a = ((progress - 0.1f) / 0.6f).coerceIn(0f, 1f)
        list.alpha = a
        todayChip.alpha = a
        tabAll.alpha = a
        clearAll.alpha = a

        bottomArea.alpha = (1f - progress * 1.6f).coerceIn(0f, 1f)
        bottomArea.scaleX = 1f - 0.08f * progress
        bottomArea.scaleY = 1f - 0.08f * progress
        setBlur(if (blurOk) (progress * 110f).toInt() else 0)
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        val start = progress
        if (start == target) {
            setProgress(target)
            return
        }
        if (target > start && start < 0.5f) {
            root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
        val dist = abs(target - start)
        val base = if (target > start) 950f else 600f
        val a = ValueAnimator.ofFloat(start, target)
        a.duration = (base * (0.35f + 0.65f * dist)).toLong()
        a.interpolator = if (target > start) openInterp else closeInterp
        a.addUpdateListener { setProgress(it.animatedValue as Float) }
        animator = a
        a.start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = ev.rawX
            downY = ev.rawY
            dragging = false
            vt?.recycle()
            vt = VelocityTracker.obtain()
            canDrag = if (progress < 0.02f) {
                ev.rawY > root.height * 0.62f
            } else {
                ev.rawY < topInset + dp(70) || !list.canScrollVertically(-1)
            }
        }
        vt?.addMovement(ev)

        if (canDrag) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!dragging) {
                        val opening = progress < 0.02f
                        val dirOk = if (opening) dy < -slop else dy > slop
                        if (dirOk && abs(dy) > abs(dx) * 1.5f) {
                            dragging = true
                            animator?.cancel()
                            startProgress = progress
                            dragOriginY = ev.rawY
                            val c = MotionEvent.obtain(ev)
                            c.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(c)
                            c.recycle()
                        }
                    }
                    if (dragging) {
                        setProgress(startProgress + (dragOriginY - ev.rawY) / (root.height * 0.8f))
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        vt?.computeCurrentVelocity(1000)
                        val vy = vt?.yVelocity ?: 0f
                        val target = when {
                            vy < -1200f -> 1f
                            vy > 1200f -> 0f
                            progress > 0.4f -> 1f
                            else -> 0f
                        }
                        dragging = false
                        canDrag = false
                        vt?.recycle()
                        vt = null
                        animateTo(target)
                        return true
                    }
                }
            }
        }

        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            vt?.recycle()
            vt = null
        }
        return super.dispatchTouchEvent(ev)
    }
}
