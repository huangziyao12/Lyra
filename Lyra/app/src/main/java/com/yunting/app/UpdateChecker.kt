package com.yunting.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/** 蓝奏云自动更新：桌面模式解析分享目录，下载 APK 后调系统安装器。 */
object UpdateChecker {
    private const val BASE = "https://caonimabi1145.lanzoub.com"
    private const val FOLDER = "/b00jfsb8oh"
    private const val PASSWORD = "23l5"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    private const val ACW_KEY = "3000176000856006061501533003690027800375"

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var checking = false
    @Volatile private var lastCheckAt = 0L
    private var pendingInstall: File? = null
    private var settingsOpened = false

    data class UpdateInfo(val version: String, val name: String, val pageUrl: String)

    fun check(activity: Activity, manual: Boolean = false) {
        if (checking) {
            if (manual) toast(activity, "正在检查更新…")
            return
        }
        if (!manual && System.currentTimeMillis() - lastCheckAt < 10 * 60_000L) return
        checking = true
        executor.execute {
            val result = runCatching { findUpdate(activity) }
            main.post {
                checking = false
                lastCheckAt = System.currentTimeMillis()
                if (activity.isFinishing) return@post
                result.onSuccess { info ->
                    if (info != null) showUpdateDialog(activity, info)
                    else if (manual) toast(activity, "检查成功：已是最新版本")
                }.onFailure {
                    if (manual) toast(activity, "检查更新失败：${it.message ?: "网络异常"}")
                }
            }
        }
    }

    private fun showUpdateDialog(activity: Activity, info: UpdateInfo) {
        AlertDialog.Builder(activity)
            .setTitle("发现新版本 ${info.version}")
            .setMessage("当前版本 ${currentVersion(activity)}，是否下载并安装？")
            .setPositiveButton("立即更新") { _, _ -> downloadAndInstall(activity, info) }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun downloadAndInstall(activity: Activity, info: UpdateInfo) {
        val progress = AlertDialog.Builder(activity)
            .setTitle("正在下载更新")
            .setMessage("连接蓝奏云…")
            .setCancelable(false)
            .create()
        progress.show()
        executor.execute {
            val result = runCatching {
                val url = resolveDownloadUrl(info.pageUrl)
                val file = downloadApk(activity, url, info)
                file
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

    private fun findUpdate(context: Context): UpdateInfo? {
        val current = currentVersion(context)
        val page = getText(BASE + FOLDER)
        val t = jsVar(page, "t") ?: error("分享页参数缺失")
        val k = jsVar(page, "k") ?: error("分享页校验缺失")
        val fid = match(page, "filemoreajax\\.php\\?file=(\\d+)") ?: error("目录 ID 缺失")
        val uid = match(page, "'uid':'([^']+)'") ?: error("用户 ID 缺失")
        val puid = match(page, "'puid':'([^']+)'") ?: error("目录参数缺失")

        var best: UpdateInfo? = null
        var bestVersion = current
        var pg = 1
        while (pg <= 10) {
            val form = linkedMapOf(
                "lx" to "2",
                "fid" to fid,
                "uid" to uid,
                "puid" to puid,
                "pg" to pg.toString(),
                "rep" to "0",
                "t" to t,
                "k" to k,
                "up" to "1",
                "ls" to "1",
                "pwd" to PASSWORD,
            )
            val body = postText("$BASE/filemoreajax.php?file=$fid", form, BASE + FOLDER)
            val json = JSONObject(body)
            if (json.optInt("zt") != 1) break
            val arr = json.optJSONArray("text") ?: break
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name_all")
                val version = apkVersion(name) ?: continue
                if (compareVersion(version, bestVersion) > 0) {
                    bestVersion = version
                    best = UpdateInfo(version, name, "$BASE/${o.optString("id")}")
                }
            }
            if (arr.length() < 50) break
            pg++
        }
        return best
    }

    private fun resolveDownloadUrl(pageUrl: String): String {
        val page = getText(pageUrl, BASE + FOLDER)
        val iframe = match(page, "<iframe[^>]+src=\"([^\"]+)\"") ?: error("下载页结构变化")
        val fnUrl = if (iframe.startsWith("http")) iframe else BASE + iframe
        val fn = getText(fnUrl, pageUrl)
        val fileId = match(fn, "ajaxfiles\\.php\\?file=(\\d+)") ?: error("下载参数缺失")
        val ajax = match(fn, "var ajaxdata = '([^']*)'") ?: error("下载校验缺失")
        val sign = match(fn, "var wp_sign = '([^']*)'") ?: error("下载签名缺失")
        val down3 = match(fn, "var down_3 = '([^']*)'") ?: ""
        val form = linkedMapOf(
            "action" to "downprocess",
            "websignkey" to ajax,
            "signs" to ajax,
            "sign" to sign,
            "websign" to "2",
            "kd" to "1",
            "ves" to "1",
        )
        val json = JSONObject(postText("$BASE/ajaxfiles.php?file=$fileId", form, fnUrl))
        if (json.optInt("zt") != 1) error("获取下载地址失败")
        val dom = json.optString("dom").ifBlank { "https://developer2oss.lanzouc.com:661" }
        return "$dom/file/${json.optString("url")}$down3"
    }

    private fun downloadApk(context: Context, url: String, info: UpdateInfo): File {
        val targets = updateTargets(context, info.version)
        for (file in targets) {
            if (isValidUpdate(context, file, info)) return file
        }
        // 网络只下一次，写公共下载目录失败再写应用缓存
        val body = fetchApkBytes(url, info.pageUrl)
        var lastError: Exception? = null
        for (file in targets) {
            try {
                file.parentFile?.mkdirs()
                if (file.exists()) file.delete()
                FileOutputStream(file).use { it.write(body) }
                if (!isValidUpdate(context, file, info)) error("安装包无效")
                return file
            } catch (e: Exception) {
                lastError = e
                runCatching { file.delete() }
            }
        }
        throw lastError ?: IllegalStateException("无法保存安装包")
    }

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
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            ?: return false
        if (archive.packageName != context.packageName) return false
        val archiveVersion = archive.versionName ?: info.version
        return compareVersion(archiveVersion, currentVersion(context)) > 0
    }

    private fun fetchApkBytes(url: String, pageUrl: String): ByteArray {
        var conn = openGet(url, referer = pageUrl)
        var body = readBytes(conn)
        if (!body.startsWithApk()) {
            val html = body.toString(Charsets.UTF_8)
            val arg1 = match(html, "arg1='([^']+)'")
            if (arg1 != null) {
                val cookie = "acw_sc__v2=${acwCookie(arg1)}"
                conn.disconnect()
                conn = openGet(url, referer = pageUrl, cookie = cookie)
                body = readBytes(conn)
            }
        }
        conn.disconnect()
        if (!body.startsWithApk()) error("下载页校验失败")
        return body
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

    private fun currentVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("0")

    private fun apkVersion(name: String): String? {
        return Regex("(?i)Lyra[\\s_-]*v?([0-9]+(?:\\.[0-9]+){1,3})\\.apk")
            .find(name)?.groupValues?.getOrNull(1)
    }

    private fun compareVersion(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }) - (y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    private fun acwCookie(arg1: String): String {
        val perm = intArrayOf(
            0xf, 0x23, 0x1d, 0x18, 0x21, 0x10, 0x1, 0x26, 0xa, 0x9,
            0x13, 0x1f, 0x28, 0x1b, 0x16, 0x17, 0x19, 0xd, 0x6, 0xb,
            0x27, 0x12, 0x14, 0x8, 0xe, 0x15, 0x20, 0x1a, 0x2, 0x1e,
            0x7, 0x4, 0x11, 0x5, 0x3, 0x1c, 0x22, 0x25, 0xc, 0x24,
        )
        val q = CharArray(perm.size)
        for (x in arg1.indices) {
            for (z in perm.indices) if (perm[z] == x + 1) q[z] = arg1[x]
        }
        val u = String(q)
        val out = StringBuilder()
        var i = 0
        while (i < u.length && i < ACW_KEY.length) {
            val a = u.substring(i, i + 2).toInt(16)
            val b = ACW_KEY.substring(i, i + 2).toInt(16)
            out.append("%02x".format(a xor b))
            i += 2
        }
        return out.toString()
    }

    private fun match(text: String, pattern: String): String? =
        Regex(pattern).find(text)?.groupValues?.getOrNull(1)

    /** 蓝奏云每次刷新会随机化 t/k 的变量名，先取表单里的变量名再取 var 值。 */
    private fun jsVar(text: String, key: String): String? {
        val name = match(text, "'$key'\\s*:\\s*([A-Za-z0-9_]+)") ?: return null
        return match(text, "var\\s+${Regex.escape(name)}\\s*=\\s*'([^']+)'")
    }

    private fun getText(url: String, referer: String? = null): String {
        val conn = open(url, referer)
        return try {
            readBytes(conn).toString(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun postText(url: String, form: Map<String, String>, referer: String): String {
        val body = form.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }.toByteArray()
        val conn = open(url, referer).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("X-Requested-With", "XMLHttpRequest")
        }
        return try {
            conn.outputStream.use { it.write(body) }
            readBytes(conn).toString(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, referer: String? = null, cookie: String? = null): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept", "*/*")
            if (referer != null) setRequestProperty("Referer", referer)
            if (cookie != null) setRequestProperty("Cookie", cookie)
        }
    }

    /** 手动跟 302，确保 CDN 跳转时 Cookie 不丢。 */
    private fun openGet(url: String, referer: String? = null, cookie: String? = null): HttpURLConnection {
        var current = url
        repeat(6) {
            val conn = open(current, referer, cookie).apply { instanceFollowRedirects = false }
            val code = conn.responseCode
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

    private fun readBytes(conn: HttpURLConnection): ByteArray {
        val code = conn.responseCode
        if (code !in 200..299) error("HTTP $code")
        val raw = conn.inputStream
        val input = if (conn.contentEncoding?.contains("gzip", true) == true) {
            GZIPInputStream(raw)
        } else {
            raw
        }
        return input.use { it.readBytes() }
    }

    private fun ByteArray.startsWithApk(): Boolean =
        size > 4 && this[0] == 0x50.toByte() && this[1] == 0x4B.toByte()

    private fun toast(context: Context, text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }
}
