package com.yunting.app

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 应用内多线程分块下载器：
 * - 每个任务最多 4 条 HTTP Range 连接并行下载同一文件的不同分段；
 * - 先写入应用专属目录的 .part 临时文件，完成后转为正式文件并发布到系统 Download/云听；
 * - 服务器不支持 Range 时自动退化为单连接整文件下载。
 */
object MultiDownloader {
    private const val THREADS = 4
    private const val MIN_SEGMENT_BYTES = 1L * 1024L * 1024L
    private const val BUFFER = 64 * 1024

    private val pool = Executors.newCachedThreadPool()

    private class Task(
        val id: Long,
        val context: Context,
        val fileName: String,
        val mime: String,
        val url: String,
    ) {
        val running = AtomicBoolean(true)
        val cancelled = AtomicBoolean(false)
        @Volatile var totalBytes: Long = -1L
        val downloaded = AtomicLong(0L)
        private val conns = java.util.Collections.synchronizedList(ArrayList<HttpURLConnection>())

        fun register(c: HttpURLConnection) {
            conns.add(c)
        }

        fun cancel() {
            cancelled.set(true)
            running.set(false)
            synchronized(conns) {
                conns.forEach { runCatching { it.disconnect() } }
                conns.clear()
            }
        }

        fun workDir(context: Context): File {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            return File(base, Downloads.DIR).apply { mkdirs() }
        }

        fun run() {
            var part: File? = null
            try {
                val dir = workDir(context)
                val finalLocal = File(dir, fileName)
                part = File(dir, "$fileName.part")
                if (part.exists()) part.delete()
                val ok = downloadTo(part)
                if (!ok || !running.get()) {
                    MultiDownloader.finish(id, false, cancelled.get())
                    runCatching { part.delete() }
                    return
                }
                if (finalLocal.exists()) finalLocal.delete()
                if (!part.renameTo(finalLocal)) {
                    part.copyTo(finalLocal, overwrite = true)
                    part.delete()
                }
                // 发布到系统 Download/云听，方便用户在文件管理里看到；失败则保留应用目录文件照样可播放
                val published = runCatching { publish(finalLocal) }.getOrDefault(false)
                if (published) {
                    runCatching { finalLocal.delete() }
                }
                MultiDownloader.finish(id, true, false)
            } catch (_: Throwable) {
                MultiDownloader.finish(id, false, cancelled.get())
                runCatching { part?.delete() }
            }
        }

        private fun downloadTo(part: File): Boolean {
            val probe = URL(url).openConnection() as HttpURLConnection
            register(probe)
            probe.connectTimeout = 15000
            probe.readTimeout = 20000
            probe.instanceFollowRedirects = true
            probe.setRequestProperty("Range", "bytes=0-0")
            probe.setRequestProperty("User-Agent", "Lyra/Android")
            val code = probe.responseCode
            if (code !in 200..299) return false
            val contentRange = probe.getHeaderField("Content-Range").orEmpty()
            val total = when {
                code == 206 && contentRange.contains('/') ->
                    contentRange.substringAfter('/').trim().toLongOrNull() ?: -1L
                else -> probe.contentLengthLong.takeIf { it > 0L } ?: -1L
            }
            runCatching { probe.inputStream.close() }
            runCatching { probe.disconnect() }
            if (total <= 0L) return false
            totalBytes = total
            val rangeSupported = code == 206 && contentRange.startsWith("bytes 0-0/")
            if (!rangeSupported || total < MIN_SEGMENT_BYTES * 2) {
                // 单连接整文件（同时支持 206 但文件较小的情况，用 0- 重新请求）
                return singleStream(part, total, rangeSupported)
            }
            val threads = THREADS
            val chunk = total / threads
            val futures = ArrayList<java.util.concurrent.Future<Boolean>>()
            for (i in 0 until threads) {
                val start = i * chunk
                val end = if (i == threads - 1) total - 1 else start + chunk - 1
                futures.add(pool.submit<Boolean> { segment(part, start, end) })
            }
            var allOk = true
            for (f in futures) {
                val r = runCatching { f.get() }.getOrDefault(false)
                if (!r) allOk = false
            }
            return allOk && running.get() && part.length() >= total
        }

        private fun singleStream(part: File, total: Long, useRange: Boolean): Boolean {
            val c = URL(url).openConnection() as HttpURLConnection
            register(c)
            c.connectTimeout = 15000
            c.readTimeout = 25000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Lyra/Android")
            if (useRange) c.setRequestProperty("Range", "bytes=0-")
            if (c.responseCode !in 200..299) return false
            RandomAccessFile(part, "rw").use { raf ->
                raf.setLength(0)
                c.inputStream.use { inp ->
                    val buf = ByteArray(BUFFER)
                    while (running.get()) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        raf.write(buf, 0, n)
                        downloaded.addAndGet(n.toLong())
                    }
                }
            }
            return downloaded.get() >= total
        }

        private fun segment(part: File, start: Long, end: Long): Boolean {
            val expected = end - start + 1
            var written = 0L
            var attempt = 0
            while (attempt < 3 && written < expected && running.get()) {
                attempt++
                var c: HttpURLConnection? = null
                try {
                    c = URL(url).openConnection() as HttpURLConnection
                    register(c)
                    c.connectTimeout = 15000
                    c.readTimeout = 25000
                    c.instanceFollowRedirects = true
                    c.setRequestProperty("User-Agent", "Lyra/Android")
                    c.setRequestProperty("Range", "bytes=${start + written}-$end")
                    if (c.responseCode != 206) throw IllegalStateException("range not supported")
                    c.inputStream.use { inp ->
                        RandomAccessFile(part, "rw").use { raf ->
                            raf.seek(start + written)
                            val buf = ByteArray(BUFFER)
                            while (written < expected && running.get()) {
                                val want = minOf(BUFFER.toLong(), expected - written).toInt()
                                val n = inp.read(buf, 0, want)
                                if (n < 0) break
                                raf.write(buf, 0, n)
                                written += n
                                downloaded.addAndGet(n.toLong())
                            }
                        }
                    }
                } catch (_: Throwable) {
                    if (!running.get()) return false
                } finally {
                    runCatching { c?.disconnect() }
                }
            }
            return written >= expected && running.get()
        }

        private fun publish(local: File): Boolean {
            val name = fileName
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + Downloads.DIR)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
                var ok = false
                runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        local.inputStream().use { inp -> inp.copyTo(out, BUFFER) }
                        out.flush()
                    }
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    resolver.update(uri, done, null, null)
                    ok = true
                }
                if (!ok) runCatching { resolver.delete(uri, null, null) }
                return ok
            }
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                Downloads.DIR,
            ).apply { mkdirs() }
            val dest = File(dir, name)
            return runCatching {
                local.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out, BUFFER) } }
                dest.isFile && dest.length() > 0L
            }.getOrDefault(false)
        }
    }

    private val lock = Any()
    private val active = HashMap<Long, Task>()
    private val failed = HashSet<Long>()

    fun start(context: Context, record: DownloadRecord, url: String, mime: String) {
        val app = context.applicationContext
        val task = Task(record.id, app, record.file, mime, url)
        synchronized(lock) {
            failed.remove(record.id)
            active[record.id] = task
        }
        pool.execute { task.run() }
    }

    private fun finish(id: Long, success: Boolean, cancelled: Boolean) {
        synchronized(lock) {
            active.remove(id)
            if (cancelled) {
                failed.remove(id)
            } else if (!success) {
                failed.add(id)
            } else {
                failed.remove(id)
            }
        }
    }

    fun cancel(id: Long) {
        val t = synchronized(lock) { active.remove(id) }
        t?.cancel()
    }

    fun isActive(id: Long): Boolean = synchronized(lock) { active.containsKey(id) }

    /** 当前应用内任务状态快照（含失败标记），供 Downloads.statusMap 合并。 */
    fun snapshot(): Map<Long, DownloadInfo> {
        val out = HashMap<Long, DownloadInfo>()
        val tasks: List<Task>
        val fails: List<Long>
        synchronized(lock) {
            tasks = active.values.toList()
            fails = failed.toList()
        }
        for (t in tasks) {
            val total = t.totalBytes
            val sofar = t.downloaded.get()
            val progress = if (total > 0L) ((sofar * 100L) / total).toInt().coerceIn(0, 99) else 0
            out[t.id] = DownloadInfo(DownloadManager.STATUS_RUNNING, progress, "", sofar, if (total > 0L) total else 0L, 0L)
        }
        for (id in fails) {
            out[id] = DownloadInfo(DownloadManager.STATUS_FAILED, 0, "", 0L, 0L, 0L)
        }
        return out
    }

    fun get(id: Long): DownloadInfo? = snapshot()[id]
}
