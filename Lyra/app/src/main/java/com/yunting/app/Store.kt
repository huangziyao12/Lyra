package com.yunting.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Locale

object Store {
    private lateinit var prefs: SharedPreferences
    private var profileCache: Profile? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences("yunting", Context.MODE_PRIVATE)
        profileCache = readProfile()
    }

    var cookie: String
        get() = prefs.getString("cookie", "").orEmpty()
        private set(value) {
            prefs.edit().putString("cookie", value).apply()
        }

    var quality: String
        get() {
            val q = prefs.getString("quality", "exhigh").orEmpty()
            return if (q == "vivid") "exhigh" else q
        }
        set(value) {
            prefs.edit().putString("quality", if (value == "vivid") "exhigh" else value).apply()
        }

    /** 母带播放：false=本地代理兼容模式，true=官方直链模式 */
    var hifiDirect: Boolean
        get() = prefs.getBoolean("hifi_direct", false)
        set(value) {
            prefs.edit().putBoolean("hifi_direct", value).apply()
        }

    /** 更新安装：false=系统安装器，true=分享给第三方安装器 */
    var thirdPartyInstaller: Boolean
        get() = prefs.getBoolean("update_third_party", false)
        set(value) {
            prefs.edit().putBoolean("update_third_party", value).apply()
        }

    /** 更新下载源：auto=自动（GitHub 优先、蓝奏云兜底），github=仅 GitHub，lanzou=仅蓝奏云 */
    var updateSource: String
        get() = prefs.getString("update_source", "auto").orEmpty().ifBlank { "auto" }
        set(value) {
            prefs.edit().putString("update_source", value).apply()
        }

    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(value) {
            prefs.edit().putBoolean("haptics", value).apply()
        }

    /** 深色模式 */
    var darkMode: Boolean
        get() = prefs.getBoolean("dark_mode", false)
        set(value) {
            prefs.edit().putBoolean("dark_mode", value).apply()
        }

    /** 歌词字号倍率：0.9 小 / 1.0 标准 / 1.15 大 / 1.3 超大 */
    var lyricScale: Float
        get() = prefs.getFloat("lyric_scale", 1f).coerceIn(0.85f, 1.4f)
        set(value) {
            prefs.edit().putFloat("lyric_scale", value.coerceIn(0.85f, 1.4f)).apply()
        }

    /** 歌词页是否显示翻译 */
    var lyricTranslation: Boolean
        get() = prefs.getBoolean("lyric_translation", true)
        set(value) {
            prefs.edit().putBoolean("lyric_translation", value).apply()
        }

    /** 播放模式：list / single / shuffle */
    var playMode: String
        get() = prefs.getString("play_mode", "list").orEmpty()
        set(value) {
            prefs.edit().putString("play_mode", value).apply()
        }

    var historyJson: String
        get() = prefs.getString("history_json", "").orEmpty()
        set(value) {
            prefs.edit().putString("history_json", value).apply()
        }

    /** 最近搜索关键词，最新的在最前，最多保留 12 条。 */
    fun searchHistory(): List<String> =
        prefs.getString("search_history", "").orEmpty()
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

    fun addSearchHistory(keyword: String) {
        val k = keyword.replace('\n', ' ').trim()
        if (k.isBlank()) return
        val list = searchHistory().filter { !it.equals(k, ignoreCase = true) }.toMutableList()
        list.add(0, k)
        prefs.edit().putString("search_history", list.take(12).joinToString("\n")).apply()
    }

    fun clearSearchHistory() {
        prefs.edit().remove("search_history").apply()
    }

    private val likedKey = "liked_song_ids"

    fun likedIds(): Set<Long> =
        prefs.getStringSet(likedKey, emptySet())
            .orEmpty()
            .mapNotNull { it.toLongOrNull() }
            .toHashSet()

    fun saveLikedIds(ids: Set<Long>) {
        prefs.edit().putStringSet(likedKey, ids.map { it.toString() }.toSet()).apply()
    }

    fun setLiked(id: Long, liked: Boolean) {
        val ids = likedIds().toMutableSet()
        if (liked) ids.add(id) else ids.remove(id)
        saveLikedIds(ids)
    }

    var sessionQueue: String
        get() = prefs.getString("session_queue", "").orEmpty()
        set(value) {
            prefs.edit().putString("session_queue", value).apply()
        }

    var sessionIndex: Int
        get() = prefs.getInt("session_index", -1)
        set(value) {
            prefs.edit().putInt("session_index", value).apply()
        }

    var sessionPosition: Long
        get() = prefs.getLong("session_position", 0L)
        set(value) {
            prefs.edit().putLong("session_position", value).apply()
        }

    var sessionDuration: Long
        get() = prefs.getLong("session_duration", 0L)
        set(value) {
            prefs.edit().putLong("session_duration", value).apply()
        }

    var sessionQuality: String
        get() = prefs.getString("session_quality", "").orEmpty()
        set(value) {
            prefs.edit().putString("session_quality", value).apply()
        }

    var sessionPlaylistId: Long
        get() = prefs.getLong("session_playlist_id", 0L)
        set(value) {
            prefs.edit().putLong("session_playlist_id", value).apply()
        }

    fun playlistProgress(playlistId: Long): PlaylistProgress? {
        if (playlistId <= 0L) return null
        val raw = prefs.getString("playlist_progress", "").orEmpty()
        if (raw.isBlank()) return null
        return runCatching {
            val o = JSONObject(raw).optJSONObject(playlistId.toString()) ?: return null
            PlaylistProgress(
                songId = o.optLong("songId"),
                index = o.optInt("index"),
                position = o.optLong("position"),
                updatedAt = o.optLong("updatedAt"),
            )
        }.getOrNull()
    }

    fun savePlaylistProgress(playlistId: Long, songId: Long, index: Int, position: Long) {
        if (playlistId <= 0L || songId <= 0L) return
        val raw = prefs.getString("playlist_progress", "").orEmpty()
        val all = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        all.put(
            playlistId.toString(),
            JSONObject()
                .put("songId", songId)
                .put("index", index)
                .put("position", position.coerceAtLeast(0L))
                .put("updatedAt", System.currentTimeMillis()),
        )
        prefs.edit().putString("playlist_progress", all.toString()).apply()
    }

    var sessionPlaying: Boolean
        get() = prefs.getBoolean("session_playing", false)
        set(value) {
            prefs.edit().putBoolean("session_playing", value).apply()
        }

    fun clearSession() {
        prefs.edit()
            .remove("session_queue")
            .remove("session_index")
            .remove("session_position")
            .remove("session_duration")
            .remove("session_quality")
            .remove("session_playing")
            .remove("session_playlist_id")
            .apply()
    }

    /** vlc / exo / media */
    var decoder: String
        get() = if ((prefs.getString("decoder", "exo") ?: "exo") == "media") "media" else "exo"
        set(value) {
            prefs.edit().putString("decoder", if (value == "media") "media" else "exo").apply()
        }

    var notificationsEnabled: Boolean
        get() = prefs.getBoolean("notifications_enabled", true)
        set(value) {
            prefs.edit().putBoolean("notifications_enabled", value).apply()
        }

    var soundEffect: String
        get() = prefs.getString("sound_effect", "关闭") ?: "关闭"
        set(value) {
            prefs.edit().putString("sound_effect", value).apply()
        }

    var playbackSpeed: Float
        get() = prefs.getFloat("playback_speed", 1f)
        set(value) {
            prefs.edit().putFloat("playback_speed", value).apply()
        }

    /** 播放页黑胶唱片主题 */
    var vinylTheme: Boolean
        get() = prefs.getBoolean("vinyl_theme", false)
        set(value) {
            prefs.edit().putBoolean("vinyl_theme", value).apply()
        }

    /** 蓝牙/车载歌词：把当前歌词写进 AVRCP 的 artist 字段 */
    var btLyrics: Boolean
        get() = prefs.getBoolean("bt_lyrics", true)
        set(value) {
            prefs.edit().putBoolean("bt_lyrics", value).apply()
        }

    val isLoggedIn: Boolean
        get() = cookieValue("MUSIC_U").isNotBlank()

    fun cookieValue(name: String): String {
        for (part in cookie.split(';')) {
            val p = part.trim()
            val i = p.indexOf('=')
            if (i > 0 && p.substring(0, i) == name) return p.substring(i + 1)
        }
        return ""
    }

    private fun baseCookie(): String {
        val saved = prefs.getString("device_cookie", "").orEmpty()
        if (saved.isNotBlank() && saved.contains("%2C")) return saved
        val rnd = SecureRandom()
        fun hex(n: Int, upper: Boolean = false): String {
            val bytes = ByteArray(n)
            rnd.nextBytes(bytes)
            val sb = StringBuilder(n * 2)
            for (b in bytes) {
                sb.append(String.format(Locale.US, if (upper) "%02X" else "%02x", b))
            }
            return sb.toString()
        }
        val nuid = hex(32)
        val chars = "abcdefghijklmnopqrstuvwxyz"
        val wnm = buildString {
            repeat(6) { append(chars[rnd.nextInt(chars.length)]) }
            append(".").append(System.currentTimeMillis()).append(".01.0")
        }
        val value = "os=pc; appver=3.1.17.204416; " +
            "osver=Microsoft-Windows-10-Professional-build-19045-64bit; " +
            "channel=netease; __remember_me=true; ntes_kaola_ad=1; " +
            "_ntes_nuid=$nuid; _ntes_nnid=$nuid%2C${System.currentTimeMillis()}; " +
            "WNMCID=$wnm; WEVNSM=1.0.0; deviceId=${hex(26, upper = true)}; " +
            "NMTID=00O${hex(19)}"
        prefs.edit().putString("device_cookie", value).apply()
        return value
    }

    fun cookieHeader(): String {
        val map = LinkedHashMap<String, String>()
        for (source in listOf(baseCookie(), cookie)) {
            for (part in source.split(';')) {
                val p = part.trim()
                val i = p.indexOf('=')
                if (i > 0) map[p.substring(0, i)] = p.substring(i + 1)
            }
        }
        map["os"] = "pc"
        map["appver"] = "3.1.17.204416"
        map["channel"] = "netease"
        if (!map.containsKey("NMTID")) {
            var nmtid = prefs.getString("nmtid", "").orEmpty()
            if (nmtid.isBlank()) {
                val bytes = ByteArray(19)
                SecureRandom().nextBytes(bytes)
                val sb = StringBuilder(41)
                sb.append("00O")
                for (b in bytes) sb.append(String.format(Locale.US, "%02x", b))
                nmtid = sb.toString()
                prefs.edit().putString("nmtid", nmtid).apply()
            }
            map["NMTID"] = nmtid
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    val deviceId: String
        get() {
            for (part in baseCookie().split(';')) {
                val p = part.trim()
                if (p.startsWith("deviceId=")) return p.removePrefix("deviceId=")
            }
            return ""
        }

    fun mergeCookies(setCookies: List<String>) {
        if (setCookies.isEmpty()) return
        val map = LinkedHashMap<String, String>()
        for (part in cookie.split(';')) {
            val p = part.trim()
            val i = p.indexOf('=')
            if (i > 0) map[p.substring(0, i)] = p.substring(i + 1)
        }
        for (raw in setCookies) {
            val first = raw.substringBefore(';').trim()
            val i = first.indexOf('=')
            if (i <= 0) continue
            val name = first.substring(0, i).trim()
            val value = first.substring(i + 1).trim()
            if (name.isBlank()) continue
            if (value.isBlank() || value.equals("deleted", true)) map.remove(name) else map[name] = value
        }
        cookie = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun saveProfile(profile: Profile?) {
        profileCache = profile
        if (profile == null) {
            prefs.edit().remove("profile").apply()
            return
        }
        val o = JSONObject()
            .put("userId", profile.userId)
            .put("nickname", profile.nickname)
            .put("avatar", profile.avatar)
            .put("signature", profile.signature)
        prefs.edit().putString("profile", o.toString()).apply()
    }

    fun profile(): Profile? = profileCache

    private fun readProfile(): Profile? {
        val raw = prefs.getString("profile", null) ?: return null
        return try {
            parseProfile(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    fun logout() {
        prefs.edit().remove("cookie").remove("profile").apply()
        profileCache = null
    }
}
