package com.yunting.app

import org.json.JSONArray
import org.json.JSONObject

data class Song(
    val id: Long,
    val name: String,
    val artists: String,
    val album: String,
    val cover: String,
    val duration: Long,
    val fee: Int = 0,
    val albumId: Long = 0L,
    val artistId: Long = 0L,
) {
    val subtitle: String
        get() = if (album.isBlank()) artists else "$artists · $album"
}

data class Playlist(
    val id: Long,
    val name: String,
    val cover: String,
    val count: Int,
    val playCount: Long,
    val creator: String = "",
    val creatorId: Long = 0L,
    val description: String = "",
    val subscribed: Boolean = false,
)

data class Profile(
    val userId: Long,
    val nickname: String,
    val avatar: String,
    val signature: String = "",
)

data class SongUrl(
    val url: String,
    val type: String,
    val br: Long,
    val size: Long,
    val level: String,
    val trial: Boolean,
)

data class LyricLine(
    val time: Long,
    val text: String,
    val translation: String = "",
)

data class Lyrics(
    val lines: List<LyricLine>,
    val instrumental: Boolean = false,
)

data class ArtistSummary(
    val id: Long,
    val name: String,
    val avatar: String,
    val albumSize: Int = 0,
)

data class AlbumSummary(
    val id: Long,
    val name: String,
    val cover: String,
    val artist: String = "",
)

data class ArtistInfo(
    val id: Long,
    val name: String,
    val avatar: String,
    val brief: String,
    val songs: List<Song>,
    val albums: List<AlbumSummary> = emptyList(),
)

data class AlbumInfo(
    val id: Long,
    val name: String,
    val cover: String,
    val artist: String,
    val description: String,
    val songs: List<Song>,
)

data class PlaylistProgress(
    val songId: Long,
    val index: Int,
    val position: Long,
    val updatedAt: Long = 0L,
)

data class Quality(
    val key: String,
    val label: String,
    val detail: String,
    val vip: Boolean,
)

val QUALITIES = listOf(
    Quality("standard", "标准音质", "128 kbps", false),
    Quality("higher", "较高音质", "192 kbps", false),
    Quality("exhigh", "极高音质", "320 kbps", false),
    Quality("lossless", "无损 SQ", "48kHz/16bit · VIP", true),
    Quality("hires", "高解析度无损", "96kHz/24bit · Hi-Res", true),
    Quality("sky", "沉浸环绕声", "空间音频 · SVIP", true),
    Quality("jyeffect", "高清臻音", "臻音增强 · SVIP", true),
    Quality("jymaster", "超清母带", "192kHz/24bit · SVIP", true),
)

fun qualityOf(key: String?): Quality = QUALITIES.firstOrNull { it.key == key } ?: QUALITIES[2]

fun qualityLabel(key: String?): String = when (key) {
    "standard" -> "标准"
    "higher" -> "较高"
    "exhigh" -> "极高"
    "lossless" -> "无损 SQ"
    "hires" -> "高清臻音"
    "jyeffect" -> "高清臻音"
    "sky" -> "沉浸环绕"
    "jymaster" -> "超清母带"
    else -> "极高"
}

private fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) {
        val o = optJSONObject(i)
        if (o != null) {
            val s = o.optString("name")
            if (s.isNotBlank()) out.add(s)
        } else {
            val s = optString(i)
            if (s.isNotBlank()) out.add(s)
        }
    }
    return out
}

fun parseSong(o: JSONObject): Song? {
    var obj = o
    val nested = o.optJSONObject("song")
    if (nested != null) obj = nested
    val id = obj.optLong("id")
    if (id <= 0L) return null
    val ar = obj.optJSONArray("ar") ?: obj.optJSONArray("artists")
    val artists = ar.strings().joinToString(" / ").ifBlank { "未知歌手" }
    val albumObj = obj.optJSONObject("al") ?: obj.optJSONObject("album")
    val album = albumObj?.optString("name").orEmpty()
    var cover = albumObj?.optString("picUrl").orEmpty()
    if (cover.isBlank()) cover = obj.optString("picUrl")
    if (cover.isBlank()) cover = obj.optString("coverImgUrl")
    val duration = obj.optLong("dt", obj.optLong("duration", 0L))
    val artistObj = obj.optJSONArray("ar")?.optJSONObject(0)
        ?: obj.optJSONArray("artists")?.optJSONObject(0)
    return Song(
        id = id,
        name = obj.optString("name", "未知歌曲").ifBlank { "未知歌曲" },
        artists = artists,
        album = album,
        cover = cover.replace("http://", "https://"),
        duration = duration,
        fee = obj.optInt("fee", 0),
        albumId = albumObj?.optLong("id") ?: 0L,
        artistId = artistObj?.optLong("id") ?: 0L,
    )
}

fun parseSongs(arr: JSONArray?): List<Song> {
    if (arr == null) return emptyList()
    val out = ArrayList<Song>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        parseSong(o)?.let { out.add(it) }
    }
    return out
}

fun cleanText(value: String?): String {
    val v = value?.trim().orEmpty()
    return if (v.equals("null", true) || v.equals("undefined", true)) "" else v
}

fun parsePlaylist(o: JSONObject): Playlist? {
    val id = o.optLong("id")
    if (id <= 0L) return null
    var cover = o.optString("coverImgUrl").orEmpty()
    if (cover.isBlank()) cover = o.optString("picUrl")
    val creatorObj = o.optJSONObject("creator")
    val creator = cleanText(creatorObj?.optString("nickname")).ifBlank {
        cleanText(o.optString("creator"))
    }
    return Playlist(
        id = id,
        name = cleanText(o.optString("name")).ifBlank { "歌单" },
        cover = cover.replace("http://", "https://"),
        count = o.optInt("trackCount", 0),
        playCount = o.optLong("playCount", 0L),
        creator = creator,
        creatorId = creatorObj?.optLong("userId") ?: 0L,
        description = cleanText(o.optString("description")),
        subscribed = o.optBoolean("subscribed", false),
    )
}

fun parsePlaylists(arr: JSONArray?): List<Playlist> {
    if (arr == null) return emptyList()
    val out = ArrayList<Playlist>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        parsePlaylist(o)?.let { out.add(it) }
    }
    return out
}

fun parseProfile(o: JSONObject?): Profile? {
    if (o == null || o.optLong("userId") <= 0L) return null
    return Profile(
        userId = o.optLong("userId"),
        nickname = cleanText(o.optString("nickname")).ifBlank { "网易云用户" },
        avatar = o.optString("avatarUrl").replace("http://", "https://"),
        signature = cleanText(o.optString("signature")),
    )
}

private val TIME_TAG = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")

fun parseLyrics(lrc: String?, translated: String?): Lyrics {
    if (lrc.isNullOrBlank()) return Lyrics(emptyList())
    val transMap = HashMap<Long, String>()
    if (!translated.isNullOrBlank()) {
        for (line in translated.lines()) {
            val matches = TIME_TAG.findAll(line).toList()
            if (matches.isEmpty()) continue
            val text = TIME_TAG.replace(line, "").trim()
            if (text.isBlank()) continue
            for (m in matches) {
                transMap[timeOf(m)] = text
            }
        }
    }
    val out = ArrayList<LyricLine>()
    for (line in lrc.lines()) {
        val matches = TIME_TAG.findAll(line).toList()
        if (matches.isEmpty()) continue
        val text = TIME_TAG.replace(line, "").trim()
        if (text.isBlank()) continue
        for (m in matches) {
            val t = timeOf(m)
            out.add(LyricLine(t, text, transMap[t].orEmpty()))
        }
    }
    out.sortBy { it.time }
    val dedup = ArrayList<LyricLine>(out.size)
    for (line in out) {
        val prev = dedup.lastOrNull()
        if (prev != null && prev.time == line.time && prev.text == line.text) continue
        dedup.add(line)
    }
    return Lyrics(dedup)
}

private fun timeOf(m: MatchResult): Long {
    val min = m.groupValues[1].toLongOrNull() ?: 0L
    val sec = m.groupValues[2].toLongOrNull() ?: 0L
    val fracRaw = m.groupValues[3]
    val frac = when (fracRaw.length) {
        0 -> 0L
        1 -> fracRaw.toLongOrNull()?.times(100) ?: 0L
        2 -> fracRaw.toLongOrNull()?.times(10) ?: 0L
        else -> fracRaw.take(3).toLongOrNull() ?: 0L
    }
    return min * 60_000L + sec * 1_000L + frac
}

fun formatDuration(ms: Long): String {
    if (ms <= 0) return "00:00"
    val total = ms / 1000
    val m = total / 60
    val s = total % 60
    return "%02d:%02d".format(m, s)
}

fun formatPlayCount(n: Long): String = when {
    n >= 100_000_000L -> "%.1f亿".format(n / 100_000_000.0)
    n >= 10_000L -> "%.1f万".format(n / 10_000.0)
    else -> n.toString()
}
