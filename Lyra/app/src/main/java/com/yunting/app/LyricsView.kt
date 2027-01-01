package com.yunting.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.max

/** 支持完整换行、中英双行、手动滚动和逐行平滑跟随的歌词视图。 */
class LyricsView(context: Context) : View(context) {
    private var lyrics: Lyrics = Lyrics(emptyList())
    private var current = -1
    private var status: String? = null
    private var large = false
    private var scale = 1f
    private var showTranslation = true
    private var blocks: List<Block> = emptyList()
    private var contentHeight = 0
    private var scrollY = 0f
    private var animator: ValueAnimator? = null
    private var focusAnimator: ValueAnimator? = null
    /** 当前高亮行的平滑焦点位置，用于歌词放大/着色过渡 */
    private var focus = -1f
    private var dragging = false
    private var downY = 0f
    private var lastY = 0f
    private var moved = false

    // 手势惯性：VelocityTracker 采样手指速度，OverScroller 做带摩擦的惯性滑行
    private val scroller = OverScroller(context)
    private var velocityTracker: VelocityTracker? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity
    private var browseUntil = 0L

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (dragging) return
            if (scroller.computeScrollOffset()) {
                scrollY = scroller.currY.toFloat().coerceIn(0f, maxScroll())
                invalidate()
                postOnAnimation(this)
            }
        }
    }

    private val browseTimeout = Runnable {
        if (!dragging && scroller.isFinished) {
            browseUntil = 0L
            if (current >= 0) animateTo(current)
        }
    }

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val transPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private data class Block(
        val text: StaticLayout,
        val translation: StaticLayout?,
        val top: Int,
        val height: Int,
    )

    fun setLyrics(value: Lyrics) {
        stopMotion()
        dragging = false
        lyrics = value
        current = if (value.lines.isEmpty()) -1 else 0
        scrollY = 0f
        status = null
        reflow()
        if (current >= 0) {
            scrollY = targetScroll(current)
            invalidate()
        }
    }

    fun setLarge(value: Boolean) {
        if (large == value) return
        stopMotion()
        large = value
        reflow()
        if (current >= 0) {
            scrollY = targetScroll(current)
            invalidate()
        }
    }

    /** 字号倍率与翻译显示开关，变更后立即重排并保持当前行居中。 */
    fun setStyle(scale: Float, showTranslation: Boolean) {
        val nextScale = scale.coerceIn(0.85f, 1.4f)
        if (abs(this.scale - nextScale) < 0.005f && this.showTranslation == showTranslation) return
        stopMotion()
        this.scale = nextScale
        this.showTranslation = showTranslation
        reflow()
        if (current >= 0) {
            scrollY = targetScroll(current)
        }
        invalidate()
    }

    fun setStatus(text: String) {
        stopMotion()
        dragging = false
        status = text
        lyrics = Lyrics(emptyList())
        current = -1
        blocks = emptyList()
        contentHeight = 0
        scrollY = 0f
        invalidate()
    }

    fun setTime(ms: Long) {
        val lines = lyrics.lines
        if (lines.isEmpty()) return
        var lo = 0
        var hi = lines.lastIndex
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].time <= ms) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx != current) {
            current = idx
            if (blocks.isNotEmpty() && !dragging && scroller.isFinished && SystemClock.uptimeMillis() >= browseUntil) {
                animateTo(idx)
            } else {
                animateFocus(idx)
                invalidate()
            }
        }
    }

    /** 自动跟随当前行：距离越远时间略长，缓出更平滑。 */
    private fun animateTo(index: Int) {
        val target = targetScroll(index)
        animateFocus(index)
        if (abs(target - scrollY) < 1f) {
            scrollY = target
            invalidate()
            return
        }
        animator?.cancel()
        cancelFling()
        val distanceRatio = abs(target - scrollY) / max(1f, height.toFloat())
        val animDuration = (280L + (distanceRatio * 260f).toLong()).coerceIn(280L, 560L)
        animator = ValueAnimator.ofFloat(scrollY, target).apply {
            duration = animDuration
            // 接近 iOS 的平滑缓出曲线：起步轻快、落位柔和，向下翻行不再一顿一顿
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            addUpdateListener {
                scrollY = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** 高亮行切换时做短暂的焦点放大/着色过渡。 */
    private fun animateFocus(index: Int) {
        if (index < 0) { focus = -1f; return }
        focusAnimator?.cancel()
        val from = if (focus < 0f) index.toFloat() else focus
        if (abs(from - index) > 6f) { focus = index.toFloat(); return }
        focusAnimator = ValueAnimator.ofFloat(from, index.toFloat()).apply {
            duration = 240L
            interpolator = PathInterpolator(0.2f, 0.9f, 0.3f, 1f)
            addUpdateListener {
                focus = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun maxScroll(): Float = max(0f, contentHeight - height.toFloat())

    private fun cancelFling() {
        removeCallbacks(flingRunnable)
        if (!scroller.isFinished) scroller.abortAnimation()
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun stopMotion() {
        animator?.cancel()
        animator = null
        focusAnimator?.cancel()
        focusAnimator = null
        cancelFling()
        removeCallbacks(browseTimeout)
        browseUntil = 0L
        recycleTracker()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        reflow()
        if (current >= 0) {
            scrollY = targetScroll(current)
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        stopMotion()
        super.onDetachedFromWindow()
    }

    private fun scheduleBrowseReturn() {
        browseUntil = SystemClock.uptimeMillis() + 3200L
        removeCallbacks(browseTimeout)
        postDelayed(browseTimeout, 3200L)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopMotion()
                dragging = true
                moved = false
                downY = event.y
                lastY = event.y
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                velocityTracker?.addMovement(event)
                if (!moved && abs(event.y - downY) > touchSlop) moved = true
                val dy = lastY - event.y
                lastY = event.y
                if (moved) {
                    scrollY = (scrollY + dy).coerceIn(0f, maxScroll())
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasMoved = moved
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                val vt = velocityTracker
                var flingVy = 0f
                if (vt != null) {
                    vt.addMovement(event)
                    vt.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                    flingVy = vt.yVelocity
                    recycleTracker()
                }
                if (wasMoved) {
                    // 抬手后按手指速度继续惯性滑行，带摩擦减速并自动停在上下边界
                    val maxY = maxScroll().toInt()
                    val velocity = (-flingVy).toInt().coerceIn(-maxFlingVelocity, maxFlingVelocity)
                    if (event.actionMasked == MotionEvent.ACTION_UP && abs(flingVy) >= minFlingVelocity && maxY > 0) {
                        cancelFling()
                        scroller.fling(0, scrollY.toInt(), 0, velocity, 0, 0, 0, maxY, 0, 0)
                        postOnAnimation(flingRunnable)
                    }
                    scheduleBrowseReturn()
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    performClick()
                }
                return true
            }
        }
        return true
    }

    @SuppressLint("WrongConstant")
    private fun reflow() {
        val width = width
        if (width <= 0 || lyrics.lines.isEmpty()) {
            blocks = emptyList()
            contentHeight = 0
            return
        }
        val maxWidth = (width - dp(24)).coerceAtLeast(dp(40))
        textPaint.textSize = dp((if (large) 19f else 14.5f) * scale)
        transPaint.textSize = dp((if (large) 13f else 10.5f) * scale)
        textPaint.textAlign = Paint.Align.LEFT
        transPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        transPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val lineGap = dp((if (large) 14f else 11f) * scale).toInt()
        val result = ArrayList<Block>(lyrics.lines.size)
        var top = 0
        for (line in lyrics.lines) {
            val text = StaticLayout.Builder
                .obtain(line.text, 0, line.text.length, textPaint, maxWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setLineSpacing(dp(2.5f * scale), 1f)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL)
                .build()
            val trans = if (showTranslation && line.translation.isNotBlank()) {
                StaticLayout.Builder
                    .obtain(line.translation, 0, line.translation.length, transPaint, maxWidth)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setIncludePad(false)
                    .setLineSpacing(dp(1.5f * scale), 1f)
                    .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                    .build()
            } else null
            val h = text.height + (trans?.height ?: 0) + lineGap
            result.add(Block(text, trans, top, h))
            top += h
        }
        blocks = result
        contentHeight = top
    }

    private fun targetScroll(index: Int): Float {
        val block = blocks.getOrNull(index) ?: return 0f
        val target = block.top + block.height / 2f - height / 2f
        return target.coerceIn(0f, max(0f, contentHeight - height.toFloat()))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (focus < 0f) focus = current.toFloat()
        if (blocks.isEmpty()) {
            textPaint.color = C.FAINT
            textPaint.textSize = dp(13f)
            textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(status ?: "暂无歌词", w / 2f, h / 2f + dp(4f), textPaint)
            return
        }
        canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        val x = dp(12).toFloat()
        textPaint.textAlign = Paint.Align.LEFT
        transPaint.textAlign = Paint.Align.LEFT
        for (i in blocks.indices) {
            val block = blocks[i]
            val y = block.top - scrollY
            if (y + block.height < 0f || y > h) continue
            val distance = abs(i - focus)
            val focusAmount = (1f - distance.coerceIn(0f, 1f))
            val textColor = when {
                distance < 0.5f -> blendColor(C.LYRIC_NEAR, C.RED, focusAmount * 2f)
                distance < 1.5f -> blendColor(C.LYRIC_MID, C.LYRIC_NEAR, (1.5f - distance))
                distance < 2.5f -> blendColor(C.LYRIC_FAR, C.LYRIC_MID, (2.5f - distance))
                else -> C.LYRIC_FAR
            }
            // 上下边缘柔和淡出，歌词进出视野不再生硬截断
            val edge = dp(30f)
            val alpha = (minOf(y + block.height, h - y) / edge).coerceIn(0f, 1f)
            val scaleLine = 1f + 0.055f * focusAmount
            val cx = w / 2f
            val cy = y + block.height / 2f
            block.text.getPaint().color = textColor
            block.text.getPaint().alpha = (255 * alpha).toInt().coerceIn(0, 255)
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(scaleLine, scaleLine)
            canvas.translate(-cx, -cy)
            canvas.save()
            canvas.translate(x, y)
            block.text.draw(canvas)
            canvas.restore()
            val trans = block.translation
            if (trans != null) {
                trans.getPaint().color = C.MUTED
                trans.getPaint().alpha = ((if (i == current) 230 else 190) * alpha).toInt().coerceIn(0, 255)
                canvas.save()
                canvas.translate(x, y + block.text.height + dp(2f))
                trans.draw(canvas)
                canvas.restore()
            }
            canvas.restore()
        }
        canvas.restore()
    }

    private fun blendColor(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * k).toInt()
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * k).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * k).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * k).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
