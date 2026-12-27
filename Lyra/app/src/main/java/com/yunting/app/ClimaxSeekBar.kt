package com.yunting.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.SeekBar

/** 在进度条上标出网易云返回的副歌/高潮区间。 */
class ClimaxSeekBar(context: Context) : SeekBar(context) {
    private var climaxStart = -1L
    private var climaxEnd = -1L
    private var total = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setClimax(start: Long, end: Long, duration: Long) {
        climaxStart = start
        climaxEnd = end
        total = duration
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (climaxStart < 0 || climaxEnd <= climaxStart || total <= 0) return
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        if (right <= left) return
        val x1 = left + (climaxStart.toFloat() / total) * (right - left)
        val x2 = left + (climaxEnd.toFloat() / total) * (right - left)
        val y = height / 2f
        paint.color = 0x55EC4141.toInt()
        canvas.drawRoundRect(
            x1, y - UI.dp(2.5f).toFloat(), x2, y + UI.dp(2.5f).toFloat(),
            UI.dp(3f).toFloat(), UI.dp(3f).toFloat(), paint,
        )
        paint.color = 0xAAEC4141.toInt()
        canvas.drawCircle(x1, y, UI.dp(2.2f).toFloat(), paint)
        canvas.drawCircle(x2, y, UI.dp(2.2f).toFloat(), paint)
    }
}
