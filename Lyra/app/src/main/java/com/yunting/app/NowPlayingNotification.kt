package com.yunting.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build

object NowPlayingNotification {
    const val CHANNEL_ID = "yunting_playback"
    const val NOTIFICATION_ID = 1001

    fun cancel(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.cancel(NOTIFICATION_ID)
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "正在播放",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Lyra 播放控制与歌词"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun flags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun contentIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java),
            flags(),
        )

    private fun serviceIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, PlaybackService::class.java).setAction(action)
        // Android 8.0+ 用 getForegroundService 拉起，后台点通知按钮不会被后台启动限制拦下
        return if (Build.VERSION.SDK_INT >= 26) {
            PendingIntent.getForegroundService(context, requestCode, intent, flags())
        } else {
            PendingIntent.getService(context, requestCode, intent, flags())
        }
    }

    fun build(context: Context): Notification {
        ensureChannel(context)
        val song = PlayerController.current
        val lyric = PlayerController.currentLyricLine
        val title = song?.name ?: "Lyra"
        val text = when {
            lyric.isNotBlank() -> lyric
            song != null -> song.artists
            else -> "准备播放"
        }
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_music)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText("Lyra · ${PlayerController.qualityText}")
            .setContentIntent(contentIntent(context))
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setShowWhen(false)
            .setColor(C.RED)
        PlayerController.artwork?.let { builder.setLargeIcon(it) }
        if (PlayerController.duration > 0) {
            builder.setProgress(
                1000,
                ((PlayerController.position * 1000L) / PlayerController.duration).toInt().coerceIn(0, 1000),
                false,
            )
        }
        val pause = PlayerController.isPlaying
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_previous),
                "上一首",
                serviceIntent(context, PlaybackService.ACTION_PREV, 11),
            ).build(),
        )
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(
                    context,
                    if (pause) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                ),
                if (pause) "暂停" else "播放",
                serviceIntent(context, PlaybackService.ACTION_PLAY_PAUSE, 12),
            ).build(),
        )
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_next),
                "下一首",
                serviceIntent(context, PlaybackService.ACTION_NEXT, 13),
            ).build(),
        )
        val token = PlayerController.sessionToken
        if (token != null) {
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(token)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        }
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }
}
