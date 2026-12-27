package com.yunting.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

enum class Icon { HOME, SEARCH, USER, PLAY, PAUSE, NEXT, PREV, BACK, DOWNLOAD, QUALITY, LIST, PLAYLIST, MUSIC, MORE, CLOSE, CHECK, LOGOUT, ARROW, REFRESH, PLUS, HEART, HEART_FILLED, REPEAT, REPEAT_ONE, SHUFFLE, MIC }

class IconView(context: Context, type: Icon, color: Int, private val px: Int) : View(context) {
    var type: Icon = type
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 2.05f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }
    private val path = Path()

    init {
        layoutParams = android.view.ViewGroup.LayoutParams(px, px)
    }

    fun setColor(color: Int) {
        paint.color = color
        fill.color = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(px, px)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = px / 24f
        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(0f, 0f)
        path.reset()
        when (type) {
            Icon.HOME -> {
                path.moveTo(3.2f, 10.4f); path.lineTo(12f, 3.2f); path.lineTo(20.8f, 10.4f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(5.2f, 9.4f); path.lineTo(5.2f, 20.4f); path.lineTo(18.8f, 20.4f); path.lineTo(18.8f, 9.4f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(10f, 20.4f); path.lineTo(10f, 14.2f); path.lineTo(14f, 14.2f); path.lineTo(14f, 20.4f)
                canvas.drawPath(path, paint)
            }
            Icon.SEARCH -> {
                canvas.drawCircle(10.7f, 10.7f, 6.4f, paint)
                path.moveTo(15.6f, 15.6f); path.lineTo(20.8f, 20.8f)
                canvas.drawPath(path, paint)
            }
            Icon.USER -> {
                canvas.drawCircle(12f, 7.8f, 3.7f, paint)
                path.moveTo(4.8f, 20.6f)
                path.cubicTo(5.6f, 16.3f, 8.4f, 14.1f, 12f, 14.1f)
                path.cubicTo(15.6f, 14.1f, 18.4f, 16.3f, 19.2f, 20.6f)
                canvas.drawPath(path, paint)
            }
            Icon.PLAY -> {
                path.moveTo(8.4f, 5.2f); path.lineTo(19.2f, 12f); path.lineTo(8.4f, 18.8f); path.close()
                canvas.drawPath(path, fill)
            }
            Icon.PAUSE -> {
                canvas.drawRoundRect(7.2f, 5.2f, 10.6f, 18.8f, 1.2f, 1.2f, fill)
                canvas.drawRoundRect(13.4f, 5.2f, 16.8f, 18.8f, 1.2f, 1.2f, fill)
            }
            Icon.NEXT -> {
                path.moveTo(6f, 5.4f); path.lineTo(16f, 12f); path.lineTo(6f, 18.6f); path.close()
                canvas.drawPath(path, fill)
                canvas.drawRoundRect(17.6f, 5.4f, 19.2f, 18.6f, 0.8f, 0.8f, fill)
            }
            Icon.PREV -> {
                canvas.drawRoundRect(4.8f, 5.4f, 6.4f, 18.6f, 0.8f, 0.8f, fill)
                path.moveTo(18f, 5.4f); path.lineTo(8f, 12f); path.lineTo(18f, 18.6f); path.close()
                canvas.drawPath(path, fill)
            }
            Icon.BACK -> {
                path.moveTo(15f, 4.2f); path.lineTo(7.2f, 12f); path.lineTo(15f, 19.8f)
                canvas.drawPath(path, paint)
            }
            Icon.ARROW -> {
                path.moveTo(9.2f, 5f); path.lineTo(16.2f, 12f); path.lineTo(9.2f, 19f)
                canvas.drawPath(path, paint)
            }
            Icon.DOWNLOAD -> {
                path.moveTo(12f, 3.4f); path.lineTo(12f, 14.8f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(7.2f, 10.2f); path.lineTo(12f, 15f); path.lineTo(16.8f, 10.2f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(4f, 20.2f); path.lineTo(20f, 20.2f)
                canvas.drawPath(path, paint)
            }
            Icon.QUALITY -> {
                canvas.drawLine(3f, 6.5f, 21f, 6.5f, paint)
                canvas.drawLine(3f, 12f, 21f, 12f, paint)
                canvas.drawLine(3f, 17.5f, 21f, 17.5f, paint)
                canvas.drawCircle(8f, 6.5f, 2.1f, fill)
                canvas.drawCircle(15.5f, 12f, 2.1f, fill)
                canvas.drawCircle(10.5f, 17.5f, 2.1f, fill)
            }
            Icon.LIST -> {
                canvas.drawLine(4f, 6f, 20f, 6f, paint)
                canvas.drawLine(4f, 12f, 20f, 12f, paint)
                canvas.drawLine(4f, 18f, 20f, 18f, paint)
            }
            Icon.PLAYLIST -> {
                canvas.drawLine(4f, 6f, 10.5f, 6f, paint)
                path.moveTo(13f, 3.8f); path.lineTo(18f, 6f); path.lineTo(13f, 8.2f); path.close()
                canvas.drawPath(path, fill)
                canvas.drawLine(4f, 12f, 20f, 12f, paint)
                canvas.drawLine(4f, 18f, 20f, 18f, paint)
            }
            Icon.REPEAT -> {
                path.moveTo(5f, 9f); path.lineTo(17.5f, 9f)
                path.moveTo(15f, 5.8f); path.lineTo(19f, 9f); path.lineTo(15f, 12.2f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(19f, 15f); path.lineTo(6.5f, 15f)
                path.moveTo(9f, 11.8f); path.lineTo(5f, 15f); path.lineTo(9f, 18.2f)
                canvas.drawPath(path, paint)
            }
            Icon.REPEAT_ONE -> {
                path.moveTo(5f, 9f); path.lineTo(17.5f, 9f)
                path.moveTo(15f, 5.8f); path.lineTo(19f, 9f); path.lineTo(15f, 12.2f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(19f, 15f); path.lineTo(6.5f, 15f)
                path.moveTo(9f, 11.8f); path.lineTo(5f, 15f); path.lineTo(9f, 18.2f)
                canvas.drawPath(path, paint)
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = this@IconView.paint.color
                    textSize = 6.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText("1", 12f, 14.5f, textPaint)
            }
            Icon.SHUFFLE -> {
                path.moveTo(4f, 7f); path.lineTo(8f, 7f); path.lineTo(15.5f, 17f); path.lineTo(19.5f, 17f)
                path.moveTo(17f, 14.3f); path.lineTo(20.5f, 17f); path.lineTo(17f, 19.7f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(4f, 17f); path.lineTo(8f, 17f); path.lineTo(15.5f, 7f); path.lineTo(19.5f, 7f)
                path.moveTo(17f, 4.3f); path.lineTo(20.5f, 7f); path.lineTo(17f, 9.7f)
                canvas.drawPath(path, paint)
            }
            Icon.MIC -> {
                path.addRoundRect(
                    android.graphics.RectF(9f, 2.8f, 15f, 13.2f),
                    3.1f, 3.1f, android.graphics.Path.Direction.CW,
                )
                canvas.drawPath(path, paint)
                path.reset()
                canvas.drawArc(5.2f, 8.2f, 18.8f, 17.5f, 0f, 180f, false, paint)
                canvas.drawLine(12f, 17.5f, 12f, 21f, paint)
                canvas.drawLine(8.8f, 21f, 15.2f, 21f, paint)
            }
            Icon.MUSIC -> {
                path.moveTo(9f, 17.4f); path.lineTo(9f, 5.4f); path.lineTo(19f, 3.2f); path.lineTo(19f, 15.2f)
                canvas.drawPath(path, paint)
                canvas.drawCircle(6.8f, 17.8f, 2.6f, fill)
                canvas.drawCircle(16.8f, 15.6f, 2.6f, fill)
            }
            Icon.MORE -> {
                canvas.drawCircle(5.2f, 12f, 1.7f, fill)
                canvas.drawCircle(12f, 12f, 1.7f, fill)
                canvas.drawCircle(18.8f, 12f, 1.7f, fill)
            }
            Icon.CLOSE -> {
                canvas.drawLine(5.4f, 5.4f, 18.6f, 18.6f, paint)
                canvas.drawLine(18.6f, 5.4f, 5.4f, 18.6f, paint)
            }
            Icon.CHECK -> {
                path.moveTo(4.6f, 12.4f); path.lineTo(9.7f, 17.4f); path.lineTo(19.6f, 6.4f)
                canvas.drawPath(path, paint)
            }
            Icon.LOGOUT -> {
                path.moveTo(11f, 4.2f); path.lineTo(5f, 4.2f); path.lineTo(5f, 19.8f); path.lineTo(11f, 19.8f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(10f, 12f); path.lineTo(20f, 12f)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(16.4f, 8.2f); path.lineTo(20.2f, 12f); path.lineTo(16.4f, 15.8f)
                canvas.drawPath(path, paint)
            }
            Icon.REFRESH -> {
                canvas.drawArc(4.2f, 4.2f, 19.8f, 19.8f, 38f, 280f, false, paint)
                path.moveTo(18.8f, 3.6f); path.lineTo(19.2f, 9.2f); path.lineTo(13.8f, 8.2f)
                canvas.drawPath(path, paint)
            }
            Icon.PLUS -> {
                canvas.drawLine(12f, 5f, 12f, 19f, paint)
                canvas.drawLine(5f, 12f, 19f, 12f, paint)
            }
            Icon.HEART -> {
                path.moveTo(12f, 20.2f)
                path.cubicTo(4.4f, 14.6f, 2.4f, 9.4f, 5.5f, 6.2f)
                path.cubicTo(8.2f, 3.5f, 11.2f, 5.6f, 12f, 7.4f)
                path.cubicTo(12.8f, 5.6f, 15.8f, 3.5f, 18.5f, 6.2f)
                path.cubicTo(21.6f, 9.4f, 19.6f, 14.6f, 12f, 20.2f)
                path.close()
                canvas.drawPath(path, paint)
            }
            Icon.HEART_FILLED -> {
                path.moveTo(12f, 20.2f)
                path.cubicTo(4.4f, 14.6f, 2.4f, 9.4f, 5.5f, 6.2f)
                path.cubicTo(8.2f, 3.5f, 11.2f, 5.6f, 12f, 7.4f)
                path.cubicTo(12.8f, 5.6f, 15.8f, 3.5f, 18.5f, 6.2f)
                path.cubicTo(21.6f, 9.4f, 19.6f, 14.6f, 12f, 20.2f)
                path.close()
                canvas.drawPath(path, fill)
            }
        }
        canvas.restore()
    }
}
