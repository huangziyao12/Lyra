package com.yunting.app

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

/**
 * 播放通知前台服务（Android 8.0+ 规范实现）：
 *
 * - 只要通过 startForegroundService() 启动，onStartCommand 第一件事就是 startForeground()，
 *   避免 Android 8.x 上「startForegroundService 未在 5 秒内调用 startForeground」导致 ANR/崩溃；
 * - 服务只负责通知栏与快捷按钮，真正的播放状态全部由 PlayerController 进程内维护；
 * - 通知按钮通过 PendingIntent.getForegroundService() 触发，后台点击时也不会被后台启动限制拦下。
 */
class PlaybackService : Service() {
    companion object {
        const val ACTION_SHOW = "com.yunting.app.PLAYBACK_SHOW"
        const val ACTION_PLAY_PAUSE = "com.yunting.app.PLAYBACK_PLAY_PAUSE"
        const val ACTION_PREV = "com.yunting.app.PLAYBACK_PREV"
        const val ACTION_NEXT = "com.yunting.app.PLAYBACK_NEXT"

        @Volatile
        private var instance: PlaybackService? = null

        /** 进入/刷新前台通知；Android 12+ 后台被拒时不抛出，只影响通知栏，不影响播放。 */
        fun start(context: Context) {
            if (!Store.notificationsEnabled) return
            val intent = Intent(context, PlaybackService::class.java).setAction(ACTION_SHOW)
            try {
                context.startForegroundService(intent)
            } catch (_: Exception) {
                runCatching { context.startService(intent) }
            }
        }

        fun refresh() {
            instance?.refreshNotification()
        }

        fun stop() {
            instance?.shutdown()
        }

        fun stop(context: Context) {
            instance?.shutdown()
            NowPlayingNotification.cancel(context)
        }
    }

    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        NowPlayingNotification.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 先进入前台（Android 8.0+ 硬性要求），再处理动作和退出判断
        val promoted = promoteToForeground()
        if (!promoted || !Store.notificationsEnabled || PlayerController.current == null) {
            shutdown()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> PlayerController.toggle()
            ACTION_PREV -> PlayerController.previous()
            ACTION_NEXT -> PlayerController.next()
        }
        if (PlayerController.current == null) {
            shutdown()
            return START_NOT_STICKY
        }
        refreshNotification()
        return START_NOT_STICKY
    }

    private fun promoteToForeground(): Boolean {
        if (foreground) return true
        return try {
            startForeground(NowPlayingNotification.NOTIFICATION_ID, NowPlayingNotification.build(this))
            foreground = true
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun refreshNotification() {
        if (!foreground && !promoteToForeground()) return
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NowPlayingNotification.NOTIFICATION_ID, NowPlayingNotification.build(this))
        }
    }

    private fun shutdown() {
        val wasForeground = foreground
        foreground = false
        if (wasForeground) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
        NowPlayingNotification.cancel(this)
        runCatching { stopSelf() }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        foreground = false
        NowPlayingNotification.cancel(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}