package com.yunting.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.net.Uri
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

data class LocalSource(val uri: android.net.Uri, val qualityKey: String, val name: String = "")

@androidx.annotation.OptIn(UnstableApi::class)
object PlayerController {
    interface Listener {
        fun onTrackChanged() {}
        fun onPlayStateChanged() {}
        fun onProgress() {}
        fun onMessage(message: String) {}
        fun onQueueChanged() {}
    }

    private lateinit var context: Context
    private val main = Handler(Looper.getMainLooper())
    private val fetchExecutor = Executors.newFixedThreadPool(2)
    private val prefetchExecutor = Executors.newSingleThreadExecutor()
    private val urlCache = HashMap<String, SongUrl>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private var exo: ExoPlayer? = null
    private var legacyPlayer: MediaPlayer? = null
    private var usingLegacy = false
    private var legacyTimeout: Runnable? = null
    private val localSources = HashMap<Long, LocalSource>()
    private var audioCache: SimpleCache? = null
    private var mediaSession: MediaSession? = null
    var sessionToken: MediaSession.Token? = null
        private set
    var artwork: Bitmap? = null
        private set
    private var lastMetadataArtwork: Bitmap? = null
    var currentLyricLine: String = ""
        private set
    private var lyricLines: List<LyricLine> = emptyList()
    private var lyricIndex = -1
    private val lyricsExecutor = Executors.newSingleThreadExecutor()
    private var lastSessionUpdate = 0L
    private var generation = 0
    private var pendingSeek = 0L
    private var lastRequestedQuality = ""
    private var lastAutoPlay = true
    private var mediaPrepared = false
    private var lastPersist = 0L
    private var restoredAutoPlay = false
    private var lastHistorySongId = 0L
    private var playbackStartedAt = 0L
    private var lastAutoNextAt = 0L
    var currentPlaylistId: Long = 0L
        private set

    private val queueList = ArrayList<Song>()
    val queue: List<Song>
        get() = queueList
    var index: Int = -1
        private set
    val current: Song?
        get() = queue.getOrNull(index)

    var isPlaying: Boolean = false
        private set
    var isPreparing: Boolean = false
        private set
    var position: Long = 0L
        private set
    var duration: Long = 0L
        private set
    var actualQuality: String = ""
        private set
    var trial: Boolean = false
        private set
    var lastError: String = ""
        private set
    var playMode: String = "list"
        private set
    var playbackSpeed: Float = 1f
        private set

    val qualityText: String
        get() = if (trial) "试听" else qualityLabel(actualQuality.ifBlank { Store.quality })

    @androidx.annotation.OptIn(UnstableApi::class)
    fun init(appContext: Context) {
        if (::context.isInitialized) return
        context = appContext.applicationContext
        playMode = Store.playMode
        playbackSpeed = Store.playbackSpeed
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android) YunTing/1.4.0")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val upstream = DefaultDataSource.Factory(context, httpFactory)
        val cache = runCatching {
            SimpleCache(
                java.io.File(context.cacheDir, "yunting_audio"),
                LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
            )
        }.getOrNull()
        audioCache = cache
        // Android 8.x 的 Media3 缓存数据源在部分高解析 FLAC 流上会失败；
        // 8.x 直接走网络（已下载文件仍优先本地），9+ 使用缓存。
        val dataFactory: DataSource.Factory = if (cache != null && Build.VERSION.SDK_INT >= 28) {
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else {
            upstream
        }
        exo = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataFactory))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(20_000, 80_000, 2_000, 5_000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build(),
            )
            .build().apply {
            setAudioAttributes(attrs, true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_NETWORK)
            addListener(playerListener)
        }
        exo?.setPlaybackSpeed(playbackSpeed)
        runCatching {
            val audioManager = context.getSystemService(android.media.AudioManager::class.java)
            val audioSession = audioManager.generateAudioSessionId()
            exo?.setAudioSessionId(audioSession)
            SoundEffects.init(context, audioSession)
        }
        val session = MediaSession(context, "YunTing").apply {
            setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS,
            )
            setCallback(mediaCallback, main)
            isActive = true
            setSessionActivity(
                PendingIntent.getActivity(
                    context,
                    20,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        mediaSession = session
        sessionToken = session.sessionToken
        restoreSession()
        main.postDelayed(ticker, 400)
    }

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    private fun notifyTrack() {
        updateMediaSession(metadata = true)
        for (l in listeners) runCatching { l.onTrackChanged() }
    }

    private fun notifyState() {
        updateMediaSession(metadata = false)
        for (l in listeners) runCatching { l.onPlayStateChanged() }
    }

    private fun notifyProgress() {
        for (l in listeners) runCatching { l.onProgress() }
    }

    private fun message(msg: String) {
        for (l in listeners) runCatching { l.onMessage(msg) }
    }


    /** 保存当前队列、歌曲下标和进度；进程被杀后下次打开继续。 */
    fun saveSession(queueChanged: Boolean = false) {
        if (!::context.isInitialized) return
        val song = current
        if (song == null || queueList.isEmpty()) {
            Store.clearSession()
            return
        }
        Store.sessionIndex = index
        Store.sessionPosition = position.coerceAtLeast(0L)
        Store.sessionDuration = duration.coerceAtLeast(0L)
        Store.sessionQuality = actualQuality.ifBlank { Store.quality }
        Store.sessionPlaying = isPlaying || isPreparing
        Store.sessionPlaylistId = currentPlaylistId
        if (currentPlaylistId > 0L) {
            Store.savePlaylistProgress(currentPlaylistId, song.id, index, position)
        }
        if (queueChanged || Store.sessionQueue.isBlank()) {
            val arr = JSONArray()
            queueList.forEach { item ->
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
            Store.sessionQueue = arr.toString()
        }
    }

    private fun restoreSession() {
        if (queueList.isNotEmpty()) return
        val raw = Store.sessionQueue
        if (raw.isBlank()) return
        val restored = ArrayList<Song>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id")
                if (id == 0L) continue
                restored.add(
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
        }
        if (restored.isEmpty()) {
            Store.clearSession()
            return
        }
        queueList.clear()
        queueList.addAll(restored)
        localSources.clear()
        for (item in queueList) {
            if (item.id < 0L) {
                Downloads.localTrackByRecord(context, -item.id)?.let {
                    localSources[item.id] = LocalSource(it.uri, it.qualityKey, item.name)
                }
            }
        }
        index = Store.sessionIndex.coerceIn(0, queueList.lastIndex)
        position = Store.sessionPosition.coerceIn(0L, Long.MAX_VALUE)
        duration = Store.sessionDuration
        actualQuality = Store.sessionQuality.ifBlank { Store.quality }
        trial = false
        isPreparing = false
        isPlaying = false
        mediaPrepared = false
        currentPlaylistId = Store.sessionPlaylistId
        restoredAutoPlay = Store.sessionPlaying
        lastError = ""
        currentLyricLine = ""
        notifyQueueChanged()
        notifyTrack()
        notifyState()
        notifyProgress()
    }

    private fun notifyQueueChanged() {
        for (l in listeners) runCatching { l.onQueueChanged() }
    }

    fun playQueue(
        songs: List<Song>,
        startIndex: Int,
        autoPlay: Boolean = true,
        localSourceMap: Map<Long, LocalSource> = emptyMap(),
        playlistId: Long = 0L,
        startPosition: Long = 0L,
    ) {
        if (songs.isEmpty()) return
        currentPlaylistId = playlistId
        localSources.clear()
        localSources.putAll(localSourceMap)
        queueList.clear()
        queueList.addAll(songs)
        index = startIndex.coerceIn(0, queueList.lastIndex)
        mediaPrepared = false
        notifyQueueChanged()
        saveSession(queueChanged = true)
        load(seek = startPosition.coerceAtLeast(0L), autoPlay = autoPlay)
    }

    fun addNext(song: Song) {
        if (queueList.isEmpty()) {
            addToQueue(song)
            return
        }
        if (index >= queueList.lastIndex) {
            queueList.add(0, song)
            index++
        } else {
            queueList.add(index + 1, song)
        }
        notifyQueueChanged()
        saveSession(queueChanged = true)
        message("已设为下一首：${song.name}")
    }

    fun addToQueue(song: Song) {
        val wasEmpty = queueList.isEmpty()
        queueList.add(song)
        if (wasEmpty) {
            index = queueList.lastIndex
            notifyQueueChanged()
            saveSession(queueChanged = true)
            load()
        } else {
            notifyQueueChanged()
            saveSession(queueChanged = true)
            message("已添加到播放队列：${song.name}")
        }
    }

    fun removeAt(position: Int) {
        if (position !in queueList.indices) return
        val wasCurrent = position == index
        val wasPlaying = isPlaying
        val wasPreparing = isPreparing
        queueList.removeAt(position)
        if (queueList.isEmpty()) {
            index = -1
            stopPlayback()
            return
        }
        if (position < index) index--
        if (wasCurrent) {
            if (index >= queueList.size) index = queueList.lastIndex
            if (index < 0) index = 0
            notifyQueueChanged()
            saveSession(queueChanged = true)
            load(seek = 0, autoPlay = wasPlaying || wasPreparing)
        } else {
            notifyQueueChanged()
            saveSession(queueChanged = true)
        }
    }

    fun clearQueue() {
        if (queueList.isEmpty()) return
        queueList.clear()
        index = -1
        stopPlayback()
    }

    fun consumeRestoredAutoPlay(): Boolean {
        val value = restoredAutoPlay
        restoredAutoPlay = false
        return value
    }

    fun resumeRestored() {
        if (current == null || mediaPrepared) return
        val resumeAt = if (duration > 1000L) {
            position.coerceIn(0L, duration - 1000L)
        } else {
            position.coerceAtLeast(0L)
        }
        load(seek = resumeAt, autoPlay = true)
    }

    private fun stopPlayback() {
        generation++
        releaseLegacy()
        hifiProxy?.stop()
        hifiProxy = null
        usingLegacy = false
        exo?.let {
            it.stop()
            it.clearMediaItems()
            it.playWhenReady = false
        }
        isPreparing = false
        isPlaying = false
        position = 0L
        duration = 0L
        actualQuality = ""
        trial = false
        mediaPrepared = false
        currentPlaylistId = 0L
        localSources.clear()
        Store.clearSession()
        lastError = ""
        artwork = null
        lastMetadataArtwork = null
        lyricLines = emptyList()
        lyricIndex = -1
        currentLyricLine = ""
        mediaSession?.let { session ->
            runCatching { session.setPlaybackState(buildPlaybackState()) }
            runCatching {
                session.setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, "Lyra")
                        .build(),
                )
            }
        }
        PlaybackService.stop()
        notifyTrack()
        notifyState()
        notifyQueueChanged()
    }

    fun toggle() {
        if (usingLegacy) {
            val mp = legacyPlayer ?: return
            if (!mediaPrepared || isPreparing) {
                load(seek = position, autoPlay = true)
                return
            }
            if (mp.isPlaying) mp.pause() else mp.start()
            isPlaying = mp.isPlaying
            notifyState()
            return
        }
        val p = exo ?: return
        if (!mediaPrepared) {
            val resumeAt = if (duration > 1000L) position.coerceIn(0L, duration - 1000L) else position.coerceAtLeast(0L)
            load(seek = resumeAt, autoPlay = true)
            return
        }
        if (isPreparing) {
            load(seek = position, autoPlay = true)
            return
        }
        if (p.isPlaying) {
            p.pause()
        } else {
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
            p.play()
        }
    }

    fun start() {
        if (usingLegacy) {
            if (!mediaPrepared || isPreparing) {
                load(seek = position, autoPlay = true)
                return
            }
            val mp = legacyPlayer ?: return
            mp.start()
            isPlaying = true
            notifyState()
            return
        }
        if (!mediaPrepared) {
            val resumeAt = if (duration > 1000L) position.coerceIn(0L, duration - 1000L) else position.coerceAtLeast(0L)
            load(seek = resumeAt, autoPlay = true)
            return
        }
        if (isPreparing) {
            load(seek = position, autoPlay = true)
            return
        }
        val p = exo ?: return
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        p.play()
    }

    fun pause() {
        if (usingLegacy) {
            legacyPlayer?.pause()
            isPlaying = false
            notifyState()
        } else {
            exo?.pause()
        }
    }

    fun next() {
        if (queue.isEmpty()) return
        if (queue.size == 1) {
            if (usingLegacy) {
                legacyPlayer?.seekTo(0)
                legacyPlayer?.start()
                isPlaying = true
                notifyState()
            } else {
                exo?.seekTo(0)
                exo?.play()
            }
            return
        }
        index = if (playMode == "shuffle") randomIndex() else (index + 1) % queue.size
        load()
    }

    fun previous() {
        if (queue.isEmpty()) return
        index = if (playMode == "shuffle") randomIndex() else if (index > 0) index - 1 else queue.lastIndex
        load()
    }

    fun refreshNotificationSetting() {
        if (!Store.notificationsEnabled) {
            PlaybackService.stop(context)
        } else if (current != null) {
            PlaybackService.start(context)
            PlaybackService.refresh()
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.5f, 2f)
        Store.playbackSpeed = playbackSpeed
        exo?.setPlaybackSpeed(playbackSpeed)
        message("播放速度：${playbackSpeed}x")
        notifyState()
    }

    fun cyclePlayMode(): String {
        playMode = when (playMode) {
            "list" -> "single"
            "single" -> "shuffle"
            else -> "list"
        }
        Store.playMode = playMode
        val label = when (playMode) {
            "single" -> "单曲循环"
            "shuffle" -> "随机播放"
            else -> "列表循环"
        }
        message("播放模式：$label")
        notifyState()
        return playMode
    }

    private fun randomIndex(): Int {
        if (queue.size <= 1) return index.coerceAtLeast(0)
        var next: Int
        do {
            next = kotlin.random.Random.nextInt(queue.size)
        } while (next == index)
        return next
    }

    fun playAt(position: Int) {
        if (position !in queue.indices) return
        index = position
        load()
    }

    fun seekTo(ms: Long) {
        val target = ms.coerceIn(0L, if (duration > 0) duration else ms)
        position = target
        if (usingLegacy) {
            if (mediaPrepared) legacyPlayer?.seekTo(target.toInt()) else pendingSeek = target
        } else if (mediaPrepared) {
            exo?.seekTo(target)
        } else {
            pendingSeek = target
        }
        notifyProgress()
        saveSession()
    }

    fun resetHifiFallback() {
        hifiProxyFallbackFor = 0L
    }

    fun reloadKernel() {
        val song = current ?: return
        val wasPlaying = isPlaying || isPreparing
        load(seek = position, autoPlay = wasPlaying)
    }

    fun setQuality(key: String) {
        if (Store.quality == key) return
        Store.quality = key
        if (current != null) {
            val pos = position
            val wasPlaying = isPlaying || isPreparing
            // 切换音质时强制去网络加载对应音质的音源，不要用本地下载的文件
            load(seek = pos, autoPlay = wasPlaying, preferLocal = false)
            message("正在切换为${qualityOf(key).label}…")
        }
    }

    private fun cacheKey(songId: Long, quality: String): String = "$songId:$quality"

    private fun qualityRank(quality: String): Int = when (quality) {
        "standard" -> 1
        "higher" -> 2
        "exhigh" -> 3
        "lossless" -> 4
        "hires", "sky", "jyeffect" -> 5
        "jymaster" -> 6
        else -> 0
    }

    /** 超清母带边下边播：完整缓存直接用本地，否则起本地流代理。 */
    private fun prepareHifiStream(songId: Long, info: SongUrl): String? {
        val dir = File(context.cacheDir, "hifi").apply { mkdirs() }
        val target = File(dir, "${songId}_${info.level}.flac")
        if (target.exists() && target.length() > 200_000L) {
            return Uri.fromFile(target).toString()
        }
        val part = File(dir, "${songId}_${info.level}.part")
        val done = File(dir, "${songId}_${info.level}.done")
        if (part.exists() && done.exists() && part.length() > 200_000L) {
            if (part.renameTo(target)) {
                runCatching { done.delete() }
                return Uri.fromFile(target).toString()
            }
        }
        hifiProxy?.stop()
        hifiProxy = null
        val proxy = HifiStreamProxy(context, songId, info)
        val url = proxy.start() ?: return null
        hifiProxy = proxy
        // 先缓冲约 1.5MB，避免高解析流刚播不久就追平下载进度
        proxy.awaitReady(1_500_000L, 6_000L)
        return url
    }

    private fun schedulePrefetch(quality: String) {
        if (playMode == "single" || queue.size <= 1) return
        val nextIndex = if (playMode == "shuffle") {
            randomIndex()
        } else if (index >= queueList.lastIndex) {
            0
        } else {
            index + 1
        }
        val next = queueList.getOrNull(nextIndex) ?: return
        val key = cacheKey(next.id, quality)
        synchronized(urlCache) {
            if (urlCache.containsKey(key)) return
        }
        prefetchExecutor.execute {
            val info = runCatching { NeteaseApi.songUrl(next.id, quality) }.getOrNull() ?: return@execute
            synchronized(urlCache) {
                if (urlCache.size > 8) urlCache.clear()
                urlCache[key] = info
            }
        }
    }

    private var kernelTriedMedia = false
    private var kernelTriedExo = false
    private var hifiProxy: HifiStreamProxy? = null
    private var hifiProxyFallbackFor = 0L
    private var legacyPfd: ParcelFileDescriptor? = null
    private var lastEarlyResumeAt = 0L

    private fun load(
        seek: Long = 0L,
        autoPlay: Boolean = true,
        qualityOverride: String? = null,
        preferLocal: Boolean = true,
        allowLegacy: Boolean = true,
        triedMedia: Boolean = false,
        triedExo: Boolean = false,
        forceMedia: Boolean = false,
    ) {
        val song = current ?: return
        releaseLegacy()
        hifiProxy?.stop()
        hifiProxy = null
        usingLegacy = false
        // 非错误回退时重置内核尝试标志；错误回退时保留已试过的标志
        if (!triedMedia && !triedExo) {
            kernelTriedMedia = false
            kernelTriedExo = false
        } else {
            kernelTriedMedia = triedMedia
            kernelTriedExo = triedExo
        }
        if (lastHistorySongId != song.id) {
            lastHistorySongId = song.id
            HistoryStore.record(song)
        }
        val desired = qualityOverride ?: Store.quality
        val requested = compatibleQuality(desired)
        if (requested != desired) {
            message("当前设备不支持${qualityOf(desired).label}，已切换为${qualityOf(requested).label}")
        }
        lastRequestedQuality = requested
        lastAutoPlay = autoPlay
        generation++
        val gen = generation
        pendingSeek = seek
        mediaPrepared = false
        restoredAutoPlay = false
        playbackStartedAt = 0L
        isPreparing = true
        isPlaying = false
        position = seek
        duration = song.duration
        trial = false
        actualQuality = ""
        lastError = ""
        artwork = null
        lastMetadataArtwork = null
        lyricLines = emptyList()
        lyricIndex = -1
        currentLyricLine = ""
        exo?.let {
            it.stop()
            it.clearMediaItems()
        }
        loadArtwork(song)
        loadLyrics(song.id)
        PlaybackService.start(context)
        notifyTrack()
        notifyState()
        saveSession()

        fetchExecutor.execute {
            val fallbackLocal = if (preferLocal) Downloads.localTrack(context, song) else null
            try {
                if (preferLocal) {
                    val localSource = localSources[song.id]
                    if (localSource != null &&
                        (localSource.name.isBlank() || localSource.name == song.name)
                    ) {
                        main.post {
                            if (gen != generation) return@post
                            beginLocalPlayback(
                                LocalTrack(localSource.uri, localSource.qualityKey),
                                seek,
                                autoPlay,
                            )
                        }
                        return@execute
                    }
                }
                // 歌单点歌默认走网络/当前音质，不自动拿本地下载顶替；只有网络失败才回退本地
                val cachedUrl = synchronized(urlCache) {
                    urlCache.remove(cacheKey(song.id, requested))
                }
                val info = cachedUrl ?: NeteaseApi.songUrl(song.id, requested)
                if (info.level == "jymaster" && (!Store.hifiDirect || hifiProxyFallbackFor == song.id)) {
                    val streamUrl = prepareHifiStream(song.id, info)
                    val playInfo = if (streamUrl != null) info.copy(url = streamUrl) else info
                    main.post {
                        if (gen != generation) return@post
                        beginPlayback(playInfo, seek, autoPlay, allowLegacy, forceMedia)
                    }
                    return@execute
                }
                main.post {
                    if (gen != generation) return@post
                    beginPlayback(info, seek, autoPlay, allowLegacy, forceMedia)
                }
            } catch (e: Exception) {
                main.post {
                    if (gen != generation) return@post
                    if (fallbackLocal != null) {
                        beginLocalPlayback(fallbackLocal, seek, autoPlay)
                        return@post
                    }
                    val fallback = fallbackQuality(requested)
                    if (fallback != null) {
                        message("该音质暂不可用，自动切换为${qualityOf(fallback).label}")
                        load(seek, autoPlay, fallback, preferLocal = false)
                    } else {
                        isPreparing = false
                        isPlaying = false
                        lastError = e.message ?: "无法获取音源"
                        notifyState()
                        message(lastError)
                    }
                }
            }
        }
    }

    /** 内核双向回退：任一内核失败后尝试另一个，两个都试过才报错。 */
    private fun tryOtherKernel(seek: Long, autoPlay: Boolean) {
        val quality = lastRequestedQuality.ifBlank { Store.quality }
        if (!kernelTriedExo) {
            lastError = "系统播放失败，正在尝试 ExoPlayer"
            message(lastError)
            load(seek = seek, autoPlay = autoPlay, qualityOverride = quality,
                preferLocal = false, triedMedia = true, triedExo = false)
            return
        }
        if (!kernelTriedMedia) {
            lastError = "ExoPlayer 播放失败，正在尝试系统 MediaPlayer"
            message(lastError)
            load(seek = seek, autoPlay = autoPlay, qualityOverride = quality,
                preferLocal = false, triedMedia = false, triedExo = true, forceMedia = true)
            return
        }
        // 两个内核都试过了
        isPreparing = false
        isPlaying = false
        lastError = "${qualityOf(quality).label} 无法播放，请尝试切换音质或内核"
        notifyState()
        message(lastError)
    }

    private fun loadArtwork(song: Song) {
        ImageLoader.load(song.cover) { bmp ->
            if (bmp != null && current?.id == song.id) {
                artwork = scaleArt(bmp)
                updateMediaSession(metadata = true)
            }
        }
    }

    private fun scaleArt(src: Bitmap): Bitmap {
        val max = 400
        if (src.width <= max && src.height <= max) return src
        val scale = max.toFloat() / maxOf(src.width, src.height)
        return Bitmap.createScaledBitmap(
            src,
            (src.width * scale).toInt().coerceAtLeast(1),
            (src.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun loadLyrics(songId: Long) {
        lyricsExecutor.execute {
            val lyrics = runCatching { NeteaseApi.lyrics(songId) }.getOrNull() ?: return@execute
            main.post {
                if (current?.id != songId) return@post
                lyricLines = lyrics.lines
                lyricIndex = -1
                currentLyricLine = lyricAt(position)
                updateMediaSession(metadata = true)
            }
        }
    }

    private fun lyricAt(ms: Long): String {
        if (lyricLines.isEmpty()) return ""
        var lo = 0
        var hi = lyricLines.lastIndex
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lyricLines[mid].time <= ms) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx == lyricIndex) return currentLyricLine
        lyricIndex = idx
        return if (idx >= 0) lyricLines[idx].text else ""
    }

    private fun updateMediaSession(metadata: Boolean) {
        val session = mediaSession ?: return
        try {
            session.setPlaybackState(buildPlaybackState())
            if (metadata) {
                val song = current
                if (song != null) {
                    val showLyric = Store.btLyrics && currentLyricLine.isNotBlank()
                    val builder = MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, song.name)
                        .putString(
                            MediaMetadata.METADATA_KEY_ARTIST,
                            if (showLyric) currentLyricLine else song.artists,
                        )
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, song.album)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, song.name)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, currentLyricLine)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, song.artists)
                        .putLong(
                            MediaMetadata.METADATA_KEY_DURATION,
                            if (duration > 0) duration else song.duration,
                        )
                    if (artwork != null && artwork !== lastMetadataArtwork) {
                        builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                        lastMetadataArtwork = artwork
                    }
                    session.setMetadata(builder.build())
                    session.setExtras(
                        Bundle().apply {
                            putString("android.media.metadata.LYRICS", currentLyricLine)
                            putString("lyrics", currentLyricLine)
                        },
                    )
                }
            }
            PlaybackService.refresh()
        } catch (_: Exception) {
        }
    }

    private fun buildPlaybackState(): PlaybackState {
        val state = when {
            isPreparing -> PlaybackState.STATE_BUFFERING
            isPlaying -> PlaybackState.STATE_PLAYING
            current != null -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_NONE
        }
        return PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_SEEK_TO,
            )
            .setState(state, position, if (isPlaying) 1f else 0f)
            .setBufferedPosition(position)
            .build()
    }

    fun refreshMediaMetadata() {
        updateMediaSession(metadata = true)
    }

    private fun releaseLegacy() {
        legacyTimeout?.let { main.removeCallbacks(it) }
        legacyTimeout = null
        val mp = legacyPlayer
        legacyPlayer = null
        runCatching { legacyPfd?.close() }
        legacyPfd = null
        if (mp != null) {
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
    }

    private fun beginLegacyPlayback(info: SongUrl, seek: Long, autoPlay: Boolean) {
        releaseLegacy()
        kernelTriedMedia = true
        val gen = generation
        usingLegacy = true
        mediaPrepared = false
        actualQuality = info.level
        trial = info.trial
        pendingSeek = seek
        position = seek
        duration = 0L
        isPreparing = true
        isPlaying = false
        val mp = MediaPlayer()
        legacyPlayer = mp
        try {
            mp.setWakeMode(context, android.os.PowerManager.PARTIAL_WAKE_LOCK)
            mp.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            val headers = HashMap<String, String>()
            headers["User-Agent"] = "Mozilla/5.0 (Linux; Android) YunTing/2.2"
            headers["Referer"] = "https://music.163.com/"
            if (info.level == "vivid") {
                headers["Cookie"] = buildString {
                    val raw = Store.cookieHeader()
                    if (raw.isNotBlank()) append(raw).append("; ")
                    append("os=android; appver=9.5.61")
                }
            }
            val uri = Uri.parse(info.url)
            if (uri.scheme == "content") {
                val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
                if (pfd != null) {
                    legacyPfd = pfd
                    mp.setDataSource(pfd.fileDescriptor)
                } else {
                    mp.setDataSource(context, uri, headers)
                }
            } else {
                mp.setDataSource(context, uri, headers)
            }
            mp.setOnPreparedListener {
                if (gen != generation) {
                    releaseLegacy()
                    return@setOnPreparedListener
                }
                legacyTimeout?.let { main.removeCallbacks(it) }
                legacyTimeout = null
                isPreparing = false
                mediaPrepared = true
                duration = mp.duration.coerceAtLeast(0).toLong()
                val startAt = if (pendingSeek > 0L) pendingSeek else seek
                pendingSeek = 0L
                if (startAt > 0L) mp.seekTo(startAt.toInt())
                if (autoPlay) mp.start()
                isPlaying = mp.isPlaying
                playbackStartedAt = System.currentTimeMillis()
                notifyState()
                notifyProgress()
                saveSession()
            }
            mp.setOnCompletionListener {
                if (gen == generation) onLegacyCompletion(mp)
            }
            mp.setOnErrorListener { _, what, extra ->
                if (gen == generation) onLegacyError(what, extra)
                true
            }
            mp.prepareAsync()
            val timeout = Runnable {
                if (gen == generation && usingLegacy && !mediaPrepared) {
                    onLegacyError(-3, 0)
                }
            }
            legacyTimeout = timeout
            main.postDelayed(timeout, 10_000L)
            if (info.trial) message("当前为试听片段")
        } catch (e: Exception) {
            onLegacyError(-1, 0)
        }
    }

    private fun onLegacyCompletion(mp: MediaPlayer) {
        if (!usingLegacy) return
        val played = mp.currentPosition.toLong()
        val dur = mp.duration.toLong()
        if (played < 1500L && dur > 3000L) {
            onLegacyError(-2, 0)
            return
        }
        // 边下边播时可能只下到一半就被 MediaPlayer 当成播完：等待后续数据后原地续播
        val expected = maxOf(dur, current?.duration ?: 0L)
        val proxy = hifiProxy
        if (proxy != null && expected > 10_000L && played < expected - 5_000L) {
            val gen = generation
            isPreparing = true
            isPlaying = false
            notifyState()
            fetchExecutor.execute {
                val ready = proxy.awaitReady(played + 1_500_000L, 20_000L)
                main.post {
                    if (gen != generation || !usingLegacy || legacyPlayer !== mp) return@post
                    if (ready) {
                        runCatching {
                            mp.seekTo(played.coerceAtLeast(0L).toInt())
                            mp.start()
                            isPreparing = false
                            isPlaying = true
                            playbackStartedAt = System.currentTimeMillis()
                            notifyState()
                            notifyProgress()
                        }
                    } else {
                        onLegacyError(-4, 0)
                    }
                }
            }
            return
        }
        isPlaying = false
        when {
            playMode == "single" -> {
                mp.seekTo(0)
                mp.start()
                isPlaying = true
                playbackStartedAt = System.currentTimeMillis()
                notifyState()
            }
            queue.size <= 1 -> {
                if (playMode == "shuffle") {
                    position = duration
                    notifyState()
                    notifyProgress()
                } else {
                    mp.seekTo(0)
                    mp.start()
                    isPlaying = true
                    playbackStartedAt = System.currentTimeMillis()
                    notifyState()
                }
            }
            else -> next()
        }
    }

    private fun onLegacyError(what: Int, extra: Int) {
        releaseLegacy()
        usingLegacy = false
        mediaPrepared = false
        isPreparing = false
        isPlaying = false
        val quality = lastRequestedQuality.ifBlank { Store.quality }
        val songId = current?.id ?: 0L
        if (quality == "jymaster" && Store.hifiDirect && hifiProxyFallbackFor != songId) {
            hifiProxyFallbackFor = songId
            lastError = "官方直链播放失败，自动切换兼容代理"
            message(lastError)
            load(
                seek = position,
                autoPlay = lastAutoPlay,
                qualityOverride = quality,
                preferLocal = false,
                allowLegacy = true,
            )
            return
        }
        lastError = "${qualityOf(quality).label}系统播放失败，正在尝试 ExoPlayer"
        message(lastError)
        load(
            seek = position,
            autoPlay = lastAutoPlay,
            qualityOverride = quality,
            preferLocal = false,
            allowLegacy = false,
            triedMedia = true,
            triedExo = false,
        )
    }

    private fun beginLocalPlayback(local: LocalTrack, seek: Long, autoPlay: Boolean) {
        val localInfo = SongUrl(
            url = local.uri.toString(),
            type = "",
            br = 0L,
            size = 0L,
            level = local.qualityKey,
            trial = false,
        )
        val localHiFi = local.qualityKey in setOf("jymaster", "hires")
        if (Store.decoder == "media" || localHiFi) {
            beginLegacyPlayback(localInfo, seek, autoPlay)
            return
        }
        val p = exo ?: return
        actualQuality = local.qualityKey
        trial = false
        pendingSeek = seek
        try {
            mediaPrepared = true
            p.setMediaItem(MediaItem.fromUri(local.uri))
            p.playWhenReady = autoPlay
            p.prepare()
        } catch (e: Exception) {
            isPreparing = false
            isPlaying = false
            lastError = "本地文件播放失败"
            notifyState()
            message(lastError)
            load(seek, autoPlay, preferLocal = false)
        }
    }

    private fun beginPlayback(info: SongUrl, seek: Long, autoPlay: Boolean, allowLegacy: Boolean,
                              forceMedia: Boolean = false) {
        val hiFi = info.level in setOf("jymaster", "hires", "lossless", "sky", "jyeffect", "vivid")
        if ((allowLegacy && Store.decoder == "media") || (allowLegacy && hiFi) || forceMedia) {
            kernelTriedMedia = true
            beginLegacyPlayback(info, seek, autoPlay)
            return
        }
        kernelTriedExo = true
        val p = exo ?: return
        actualQuality = info.level
        trial = info.trial
        pendingSeek = seek
        try {
            mediaPrepared = true
            p.setMediaItem(MediaItem.fromUri(info.url))
            p.playWhenReady = autoPlay
            p.prepare()
            if (info.trial) message("当前为试听片段")
        } catch (e: Exception) {
            isPreparing = false
            isPlaying = false
            // ExoPlayer 直接构造失败，尝试另一个内核
            tryOtherKernel(seek, autoPlay)
        }
    }

    private fun compatibleQuality(requested: String): String = requested

    private fun fallbackQuality(requested: String): String? = when (requested) {
        "jymaster" -> "hires"
        "hires" -> "lossless"
        "sky", "jyeffect", "vivid" -> "lossless"
        "lossless" -> "exhigh"
        "exhigh" -> "higher"
        "higher" -> "standard"
        else -> null
    }

    private val mediaCallback = object : MediaSession.Callback() {
        override fun onPlay() {
            main.post { start() }
        }

        override fun onPause() {
            main.post { pause() }
        }

        override fun onSkipToNext() {
            main.post { next() }
        }

        override fun onSkipToPrevious() {
            main.post { previous() }
        }

        override fun onSeekTo(pos: Long) {
            main.post { seekTo(pos) }
        }

        override fun onStop() {
            main.post { pause() }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (usingLegacy) return
            val p = exo ?: return
            when (playbackState) {
                Player.STATE_READY -> {
                    mediaPrepared = true
                    isPreparing = false
                    if (playbackStartedAt == 0L) playbackStartedAt = System.currentTimeMillis()
                    if (p.duration > 0) duration = p.duration
                    if (pendingSeek > 0) {
                        p.seekTo(pendingSeek)
                        pendingSeek = 0
                    }
                    isPlaying = p.isPlaying
                    notifyState()
                    notifyProgress()
                }
                Player.STATE_ENDED -> {
                    isPlaying = false
                    val now = System.currentTimeMillis()
                    val sinceStart = if (playbackStartedAt > 0L) now - playbackStartedAt else Long.MAX_VALUE
                    val played = maxOf(position, p.currentPosition)
                    // 音源无效/解码失败时会瞬间 ENDED；不要连续自动下一首。
                    if (sinceStart < 2500L || (duration > 3000L && played < 1500L)) {
                        val spatial = lastRequestedQuality in setOf("sky", "jyeffect", "vivid")
                        val fallback = if (spatial) "lossless" else null
                        if (fallback != null) {
                            message("${qualityOf(lastRequestedQuality).label}无法播放，已切换为无损 SQ")
                            load(seek = 0, autoPlay = true, qualityOverride = fallback, preferLocal = false)
                            return
                        }
                        isPreparing = false
                        notifyState()
                        message("音源异常或无法解码，已停止自动切歌")
                        return
                    }
                    val expected = maxOf(duration, current?.duration ?: 0L)
                    if (expected > 10_000L && played < expected - 5_000L) {
                        if (now - lastEarlyResumeAt < 4_000L) {
                            isPreparing = false
                            notifyState()
                            message("缓冲不足，请稍后再试")
                            return
                        }
                        lastEarlyResumeAt = now
                        isPreparing = true
                        notifyState()
                        p.seekTo(played)
                        p.play()
                        return
                    }
                    if (now - lastAutoNextAt < 1500L) return
                    lastAutoNextAt = now
                    when {
                        playMode == "single" -> {
                            p.seekTo(0)
                            p.play()
                        }
                        queue.size <= 1 -> {
                            if (playMode == "shuffle") {
                                position = duration
                                notifyState()
                                notifyProgress()
                            } else {
                                p.seekTo(0)
                                p.play()
                            }
                        }
                        else -> next()
                    }
                }
                Player.STATE_BUFFERING -> {
                    if (!p.isPlaying) isPreparing = true
                }
                else -> Unit
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            if (usingLegacy) return
            if (playing) {
                mediaPrepared = true
                if (playbackStartedAt == 0L) playbackStartedAt = System.currentTimeMillis()
            }
            isPlaying = playing
            if (playing) isPreparing = false
            notifyState()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (usingLegacy) return
            mediaPrepared = false
            isPreparing = false
            isPlaying = false
            val requested = lastRequestedQuality
            val songId = current?.id ?: 0L
            if (requested == "jymaster" && Store.hifiDirect && hifiProxyFallbackFor != songId) {
                hifiProxyFallbackFor = songId
                lastError = "官方直链播放失败，自动切换兼容代理"
                message(lastError)
                load(
                    seek = position,
                    autoPlay = lastAutoPlay,
                    qualityOverride = requested,
                    preferLocal = false,
                    allowLegacy = true,
                )
                return
            }
            val hiFi = requested in setOf("jymaster", "hires", "lossless", "sky", "jyeffect", "vivid")
            // 高保真音质在 ExoPlayer 上解码较差，优先尝试系统 MediaPlayer，而不是降级音质
            if (hiFi && !kernelTriedMedia) {
                lastError = "${qualityOf(requested).label} ExoPlayer 播放失败，正在尝试系统 MediaPlayer"
                message(lastError)
                load(seek = position, autoPlay = lastAutoPlay, qualityOverride = requested, preferLocal = false,
                    triedMedia = false, triedExo = true, forceMedia = true)
                return
            }
            val fallback = fallbackQuality(requested)
            if (fallback != null) {
                lastError = "该音质播放失败，自动切换为${qualityOf(fallback).label}"
                message(lastError)
                load(seek = position, autoPlay = lastAutoPlay, qualityOverride = fallback, preferLocal = false,
                    triedMedia = false, triedExo = true)
            } else {
                tryOtherKernel(position, lastAutoPlay)
            }
        }
    }

    private fun tickCommon() {
        val line = lyricAt(position)
        if (line != currentLyricLine) {
            currentLyricLine = line
            updateMediaSession(metadata = true)
        }
        val now = System.currentTimeMillis()
        if (now - lastSessionUpdate > 1000L) {
            lastSessionUpdate = now
            mediaSession?.setPlaybackState(buildPlaybackState())
        }
        if (mediaPrepared && now - lastPersist > 2000L) {
            lastPersist = now
            saveSession()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (usingLegacy) {
                val mp = legacyPlayer
                if (mp != null) {
                    runCatching {
                        if (mediaPrepared) {
                            position = mp.currentPosition.toLong()
                            if (mp.duration > 0) duration = mp.duration.toLong()
                            isPlaying = mp.isPlaying
                        }
                        tickCommon()
                    }
                    notifyProgress()
                }
            } else {
                val p = exo
                if (p != null) {
                    runCatching {
                        if (mediaPrepared) {
                            position = p.currentPosition
                            if (p.duration > 0) duration = p.duration
                        }
                        tickCommon()
                    }
                    notifyProgress()
                }
            }
            main.postDelayed(this, 450)
        }
    }
}
