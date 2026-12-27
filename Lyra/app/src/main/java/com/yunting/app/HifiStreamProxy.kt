package com.yunting.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.math.min

/**
 * 高解析音源边下边播：
 * 后台把网络流写入本地文件，同时用 127.0.0.1 的 HTTP 服务按 Range 供播放器读取。
 */
class HifiStreamProxy(
    private val context: Context,
    private val songId: Long,
    private val info: SongUrl,
) {
    private val dir = File(context.cacheDir, "hifi").apply { mkdirs() }
    private val partFile = File(dir, "${songId}_${info.level}.part")
    private val doneFile = File(dir, "${songId}_${info.level}.done")
    private val lock = Object()

    @Volatile private var downloaded = 0L
    @Volatile private var total = -1L
    @Volatile private var failed = false
    @Volatile private var finished = false
    @Volatile private var stopped = false

    private var server: ServerSocket? = null
    private var downloader: Thread? = null
    private var connection: HttpURLConnection? = null

    /** 返回可供 MediaPlayer 播放的本地地址；失败返回 null。 */
    fun start(): String? {
        runCatching { partFile.delete() }
        runCatching { doneFile.delete() }
        runCatching { partFile.createNewFile() }

        val socket = runCatching {
            ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        }.getOrNull() ?: return null
        server = socket

        downloader = Thread({ download() }, "hifi-download-$songId").apply {
            isDaemon = true
            start()
        }
        Thread({ acceptLoop(socket) }, "hifi-server-$songId").apply {
            isDaemon = true
            start()
        }
        return "http://127.0.0.1:${socket.localPort}/stream"
    }

    /** 等到已下载到至少 minBytes；超时或失败返回 false。 */
    fun awaitReady(minBytes: Long, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (!stopped && !failed && downloaded < minBytes &&
                System.currentTimeMillis() < deadline
            ) {
                lock.wait(100)
            }
            return downloaded >= minBytes
        }
    }

    fun stop() {
        stopped = true
        runCatching { server?.close() }
        server = null
        runCatching { connection?.disconnect() }
        downloader?.interrupt()
        downloader = null
        synchronized(lock) { lock.notifyAll() }
        if (finished) {
            runCatching {
                if (partFile.exists() && !partFile.name.endsWith(".flac")) {
                    // 保留 .part 供下次启动时复用，done 标记完整性
                    if (!doneFile.exists()) doneFile.writeText("1")
                }
            }
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!stopped) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            Thread({ handle(client) }, "hifi-client-$songId").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun download() {
        var out: FileOutputStream? = null
        try {
            val conn = (URL(info.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) YunTing/2.2")
                setRequestProperty("Referer", "https://music.163.com/")
            }
            connection = conn
            conn.connect()
            if (conn.responseCode !in 200..299) {
                failed = true
                return
            }
            total = conn.contentLengthLong.takeIf { it > 0 } ?: info.size
            out = FileOutputStream(partFile, false)
            conn.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (!stopped) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    out.flush()
                    synchronized(lock) {
                        downloaded += n
                        lock.notifyAll()
                    }
                }
            }
            out.close()
            out = null
            if (!failed) {
                finished = true
                runCatching { doneFile.writeText("1") }
            }
        } catch (_: Exception) {
            failed = true
        } finally {
            runCatching { out?.close() }
            runCatching { connection?.disconnect() }
            synchronized(lock) { lock.notifyAll() }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 30_000
            val input = client.getInputStream()
            val reader = input.bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine().orEmpty()
            val method = requestLine.substringBefore(' ').uppercase()
            var rangeHeader: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(':').trim()
                }
            }

            // 等下载线程拿到总长度
            val deadline = System.currentTimeMillis() + 20_000L
            while (total <= 0 && !failed && !stopped && System.currentTimeMillis() < deadline) {
                synchronized(lock) { lock.wait(100) }
            }
            if (total <= 0 || failed) {
                writeError(client, "503 Service Unavailable")
                return
            }

            var start = 0L
            var end = total - 1
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val spec = rangeHeader.removePrefix("bytes=").substringBefore(',')
                start = spec.substringBefore('-').toLongOrNull() ?: 0L
                val endPart = spec.substringAfter('-', "")
                if (endPart.isNotBlank()) end = endPart.toLongOrNull() ?: end
            }
            if (start >= total) {
                writeError(client, "416 Range Not Satisfiable")
                return
            }
            end = end.coerceAtMost(total - 1)
            if (end < start) end = total - 1

            // 等到起点数据可读
            val waitUntil = System.currentTimeMillis() + 30_000L
            while (downloaded <= start && !failed && !stopped &&
                System.currentTimeMillis() < waitUntil
            ) {
                synchronized(lock) { lock.wait(100) }
            }
            if (downloaded <= start || failed) {
                writeError(client, "503 Service Unavailable")
                return
            }

            val partial = rangeHeader != null || start > 0L
            val header = buildString {
                append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: audio/flac\r\n")
                append("Accept-Ranges: bytes\r\n")
                if (partial) append("Content-Range: bytes $start-$end/$total\r\n")
                append("Content-Length: ${end - start + 1}\r\n")
                append("Connection: close\r\n\r\n")
            }
            val output = client.getOutputStream()
            output.write(header.toByteArray(Charsets.ISO_8859_1))
            output.flush()
            if (method == "HEAD") return

            RandomAccessFile(partFile, "r").use { raf ->
                raf.seek(start)
                var pos = start
                val buffer = ByteArray(64 * 1024)
                while (pos <= end && !stopped) {
                    val available = downloaded - pos
                    if (available > 0) {
                        val want = min(min(available, end - pos + 1), buffer.size.toLong()).toInt()
                        val read = raf.read(buffer, 0, want)
                        if (read <= 0) {
                            if (finished || failed) break
                            Thread.sleep(30)
                            continue
                        }
                        output.write(buffer, 0, read)
                        output.flush()
                        pos += read
                    } else if (finished || failed) {
                        break
                    } else {
                        Thread.sleep(30)
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { client.close() }
        }
    }

    private fun writeError(client: Socket, status: String) {
        runCatching {
            client.getOutputStream().write(
                "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.ISO_8859_1),
            )
        }
    }
}
