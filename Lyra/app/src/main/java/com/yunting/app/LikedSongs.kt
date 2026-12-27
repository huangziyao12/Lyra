package com.yunting.app

import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

/** 维护「我喜欢的音乐」歌曲 id，用于播放页红心状态。 */
object LikedSongs {
    private var loading = false
    private var lastRefresh = 0L
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun clear() {
        loading = false
        lastRefresh = 0L
        Store.saveLikedIds(emptySet())
    }

    fun isLiked(id: Long): Boolean = id > 0L && Store.likedIds().contains(id)

    fun setLiked(id: Long, liked: Boolean) {
        Store.setLiked(id, liked)
    }

    fun refresh(context: Context, force: Boolean = false) {
        if (!Store.isLoggedIn || loading) return
        val profile = Store.profile() ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastRefresh < 6L * 60 * 60 * 1000) return
        loading = true
        val app = context.applicationContext
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.likedSongIds(profile.userId) }
            result.onSuccess {
                Store.saveLikedIds(it)
                lastRefresh = System.currentTimeMillis()
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    listeners.forEach { it() }
                }
            }
            loading = false
        }
    }
}
