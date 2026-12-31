package com.yunting.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import android.os.Handler
import android.os.Looper

object ImageLoader {
    fun init(context: Context) {
        // 磁盘缓存由 CacheStore 管理，初始化时确保目录就绪。
    }

    fun clearMemory() {
        cache.evictAll()
    }

    private val maxCache = (Runtime.getRuntime().maxMemory() / 10).coerceAtMost(48L * 1024 * 1024).toInt()
    private val cache = object : LruCache<String, Bitmap>(maxCache) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val executor = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())

    fun normalize(url: String?): String {
        if (url.isNullOrBlank()) return ""
        var u = url.trim()
        if (u.startsWith("//")) u = "https:$u"
        if (u.startsWith("http://")) u = "https://" + u.removePrefix("http://")
        return u
    }

    fun load(url: String?, callback: (Bitmap?) -> Unit) {
        val key = normalize(url)
        if (key.isBlank()) {
            callback(null)
            return
        }
        cache.get(key)?.let {
            callback(it)
            return
        }
        executor.execute {
            var bitmap: Bitmap? = null
            try {
                val diskBytes = CacheStore.imageGet(key)
                val bytes = if (diskBytes != null) {
                    diskBytes
                } else {
                    val conn = URL(key).openConnection() as HttpURLConnection
                    conn.connectTimeout = 12_000
                    conn.readTimeout = 18_000
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) YunTing/1.0")
                    conn.setRequestProperty("Referer", "https://music.163.com/")
                    val remote = conn.inputStream.use { it.readBytes() }
                    conn.disconnect()
                    CacheStore.imagePut(key, remote)
                    remote
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (bitmap != null) cache.put(key, bitmap)
            } catch (_: Throwable) {
                bitmap = null
            }
            main.post { callback(bitmap) }
        }
    }
}

class CoverView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private val path = Path()
    private var bitmap: Bitmap? = null
    private var shaderBitmap: Bitmap? = null
    private var cachedShader: BitmapShader? = null
    private var currentUrl: String = ""
    private var radius: Float = UI.dp(10).toFloat()
    private var placeholder: Int = 0
    private var placeholderSet: Boolean = false

    fun setRadiusDp(value: Int) {
        radius = UI.dp(value).toFloat()
        invalidate()
    }

    fun setPlaceholder(color: Int) {
        placeholder = color
        placeholderSet = true
        invalidate()
    }

    fun load(url: String?) {
        val key = ImageLoader.normalize(url)
        currentUrl = key
        bitmap = null
        cachedShader = null
        shaderBitmap = null
        invalidate()
        if (key.isBlank()) return
        ImageLoader.load(key) { bmp ->
            if (currentUrl == key) {
                bitmap = bmp
                invalidate()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        path.reset()
        path.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        val ph = if (placeholderSet) placeholder else C.SURFACE_2
        canvas.drawColor(ph)
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            val scale = maxOf(w / bmp.width, h / bmp.height)
            matrix.reset()
            matrix.setScale(scale, scale)
            matrix.postTranslate((w - bmp.width * scale) / 2f, (h - bmp.height * scale) / 2f)
            if (shaderBitmap !== bmp || cachedShader == null) {
                shaderBitmap = bmp
                cachedShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            val shader = cachedShader
            if (shader != null) {
                shader.setLocalMatrix(matrix)
                shaderPaint.shader = shader
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
            }
        } else {
            paint.color = ph
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.color = if (Theme.dark) 0x33FFFFFF else 0x22000000
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = UI.dp(1).toFloat()
            canvas.drawCircle(w / 2f, h / 2f, minOf(w, h) * 0.14f, paint)
            paint.style = Paint.Style.FILL
        }
        canvas.restore()
    }
}

fun ImageView.loadRounded(url: String?) {
    val key = ImageLoader.normalize(url)
    tag = key
    setImageDrawable(null)
    if (key.isBlank()) return
    ImageLoader.load(key) { bmp ->
        if (tag == key) setImageBitmap(bmp)
    }
}
