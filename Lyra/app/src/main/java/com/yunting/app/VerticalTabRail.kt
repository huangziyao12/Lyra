package com.yunting.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.liquidglass.LiquidGlassView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * 横屏左侧竖向液态玻璃导航栏：
 * 与竖屏底部 LiquidGlassTabBar 同一套交互——按住上下拖动玻璃滴选择，
 * 松手弹性吸附到最近项；玻璃滴折射放大下方图标，同时被指向的项轻微放大。
 */
class VerticalTabRail(context: Context) : LiquidGlassView(context) {

    class TabItem(val title: CharSequence, val icon: Drawable?)

    /** 切换回调（点击、拖拽吸附或代码设置 selectedIndex 都会触发） */
    var onTabSelected: ((index: Int) -> Unit)? = null

    var selectedTintColor: Int = 0xFFEC4141.toInt()
        set(value) {
            if (field != value) {
                field = value
                updateTabStyles()
            }
        }

    var normalTintColor: Int = 0xFF85858C.toInt()
        set(value) {
            if (field != value) {
                field = value
                updateTabStyles()
            }
        }

    private var selected = 0

    /** 当前选中下标；设置时玻璃滴滑过去并触发回调 */
    var selectedIndex: Int
        get() = selected
        set(value) = selectTab(value, animate = true)

    private class TabHolder(val root: LinearLayout, val icon: ImageView?, val label: TextView)

    private val tabsColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val tabs = mutableListOf<TabHolder>()
    private val droplet = LiquidGlassView(context)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var dragging = false
    private var settleAnimator: ValueAnimator? = null

    private val itemHeight: Int get() = dp(54)
    private val itemGap: Int get() = dp(3)

    init {
        enablePressEffect = false
        clipChildren = false
        clipToPadding = false
        val pad = dp(4)
        setPadding(pad, pad, pad, pad)

        addView(tabsColumn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        droplet.apply {
            enablePressEffect = false
            // 透明放大镜：只折射不模糊，拖动时放大镜鼓起
            enableBackdropBlur = false
            cornerRadius = 999f
            bevelWidth = dpF(10)
            refractionHeight = dpF(5)
            refractionFalloff = 2.2f
            dispersionStrength = 0.04f
            visibility = GONE
        }
        addView(droplet, LayoutParams(0, 0, Gravity.TOP or Gravity.START))
    }

    fun setTabs(items: List<TabItem>) {
        tabsColumn.removeAllViews()
        tabs.clear()
        items.forEach { item ->
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(5))
            }
            val icon = ImageView(context).apply {
                setImageDrawable(item.icon)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            }
            root.addView(icon)
            val label = TextView(context).apply {
                text = item.title
                textSize = 10f
                maxLines = 1
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(0, dp(3), 0, 0)
            }
            root.addView(label, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
            tabs += TabHolder(root, icon, label)
            tabsColumn.addView(root, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                itemHeight,
            ).apply {
                if (tabs.size > 1) topMargin = itemGap
            })
        }
        selected = 0
        updateTabStyles()
        droplet.visibility = if (tabs.isEmpty()) GONE else VISIBLE
        requestLayout()
    }

    fun forceDarkMode(dark: Boolean) {
        overLight = !dark
        droplet.overLight = !dark
        updateTabStyles()
        droplet.invalidate()
    }

    // ==================== 选择与样式 ====================

    private fun selectTab(index: Int, animate: Boolean) {
        val clamped = index.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
        val changed = clamped != selected
        selected = clamped
        if (changed) updateTabStyles()
        if (animate) animateDropletTo(clamped) else syncDroplet()
        if (changed) onTabSelected?.invoke(clamped)
    }

    private fun updateTabStyles() {
        tabs.forEachIndexed { index, tab ->
            val color = if (index == selected) selectedTintColor else normalTintColor
            tab.icon?.imageTintList = ColorStateList.valueOf(color)
            tab.label.setTextColor(color)
        }
        droplet.invalidate()
    }

    // ==================== 玻璃滴定位与动画 ====================

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (settleAnimator?.isRunning != true && !dragging) syncDroplet()
    }

    private fun syncDroplet() {
        val tab = tabs.getOrNull(selected)?.root
        if (tab == null || tab.height <= 0) {
            droplet.visibility = GONE
            return
        }
        droplet.visibility = VISIBLE
        syncDropletSize(tab.width, tab.height)
        droplet.translationX = (tabsColumn.left + tab.left - paddingLeft).toFloat()
        droplet.translationY = (tabsColumn.top + tab.top - paddingTop).toFloat()
        droplet.scaleX = 1f
        droplet.scaleY = 1f
        droplet.invalidate()
        applyLensMagnification()
    }

    private fun syncDropletSize(w: Int, h: Int) {
        val lp = droplet.layoutParams as LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            droplet.layoutParams = lp
        }
    }

    private fun animateDropletTo(index: Int) {
        val tab = tabs.getOrNull(index)?.root ?: return
        if (tab.height <= 0) return
        syncDropletSize(tab.width, tab.height)

        settleAnimator?.cancel()
        val startY = droplet.translationY
        val targetX = (tabsColumn.left + tab.left - paddingLeft).toFloat()
        val targetY = (tabsColumn.top + tab.top - paddingTop).toFloat()
        val dist = targetY - startY
        if (abs(dist) < 0.5f) {
            syncDroplet()
            return
        }

        // 纵向移动：沿移动方向拉长（上限 ~24%），横向等体积收缩
        val stretch = 0.24f * min(1f, abs(dist) / (tab.height * 3f))
        val overshoot = OvershootInterpolator(1.1f)

        settleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val s = sin(PI.toFloat() * min(t * 1.15f, 1f))
                val sy = 1f + stretch * s
                val sx = 1f - stretch * 0.55f * s
                droplet.scaleX = sx
                droplet.scaleY = sy
                droplet.translationX = targetX
                droplet.translationY =
                    clampDropletY(startY + dist * overshoot.getInterpolation(t), sy)
                droplet.invalidate()
                applyLensMagnification()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled) syncDroplet()
                }
            })
            start()
        }
    }

    /** 按当前纵向拉伸量钳制平移，保证玻璃滴可视边缘始终留在栏内 */
    private fun clampDropletY(y: Float, scaleY: Float): Float {
        val colH = tabsColumn.height.toFloat()
        val h = droplet.height.toFloat()
        if (colH <= 0f || h <= 0f) return y
        val bulge = (scaleY - 1f) * h / 2f
        val minY = bulge
        val maxY = colH - h - bulge
        return if (minY <= maxY) y.coerceIn(minY, maxY) else (colH - h) / 2f
    }

    /** 被玻璃滴覆盖的图标项放大；离滴越近放得越大，让拖动手感更明确 */
    private fun applyLensMagnification() {
        if (droplet.visibility != VISIBLE || droplet.height <= 0) return
        val lensCenter = droplet.translationY + droplet.height / 2f
        val reach = itemHeight * 0.95f
        tabs.forEach { tab ->
            val root = tab.root
            val center = tabsColumn.top + root.top + root.height / 2f
            val d = abs(center - lensCenter)
            val k = (1f - d / reach).coerceIn(0f, 1f)
            val scale = 1f + 0.16f * k
            root.scaleX = scale
            root.scaleY = scale
        }
    }

    // ==================== 触摸：点击选择 + 拖拽玻璃滴 ====================

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(event.y - downY) > touchSlop) {
                    dragging = true
                    settleAnimator?.cancel()
                    // 按住拖拽时玻璃滴微微鼓起
                    droplet.scaleX = 1.07f
                    droplet.scaleY = 1.07f
                    Haptics.tick()
                }
                if (dragging) dragDropletTo(event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    dragging = false
                    selectTab(nearestTabIndex(), animate = true)
                } else {
                    selectTab(tabIndexAt(event.y), animate = true)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                animateDropletTo(selected)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dragDropletTo(y: Float) {
        if (tabsColumn.height <= 0 || droplet.height <= 0) return
        val local = y - paddingTop - droplet.height / 2f
        droplet.translationY = clampDropletY(local, droplet.scaleY)
        droplet.invalidate()
        applyLensMagnification()
    }

    private fun nearestTabIndex(): Int {
        val centerY = droplet.translationY + droplet.height / 2f
        var best = selected
        var bestDist = Float.MAX_VALUE
        tabs.forEachIndexed { index, tab ->
            val tabCenter = tabsColumn.top + tab.root.top + tab.root.height / 2f
            val d = abs(tabCenter - centerY)
            if (d < bestDist) {
                bestDist = d
                best = index
            }
        }
        return best
    }

    private fun tabIndexAt(y: Float): Int {
        val local = y - tabsColumn.top
        var best = 0
        var bestDist = Float.MAX_VALUE
        tabs.forEachIndexed { index, tab ->
            val center = tab.root.top + tab.root.height / 2f
            val d = abs(center - local)
            if (d < bestDist) {
                bestDist = d
                best = index
            }
        }
        return best
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Int): Float = v * resources.displayMetrics.density
}
