package com.yunting.app

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/**
 * 蓝奏云自动更新源（全程模拟 Windows 桌面 Chrome，无界面、无弹窗）。
 *
 * 流程：
 *   分享文件夹页（桌面 UA -> 拿 t/k/uid/puid/ajaxfolder 接口）
 *   -> POST 文件夹列表（带访问密码）拿到 Lyra-*.apk 文件列表
 *   -> 单文件页 -> /fn iframe -> ajaxfiles.php 换取下载地址
 *   -> 直链域名如遇 arg1 反爬页，自动计算 acw_sc__v2 Cookie 重试
 *   -> 跟随 302 流式下载 APK。
 */
object LanzouUpdater {
    private const val SHARE_BASE = "https://caonimabi1145.lanzoub.com"
    private const val SHARE_PATH = "/b00jfxmk3e"
    private const val PASSWORD = "23l5"
    private const val FALLBACK_DOM = "https://developer2oss.lanzouc.com:661"

    /** 固定桌面 Chrome UA：蓝奏云对手机 UA 会拒绝下载。 */
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val ACW_KEY = "3000176000856006061501533003690027800375"

    private val PERM = intArrayOf(
        0xf, 0x23, 0x1d, 0x18, 0x21, 0x10, 0x1, 0x26, 0xa, 0x9,
        0x13, 0x1f, 0x28, 0x1b, 0x16, 0x17, 0x19, 0xd, 0x6, 0xb,
        0x27, 0x12, 0x14, 0x8, 0xe, 0x15, 0x20, 0x1a, 0x2, 0x1e,
        0x7, 0x4, 0x11, 0x5, 0x3, 0x1c, 0x22, 0x25, 0xc, 0x24,
    )

    data class FileEntry(
        val version: String,
        val name: String,
        val id: String,
        val base: String,
        val sharePage: String,
    )

    private class Resp(
        val code: Int,
        val url: String,
        val body: ByteArray,
    ) {
        val text: String get() = body.toString(Charsets.UTF_8)
    }

    private class DownloadResp(
        val conn: HttpURLConnection,
        val input: InputStream,
    ) {
        fun close() {
            runCatching { input.close() }
            runCatching { conn.disconnect() }
        }
    }

    /** 单次蓝奏云会话内的 Cookie 罐（按域名分开保存，模拟桌面浏览器的 cookie 行为）。 */
    private class Session {
        private val jars = HashMap<String, HashMap<String, String>>()

        fun headerFor(url: String): String? {
            val host = runCatching { URI(url).host }.getOrNull() ?: return null
            val jar = jars[host] ?: return null
            if (jar.isEmpty()) return null
            return jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun collect(url: String, conn: HttpURLConnection) {
            val host = runCatching { URI(url).host }.getOrNull() ?: return
            val fields = conn.headerFields ?: return
            val lines = ArrayList<String>()
            for ((k, v) in fields) {
                if (k != null && k.equals("Set-Cookie", ignoreCase = true) && v != null) lines.addAll(v)
            }
            for (line in lines) {
                val nv = line.substringBefore(';').trim()
                val eq = nv.indexOf('=')
                if (eq <= 0) continue
                val name = nv.substring(0, eq).trim()
                val value = nv.substring(eq + 1).trim()
                jars.getOrPut(host) { HashMap() }[name] = value
            }
        }

        fun set(host: String, name: String, value: String) {
            jars.getOrPut(host) { HashMap() }[name] = value
        }

        fun clearHost(host: String) {
            jars.remove(host)
        }
    }

    /* ------------------------------ 对外接口 ------------------------------ */

    /** 列出分享文件夹里所有 Lyra-*.apk，按版本从高到低排序。 */
    fun listFiles(
        currentVersion: String,
        apkVersion: (String) -> String?,
    ): List<FileEntry> {
        val session = Session()
        val share = get(session, SHARE_BASE + SHARE_PATH, referer = null)
        if (share.code !in 200..299) error("蓝奏云分享页 HTTP ${share.code}")
        val html = share.text
        val base = originOf(share.url)
        val api = match(html, "url\\s*:\\s*'([^']*ajaxfolder\\.php\\?file=\\d+)'")
            ?: match(html, "['\"]([^'\"]*ajaxfolder\\.php\\?file=\\d+)['\"]")
            ?: match(html, "ajaxfolder\\.php\\?file=(\\d+)")?.let { "https://apifile2.woozooo.com/ajaxfolder.php?file=$it" }
            ?: error("蓝奏云分享页参数变化(HTTP ${share.code}, ${share.body.size}B)")
        val fid = match(api, "file=(\\d+)") ?: error("蓝奏云目录 ID 缺失")
        val uid = match(html, "'uid':'([^']+)'") ?: error("蓝奏云用户参数缺失")
        val puid = match(html, "'puid':'([^']+)'") ?: error("蓝奏云目录参数缺失")
        val t = jsVar(html, "t") ?: error("蓝奏云分享页校验缺失(t)")
        val k = jsVar(html, "k") ?: error("蓝奏云分享页校验缺失(k)")

        val out = ArrayList<FileEntry>()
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
            val resp = post(session, api, form, referer = share.url)
            if (resp.code !in 200..299) {
                if (pg == 1) error("蓝奏云目录接口 HTTP ${resp.code}")
                break
            }
            val json = runCatching { JSONObject(resp.text) }.getOrNull()
                ?: if (pg == 1) error("蓝奏云目录接口返回异常") else break
            if (json.optInt("zt") != 1) {
                val info = json.optString("info").ifBlank { json.optString("inf") }
                if (pg == 1) error("蓝奏云目录获取失败：${info.ifBlank { "zt=${json.optInt("zt")}" }}")
                break
            }
            val arr = json.optJSONArray("text") ?: break
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name_all")
                val version = apkVersion(name) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                out.add(FileEntry(version, name, id, base, share.url))
            }
            if (arr.length() < 50) break
            pg++
        }
        return out.sortedWith { a, b -> compareVersion(b.version, a.version) }
    }

    /** 在分享文件夹中找指定版本（或最新）的安装包。 */
    fun findEntry(
        currentVersion: String,
        wantedVersion: String?,
        apkVersion: (String) -> String?,
    ): FileEntry? {
        val files = listFiles(currentVersion, apkVersion)
        if (wantedVersion != null) {
            return files.firstOrNull { it.version == wantedVersion }
        }
        return files.firstOrNull { compareVersion(it.version, currentVersion) > 0 }
    }

    /**
     * 解析蓝奏云直链并把 APK 流式下载到 [part]（单连接、无 Range，蓝奏云 CDN 不支持分段）。
     * [knownTotal] 是已知文件大小时用于进度显示，未知传 0。
     */
    fun download(
        entry: FileEntry,
        part: File,
        knownTotal: Long,
        isCancelled: () -> Boolean = { false },
        onProgress: (pos: Long, speed: Long, total: Long, note: String) -> Unit,
    ) {
        val session = Session()
        val (direct, filePageUrl) = resolveDirect(session, entry)
        if (part.exists()) part.delete()
        part.parentFile?.mkdirs()
        var lastAttemptErr: Throwable? = null
        // 蓝奏云直链偶尔返回 arg1 反爬页，统一在 openStream 里自动解 Cookie 重试
        for (attempt in 0 until 3) {
            if (isCancelled()) throw UpdateCancelledException()
            var resp: DownloadResp? = null
            try {
                resp = openFollowing(session, direct, referer = filePageUrl, accept = "*/*", readMs = 60_000)
                val code = resp.conn.responseCode
                if (code !in 200..299) error("蓝奏云直链 HTTP $code")
                var pos = 0L
                var winTime = System.currentTimeMillis()
                var winBytes = 0L
                var lastEmit = 0L
                FileOutputStream(part, false).use { out ->
                    resp.input.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelled()) throw UpdateCancelledException()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            pos += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 250) {
                                lastEmit = now
                                val speed = if (now > winTime) (pos - winBytes) * 1000 / (now - winTime) else 0L
                                if (now - winTime >= 1000) {
                                    winTime = now
                                    winBytes = pos
                                }
                                onProgress(pos, speed, knownTotal, "蓝奏云")
                            }
                        }
                    }
                }
                if (pos < 10_000L) error("蓝奏云返回内容异常")
                if (knownTotal > 0 && pos != knownTotal) error("蓝奏云下载不完整（$pos/$knownTotal）")
                // 校验 APK 魔数 PK
                val head = ByteArray(4)
                part.inputStream().use { it.read(head) }
                if (!(head[0] == 0x50.toByte() && head[1] == 0x4B.toByte())) error("蓝奏云返回的不是 APK")
                onProgress(pos, 0L, knownTotal, "蓝奏云")
                return
            } catch (e: Throwable) {
                if (e is UpdateCancelledException || isCancelled()) throw UpdateCancelledException()
                lastAttemptErr = e
                runCatching { if (part.exists()) part.delete() }
            } finally {
                resp?.close()
            }
        }
        throw (lastAttemptErr ?: IllegalStateException("蓝奏云下载失败"))
    }

    /* ------------------------------ 下载地址解析 ------------------------------ */

    private fun resolveDirect(session: Session, entry: FileEntry): Pair<String, String> {
        val fileUrl = entry.base + "/" + entry.id
        val page = get(session, fileUrl, referer = entry.sharePage)
        if (page.code !in 200..299) error("蓝奏云文件页 HTTP ${page.code}")
        val iframe = match(page.text, "<iframe[^>]+src=\"([^\"]+)\"")
            ?: error("蓝奏云下载页结构变化")
        val fnUrl = resolveUrl(page.url.ifBlank { fileUrl }, iframe)
        val fn = get(session, fnUrl, referer = page.url.ifBlank { fileUrl })
        if (fn.code !in 200..299) error("蓝奏云下载页 HTTP ${fn.code}")
        val fileId = match(fn.text, "ajaxfiles\\.php\\?file=(\\d+)") ?: error("蓝奏云下载参数缺失")
        val ajax = match(fn.text, "var ajaxdata = '([^']*)'") ?: error("蓝奏云下载校验缺失")
        val sign = match(fn.text, "var wp_sign = '([^']*)'") ?: error("蓝奏云下载签名缺失")
        val down3 = match(fn.text, "var down_3 = '([^']*)'") ?: ""
        val form = linkedMapOf(
            "action" to "downprocess",
            "websignkey" to ajax,
            "signs" to ajax,
            "sign" to sign,
            "websign" to "2",
            "kd" to "1",
            "ves" to "1",
        )
        val base = originOf(fn.url.ifBlank { fnUrl })
        val ajaxResp = post(session, "$base/ajaxfiles.php?file=$fileId", form, referer = fn.url.ifBlank { fnUrl })
        val json = runCatching { JSONObject(ajaxResp.text) }.getOrNull()
            ?: error("蓝奏云下载地址返回异常")
        if (json.optInt("zt") != 1) error("蓝奏云获取下载地址失败")
        val dom = json.optString("dom").ifBlank { FALLBACK_DOM }
        val url = json.optString("url")
        if (url.isBlank()) error("蓝奏云下载地址为空")
        return Pair("$dom/file/$url$down3", page.url.ifBlank { fileUrl })
    }

    /* ------------------------------ HTTP 基础 ------------------------------ */

    private fun get(session: Session, url: String, referer: String?, accept: String = "*/*"): Resp {
        return request(session, url, "GET", null, referer, accept)
    }

    private fun post(session: Session, url: String, form: Map<String, String>, referer: String?): Resp {
        return request(session, url, "POST", form, referer, "*/*")
    }

    /**
     * 发起请求：手动跟随 302（保留 Cookie 与 Referer），
     * 遇到蓝奏云 [arg1] 反爬挑战页时计算 acw_sc__v2 Cookie 后自动重试。
     */
    private fun request(
        session: Session,
        url: String,
        method: String,
        form: Map<String, String>?,
        referer: String?,
        accept: String,
    ): Resp {
        var currentUrl = url
        var currentMethod = method
        var currentForm = form
        var currentReferer = referer
        var acwRetries = 0
        var hops = 0
        while (true) {
            val conn = open(session, currentUrl, currentMethod, currentForm, currentReferer, accept, 20_000)
            val code: Int
            val body: ByteArray
            val location: String?
            try {
                if (currentForm != null) {
                    val encoded = currentForm.entries.joinToString("&") {
                        "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
                    }
                    conn.doOutput = true
                    conn.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
                }
                code = conn.responseCode
                location = conn.getHeaderField("Location")
                session.collect(currentUrl, conn)
                val raw = decodedStream(conn, code)
                body = raw?.use { it.readBytesLimited(4 * 1024 * 1024) } ?: ByteArray(0)
            } finally {
                runCatching { conn.disconnect() }
            }

            // 蓝奏云反爬：<6000 字节的 JS 页，含 arg1='...'
            if (code in 200..299 && body.size < 6000 && currentMethod == "GET") {
                val html = body.toString(Charsets.UTF_8)
                val arg1 = match(html, "arg1='([^']+)'")
                if (arg1 != null && acwRetries < 3) {
                    val host = runCatching { URI(currentUrl).host }.getOrNull()
                    if (host != null) session.set(host, "acw_sc__v2", acwCookie(arg1))
                    acwRetries++
                    runCatching { Thread.sleep(350) }
                    continue
                }
            }

            if (code in 300..399) {
                if (!location.isNullOrBlank() && hops < 8) {
                    currentUrl = resolveUrl(currentUrl, location)
                    hops++
                    // 301/302/303 后统一切 GET；307/308 保留原方法
                    if ((code == 301 || code == 302 || code == 303) && currentMethod != "GET") {
                        currentMethod = "GET"
                        currentForm = null
                    }
                    continue
                }
            }
            return Resp(code, currentUrl, body)
        }
    }

    /** 打开连接并自动跟随重定向/反爬页；返回的 conn 已处于最终响应状态（用于大文件流式下载）。 */
    private fun openFollowing(
        session: Session,
        url: String,
        referer: String?,
        accept: String,
        readMs: Int,
    ): DownloadResp {
        var currentUrl = url
        var currentReferer = referer
        var hops = 0
        var acwTries = 0
        while (hops < 8) {
            val conn = open(session, currentUrl, "GET", null, currentReferer, accept, readMs)
            val code = conn.responseCode
            session.collect(currentUrl, conn)
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("跳转地址缺失")
                currentUrl = resolveUrl(currentUrl, loc)
                // 保持最初的 Referer（与浏览器 302 跳转后仍带原页 Referer 的行为一致）
                hops++
                continue
            }
            if (code in 200..299) {
                val ctype = conn.contentType ?: ""
                if (ctype.contains("html", ignoreCase = true)) {
                    val html = decodedStream(conn, code)?.use { it.readBytesLimited(64 * 1024).toString(Charsets.UTF_8) } ?: ""
                    conn.disconnect()
                    val arg1 = match(html, "arg1='([^']+)'")
                    if (arg1 != null && acwTries < 3) {
                        val host = runCatching { URI(currentUrl).host }.getOrNull()
                        if (host != null) session.set(host, "acw_sc__v2", acwCookie(arg1))
                        acwTries++
                        runCatching { Thread.sleep(300) }
                        // 带上 acw_sc__v2 Cookie 重新请求当前地址（可能继续 302 到文件 CDN）
                        continue
                    }
                    error("蓝奏云返回 HTML 页面而非文件")
                }
                val input = try { decodedStream(conn, code) } catch (e: Throwable) { conn.disconnect(); throw e }
                return DownloadResp(conn, input ?: run { conn.disconnect(); error("蓝奏云响应为空") })
            }
            conn.disconnect()
            error("蓝奏云 HTTP $code")
        }
        error("跳转次数过多")
    }

    private fun open(
        session: Session,
        url: String,
        method: String,
        form: Map<String, String>?,
        referer: String?,
        accept: String,
        readMs: Int,
    ): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = readMs
            instanceFollowRedirects = false
            requestMethod = method
            setRequestProperty("User-Agent", DESKTOP_UA)
            setRequestProperty("Accept", accept)
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("Connection", "keep-alive")
            if (method == "POST") {
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
            }
            if (referer != null) setRequestProperty("Referer", referer)
            val cookie = session.headerFor(url)
            if (cookie != null) setRequestProperty("Cookie", cookie)
        }
    }

    /**
     * 蓝奏云 WAF 会无视 identity 强制 gzip：按其 Content-Encoding 或 gzip 魔数自动解压。
     * Android 的 HttpURLConnection 不会自动解开 gzip，不解压会拿到乱码并误判“分享页参数变化”。
     */
    private fun decodedStream(conn: HttpURLConnection, code: Int): InputStream? {
        val raw: InputStream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: return null)
        val enc = (conn.contentEncoding ?: "").lowercase()
        if (enc.contains("gzip")) return GZIPInputStream(raw)
        val buffered = BufferedInputStream(raw, 8192)
        buffered.mark(2)
        val b1 = buffered.read()
        val b2 = buffered.read()
        buffered.reset()
        return if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(buffered) else buffered
    }

    private fun InputStream.readBytesLimited(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun originOf(url: String): String {
        val u = URI(url)
        val scheme = u.scheme ?: "https"
        val host = u.host ?: error("无效地址: $url")
        val port = if (u.port > 0) ":${u.port}" else ""
        return "$scheme://$host$port"
    }

    private fun resolveUrl(base: String, loc: String): String {
        return runCatching { URI(base).resolve(loc).toString() }.getOrElse { loc }
    }

    /* ------------------------------ 解析工具 ------------------------------ */

    private fun acwCookie(arg1: String): String {
        val q = CharArray(PERM.size)
        for (x in arg1.indices) {
            for (z in PERM.indices) if (PERM[z] == x + 1) q[z] = arg1[x]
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

    /** 蓝奏云分享页会随机化 t/k 的变量名：取 't':name 后再取 var name='...'，或直接 't':'...'。 */
    private fun jsVar(text: String, key: String): String? {
        val m = Regex("'${Regex.escape(key)}'\\s*:\\s*(?:'([^']*)'|([A-Za-z0-9_]+))").find(text) ?: return null
        if (m.groups[1] != null) return m.groupValues[1]
        val name = m.groupValues[2]
        if (name.isBlank()) return null
        return match(text, "var\\s+${Regex.escape(name)}\\s*=\\s*'([^']+)'")
    }

    private fun compareVersion(a: String, b: String): Int {
        val x = a.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }
}