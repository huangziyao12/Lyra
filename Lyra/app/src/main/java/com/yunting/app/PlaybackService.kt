package com.yunting.app

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder

class PlaybackService : Service() {
    companion object {
        const val ACTION_SHOW = "com.yunting.app.PLAYBACK_SHOW"
        const val ACTION_PLAY_PAUSE = "com.yunting.app.PLAYBACK_PLAY_PAUSE"
        const val ACTION_PREV = "com.yunting.app.PLAYBACK_PREV"
        const val ACTION_NEXT = "com.yunting.app.PLAYBACK_NEXT"

        @Volatile
        private var instance: PlaybackService? = null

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
            instance?.stopSelf()
        }

        fun stop(context: Context) {
            instance?.stopSelf()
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
        if (!Store.notificationsEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> PlayerController.toggle()
            ACTION_PREV -> PlayerController.previous()
            ACTION_NEXT -> PlayerController.next()
        }
        if (PlayerController.current == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NowPlayingNotification.NOTIFICATION_ID, NowPlayingNotification.build(this))
            foreground = true
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    private fun refreshNotification() {
        if (!foreground) return
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NowPlayingNotification.NOTIFICATION_ID, NowPlayingNotification.build(this))
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        foreground = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        NowPlayingNotification.cancel(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
