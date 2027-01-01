package com.yunting.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.Executors

data class VerifyInfo(
    val url: String,
    val verifyId: Int,
    val verifyType: Int,
    val token: String,
    val eventId: String,
    val sign: String,
)

class ApiException(
    message: String,
    val verify: VerifyInfo? = null,
) : Exception(message)

data class SearchResult(
    val songs: List<Song>,
    val playlists: List<Playlist>,
    val artists: List<ArtistSummary> = emptyList(),
    val albums: List<AlbumSummary> = emptyList(),
)
data class PlaylistDetail(val playlist: Playlist, val songs: List<Song>)
data class AccountResult(val profile: Profile?)

object NeteaseApi {
    private const val BASE = "https://music.163.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    val executor = Executors.newFixedThreadPool(4)

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun query(params: Map<String, String>): String {
        if (params.isEmpty()) return ""
        return params.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" }
    }

    private fun open(url: String, method: String, extraCookie: String? = null): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Referer", "https://music.163.com/")
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        val cookies = buildList {
            if (extraCookie.isNullOrBlank()) {
                if (Store.cookieHeader().isNotBlank()) add(Store.cookieHeader())
            } else {
                // Vivid 客户端身份必须覆盖原有的 os/appver，不能重复追加
                val old = Store.cookieHeader()
                    .split(';')
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .filterNot {
                        it.startsWith("os=", true) || it.startsWith("appver=", true)
                    }
                addAll(old)
                add(extraCookie)
            }
        }.joinToString("; ")
        if (cookies.isNotBlank()) conn.setRequestProperty("Cookie", cookies)
        return conn
    }

    private fun read(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val stream: InputStream = if (code in 200..399) {
            conn.inputStream
        } else {
            conn.errorStream ?: conn.inputStream
        }
        val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        val setCookies = conn.headerFields.entries
            .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
            .flatMap { it.value.orEmpty() }
        Store.mergeCookies(setCookies)
        if (code !in 200..399) {
            val obj = runCatching { JSONObject(text) }.getOrNull()
            val msg = obj?.optString("message").orEmpty()
                .ifBlank { obj?.optString("msg").orEmpty() }
                .ifBlank { obj?.optJSONObject("data")?.optString("blockText").orEmpty() }
            val jsonCode = obj?.optInt("code", 0) ?: 0
            if (jsonCode == -462) {
                throw ApiException("需要安全验证", parseVerify(obj))
            }
            throw ApiException(
                when {
                    msg.isNotBlank() -> msg
                    else -> "服务器返回 HTTP $code"
                },
            )
        }
        return text
    }

    private fun getJson(url: String): JSONObject {
        val cacheKey = CacheStore.apiKey(url, Store.cookie)
        CacheStore.apiGet(cacheKey)?.let { cached ->
            runCatching { JSONObject(cached) }.getOrNull()?.let { return it }
        }
        val conn = open(url, "GET")
        return try {
            val text = read(conn)
            if (text.isBlank()) throw ApiException("网易云没有返回内容，请稍后再试")
            CacheStore.apiPut(cacheKey, text, cacheTtl(url))
            JSONObject(text)
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException(e.message ?: "网络连接失败")
        } finally {
            conn.disconnect()
        }
    }

    private fun postForm(url: String, body: String): JSONObject {
        val conn = open(url, "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val text = read(conn)
            if (text.isBlank()) throw ApiException("网易云没有返回内容，请稍后再试")
            JSONObject(text)
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException(e.message ?: "网络连接失败")
        } finally {
            conn.disconnect()
        }
    }

    private fun cacheTtl(url: String): Long = when {
        url.contains("/song/lyric") || url.contains("/song/chorus") -> 6L * 60 * 60 * 1000
        url.contains("/song/enhance/player/url") -> 5L * 60 * 1000
        url.contains("/api/user/playlist") || url.contains("/nuser/account/get") -> 30_000L
        else -> 10L * 60 * 1000
    }

    private fun apiGet(path: String, params: Map<String, String> = emptyMap()): JSONObject {
        val q = query(params)
        return getJson(BASE + path + if (q.isBlank()) "" else "?$q")
    }

    private fun weapi(path: String, params: JSONObject): JSONObject {
        val csrf = Store.cookieValue("__csrf")
        params.put("e_r", false)
        params.put("csrf_token", csrf)
        val (p, key) = Crypto.weapi(params)
        val body = "params=${encode(p)}&encSecKey=${encode(key)}"
        return postForm("$BASE$path?csrf_token=${encode(csrf)}", body)
    }

    private fun parseVerify(json: JSONObject?): VerifyInfo? {
        val data = json?.optJSONObject("data") ?: return null
        val paramsObj = data.optJSONObject("params")
        val eventId = paramsObj?.optString("event_id").orEmpty()
        val sign = paramsObj?.optString("sign").orEmpty()
        val token = data.optString("verifyToken")
        val verifyId = data.optInt("verifyId")
        val verifyType = data.optInt("verifyType")
        var url = data.optString("url").ifBlank { data.optString("verifyUrl") }
        if (url.startsWith("/")) url = "https://st.music.163.com$url"
        if (url.isBlank()) {
            if (token.isBlank()) return null
            val p = JSONObject().put("event_id", eventId).put("sign", sign).toString()
            url = "https://st.music.163.com/encrypt-pages?params=${encode(p)}" +
                "&verifyType=$verifyType&verifyId=$verifyId&verifyToken=${encode(token)}"
        }
        return VerifyInfo(url, verifyId, verifyType, token, eventId, sign)
    }

    private fun check(json: JSONObject) {
        val code = json.optInt("code", 200)
        if (code != 200 && code != 801 && code != 802 && code != 803 && code != 800) {
            if (code == -462) throw ApiException("需要安全验证", parseVerify(json))
            val msg = json.optString("message").ifBlank { json.optString("msg") }
            throw ApiException(if (msg.isBlank()) "请求失败（$code）" else msg)
        }
    }

    private fun ensureAnonymous() {
        if (Store.cookieValue("MUSIC_A").isNotBlank()) return
        val deviceId = Store.deviceId
        if (deviceId.isBlank()) return
        try {
            val json = weapi(
                "/weapi/register/anonimous",
                JSONObject().put("username", Crypto.anonymousUsername(deviceId)),
            )
            check(json)
        } catch (_: Exception) {
            // 匿名 token 只用于提高登录/验证码接口成功率，失败时仍尝试正式登录。
        }
    }

    fun personalizedPlaylists(): List<Playlist> {
        val json = apiGet("/api/personalized/playlist", mapOf("limit" to "30"))
        check(json)
        return parsePlaylists(json.optJSONArray("result"))
    }

    fun newSongs(): List<Song> {
        val json = apiGet("/api/personalized/newsong", mapOf("limit" to "8"))
        check(json)
        return parseSongs(json.optJSONArray("result"))
    }

    fun search(keyword: String): SearchResult {
        val key = keyword.trim()
        if (key.isBlank()) return SearchResult(emptyList(), emptyList())
        val songsJson = apiGet(
            "/api/search/get/web",
            mapOf("s" to key, "type" to "1", "limit" to "40", "offset" to "0"),
        )
        check(songsJson)
        val songs = parseSongs(songsJson.optJSONObject("result")?.optJSONArray("songs"))
        val listJson = apiGet(
            "/api/search/get/web",
            mapOf("s" to key, "type" to "1000", "limit" to "9", "offset" to "0"),
        )
        check(listJson)
        val lists = parsePlaylists(listJson.optJSONObject("result")?.optJSONArray("playlists"))
        val artistsJson = apiGet(
            "/api/search/get/web",
            mapOf("s" to key, "type" to "100", "limit" to "12", "offset" to "0"),
        )
        val artists = ArrayList<ArtistSummary>()
        artistsJson.optJSONObject("result")?.optJSONArray("artists")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id")
                if (id <= 0L) continue
                artists.add(
                    ArtistSummary(
                        id = id,
                        name = o.optString("name"),
                        avatar = o.optString("picUrl").ifBlank { o.optString("img1v1Url") },
                        albumSize = o.optInt("albumSize"),
                    ),
                )
            }
        }
        val albumsJson = apiGet(
            "/api/search/get/web",
            mapOf("s" to key, "type" to "10", "limit" to "12", "offset" to "0"),
        )
        val albums = ArrayList<AlbumSummary>()
        albumsJson.optJSONObject("result")?.optJSONArray("albums")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id")
                if (id <= 0L) continue
                albums.add(
                    AlbumSummary(
                        id = id,
                        name = o.optString("name"),
                        cover = o.optString("picUrl"),
                        artist = o.optJSONObject("artist")?.optString("name")
                            ?: o.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty(),
                    ),
                )
            }
        }
        return SearchResult(songs, lists, artists, albums)
    }

    fun account(): AccountResult {
        if (!Store.isLoggedIn) return AccountResult(null)
        val json = apiGet("/api/nuser/account/get")
        check(json)
        return AccountResult(parseProfile(json.optJSONObject("profile")))
    }

    fun createPlaylist(name: String): Playlist? {
        if (name.isBlank()) throw ApiException("请输入歌单名称")
        val json = weapi(
            "/weapi/playlist/create",
            JSONObject()
                .put("name", name.trim())
                .put("privacy", "0")
                .put("type", "NORMAL"),
        )
        check(json)
        CacheStore.clearApi()
        return parsePlaylist(json.optJSONObject("playlist") ?: JSONObject().put("name", name))
    }

    fun artistDetail(id: Long): ArtistInfo {
        val json = apiGet("/api/artist/head/info/get", mapOf("id" to id.toString()))
        check(json)
        val a = json.optJSONObject("data")?.optJSONObject("artist")
            ?: throw ApiException("歌手不存在")
        val songs = runCatching { artistTopSongs(id) }.getOrDefault(emptyList())
        val albums = runCatching { artistAlbums(id) }.getOrDefault(emptyList())
        return ArtistInfo(
            id = a.optLong("id", id),
            name = a.optString("name"),
            avatar = a.optString("avatar").ifBlank { a.optString("cover") },
            brief = a.optString("briefDesc").ifBlank { a.optString("trans") },
            songs = songs,
            albums = albums,
        )
    }

    fun artistAlbums(id: Long): List<AlbumSummary> {
        val json = apiGet(
            "/api/artist/albums/$id",
            mapOf("limit" to "30", "offset" to "0", "total" to "true"),
        )
        check(json)
        val arr = json.optJSONArray("hotAlbums") ?: return emptyList()
        val out = ArrayList<AlbumSummary>()
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            val albumId = a.optLong("id")
            if (albumId <= 0L) continue
            out.add(
                AlbumSummary(
                    id = albumId,
                    name = a.optString("name"),
                    cover = a.optString("picUrl"),
                    artist = a.optJSONArray("artists")?.optJSONObject(0)?.optString("name")
                        ?: a.optString("artist"),
                ),
            )
        }
        return out
    }

    fun artistTopSongs(id: Long): List<Song> {
        val json = apiGet("/api/artist/top/song", mapOf("id" to id.toString()))
        check(json)
        val arr = json.optJSONArray("songs") ?: json.optJSONArray("hotSongs") ?: return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until arr.length()) {
            parseSong(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
        }
        return out
    }

    fun albumDetail(id: Long): AlbumInfo {
        val json = apiGet("/api/v1/album/$id")
        check(json)
        val a = json.optJSONObject("album") ?: throw ApiException("专辑不存在")
        val arr = json.optJSONArray("songs") ?: return AlbumInfo(
            id = id,
            name = a.optString("name"),
            cover = a.optString("picUrl"),
            artist = a.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty(),
            description = a.optString("description"),
            songs = emptyList(),
        )
        val songs = ArrayList<Song>()
        for (i in 0 until arr.length()) {
            parseSong(arr.optJSONObject(i) ?: continue)?.let { songs.add(it) }
        }
        return AlbumInfo(
            id = id,
            name = a.optString("name"),
            cover = a.optString("picUrl"),
            artist = a.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty(),
            description = a.optString("description"),
            songs = songs,
        )
    }

    fun privateFm(): List<Song> {
        val json = weapi("/weapi/v1/radio/get", JSONObject())
        check(json)
        val arr = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until arr.length()) {
            parseSong(arr.optJSONObject(i) ?: continue)?.let { out.add(it) }
        }
        return out
    }

    /** 心动模式：根据当前歌曲获取相似歌曲列表。 */
    fun similarSongs(songId: Long, limit: Int = 20): List<Song> {
        val out = ArrayList<Song>()
        fun parse(json: JSONObject?): List<Song> {
            if (json == null) return emptyList()
            val arr = json.optJSONArray("songs") ?: return emptyList()
            val list = ArrayList<Song>()
            for (i in 0 until arr.length()) {
                parseSong(arr.optJSONObject(i) ?: continue)?.let { list.add(it) }
            }
            return list
        }
        val direct = runCatching {
            apiGet("/api/v1/discovery/simiSong", mapOf(
                "songid" to songId.toString(),
                "limit" to limit.toString(),
                "offset" to "0",
            ))
        }.getOrNull()
        out.addAll(parse(direct))
        if (out.isEmpty()) {
            val encrypted = runCatching {
                weapi("/weapi/v1/discovery/simiSong", JSONObject().put("songid", songId).put("limit", limit).put("offset", 0))
            }.getOrNull()
            out.addAll(parse(encrypted))
        }
        return out
    }

    fun recognize(audioFp: String, durationSeconds: Int): List<Song> {
        if (audioFp.isBlank()) return emptyList()
        val fp = URLEncoder.encode(audioFp, "UTF-8")
        val sessionId = UUID.randomUUID().toString().replace("-", "")
        val url = "https://interface.music.163.com/api/music/audio/match" +
            "?sessionId=$sessionId&algorithmCode=shazam_v2" +
            "&duration=$durationSeconds&rawdata=$fp&times=1&decrypt=1"
        val conn = open(url, "GET")
        val json = try {
            val text = read(conn)
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
        check(json)
        val result = json.optJSONObject("data")?.optJSONArray("result") ?: return emptyList()
        val out = ArrayList<Song>()
        for (i in 0 until result.length()) {
            val item = result.optJSONObject(i) ?: continue
            val songObj = item.optJSONObject("song") ?: continue
            parseSong(songObj)?.let { out.add(it) }
        }
        return out
    }

    fun likedSongIds(uid: Long): Set<Long> {
        val json = apiGet("/api/song/like/get", mapOf("uid" to uid.toString()))
        check(json)
        val arr = json.optJSONArray("ids") ?: return emptySet()
        val out = HashSet<Long>(arr.length())
        for (i in 0 until arr.length()) {
            val id = arr.optLong(i)
            if (id > 0L) out.add(id)
        }
        return out
    }

    fun likeSong(songId: Long, like: Boolean = true): JSONObject {
        val json = weapi(
            "/weapi/radio/like",
            JSONObject()
                .put("alg", "itembased")
                .put("trackId", songId)
                .put("like", like)
                .put("time", "3"),
        )
        check(json)
        CacheStore.clearApi()
        return json
    }

    fun addToPlaylist(playlistId: Long, songIds: List<Long>): JSONObject {
        val arr = JSONArray()
        songIds.forEach { arr.put(it) }
        val json = weapi(
            "/weapi/playlist/manipulate/tracks",
            JSONObject()
                .put("op", "add")
                .put("pid", playlistId)
                .put("trackIds", arr.toString())
                .put("imme", "true"),
        )
        check(json)
        CacheStore.clearApi()
        return json
    }

    fun subscribePlaylist(playlistId: Long, subscribe: Boolean): JSONObject {
        val json = weapi(
            "/weapi/playlist/subscribe",
            JSONObject()
                .put("id", playlistId)
                .put("t", if (subscribe) 1 else 2),
        )
        check(json)
        CacheStore.clearApi()
        return json
    }

    fun deletePlaylist(playlistId: Long): JSONObject {
        val json = weapi(
            "/weapi/playlist/delete",
            JSONObject().put("pid", playlistId),
        )
        check(json)
        CacheStore.clearApi()
        return json
    }

    fun removeFromPlaylist(playlistId: Long, songIds: List<Long>): JSONObject {
        val arr = JSONArray()
        songIds.forEach { arr.put(it) }
        val json = weapi(
            "/weapi/playlist/manipulate/tracks",
            JSONObject()
                .put("op", "del")
                .put("pid", playlistId)
                .put("trackIds", arr.toString())
                .put("imme", "true"),
        )
        check(json)
        CacheStore.clearApi()
        return json
    }

    fun userPlaylists(uid: Long): List<Playlist> {
        val json = apiGet(
            "/api/user/playlist",
            mapOf("uid" to uid.toString(), "limit" to "100", "offset" to "0"),
        )
        check(json)
        return parsePlaylists(json.optJSONArray("playlist"))
    }

    fun playlistDetail(id: Long): PlaylistDetail {
        var lastError: Exception? = null
        for (attempt in 0..2) {
            try {
                return fetchPlaylistDetail(id, "/api/v6/playlist/detail", "1000")
            } catch (e: Exception) {
                lastError = e
                if (attempt < 2) {
                    runCatching { Thread.sleep(350L * (attempt + 1)) }
                }
            }
        }
        // 服务端偶发“服务器忙碌”，换一个详情端点再试一次。
        try {
            return fetchPlaylistDetail(id, "/api/playlist/detail", "0")
        } catch (e: Exception) {
            lastError = e
        }
        throw lastError ?: ApiException("歌单加载失败")
    }

    private fun fetchPlaylistDetail(id: Long, path: String, n: String): PlaylistDetail {
        val json = apiGet(path, mapOf("id" to id.toString(), "n" to n))
        check(json)
        val pObj = json.optJSONObject("playlist") ?: throw ApiException("歌单不存在")
        val playlist = parsePlaylist(pObj) ?: throw ApiException("歌单不存在")
        val tracks = ArrayList<Song>()
        val tracksArr = pObj.optJSONArray("tracks")
        if (tracksArr != null) {
            for (i in 0 until tracksArr.length()) {
                val o = tracksArr.optJSONObject(i) ?: continue
                parseSong(o)?.let { tracks.add(it) }
            }
        }
        val idsArr = pObj.optJSONArray("trackIds")
        if (idsArr != null && tracks.size < idsArr.length()) {
            val known = tracks.map { it.id }.toHashSet()
            val missing = ArrayList<Long>()
            for (i in 0 until idsArr.length()) {
                val o = idsArr.optJSONObject(i) ?: continue
                val sid = o.optLong("id")
                if (sid > 0 && !known.contains(sid)) missing.add(sid)
            }
            for (chunk in missing.chunked(300)) {
                try {
                    val detail = apiGet(
                        "/api/song/detail",
                        mapOf("ids" to chunk.joinToString(",", "[", "]")),
                    )
                    val arr = detail.optJSONArray("songs")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            parseSong(o)?.let { tracks.add(it) }
                        }
                    }
                } catch (_: Exception) {
                    // Keep the tracks already available.
                }
            }
        }
        return PlaylistDetail(playlist, tracks)
    }

    fun chorus(songId: Long): Pair<Long, Long>? {
        val json = apiGet("/api/song/chorus", mapOf("ids" to "[$songId]"))
        val arr = json.optJSONArray("chorus") ?: json.optJSONArray("data") ?: return null
        val o = arr.optJSONObject(0) ?: return null
        val start = o.optLong("startTime", -1L)
        val end = o.optLong("endTime", -1L)
        if (start < 0L || end <= start) return null
        return start to end
    }

    fun lyrics(songId: Long): Lyrics {
        val json = apiGet(
            "/api/song/lyric",
            mapOf("id" to songId.toString(), "lv" to "-1", "kv" to "-1", "tv" to "-1"),
        )
        val lrc = json.optJSONObject("lrc")?.optString("lyric")
        val tlyric = json.optJSONObject("tlyric")?.optString("lyric")
        return parseLyrics(lrc, tlyric)
    }

    fun songUrl(songId: Long, qualityKey: String): SongUrl {
        val quality = qualityOf(qualityKey)
        val encodeType = if (quality.key in setOf("lossless", "hires", "sky", "jyeffect", "jymaster")) "flac" else "mp3"
        val params = linkedMapOf(
            "ids" to "[$songId]",
            "level" to quality.key,
            "encodeType" to encodeType,
        )
        if (quality.key == "sky") {
            // 沉浸环绕声需要指定沉浸声格式，默认 c51
            params["immerseType"] = "c51"
        }
        val json = if (quality.key in setOf("sky", "vivid")) {
            // Audio Vivid 只有新版安卓客户端身份才返回 URL
            val q = query(params)
            val conn = open(
                "$BASE/api/song/enhance/player/url/v1?$q",
                "GET",
                "os=android; appver=9.5.61",
            )
            try {
                JSONObject(read(conn))
            } finally {
                conn.disconnect()
            }
        } else {
            apiGet("/api/song/enhance/player/url/v1", params)
        }
        check(json)
        val data = json.optJSONArray("data")?.optJSONObject(0)
            ?: throw ApiException("没有拿到音源")
        val url = data.optString("url")
        if (url.isBlank() || url == "null") {
            throw ApiException("该歌曲暂无版权或需要会员")
        }
        val trial = data.opt("freeTrialInfo") != null && data.opt("freeTrialInfo") != JSONObject.NULL
        return SongUrl(
            url = url.replace("http://", "https://"),
            type = data.optString("type", "mp3"),
            br = data.optLong("br", 0L),
            size = data.optLong("size", 0L),
            level = data.optString("level", quality.key),
            trial = trial,
        )
    }

    fun qrCreate(): String {
        val json = weapi("/weapi/login/qrcode/unikey", JSONObject().put("type", 1))
        check(json)
        return json.optString("unikey").ifBlank { throw ApiException("二维码生成失败") }
    }

    /** code: 800 过期, 801 等待扫码, 802 已扫码待确认, 803 成功 */
    fun qrPoll(key: String): Int {
        val json = weapi(
            "/weapi/login/qrcode/client/login",
            JSONObject().put("key", key).put("type", 1),
        )
        return json.optInt("code", 801)
    }

    fun sendSmsCode(phone: String): JSONObject {
        if (phone.isBlank()) throw ApiException("请填写手机号")
        ensureAnonymous()
        val json = weapi(
            "/weapi/sms/captcha/sent",
            JSONObject()
                .put("cellphone", phone.trim())
                .put("ctcode", "86")
                .put("secrete", "music_middleuser_pclogin"),
        )
        check(json)
        return json
    }

    fun loginCellphoneCaptcha(phone: String, captcha: String): JSONObject {
        if (phone.isBlank() || captcha.isBlank()) throw ApiException("请填写手机号和验证码")
        ensureAnonymous()
        val json = weapi(
            "/weapi/w/login/cellphone",
            JSONObject()
                .put("type", "1")
                .put("https", "true")
                .put("phone", phone.trim())
                .put("countrycode", "86")
                .put("captcha", captcha.trim())
                .put("remember", "true")
                .put("secureCaptcha", ""),
        )
        check(json)
        return json
    }

    fun loginCellphone(phone: String, password: String): JSONObject {
        if (phone.isBlank() || password.isBlank()) throw ApiException("请填写手机号和密码")
        ensureAnonymous()
        val json = weapi(
            "/weapi/w/login/cellphone",
            JSONObject()
                .put("type", "1")
                .put("https", "true")
                .put("phone", phone.trim())
                .put("countrycode", "86")
                .put("password", Crypto.md5(password))
                .put("remember", "true")
                .put("secureCaptcha", ""),
        )
        check(json)
        return json
    }

    fun loginEmail(email: String, password: String): JSONObject {
        if (email.isBlank() || password.isBlank()) throw ApiException("请填写邮箱和密码")
        ensureAnonymous()
        val json = weapi(
            "/weapi/w/login",
            JSONObject()
                .put("type", "0")
                .put("https", "true")
                .put("username", email.trim())
                .put("password", Crypto.md5(password))
                .put("rememberLogin", "true"),
        )
        check(json)
        return json
    }
}
