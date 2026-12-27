package com.yunting.app

import org.json.JSONArray
import org.json.JSONObject

/** 最近播放，最多保留 40 首。 */
object HistoryStore {
    private const val MAX = 40

    fun songs(): List<Song> {
        val raw = Store.historyJson
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<Song>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id")
                if (id == 0L) continue
                out.add(
                    Song(
                        id = id,
                        name = o.optString("name"),
                        artists = o.optString("artists"),
                        album = o.optString("album"),
                        cover = o.optString("cover"),
                        duration = o.optLong("duration"),
                        fee = o.optInt("fee"),
                        albumId = o.optLong("albumId"),
                        artistId = o.optLong("artistId"),
                    ),
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    fun record(song: Song) {
        if (song.id <= 0L) return
        val list = songs().toMutableList()
        list.removeAll { it.id == song.id }
        list.add(0, song)
        while (list.size > MAX) list.removeAt(list.lastIndex)
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("artists", item.artists)
                    .put("album", item.album)
                    .put("cover", item.cover)
                    .put("duration", item.duration)
                    .put("fee", item.fee)
                    .put("albumId", item.albumId)
                    .put("artistId", item.artistId),
            )
        }
        Store.historyJson = arr.toString()
    }
}
