package com.yunting.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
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
    private var dragging = false
    private var downY = 0f
    private var lastY = 0f
    private var moved = false

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val transPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private data class Block(
        val text: StaticLayout,
        val translation: StaticLayout?,
        val top: Int,
        val height: Int,
    )

    fun setLyrics(value: Lyrics) {
        animator?.cancel()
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
        this.scale = nextScale
        this.showTranslation = showTranslation
        reflow()
        if (current >= 0) {
            scrollY = targetScroll(current)
        }
        invalidate()
    }

    fun setStatus(text: String) {
        animator?.cancel()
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
            if (blocks.isNotEmpty() && !dragging) {
                val target = targetScroll(idx)
                animator?.cancel()
                animator = ValueAnimator.ofFloat(scrollY, target).apply {
                    duration = 380L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        scrollY = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else {
                invalidate()
            }
        }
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
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                dragging = true
                moved = false
                downY = event.y
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.y - downY) > dp(7)) moved = true
                val dy = lastY - event.y
                lastY = event.y
                scrollY = (scrollY + dy).coerceIn(0f, max(0f, contentHeight - height.toFloat()))
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                if (!moved && event.actionMasked == MotionEvent.ACTION_UP) {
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
            val distance = abs(i - current)
            val textColor = when {
                i == current -> C.RED
                distance == 1 -> C.LYRIC_NEAR
                distance == 2 -> C.LYRIC_MID
                else -> C.LYRIC_FAR
            }
            if (i == current) {
                // 当前行加柔和红色圆角底衬，长句换行时也能一眼定位
                highlightPaint.color = if (Theme.dark) 0x2EEC4141 else 0x12EC4141
                canvas.drawRoundRect(
                    dp(4f), y + dp(2f), w - dp(4f), y + block.height - dp(3f),
                    dp(14f), dp(14f), highlightPaint,
                )
            }
            block.text.getPaint().color = textColor
            canvas.save()
            canvas.translate(x, y)
            block.text.draw(canvas)
            canvas.restore()
            val trans = block.translation
            if (trans != null) {
                trans.getPaint().color = if (i == current) 0xCCEC4141.toInt() else C.MUTED
                canvas.save()
                canvas.translate(x, y + block.text.height + dp(2f))
                trans.draw(canvas)
                canvas.restore()
            }
        }
        canvas.restore()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
