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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * 在线更新（Android 2.6.11）。
 *
 * 检查（从“逐个试”改为“同时赛跑”）：
 *   - 同时请求 GitHub API 列表 / latest / Release 内的小清单 android-update.json，各走直连 + 多个镜像；
 *   - 谁先返回有效结果用谁，额外留 0.45 秒收其它结果取最高版本；已是最新时最多多等 2.5 秒。
 *
 * 下载（从“平均轮流用所有源”改为“只喂最快的源”）：
 *   - 并发探测所有源（每源只测 128KB，最多等 3 秒），按实测速度排序；
 *   - 512KB 分段 + 6 条连接并发，按速度加权挑源：最快的源独占多条连接，慢源/失败源自动降权冷却；
 *   - 某条连接 4 秒窗口低于 20KB/s 或读超时 6 秒立刻换源、用 Range 从断点续传；
 *   - 支持新版本附带 CDN 备用地址（清单 urls 字段）；结束时用 Release digest / 清单 sha256 校验。
 */
class UpdateCancelledException : Exception("已取消更新")

object UpdateChecker {
    /** 用户点击「取消」后置为 true，下载循环在下一个数据块处立即中止。 */
    @Volatile private var cancelRequested = false
    private fun rethrowIfCancelled(e: Throwable) {
        if (cancelRequested || e is UpdateCancelledException) throw UpdateCancelledException()
    }
    private const val REPO = "huangziyao12/Lyra"
    private const val API_LIST_URL = "https://api.github.com/repos/$REPO/releases?per_page=30"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val MANIFEST_URL = "https://github.com/$REPO/releases/latest/download/android-update.json"
    private const val RELEASE_PAGE = "https://github.com/$REPO/releases/latest"
    private const val UA = "Lyra-Android-Updater/2.0"

    private val MIRRORS = listOf(
        "https://ghproxy.net/" to "ghproxy.net",
        "https://gh-proxy.com/" to "gh-proxy.com",
        "https://hk.gh-proxy.com/" to "hk.gh-proxy.com",
        "https://ghfast.top/" to "ghfast.top",
        "https://ghproxy.cfd/" to "ghproxy.cfd",
    )

    private const val PROBE_BYTES = 131072
    private const val PROBE_WINDOW_MS = 3000L
    private const val PARALLEL_CHUNK = 512L * 1024
    private const val PARALLEL_CONNS = 6
    private const val CHUNK_MIN_SPEED = 20L * 1024 // 单连接 4 秒窗口低于 20KB/s → 判定过慢换源
    private const val CHUNK_STALL_MS = 6_000

    private val worker = Executors.newSingleThreadExecutor()
    private val checkPool = Executors.newCachedThreadPool()
    private val pool = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var checking = false
    @Volatile private var activeMode: String? = null
    private val checkGen = AtomicInteger(0)
    private val checkConns = ConcurrentHashMap.newKeySet<HttpURLConnection>()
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
        val altUrls: List<String> = emptyList(),
        /** 该更新信息是否来自蓝奏云（蓝奏云只有文件列表，没有 SHA256/大小） */
        val lanzou: Boolean = false,
        val lanzouBase: String = "",
        val lanzouId: String = "",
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

    private data class CheckOutcome(val valid: Boolean, val info: UpdateInfo?)

    /* ------------------------------ 检查更新 ------------------------------ */

    /** 更新下载源切换后调用：作废上一轮还在跑的检查（例如自动检查正在请求 GitHub），确保下一次严格按新渠道检查。 */
    fun onSourceChanged() {
        checkGen.incrementAndGet()
        cancelCheckConnections()
        checking = false
        activeMode = null
        lastCheckAt = 0L
    }

    /** 立刻断开旧渠道检查正在使用的 HTTP 连接，避免切换渠道后旧 GitHub 请求继续在后台连接。 */
    private fun cancelCheckConnections() {
        val snapshot = ArrayList(checkConns)
        checkConns.clear()
        for (c in snapshot) runCatching { c.disconnect() }
    }

    fun check(activity: Activity, manual: Boolean = false) {
        val mode = Store.updateSource
        if (checking) {
            if (!manual) return
            if (mode == activeMode) {
                toast(activity, "正在检查更新…")
                return
            }
            // 渠道已切换：作废旧渠道的检查并断开旧连接（旧线程结果会被 gen 丢弃），立即按新渠道重新开始
            checkGen.incrementAndGet()
            cancelCheckConnections()
            checking = false
        }
        if (!manual && System.currentTimeMillis() - lastCheckAt < 10 * 60_000L) return
        checking = true
        activeMode = mode
        val gen = checkGen.incrementAndGet()
        checkPool.execute {
            val result = runCatching { findUpdate(activity, mode, gen) }
            main.post {
                if (gen != checkGen.get()) return@post
                checking = false
                activeMode = null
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

    /** 所有检查地址并发请求，先到先得，短暂收尾取最高版本；蓝奏云作为可选/兜底来源。 */
    private fun findUpdate(context: Context, mode: String, gen: Int): UpdateInfo? {
        val current = currentVersion(context)
        if (gen != checkGen.get()) return null
        // 强制蓝奏云：只走桌面浏览器链路解析蓝奏云分享目录，绝不请求 GitHub API / 镜像 / Release 清单
        if (mode == "lanzou") return findLanzouUpdate(current)

        val urls = LinkedHashSet<String>()
        urls.add(API_LIST_URL)
        urls.add(API_URL)
        urls.add(MANIFEST_URL)
        for ((prefix, _) in MIRRORS) {
            urls.add(prefix + API_LIST_URL)
            urls.add(prefix + API_URL)
            urls.add(prefix + MANIFEST_URL)
        }
        val queue = LinkedBlockingQueue<CheckOutcome>()
        val latch = CountDownLatch(urls.size + 1)
        val githubValid = AtomicInteger(0)
        val lanzouDone = AtomicBoolean(false)
        for (u in urls) {
            pool.execute {
                try {
                    if (gen != checkGen.get()) {
                        queue.offer(CheckOutcome(false, null))
                        return@execute
                    }
                    val text = getTextFast(u, gen)
                    if (gen != checkGen.get()) {
                        queue.offer(CheckOutcome(false, null))
                        return@execute
                    }
                    val info = when {
                        u.endsWith("android-update.json") -> parseManifest(text, current)
                        u.endsWith("?per_page=30") -> parseReleases(text, current)
                        else -> parseSingleRelease(text, current)
                    }
                    githubValid.incrementAndGet()
                    queue.offer(CheckOutcome(true, info))
                } catch (_: Throwable) {
                    queue.offer(CheckOutcome(false, null))
                } finally {
                    latch.countDown()
                }
            }
        }
        if (mode == "auto") {
            // 蓝奏云文件夹检查与 GitHub 并发：正常情况下 GitHub 更快，只有 GitHub 全军覆没时才等蓝奏云结果
            pool.execute {
                try {
                    val info = findLanzouUpdate(current)
                    queue.offer(CheckOutcome(true, info))
                } catch (_: Throwable) {
                    queue.offer(CheckOutcome(false, null))
                } finally {
                    lanzouDone.set(true)
                    latch.countDown()
                }
            }
        } else {
            lanzouDone.set(true)
            latch.countDown()
        }
        val start = System.currentTimeMillis()
        var firstValidAt = 0L
        var best: UpdateInfo? = null
        var gotValid = 0
        while (true) {
            val now = System.currentTimeMillis()
            if (best != null && firstValidAt > 0L && (now - firstValidAt >= 450L || latch.count == 0L)) break
            // 没有发现新版本：等 GitHub 明确回复（>=2 个有效）并且蓝奏云也已回复（最多再等 3 秒）
            if (best == null && githubValid.get() >= 2 && lanzouDone.get()) break
            if (best == null && githubValid.get() >= 2 && firstValidAt > 0L && now - firstValidAt >= 3_000L) break
            // 所有请求都已结束且队列已排空：没有可用结果就直接收尾，不再空等 16 秒
            if (latch.count == 0L && queue.isEmpty()) break
            if (now - start >= 16_000L) break
            val waitMs = when {
                firstValidAt > 0L -> 300L
                else -> 500L
            }
            val r = queue.poll(waitMs, TimeUnit.MILLISECONDS)
            if (r != null && r.valid) {
                gotValid++
                if (firstValidAt == 0L) firstValidAt = System.currentTimeMillis()
                val info = r.info
                if (info != null) {
                    if (best == null || compareVersion(info.version, best.version) > 0 ||
                        (compareVersion(info.version, best.version) == 0 && best.lanzou && !info.lanzou)
                    ) {
                        best = info
                    }
                }
                // GitHub 已给出带新版本的答案后，最多再收 0.45 秒便结束；若拿到的是蓝奏云答案，也等 GitHub 短暂收尾
                if (gotValid >= 2 && best != null && githubValid.get() >= 1 && now - firstValidAt >= 400L) break
            }
        }
        return best
    }

    /** 只查蓝奏云分享文件夹（模拟电脑端访问），返回其中的最高版本 APK。 */
    private fun findLanzouUpdate(current: String): UpdateInfo? {
        val entry = LanzouUpdater.findEntry(current, null, ::apkVersion) ?: return null
        return UpdateInfo(
            version = entry.version,
            tag = "v${entry.version}",
            name = "Lyra ${entry.version}",
            notes = "通过蓝奏云分享目录获取的最新安装包",
            pageUrl = entry.sharePage,
            assetName = entry.name,
            assetUrl = "",
            size = 0L,
            sha256 = "",
            lanzou = true,
            lanzouBase = entry.base,
            lanzouId = entry.id,
        )
    }

    /** api.github.com/releases 列表 JSON。 */
    private fun parseReleases(text: String, current: String): UpdateInfo? {
        return parseReleaseArray(JSONArray(text), current)
    }

    /** api.github.com/releases/latest 单个 Release JSON。 */
    private fun parseSingleRelease(text: String, current: String): UpdateInfo? {
        val obj = JSONObject(text)
        if (obj.optString("tag_name").isBlank()) error("无效响应")
        return parseReleaseArray(JSONArray().put(obj), current)
    }

    private fun parseReleaseArray(list: JSONArray, current: String): UpdateInfo? {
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

    /** Release 附件 android-update.json（每次发版同步上传的小清单）。 */
    private fun parseManifest(text: String, current: String): UpdateInfo? {
        val o = JSONObject(text)
        val version = o.optString("version").trim().trimStart('v', 'V')
        if (version.isBlank()) error("清单无效")
        val tag = o.optString("tag").trim().ifBlank { "v$version" }
        val assetName = o.optString("assetName").trim().ifBlank { "Lyra-$version.apk" }
        val pageUrl = o.optString("pageUrl").trim().ifBlank { "https://github.com/$REPO/releases/tag/$tag" }
        val urls = ArrayList<String>()
        val arr = o.optJSONArray("urls")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.startsWith("http")) urls.add(s)
            }
        }
        if (compareVersion(version, current) <= 0) return null
        return UpdateInfo(
            version = version,
            tag = tag,
            name = o.optString("name", "Lyra $version"),
            notes = o.optString("notes", ""),
            pageUrl = pageUrl,
            assetName = assetName,
            assetUrl = "https://github.com/$REPO/releases/download/$tag/$assetName",
            size = o.optLong("size", 0L),
            sha256 = o.optString("sha256").trim().lowercase(),
            altUrls = urls,
        )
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
            append("\n来源：").append(if (info.lanzou) "蓝奏云分享目录（桌面浏览器链路）" else "GitHub Releases")
            if (sizeText.isNotBlank()) append("\n").append(sizeText)
            if (notes.isNotBlank()) append("\n\n").append(notes)
        }
        UI.dialogBuilder(activity)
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
        cancelRequested = false
        val progress = UI.dialogBuilder(activity)
            .setTitle("正在下载 v${info.version}")
            .setMessage("正在连接最快的下载节点…")
            .setNegativeButton("取消下载", null)
            .setCancelable(false)
            .create()
        progress.setOnShowListener {
            runCatching {
                progress.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                    if (!cancelRequested) {
                        cancelRequested = true
                        runCatching { progress.setMessage("正在取消下载…") }
                    }
                }
            }
        }
        progress.show()
        worker.execute {
            val result = runCatching {
                downloadApk(activity, info) { text ->
                    if (cancelRequested) throw UpdateCancelledException()
                    main.post { if (!activity.isFinishing) runCatching { progress.setMessage(text) } }
                }
            }
            main.post {
                val cancelled = result.exceptionOrNull() is UpdateCancelledException || cancelRequested
                if (cancelled) cleanupPartial(activity, info.version)
                cancelRequested = false
                if (activity.isFinishing) return@post
                runCatching { progress.dismiss() }
                if (cancelled) {
                    toast(activity, "已取消更新")
                    return@post
                }
                result.onSuccess { file ->
                    if (Store.thirdPartyInstaller) shareApk(activity, file)
                    else install(activity, file)
                }.onFailure {
                    toast(activity, "更新失败：${it.message ?: "下载失败"}")
                }
            }
        }
    }

    /** 取消下载后清理未完成的 .part 临时文件，保留已校验完成的旧安装包。 */
    private fun cleanupPartial(context: Context, version: String) {
        for (t in updateTargets(context, version)) {
            runCatching { File(t.parentFile, t.name + ".part").delete() }
        }
        runCatching {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), Downloads.DIR)
            dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
        }
    }

    /* ------------------------------ 下载 ------------------------------ */

    private fun downloadApk(context: Context, info: UpdateInfo, onProgress: (String) -> Unit): File {
        if (cancelRequested) throw UpdateCancelledException()
        val targets = updateTargets(context, info.version)
        for (file in targets) {
            if (isValidUpdate(context, file, info)) return file
        }
        val mode = Store.updateSource

        // 仅蓝奏云，或更新信息本身来自蓝奏云（GitHub 不可用时）：直接走蓝奏云单连接下载
        if (mode == "lanzou" || info.lanzou) {
            var lanzouError: Exception? = null
            for (target in targets) {
                try {
                    target.parentFile?.mkdirs()
                    downloadViaLanzou(context, info, target, onProgress)
                    if (!isValidUpdate(context, target, info)) error("安装包校验失败（包名或版本号不匹配）")
                    return target
                } catch (e: Exception) {
                    rethrowIfCancelled(e)
                    lanzouError = e
                    runCatching { File(target.parentFile, target.name + ".part").delete() }
                    runCatching { if (target.exists()) target.delete() }
                }
            }
            throw (lanzouError ?: IllegalStateException("蓝奏云下载失败"))
        }

        // GitHub Releases + 镜像加速（6 连接并发分段，按速度加权选源）
        val sources = pickSources(buildSources(info))
        if (cancelRequested) throw UpdateCancelledException()
        var lastError: Exception? = null
        for (target in targets) {
            try {
                target.parentFile?.mkdirs()
                downloadToFile(info, target, sources, onProgress)
                if (!isValidUpdate(context, target, info)) error("安装包校验失败（包名或版本号不匹配）")
                return target
            } catch (e: Exception) {
                rethrowIfCancelled(e)
                lastError = e
                runCatching { File(target.parentFile, target.name + ".part").delete() }
                runCatching { if (target.exists()) target.delete() }
            }
        }
        // 自动模式：GitHub 所有源都失败时，静默改用蓝奏云重新下载
        if (mode == "auto") {
            for (target in targets) {
                try {
                    target.parentFile?.mkdirs()
                    onProgress("GitHub 下载失败，改用蓝奏云…")
                    downloadViaLanzou(context, info, target, onProgress)
                    if (!isValidUpdate(context, target, info)) error("安装包校验失败（包名或版本号不匹配）")
                    return target
                } catch (e: Exception) {
                    rethrowIfCancelled(e)
                    runCatching { File(target.parentFile, target.name + ".part").delete() }
                    runCatching { if (target.exists()) target.delete() }
                }
            }
        }
        throw (lastError ?: IllegalStateException("无法保存安装包"))
    }

    /** 蓝奏云单连接下载（模拟 Windows 桌面 Chrome，自动处理分享目录、反爬 Cookie 与 302 跳转）。 */
    private fun downloadViaLanzou(context: Context, info: UpdateInfo, target: File, onProgress: (String) -> Unit) {
        val entry = if (info.lanzou && info.lanzouId.isNotBlank()) {
            LanzouUpdater.FileEntry(info.version, info.assetName, info.lanzouId, info.lanzouBase, info.pageUrl)
        } else {
            LanzouUpdater.findEntry(currentVersion(context), info.version, ::apkVersion)
                ?: error("蓝奏云未找到 v${info.version} 安装包")
        }
        val part = File(target.parentFile, target.name + ".part")
        if (part.exists()) part.delete()
        onProgress("正在连接蓝奏云…")
        LanzouUpdater.download(entry, part, info.size, isCancelled = { cancelRequested }) { pos, speed, total, note ->
            if (cancelRequested) throw UpdateCancelledException()
            if (total > 0) {
                val pct = (pos * 100 / total).coerceAtMost(99L)
                onProgress("${note}下载\n$pct%  ${fmtBytes(pos)} / ${fmtBytes(total)}  ${fmtBytes(speed)}/s")
            } else {
                onProgress("${note}下载\n${fmtBytes(pos)}  ${fmtBytes(speed)}/s")
            }
        }
        verifyAndCommit(info, part, target)
    }

    private fun downloadToFile(info: UpdateInfo, target: File, sources: List<Source>, onProgress: (String) -> Unit) {
        val part = File(target.parentFile, target.name + ".part")
        if (part.exists()) part.delete()
        val total = info.size
        val okSources = sources.filter { it.ok }
        val ranged = okSources.filter { it.ranged }
        var lastErr: Exception? = null
        if (total >= 1024L * 1024 && ranged.isNotEmpty()) {
            try {
                downloadParallel(part, total, ranged, onProgress)
                verifyAndCommit(info, part, target)
                return
            } catch (e: Exception) {
                rethrowIfCancelled(e)
                lastErr = e
                runCatching { if (part.exists()) part.delete() }
            }
        }
        downloadSequential(info, part, total, sources, onProgress, lastErr)
        verifyAndCommit(info, part, target)
    }

    /** 按速度加权挑选下载源的计分板：快源权重高，失败/过慢的源立刻降权并冷却 4 秒。 */
    private class ScoreBoard(private val speeds: List<Double>) {
        private val scores = DoubleArray(speeds.size) { speeds[it].coerceAtLeast(1024.0) }
        private val blockedUntil = LongArray(speeds.size)

        @Synchronized
        fun pick(): Int {
            val now = System.currentTimeMillis()
            // 只用当前最快（top）的那个可用源：按分数取最大，不再随机分摊到所有镜像，
            // 只有最快的源失败/过慢被降权冷却后才轮到下一个源
            var best = -1
            for (i in scores.indices) {
                if (blockedUntil[i] > now) continue
                if (best < 0 || scores[i] > scores[best]) best = i
            }
            if (best >= 0) return best
            // 全部在冷却：放行分数最高的源
            best = 0
            for (i in scores.indices) if (scores[i] > scores[best]) best = i
            blockedUntil[best] = 0L
            return best
        }

        @Synchronized
        fun reward(i: Int, speed: Double) {
            if (speed > 0) {
                scores[i] = scores[i] * 0.6 + speed * 0.4
                blockedUntil[i] = 0L
            }
        }

        @Synchronized
        fun penalize(i: Int) {
            scores[i] = (scores[i] * 0.1).coerceAtLeast(1.0)
            blockedUntil[i] = System.currentTimeMillis() + 4_000L
        }
    }

    /** 多连接并发分段：512KB 一段、6 条连接，按综合速度（探测 + 实时）加权分配，断点续传。 */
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
        val board = ScoreBoard(ranged.map { it.speed.toDouble() })
        val topNames = ranged.take(2).joinToString(" / ") { it.name }
        val lock = Any()
        var lastEmit = 0L
        var lastBytes = 0L
        var lastTime = System.currentTimeMillis()
        val emit = { force: Boolean ->
            val now = System.currentTimeMillis()
            synchronized(lock) {
                if (force || now - lastEmit >= 200 || received.get() >= total) {
                    val dt = (now - lastTime).coerceAtLeast(1L)
                    val bytes = received.get()
                    val speed = (bytes - lastBytes) * 1000 / dt
                    lastEmit = now
                    lastBytes = bytes
                    lastTime = now
                    val pct = if (total > 0) (bytes * 100 / total).coerceAtMost(99L) else 0L
                    onProgress("极速下载 · $topNames\n$pct%  ${fmtBytes(bytes)} / ${fmtBytes(total)}  ${fmtBytes(speed)}/s")
                }
            }
        }
        val task = Runnable {
            while (!failed.get()) {
                if (cancelRequested) {
                    if (failed.compareAndSet(false, true)) firstErr.set(UpdateCancelledException())
                    return@Runnable
                }
                val idx = cursor.getAndIncrement()
                if (idx >= chunks.size) return@Runnable
                val chunk = chunks[idx]
                try {
                    var tries = 0
                    val maxTries = 8
                    var lastErr: Throwable? = null
                    while (chunk[0] + chunk[2] < chunk[1] && tries < maxTries) {
                        if (failed.get()) return@Runnable
                        if (cancelRequested) throw UpdateCancelledException()
                        val si = board.pick()
                        val src = ranged[si]
                        val from = chunk[0] + chunk[2]
                        val before = chunk[2]
                        val t0 = System.currentTimeMillis()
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
                            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                            board.reward(si, (chunk[2] - before) * 1000.0 / dt)
                        } catch (e: Throwable) {
                            rethrowIfCancelled(e)
                            lastErr = e
                            if (chunk[2] > before) {
                                // 中途断流：已收到的部分有效，按实际速率降权后换源续传
                                val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                                board.penalize(si)
                            } else {
                                board.penalize(si)
                            }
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

    /** 下载单个分段 [start, end]（闭区间），206 才有效；返回时已收完。失败/过慢抛异常，由上层换源续传。 */
    private fun fetchChunk(url: String, start: Long, end: Long, onData: (ByteArray, Int, Long) -> Unit) {
        var conn: HttpURLConnection? = null
        var ok = false
        try {
            conn = openWithRedirect(
                url,
                mapOf("Range" to "bytes=$start-$end", "Accept" to "*/*", "Accept-Encoding" to "identity"),
                connectMs = 5_000,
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
                    if (cancelRequested) throw UpdateCancelledException()
                    val want = min(buf.size.toLong(), end + 1 - pos).toInt()
                    val n = input.read(buf, 0, want)
                    if (n < 0) break
                    if (n == 0) continue
                    onData(buf, n, pos)
                    pos += n
                    val now = System.currentTimeMillis()
                    if (now - winStart >= 4_000) {
                        val speed = (pos - winBytes) * 1000 / (now - winStart)
                        winStart = now
                        winBytes = pos
                        if (speed < CHUNK_MIN_SPEED) error("当前连接过慢")
                    }
                }
            }
            if (pos <= end) error("连接提前结束")
            ok = true
        } finally {
            // 成功时不断开，让 HttpURLConnection 把连接放回池里复用，省去每个分段重新握手
            if (!ok) runCatching { conn?.disconnect() }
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
        val ordered = sources.filter { it.ok } + sources.filter { !it.ok }
        for (src in ordered) {
            if (cancelRequested) throw UpdateCancelledException()
            var tries = 0
            while (tries < 2) {
                tries++
                if (cancelRequested) throw UpdateCancelledException()
                var conn: HttpURLConnection? = null
                try {
                    val have = if (part.exists()) part.length() else 0L
                    val headers = HashMap<String, String>()
                    headers["Accept"] = "*/*"
                    if (have > 0 && src.ranged) headers["Range"] = "bytes=$have-"
                    conn = openWithRedirect(src.url, headers, connectMs = 5_000, readMs = 12_000)
                    val code = conn.responseCode
                    if (code != 200 && code != 206) error("HTTP $code")
                    var pos = if (code == 206) have else 0L
                    FileOutputStream(part, code == 206).use { out ->
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                if (cancelRequested) throw UpdateCancelledException()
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
                    rethrowIfCancelled(e)
                    lastErr = e
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
        }
        throw (lastErr ?: IllegalStateException("所有下载源均不可用"))
    }

    private fun verifyAndCommit(info: UpdateInfo, part: File, target: File) {
        if (cancelRequested) throw UpdateCancelledException()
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

    /* ------------------------------ 下载源构建 / 测速 ------------------------------ */

    private fun buildSources(info: UpdateInfo): List<Source> {
        val list = ArrayList<Source>()
        val seen = HashSet<String>()
        fun add(src: Source) {
            if (seen.add(src.url)) list.add(src)
        }
        for ((i, u) in info.altUrls.withIndex()) {
            val host = runCatching { URI(u).host.orEmpty() }.getOrDefault("").removePrefix("www.")
            val label = when {
                host.contains("jsdelivr") -> "jsDelivr CDN"
                host.contains("github") -> "GitHub 直连"
                host.isNotBlank() -> host
                else -> "CDN-$i"
            }
            add(Source("alt$i", label, u, !host.contains("github")))
        }
        val assetUrl = info.assetUrl
        val host = runCatching { URI(assetUrl).host.orEmpty().lowercase() }.getOrDefault("")
        val isGithub = host == "github.com" || host.endsWith(".github.com") || host.endsWith(".githubusercontent.com")
        if (isGithub) {
            for ((prefix, name) in MIRRORS) add(Source(prefix.trimEnd('/'), name, prefix + assetUrl, true))
        }
        if (assetUrl.startsWith("http")) add(Source("direct", "GitHub 直连", assetUrl, false))
        return list
    }

    private fun pickSources(all: List<Source>): List<Source> {
        if (all.size <= 1) return all
        val probed = arrayOfNulls<Source>(all.size)
        val latch = CountDownLatch(all.size)
        for ((i, s) in all.withIndex()) {
            pool.execute {
                probed[i] = probeSource(s)
                latch.countDown()
            }
        }
        // 最多等 3 秒：快的源此时早已测完，慢的源直接按不可用处理，不拖慢整体
        runCatching { latch.await(PROBE_WINDOW_MS, TimeUnit.MILLISECONDS) }
        val results = all.mapIndexed { i, s -> probed[i] ?: s.copy(ok = false) }
        val ok = results.filter { it.ok }.sortedByDescending {
            // 吞吐优先，直连打 0.45 折（同等速度优先镜像），首字节延迟轻微惩罚
            (if (it.mirror) it.speed.toDouble() else it.speed * 0.45) - it.ttfbMs * 500.0
        }
        // 丢掉明显慢于最快源（<15%）的源，避免把连接浪费在慢源上；但保留至少 1 个
        if (ok.size > 1) {
            val fastest = ok.first().speed.coerceAtLeast(1L)
            val kept = ok.filter { it.speed * 100 >= fastest * 15 }
            if (kept.isNotEmpty()) return kept + results.filter { !it.ok }
        }
        return ok + results.filter { !it.ok }
    }

    private fun probeSource(src: Source): Source {
        val t0 = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            conn = openWithRedirect(
                src.url,
                mapOf("Range" to "bytes=0-${PROBE_BYTES - 1}", "Accept" to "*/*", "Accept-Encoding" to "identity"),
                connectMs = 4_000,
                readMs = 5_000,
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

    private fun getTextFast(url: String, gen: Int): String {
        if (gen != checkGen.get()) error("已取消")
        val conn = openWithRedirect(url, mapOf("Accept" to "*/*"), connectMs = 4_000, readMs = 6_000, track = checkConns)
        return try {
            if (gen != checkGen.get()) error("已取消")
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            if (gen != checkGen.get()) error("已取消")
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            checkConns.remove(conn)
            conn.disconnect()
        }
    }

    /** 手动跟随 301/302/307/308，保证 Range / Accept 等请求头在跳转后仍然带上。 */
    private fun openWithRedirect(
        url: String,
        headers: Map<String, String> = emptyMap(),
        connectMs: Int = 12_000,
        readMs: Int = 20_000,
        track: MutableSet<HttpURLConnection>? = null,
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
            track?.add(conn)
            val code = runCatching { conn.responseCode }.getOrElse {
                track?.remove(conn)
                conn.disconnect()
                throw it
            }
            if (code in 301..308) {
                val location = conn.getHeaderField("Location")
                track?.remove(conn)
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