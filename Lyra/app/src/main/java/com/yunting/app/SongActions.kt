package com.yunting.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

object SongActions {
    private val main = Handler(Looper.getMainLooper())

    fun show(context: Context, song: Song, onChanged: (() -> Unit)? = null) {
        val entries = listOf(
            GlassMenuEntry("收藏到「我喜欢的音乐」"),
            GlassMenuEntry("添加到歌单"),
            GlassMenuEntry("下一首播放"),
            GlassMenuEntry("加入播放队列"),
            GlassMenuEntry("下载"),
            GlassMenuEntry("查看歌手", song.artists),
            GlassMenuEntry("查看专辑", song.album.ifBlank { "暂无专辑信息" }),
        )
        val handler: (Int) -> Unit = { which ->
            when (which) {
                0 -> favorite(context, song, onChanged)
                1 -> PlaylistPicker.pick(context, listOf(song.id))
                2 -> {
                    PlayerController.addNext(song)
                    Toast.makeText(context, "已设为下一首", Toast.LENGTH_SHORT).show()
                }
                3 -> PlayerController.addToQueue(song)
                4 -> download(context, song)
                5 -> openDetail(context, true, song.artistId)
                6 -> openDetail(context, false, song.albumId)
            }
        }
        val activity = context as? Activity
        if (activity != null) {
            GlassMenuSheet.show(activity, song.name, entries, handler)
        } else {
            AlertDialog.Builder(context)
                .setTitle(song.name)
                .setItems(entries.map { it.label }.toTypedArray()) { _, which -> handler(which) }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun openDetail(context: Context, artist: Boolean, id: Long) {
        if (id <= 0L) {
            Toast.makeText(context, if (artist) "暂无歌手信息" else "暂无专辑信息", Toast.LENGTH_SHORT).show()
            return
        }
        val activity = context as? Activity ?: return
        val target = if (artist) ArtistActivity::class.java else AlbumActivity::class.java
        activity.startActivity(android.content.Intent(activity, target).putExtra("id", id))
    }

    private fun download(context: Context, song: Song) {
        val activity = context as? Activity
        if (activity != null) {
            GlassQualitySheet.show(activity, "下载 · ${song.name}", Store.quality) { q ->
                Downloads.requestDownload(context, song, q.key)
            }
        } else {
            UI.showQualityDialog(context, "下载《${song.name}》", Store.quality) { q ->
                Downloads.requestDownload(context, song, q.key)
            }
        }
    }

    fun favorite(context: Context, song: Song, onChanged: (() -> Unit)? = null) {
        if (!Store.isLoggedIn) {
            Toast.makeText(context, "请先登录网易云账号", Toast.LENGTH_SHORT).show()
            return
        }
        Haptics.tap()
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.likeSong(song.id, true) }
            main.post {
                result.onSuccess {
                    Haptics.success()
                    Toast.makeText(context, "已收藏：${song.name}", Toast.LENGTH_SHORT).show()
                    onChanged?.invoke()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "收藏失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

object PlaylistPicker {
    private val main = Handler(Looper.getMainLooper())

    fun pick(context: Context, songIds: List<Long>) {
        if (!Store.isLoggedIn) {
            Toast.makeText(context, "请先登录网易云账号", Toast.LENGTH_SHORT).show()
            return
        }
        val profile = Store.profile()
        if (profile == null) {
            Toast.makeText(context, "正在同步账号，请稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.userPlaylists(profile.userId) }
            main.post {
                result.onSuccess { lists ->
                    if (lists.isEmpty()) {
                        Toast.makeText(context, "没有可用的歌单", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    val activity = context as? Activity
                    if (activity != null) {
                        GlassMenuSheet.show(
                            activity,
                            "添加到歌单",
                            lists.map { GlassMenuEntry(it.name, "${it.count} 首") },
                        ) { which ->
                            add(context, lists[which], songIds)
                        }
                    } else {
                        AlertDialog.Builder(context)
                            .setTitle("添加到歌单")
                            .setItems(lists.map { it.name }.toTypedArray()) { _, which ->
                                add(context, lists[which], songIds)
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                }.onFailure {
                    Toast.makeText(context, it.message ?: "歌单加载失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun add(context: Context, playlist: Playlist, songIds: List<Long>) {
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.addToPlaylist(playlist.id, songIds) }
            main.post {
                result.onSuccess {
                    Haptics.success()
                    Toast.makeText(context, "已添加到「${playlist.name}」", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "添加失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
