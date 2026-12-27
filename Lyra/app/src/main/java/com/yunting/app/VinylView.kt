package com.yunting.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator

/** 黑胶唱片封面：旋转唱片 + 圆形专辑封面。 */
class VinylView(context: Context) : View(context) {
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = UI.dp(0.7f).toFloat()
        color = 0x18FFFFFF
    }
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = UI.dp(1f).toFloat()
        color = 0x33FFFFFF
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = UI.dp(2f).toFloat()
        color = 0x22FFFFFF
    }
    private val matrix = Matrix()
    private val clipPath = Path()
    private var bitmap: Bitmap? = null
    private var discBitmap: Bitmap? = null
    private var discSize = 0
    private var artShader: BitmapShader? = null
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A0A0C.toInt() }
    private val spindlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF333338.toInt() }
    private var currentUrl = ""
    private var angle = 0f
    private var playing = false
    private var animator: ValueAnimator? = null

    fun setCover(url: String?) {
        val key = ImageLoader.normalize(url)
        if (key == currentUrl) return
        currentUrl = key
        bitmap = null
        artShader = null
        invalidate()
        if (key.isBlank()) return
        ImageLoader.load(key) { bmp ->
            if (currentUrl == key) {
                bitmap = bmp
                artShader = bmp?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
                invalidate()
            }
        }
    }

    fun animateSwitch() {
        if (visibility != View.VISIBLE) return
        animate().cancel()
        animate()
            .alpha(0.15f)
            .translationX(width * 0.18f)
            .rotation(-12f)
            .scaleX(0.82f)
            .scaleY(0.82f)
            .setDuration(210L)
            .withEndAction {
                translationX = -width * 0.18f
                rotation = 12f
                animate()
                    .alpha(1f)
                    .translationX(0f)
                    .rotation(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(330L)
                    .start()
            }
            .start()
    }

    fun setPlaying(value: Boolean) {
        playing = value
        if (value) startRotation() else animator?.pause()
    }

    private fun startRotation() {
        val a = animator
        if (a == null) {
            animator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 20_000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    angle = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else if (a.isPaused) {
            a.resume()
        } else if (!a.isStarted) {
            a.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (playing) startRotation()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        discBitmap?.recycle()
        discBitmap = null
        discSize = 0
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val radius = minOf(w, h) / 2f - UI.dp(2f)
        val size = (minOf(w, h)).toInt()
        if (discBitmap == null || discSize != size) {
            discBitmap?.recycle()
            discSize = size
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                size / 2f, size / 2f, radius,
                intArrayOf(0xFF2A2A2E.toInt(), 0xFF111114.toInt(), 0xFF050506.toInt()),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP,
            )
            c.drawCircle(size / 2f, size / 2f, radius, p)
            for (i in 1..14) {
                c.drawCircle(size / 2f, size / 2f, radius * (0.38f + i * 0.041f), groovePaint)
            }
            c.drawCircle(size / 2f, size / 2f, radius - UI.dp(1f), ringPaint)
            c.drawArc(
                size / 2f - radius * 0.75f, size / 2f - radius * 0.75f,
                size / 2f + radius * 0.75f, size / 2f + radius * 0.75f,
                205f, 70f, false, highlightPaint,
            )
            discBitmap = bmp
        }
        discBitmap?.let { canvas.drawBitmap(it, cx - size / 2f, cy - size / 2f, null) }

        val artRadius = radius * 0.35f
        canvas.save()
        canvas.rotate(angle, cx, cy)
        clipPath.reset()
        clipPath.addCircle(cx, cy, artRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        canvas.drawColor(0xFF151518.toInt())
        val bmp = bitmap
        val shader = artShader
        if (bmp != null && shader != null && !bmp.isRecycled) {
            val scale = maxOf(artRadius * 2f / bmp.width, artRadius * 2f / bmp.height)
            matrix.reset()
            matrix.setScale(scale, scale)
            matrix.postTranslate(cx - bmp.width * scale / 2f, cy - bmp.height * scale / 2f)
            shader.setLocalMatrix(matrix)
            artPaint.shader = shader
            canvas.drawCircle(cx, cy, artRadius, artPaint)
            artPaint.shader = null
        } else {
            canvas.drawCircle(cx, cy, artRadius, fallbackPaint)
        }
        canvas.restore()
        canvas.drawCircle(cx, cy, artRadius, ringPaint)
        canvas.drawCircle(cx, cy, UI.dp(4f).toFloat(), holePaint)
        canvas.drawCircle(cx, cy, UI.dp(1.5f).toFloat(), spindlePaint)
    }
}
