package com.yunting.app

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** 网易云接口与封面图的磁盘缓存。 */
object CacheStore {
    private lateinit var apiDir: File
    private lateinit var imageDir: File
    private val lock = Any()

    fun init(context: Context) {
        val root = File(context.cacheDir, "yunting_cache")
        apiDir = File(root, "api").apply { mkdirs() }
        imageDir = File(root, "images").apply { mkdirs() }
    }

    private fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format(Locale.US, "%02x", b))
        return sb.toString()
    }

    fun apiKey(url: String, cookie: String): String = hash("$cookie\n$url")

    fun apiGet(key: String): String? {
        if (!::apiDir.isInitialized) return null
        val file = File(apiDir, key)
        if (!file.isFile) return null
        return try {
            val raw = file.readText()
            val split = raw.indexOf('\n')
            if (split <= 0) return null
            val expires = raw.substring(0, split).toLongOrNull() ?: return null
            if (System.currentTimeMillis() > expires) {
                file.delete()
                null
            } else {
                raw.substring(split + 1)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun apiPut(key: String, text: String, ttlMs: Long) {
        if (!::apiDir.isInitialized) return
        synchronized(lock) {
            try {
                File(apiDir, key).writeText("${System.currentTimeMillis() + ttlMs}\n$text")
            } catch (_: Exception) {
            }
        }
    }

    fun imageGet(key: String): ByteArray? {
        if (!::imageDir.isInitialized) return null
        val file = File(imageDir, hash(key))
        if (!file.isFile || file.length() <= 0) return null
        return try {
            if (System.currentTimeMillis() - file.lastModified() > 7L * 24 * 60 * 60 * 1000) {
                file.delete()
                null
            } else {
                file.readBytes()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun imagePut(key: String, bytes: ByteArray) {
        if (!::imageDir.isInitialized || bytes.isEmpty()) return
        synchronized(lock) {
            try {
                File(imageDir, hash(key)).writeBytes(bytes)
            } catch (_: Exception) {
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            if (::apiDir.isInitialized) apiDir.deleteRecursively()
            if (::imageDir.isInitialized) imageDir.deleteRecursively()
            if (::apiDir.isInitialized) apiDir.mkdirs()
            if (::imageDir.isInitialized) imageDir.mkdirs()
        }
    }

    fun clearApi() {
        synchronized(lock) {
            if (::apiDir.isInitialized) {
                apiDir.deleteRecursively()
                apiDir.mkdirs()
            }
        }
    }

    fun sizeBytes(): Long {
        fun size(dir: File?): Long {
            if (dir == null || !dir.exists()) return 0L
            var total = 0L
            dir.listFiles()?.forEach { f ->
                total += if (f.isDirectory) size(f) else f.length()
            }
            return total
        }
        return size(if (::apiDir.isInitialized) apiDir else null) +
            size(if (::imageDir.isInitialized) imageDir else null)
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        if (bytes < 1024 * 1024) return "%.1f KB".format(bytes / 1024.0)
        return "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }
}
