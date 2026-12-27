package com.yunting.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * GitHub Releases 在线更新（公开仓库无需 Token）。
 *
 * - 检查：遍历 GitHub Releases 列表（跳过 draft/pre-release 与不带 APK 的纯桌面版发布），
 *        按 tag_name 与当前 versionName 做 semver 比较，取带 .apk 附件的最高版本；
 *         API 直连失败自动走镜像前缀重试。
 * - 下载：先并发测速镜像（ghproxy.net / gh-proxy.com / hk.gh-proxy.com / ghfast.top / ghproxy.cfd）与 GitHub 直连；
 *         大文件（≥2MB）且镜像支持 Range 时按 2MB 分段、最多 4 条连接并发拉取；连接卡住/过慢自动换源续传；
 *         下载完成用 Release 附件的 sha256 digest 校验（若存在），再校验 APK 包名与版本号后调系统安装器。
 */
object UpdateChecker {
    private const val REPO = "huangziyao12/Lyra"
    private const val API_LIST_URL = "https://api.github.com/repos/$REPO/releases?per_page=30"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val RELEASE_PAGE = "https://github.com/$REPO/releases/latest"
    private const val UA = "Lyra-Android-Updater/1.0"

    private val MIRRORS = listOf(
        "https://ghproxy.net/" to "ghproxy.net",
        "https://gh-proxy.com/" to "gh-proxy.com",
        "https://hk.gh-proxy.com/" to "hk.gh-proxy.com",
        "https://ghfast.top/" to "ghfast.top",
        "https://ghproxy.cfd/" to "ghproxy.cfd",
    )

    private const val PROBE_BYTES = 262144
    private const val PARALLEL_CHUNK = 2L * 1024 * 1024
    private const val PARALLEL_CONNS = 4
    private const val CHUNK_MIN_SPEED = 32L * 1024 // 单连接持续 10 秒低于 32KB/s → 换源
    private const val CHUNK_STALL_MS = 15_000

    private val worker = Executors.newSingleThreadExecutor()
    private val pool = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var checking = false
    @Volatile private var lastCheckAt = 0L
    private var pendingInstall: File? = null
    private var settingsOpened = false

    data class UpdateInfo(
        val version: String,
        val tag: String,
        val name: String,
        val notes: String,
        val pageUrl: String,
        val assetName: String,
        val assetUrl: String,
        val size: Long,
        val sha256: String,
    )

    private data class Source(
        val id: String,
        val name: String,
        val url: String,
        val mirror: Boolean,
        val ranged: Boolean = false,
        val ttfbMs: Long = 0L,
        val speed: Long = 0L,
        val ok: Boolean = false,
    )

    /* ------------------------------ 检查更新 ------------------------------ */

    fun check(activity: Activity, manual: Boolean = false) {
        if (checking) {
            if (manual) toast(activity, "正在检查更新…")
            return
        }
        if (!manual && System.currentTimeMillis() - lastCheckAt < 10 * 60_000L) return
        checking = true
        worker.execute {
            val result = runCatching { findUpdate(activity) }
            main.post {
                checking = false
                lastCheckAt = System.currentTimeMillis()
                if (activity.isFinishing) return@post
                result.onSuccess { info ->
                    if (info != null) showUpdateDialog(activity, info)
                    else if (manual) toast(activity, "已是最新版本 v${currentVersion(activity)}")
                }.onFailure {
                    if (manual) toast(activity, "检查更新失败：${it.message ?: "网络异常"}")
                }
            }
        }
    }

    private fun findUpdate(context: Context): UpdateInfo? {
        val current = currentVersion(context)
        val urls = ArrayList<String>()
        urls.add(API_LIST_URL)
        for ((prefix, _) in MIRRORS) urls.add(prefix + API_LIST_URL)
        var lastErr: Exception? = null
        var releases: JSONArray? = null
        for (u in urls) {
            try {
                val arr = JSONArray(getText(u))
                if (arr.length() > 0) {
                    releases = arr
                    break
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        // 列表接口整体不可用时退回 latest 单个 Release
        if (releases == null) {
            val single = ArrayList<String>()
            single.add(API_URL)
            for ((prefix, _) in MIRRORS) single.add(prefix + API_URL)
            for (u in single) {
                try {
                    val obj = JSONObject(getText(u))
                    if (obj.optString("tag_name").isNotBlank()) {
                        releases = JSONArray().put(obj)
                        break
                    }
                } catch (e: Exception) {
                    lastErr = e
                }
            }
        }
        val list = releases ?: throw (lastErr ?: IllegalStateException("网络异常"))

        // 从新到旧遍历所有正式 Release：桌面端更新版本可能不带 APK，跳过它们，找带 .apk 附件的最高版本
        var bestInfo: UpdateInfo? = null
        var bestVer = ""
        for (i in 0 until list.length()) {
            val rel = list.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) continue
            val tag = rel.optString("tag_name").trim()
            if (tag.isBlank()) continue
            val version = tag.trimStart('v', 'V')
            if (compareVersion(version, current) <= 0) continue

            // 选附件：优先带版本号的 Lyra-*.apk，其次任意 .apk；多个时取版本最高
            var best: JSONObject? = null
            var bestVerInRel = ""
            val assets = rel.optJSONArray("assets")
            if (assets != null) {
                for (j in 0 until assets.length()) {
                    val a = assets.optJSONObject(j) ?: continue
                    val n = a.optString("name")
                    if (!n.endsWith(".apk", ignoreCase = true)) continue
                    val v = apkVersion(n) ?: version
                    if (best == null || compareVersion(v, bestVerInRel) > 0) {
                        best = a
                        bestVerInRel = v
                    }
                }
            }
            val asset = best ?: continue
            val assetVersion = bestVerInRel.ifBlank { version }
            if (compareVersion(assetVersion, current) <= 0) continue
            if (bestInfo == null || compareVersion(assetVersion, bestVer) > 0) {
                bestVer = assetVersion
                val digest = asset.optString("digest").trim().removePrefix("sha256:").lowercase()
                bestInfo = UpdateInfo(
                    version = assetVersion,
                    tag = tag,
                    name = rel.optString("name", "Lyra $assetVersion"),
                    notes = rel.optString("body", ""),
                    pageUrl = rel.optString("html_url", RELEASE_PAGE).ifBlank { RELEASE_PAGE },
                    assetName = asset.optString("name"),
                    assetUrl = asset.optString("browser_download_url"),
                    size = asset.optLong("size", 0L),
                    sha256 = digest,
                )
            }
        }
        return bestInfo
    }

    private fun showUpdateDialog(activity: Activity, info: UpdateInfo) {
        val sizeText = if (info.size > 0) "安装包 ${fmtBytes(info.size)}" else ""
        val notes = info.notes.trim().lineSequence()
            .filter { it.isNotBlank() }
            .map { it.trim().trimStart('#').trim().removePrefix("- ").removePrefix("* ") }
            .take(6)
            .joinToString("\n")
        val msg = buildString {
            append("当前 v").append(currentVersion(activity)).append("  →  最新 v").append(info.version)
            if (sizeText.isNotBlank()) append("\n").append(sizeText)
            if (notes.isNotBlank()) append("\n\n").append(notes)
        }
        AlertDialog.Builder(activity)
            .setTitle("发现新版本 v${info.version}")
            .setMessage(msg)
            .setPositiveButton("立即更新") { _, _ -> downloadAndInstall(activity, info) }
            .setNegativeButton("稍后", null)
            .setNeutralButton("发布页") { _, _ ->
                runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.pageUrl))) }
            }
            .show()
    }

    private fun downloadAndInstall(activity: Activity, info: UpdateInfo) {
        val progress = AlertDialog.Builder(activity)
            .setTitle("正在下载 v${info.version}")
            .setMessage("正在测速选择最快的下载源…")
            .setCancelable(false)
            .create()
        progress.show()
        worker.execute {
            val result = runCatching {
                downloadApk(activity, info) { text ->
                    main.post { if (!activity.isFinishing) runCatching { progress.setMessage(text) } }
                }
            }
            main.post {
                if (activity.isFinishing) return@post
                runCatching { progress.dismiss() }
                result.onSuccess { file ->
                    if (Store.thirdPartyInstaller) shareApk(activity, file)
                    else install(activity, file)
                }.onFailure {
                    toast(activity, "更新失败：${it.message ?: "下载失败"}")
                }
            }
        }
    }

    /* ------------------------------ 下载 ------------------------------ */

    private fun downloadApk(context: Context, info: UpdateInfo, onProgress: (String) -> Unit): File {
        val targets = updateTargets(context, info.version)
        for (file in targets) {
            if (isValidUpdate(context, file, info)) return file
        }
        val sources = pickSources(buildSources(info.assetUrl))
        var lastError: Exception? = null
        for (target in targets) {
            try {
                target.parentFile?.mkdirs()
                downloadToFile(info, target, sources, onProgress)
                if (!isValidUpdate(context, target, info)) error("安装包校验失败（包名或版本号不匹配）")
                return target
            } catch (e: Exception) {
                lastError = e
                runCatching { File(target.parentFile, target.name + ".part").delete() }
                runCatching { if (target.exists()) target.delete() }
            }
        }
        throw (lastError ?: IllegalStateException("无法保存安装包"))
    }

    private fun downloadToFile(info: UpdateInfo, target: File, sources: List<Source>, onProgress: (String) -> Unit) {
        val part = File(target.parentFile, target.name + ".part")
        if (part.exists()) part.delete()
        val total = info.size
        val ranged = sources.filter { it.ok && it.ranged }
        var lastErr: Exception? = null
        if (total >= 2L * 1024 * 1024 && ranged.isNotEmpty()) {
            try {
                downloadParallel(part, total, ranged, onProgress)
                verifyAndCommit(info, part, target)
                return
            } catch (e: Exception) {
                lastErr = e
                runCatching { if (part.exists()) part.delete() }
            }
        }
        downloadSequential(info, part, total, sources, onProgress, lastErr)
        verifyAndCommit(info, part, target)
    }

    /** 多源分段并发：2MB 一段、最多 4 条连接，失败/过慢自动换源并用 Range 从断点续传。 */
    private fun downloadParallel(part: File, total: Long, ranged: List<Source>, onProgress: (String) -> Unit) {
        val chunks = ArrayList<LongArray>()
        var s = 0L
        while (s < total) {
            val e = min(total, s + PARALLEL_CHUNK)
            chunks.add(longArrayOf(s, e, 0L)) // [start, endExclusive, received]
            s = e
        }
        val raf = RandomAccessFile(part, "rw")
        raf.setLength(total)
        val received = AtomicLong(0L)
        val failed = AtomicBoolean(false)
        val firstErr = AtomicReference<Throwable?>(null)
        val cursor = AtomicInteger(0)
        val rr = AtomicInteger(0)
        val names = ranged.take(3).joinToString(" / ") { it.name }
        val lock = Any()
        var lastEmit = 0L
        var lastBytes = 0L
        var lastTime = System.currentTimeMillis()
        val emit = { force: Boolean ->
            val now = System.currentTimeMillis()
            synchronized(lock) {
                if (force || now - lastEmit >= 250 || received.get() >= total) {
                    val dt = (now - lastTime).coerceAtLeast(1L)
                    val bytes = received.get()
                    val speed = (bytes - lastBytes) * 1000 / dt
                    lastEmit = now
                    lastBytes = bytes
                    lastTime = now
                    val pct = if (total > 0) (bytes * 100 / total).coerceAtMost(99L) else 0L
                    onProgress("多源并发 · $names\n$pct%  ${fmtBytes(bytes)} / ${fmtBytes(total)}  ${fmtBytes(speed)}/s")
                }
            }
        }
        val task = Runnable {
            while (!failed.get()) {
                val idx = cursor.getAndIncrement()
                if (idx >= chunks.size) return@Runnable
                val chunk = chunks[idx]
                try {
                    var tries = 0
                    val maxTries = maxOf(6, ranged.size * 3)
                    var lastErr: Throwable? = null
                    while (chunk[0] + chunk[2] < chunk[1] && tries < maxTries) {
                        if (failed.get()) return@Runnable
                        val src = ranged[rr.getAndIncrement() % ranged.size]
                        val from = chunk[0] + chunk[2]
                        try {
                            fetchChunk(src.url, from, chunk[1] - 1) { buf, n, pos ->
                                synchronized(raf) {
                                    raf.seek(pos)
                                    raf.write(buf, 0, n)
                                }
                                chunk[2] += n
                                received.addAndGet(n.toLong())
                                emit(false)
                            }
                        } catch (e: Throwable) {
                            lastErr = e
                        }
                        tries++
                    }
                    if (chunk[0] + chunk[2] < chunk[1]) throw (lastErr ?: IllegalStateException("分段下载失败"))
                    emit(false)
                } catch (e: Throwable) {
                    if (failed.compareAndSet(false, true)) firstErr.set(e)
                }
            }
        }
        val threads = ArrayList<Thread>()
        try {
            val n = minOf(PARALLEL_CONNS, chunks.size)
            repeat(n) {
                val t = Thread(task, "lyra-update-$it")
                threads.add(t)
                t.start()
            }
            for (t in threads) t.join()
            if (failed.get()) throw (firstErr.get() ?: IllegalStateException("分段下载失败"))
            emit(true)
        } finally {
            runCatching { raf.close() }
        }
    }

    /** 下载单个分段 [start, end]（闭区间），206 才有效；返回时已收完。失败抛异常，由上层换源续传。 */
    private fun fetchChunk(url: String, start: Long, end: Long, onData: (ByteArray, Int, Long) -> Unit) {
        var conn: HttpURLConnection? = null
        try {
            conn = openWithRedirect(
                url,
                mapOf("Range" to "bytes=$start-$end", "Accept" to "*/*"),
                connectMs = 10_000,
                readMs = CHUNK_STALL_MS,
            )
            val code = conn.responseCode
            if (code != 206) error(if (code == 200) "该源不支持分段" else "HTTP $code")
            val cr = conn.getHeaderField("Content-Range") ?: ""
            val m = Regex("bytes (\\d+)-").find(cr)
            if (m != null && m.groupValues[1].toLongOrNull() != start) error("分段起点不匹配")
            var pos = start
            var winStart = System.currentTimeMillis()
            var winBytes = pos
            conn.inputStream.use { input ->
                val buf = ByteArray(64 * 1024)
                while (pos <= end) {
                    val want = min(buf.size.toLong(), end + 1 - pos).toInt()
                    val n = input.read(buf, 0, want)
                    if (n < 0) break
                    if (n == 0) continue
                    onData(buf, n, pos)
                    pos += n
                    val now = System.currentTimeMillis()
                    if (now - winStart >= 10_000) {
                        val speed = (pos - winBytes) * 1000 / (now - winStart)
                        winStart = now
                        winBytes = pos
                        if (speed < CHUNK_MIN_SPEED) error("当前连接过慢")
                    }
                }
            }
            if (pos <= end) error("连接提前结束")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** 单线程兜底：逐源尝试，支持 Range 断点续传。 */
    private fun downloadSequential(
        info: UpdateInfo,
        part: File,
        total: Long,
        sources: List<Source>,
        onProgress: (String) -> Unit,
        prevErr: Exception?,
    ) {
        if (part.exists()) part.delete()
        var lastErr: Throwable? = prevErr
        var lastEmit = 0L
        var winBytes = 0L
        var winTime = System.currentTimeMillis()
        for (src in sources) {
            var tries = 0
            while (tries < 2) {
                tries++
                var conn: HttpURLConnection? = null
                try {
                    val have = if (part.exists()) part.length() else 0L
                    val headers = HashMap<String, String>()
                    headers["Accept"] = "*/*"
                    if (have > 0 && src.ranged) headers["Range"] = "bytes=$have-"
                    conn = openWithRedirect(src.url, headers, connectMs = 12_000, readMs = 25_000)
                    val code = conn.responseCode
                    if (code != 200 && code != 206) error("HTTP $code")
                    var pos = if (code == 206) have else 0L
                    FileOutputStream(part, code == 206).use { out ->
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                pos += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 250) {
                                    lastEmit = now
                                    val speed = if (now > winTime) (pos - winBytes) * 1000 / (now - winTime) else 0L
                                    winBytes = pos
                                    winTime = now
                                    val pct = if (total > 0) (pos * 100 / total).coerceAtMost(99L) else 0L
                                    onProgress("${src.name}\n$pct%  ${fmtBytes(pos)} / ${fmtBytes(total)}  ${fmtBytes(speed)}/s")
                                }
                            }
                        }
                    }
                    if (total > 0 && pos < total) error("下载不完整")
                    return
                } catch (e: Throwable) {
                    lastErr = e
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
        }
        throw (lastErr ?: IllegalStateException("所有下载源均不可用"))
    }

    private fun verifyAndCommit(info: UpdateInfo, part: File, target: File) {
        if (!part.isFile) error("安装包未写入")
        if (info.size > 0 && part.length() != info.size) error("安装包大小不匹配")
        if (info.sha256.isNotBlank() && !sha256(part).equals(info.sha256, ignoreCase = true)) {
            error("SHA256 校验失败，已丢弃损坏文件")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /* ------------------------------ 镜像测速 ------------------------------ */

    private fun buildSources(assetUrl: String): List<Source> {
        val host = runCatching { URI(assetUrl).host.orEmpty().lowercase() }.getOrDefault("")
        val isGithub = host == "github.com" || host.endsWith(".github.com") || host.endsWith(".githubusercontent.com")
        val direct = Source("direct", "GitHub 直连", assetUrl, false)
        if (!isGithub) return listOf(direct)
        val list = ArrayList<Source>()
        for ((prefix, name) in MIRRORS) list.add(Source(prefix.trimEnd('/'), name, prefix + assetUrl, true))
        list.add(direct)
        return list
    }

    private fun pickSources(all: List<Source>): List<Source> {
        if (all.size == 1) return all
        val probed = arrayOfNulls<Source>(all.size)
        val latch = CountDownLatch(all.size)
        for ((i, s) in all.withIndex()) {
            pool.execute {
                probed[i] = probeSource(s)
                latch.countDown()
            }
        }
        runCatching { latch.await(9500, TimeUnit.MILLISECONDS) }
        val results = all.mapIndexed { i, s -> probed[i] ?: s.copy(ok = false) }
        val ok = results.filter { it.ok }.sortedByDescending {
            // 吞吐优先，直连打 0.45 折（同等速度优先镜像），首字节延迟轻微惩罚
            (if (it.mirror) it.speed.toDouble() else it.speed * 0.45) - it.ttfbMs * 500.0
        }
        return ok + results.filter { !it.ok }
    }

    private fun probeSource(src: Source): Source {
        val t0 = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            conn = openWithRedirect(
                src.url,
                mapOf("Range" to "bytes=0-${PROBE_BYTES - 1}", "Accept" to "*/*"),
                connectMs = 6_000,
                readMs = 8_000,
            )
            val code = conn.responseCode
            if (code != 200 && code != 206) return src.copy(ok = false)
            var received = 0
            var ttfb = 0L
            conn.inputStream.use { input ->
                val buf = ByteArray(64 * 1024)
                while (received < PROBE_BYTES) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (ttfb == 0L) ttfb = System.currentTimeMillis() - t0
                    received += n
                }
            }
            if (received <= 0) return src.copy(ok = false)
            if (ttfb <= 0L) ttfb = System.currentTimeMillis() - t0
            val bodyMs = (System.currentTimeMillis() - t0 - ttfb).coerceAtLeast(1L)
            return src.copy(
                ok = true,
                ranged = code == 206,
                ttfbMs = ttfb,
                speed = received.toLong() * 1000 / bodyMs,
            )
        } catch (e: Exception) {
            return src.copy(ok = false)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /* ------------------------------ 本地安装 ------------------------------ */

    private fun updateTargets(context: Context, version: String): List<File> {
        val out = ArrayList<File>(2)
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Downloads.DIR,
        )
        if ((publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite()) {
            out.add(File(publicDir, "Lyra-$version.apk"))
        }
        val cacheDir = File(context.cacheDir, "updates").apply { mkdirs() }
        out.add(File(cacheDir, "Lyra-$version.apk"))
        return out
    }

    private fun isValidUpdate(context: Context, file: File, info: UpdateInfo): Boolean {
        if (!file.isFile || file.length() < 100_000L) return false
        if (info.size > 0 && file.length() != info.size) return false
        if (info.sha256.isNotBlank()) {
            val got = runCatching { sha256(file) }.getOrNull() ?: return false
            if (!got.equals(info.sha256, ignoreCase = true)) return false
        }
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            ?: return false
        if (archive.packageName != context.packageName) return false
        val archiveVersion = archive.versionName ?: info.version
        return compareVersion(archiveVersion, currentVersion(context)) > 0
    }

    fun onResume(activity: Activity) {
        val pending = pendingInstall ?: run {
            val path = activity.getSharedPreferences("lyra_update", 0)
                .getString("pending_apk", null)
            if (path.isNullOrBlank()) null else File(path)
        } ?: return
        if (!pending.isFile) {
            clearPending(activity)
            return
        }
        if (Build.VERSION.SDK_INT < 26 ||
            activity.packageManager.canRequestPackageInstalls()
        ) {
            pendingInstall = null
            settingsOpened = false
            clearPending(activity)
            launchInstaller(activity, pending)
        }
    }

    private fun install(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            pendingInstall = file
            activity.getSharedPreferences("lyra_update", 0)
                .edit().putString("pending_apk", file.absolutePath).apply()
            if (!settingsOpened) {
                settingsOpened = true
                runCatching {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}"),
                        ),
                    )
                }
            } else {
                toast(activity, "请先允许 Lyra 安装未知应用")
            }
            return
        }
        pendingInstall = null
        settingsOpened = false
        clearPending(activity)
        launchInstaller(activity, file)
    }

    private fun clearPending(activity: Activity) {
        activity.getSharedPreferences("lyra_update", 0).edit().remove("pending_apk").apply()
    }

    private fun shareApk(activity: Activity, file: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.android.package-archive"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            activity.startActivity(Intent.createChooser(intent, "选择第三方安装器"))
        }.onFailure { toast(activity, "没有可分享的应用：${it.message}") }
    }

    private fun launchInstaller(activity: Activity, file: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { activity.startActivity(intent) }
            .onFailure { toast(activity, "无法打开安装器：${it.message}") }
    }

    /* ------------------------------ 基础工具 ------------------------------ */

    private fun currentVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("0")

    private fun apkVersion(name: String): String? {
        return Regex("(?i)Lyra[\\s_-]*v?([0-9]+(?:\\.[0-9]+){1,3})\\.apk")
            .find(name)?.groupValues?.getOrNull(1)
    }

    private fun compareVersion(a: String, b: String): Int {
        val x = a.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }) - (y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    private fun fmtBytes(b: Long): String = when {
        b >= 1024L * 1024 * 1024 -> "%.2f GB".format(b / 1024.0 / 1024.0 / 1024.0)
        b >= 1024L * 1024 -> "%.1f MB".format(b / 1024.0 / 1024.0)
        b >= 1024L -> "%.0f KB".format(b / 1024.0)
        else -> "$b B"
    }

    private fun getText(url: String): String {
        val conn = openWithRedirect(url, mapOf("Accept" to "application/vnd.github+json"), connectMs = 8_000, readMs = 12_000)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }

    /** 手动跟随 301/302/307/308，保证 Range / Accept 等请求头在跳转后仍然带上。 */
    private fun openWithRedirect(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectMs: Int = 12_000,
        readMs: Int = 20_000,
    ): HttpURLConnection {
        var current = url
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectMs
                readTimeout = readMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "*/*")
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            val code = runCatching { conn.responseCode }.getOrElse {
                conn.disconnect()
                throw it
            }
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) error("跳转地址缺失")
                current = URI(current).resolve(location).toString()
            } else {
                return conn
            }
        }
        error("跳转次数过多")
    }

    private fun toast(context: Context, text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }
}