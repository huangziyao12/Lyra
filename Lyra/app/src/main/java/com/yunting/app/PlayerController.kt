package com.yunting.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

data class LocalSource(val uri: Uri, val qualityKey: String, val name: String = "")

/**
 * 统一的播放控制器（2.6.9 重构）：
 *
 * - 只保留 ExoPlayer 一个播放引擎，去掉 MediaPlayer 双内核来回回退；
 * - 播放流程固定为一条链：取音源（本地/网络，失败重试 1 次）→ 装载 → READY / 出错重试 → 降音质；
 * - 每次 load() 递增 generation，所有异步回调（取 URL、超时、播放器事件）都先核对 generation；
 * - toggle()/start() 在加载中只改变播放意图，不再重复触发 load()；
 * - 加载超过 20 秒自动按“刷新音源重试 → 降音质”处理，不再无限卡在缓冲；
 * - 音频会话/音效只在 Android 10+ 启用（Android 8.x 上自定义 session + Equalizer 会导致偶发无声/起播失败）。
 */
@androidx.annotation.OptIn(UnstableApi::class)
object PlayerController {
    interface Listener {
        fun onTrackChanged() {}
        fun onPlayStateChanged() {}
        fun onProgress() {}
        fun onMessage(message: String) {}
        fun onQueueChanged() {}
    }

    private enum class Phase { IDLE, LOADING, READY, ERROR }

    private const val PREPARE_TIMEOUT_MS = 20_000L
    private const val TICK_MS = 450L
    private const val EFFECTS_MIN_SDK = 29

    private lateinit var context: Context
    private val main = Handler(Looper.getMainLooper())
    private val fetchExecutor = Executors.newFixedThreadPool(2)
    private val prefetchExecutor = Executors.newSingleThreadExecutor()
    private val lyricsExecutor = Executors.newSingleThreadExecutor()
    private val urlCache = HashMap<String, SongUrl>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val localSources = ConcurrentHashMap<Long, LocalSource>()

    private val queueList = ArrayList<Song>()
    val queue: List<Song>
        get() = queueList
    var index: Int = -1
        private set
    val current: Song?
        get() = queue.getOrNull(index)

    private var exo: ExoPlayer? = null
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

    /** 播放状态机，只在主线程读写。 */
    private var phase = Phase.IDLE
    /** 每次 load() 递增；所有异步回调先核对，避免旧请求覆盖新歌。 */
    @Volatile
    private var generation = 0
    /** 用户意图：想播放（true）还是暂停（false）。 */
    private var wantPlay = false
    private var lastAutoPlay = true
    private var lastRequestedQuality = ""
    /** 本轮 load 是否已经做过一次“刷新音源重试”。 */
    private var retriedCurrentLoad = false
    private var prepareTimeout: Runnable? = null
    private var hifiProxy: HifiStreamProxy? = null
    private var hifiProxyFallbackFor = 0L
    private var lastHistorySongId = 0L
    private var playbackStartedAt = 0L
    private var lastAutoNextAt = 0L
    private var lastSessionUpdate = 0L
    private var lastPersist = 0L
    private var restoredAutoPlay = false
    /** 睡眠定时：绝对到期时间（0 表示未设置）；sleepAtTrackEnd 为“播完当前歌曲暂停”。 */
    private var sleepDeadlineMs = 0L
    private var sleepAtTrackEnd = false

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
    var currentPlaylistId: Long = 0L
        private set

    val qualityText: String
        get() = if (trial) "试听" else qualityLabel(actualQuality.ifBlank { Store.quality })

    /* ------------------------------ 初始化 ------------------------------ */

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
            .setUserAgent("Mozilla/5.0 (Linux; Android) YunTing/2.6.9")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(20_000)
        val upstream = DefaultDataSource.Factory(context, httpFactory)

        val cache = runCatching {
            SimpleCache(
                File(context.cacheDir, "yunting_audio"),
                LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
            )
        }.getOrNull()
        audioCache = cache
        // Android 8.x 的 Media3 缓存数据源在部分高解析 FLAC 流上会失败；8.x 直接走网络（已下载文件仍优先本地），9+ 使用缓存。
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
                    .setBufferDurationsMs(20_000, 60_000, 2_000, 4_000)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build(),
            )
            .build().apply {
                setAudioAttributes(attrs, true)      // 自动处理音频焦点：来电/其他应用播放时暂停并恢复
                setHandleAudioBecomingNoisy(true)    // 拔耳机自动暂停
                setWakeMode(C.WAKE_MODE_NETWORK)
                setPlaybackSpeed(playbackSpeed)
                addListener(playerListener)
            }

        // 音效挂在自定义音频会话上；Android 8.x 上强制指定 session + Equalizer 会导致 AudioTrack 起播失败/无声，
        // 因此只在 Android 10+ 启用，8.x 使用 ExoPlayer 默认音频会话。
        if (Build.VERSION.SDK_INT >= EFFECTS_MIN_SDK) {
            runCatching {
                val audioManager = context.getSystemService(android.media.AudioManager::class.java)
                val audioSession = audioManager.generateAudioSessionId()
                exo?.setAudioSessionId(audioSession)
                SoundEffects.init(context, audioSession)
            }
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
        main.postDelayed(ticker, TICK_MS)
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

    private fun notifyQueueChanged() {
        for (l in listeners) runCatching { l.onQueueChanged() }
    }

    private fun message(msg: String) {
        for (l in listeners) runCatching { l.onMessage(msg) }
    }

    /* ------------------------------ 会话保存 / 恢复 ------------------------------ */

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
        phase = Phase.IDLE
        wantPlay = false
        isPreparing = false
        isPlaying = false
        currentPlaylistId = Store.sessionPlaylistId
        restoredAutoPlay = Store.sessionPlaying
        lastError = ""
        currentLyricLine = ""
        notifyQueueChanged()
        notifyTrack()
        notifyState()
        notifyProgress()
    }

    /* ------------------------------ 队列操作 ------------------------------ */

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
        val shouldPlay = wantPlay || isPlaying || isPreparing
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
            load(seek = 0, autoPlay = shouldPlay)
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
        if (current == null) return
        if (phase == Phase.LOADING || phase == Phase.READY) return
        load(seek = resumePosition(), autoPlay = true)
    }

    private fun stopPlayback() {
        generation++
        cancelPrepareTimeout()
        hifiProxy?.stop()
        hifiProxy = null
        exo?.let {
            runCatching { it.stop() }
            it.clearMediaItems()
            it.playWhenReady = false
        }
        phase = Phase.IDLE
        wantPlay = false
        isPreparing = false
        isPlaying = false
        position = 0L
        duration = 0L
        actualQuality = ""
        trial = false
        currentPlaylistId = 0L
        sleepDeadlineMs = 0L
        sleepAtTrackEnd = false
        localSources.clear()
        Store.clearSession()
        lastError = ""
        artwork = null
        lastMetadataArtwork = null
        lyricLines = emptyList()
        lyricIndex = -1
        currentLyricLine = ""
        updateMediaSession(metadata = true)
        PlaybackService.stop()
        notifyTrack()
        notifyState()
        notifyQueueChanged()
    }

    /* ------------------------------ 播放控制 ------------------------------ */

    private fun resumePosition(): Long {
        return if (duration > 1000L) {
            position.coerceIn(0L, duration - 1000L)
        } else {
            position.coerceAtLeast(0L)
        }
    }

    fun toggle() {
        if (current == null) return
        if (isPlaying || (phase == Phase.LOADING && wantPlay)) pause() else start()
    }

    fun start() {
        val song = current ?: return
        wantPlay = true
        when (phase) {
            Phase.IDLE, Phase.ERROR -> load(seek = resumePosition(), autoPlay = true)
            Phase.LOADING -> {
                exo?.playWhenReady = true
                notifyState()
            }
            Phase.READY -> {
                val p = exo ?: return
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                p.playWhenReady = true
                p.play()
                notifyState()
            }
        }
        if (song.id == lastHistorySongId && Store.notificationsEnabled) PlaybackService.start(context)
    }

    fun pause() {
        wantPlay = false
        exo?.playWhenReady = false
        isPlaying = false
        isPreparing = false
        notifyState()
        saveSession()
    }

    /** 睡眠定时：minutes > 0 为倒计时暂停；atTrackEnd 为播完当前歌曲暂停；传 null/false 关闭。 */
    fun setSleepTimer(minutes: Int?, atTrackEnd: Boolean = false) {
        if (atTrackEnd) {
            sleepAtTrackEnd = true
            sleepDeadlineMs = 0L
            message("睡眠定时：当前歌曲播完后暂停")
            notifyState()
            return
        }
        val m = minutes ?: 0
        if (m <= 0) {
            sleepDeadlineMs = 0L
            sleepAtTrackEnd = false
            message("睡眠定时已关闭")
            notifyState()
            return
        }
        sleepAtTrackEnd = false
        sleepDeadlineMs = System.currentTimeMillis() + m * 60_000L
        message("睡眠定时：${m} 分钟后暂停播放")
        notifyState()
    }

    fun sleepTimerEnabled(): Boolean = sleepAtTrackEnd || sleepDeadlineMs > 0L

    fun sleepTimerLabel(): String {
        if (sleepAtTrackEnd) return "播完当前歌曲"
        if (sleepDeadlineMs > 0L) {
            val left = sleepDeadlineMs - System.currentTimeMillis()
            if (left <= 0L) return "即将暂停"
            val mins = ((left + 59_999L) / 60_000L).coerceAtLeast(1L)
            return "剩余 $mins 分钟"
        }
        return "关闭"
    }

    fun next() {
        if (queue.isEmpty()) return
        if (queue.size == 1) {
            restartCurrent()
            return
        }
        index = if (playMode == "shuffle") randomIndex() else (index + 1) % queue.size
        load(autoPlay = true)
    }

    fun previous() {
        if (queue.isEmpty()) return
        if (queue.size == 1) {
            if (position > 3000L) seekTo(0L)
            restartCurrent()
            return
        }
        index = if (playMode == "shuffle") randomIndex() else if (index > 0) index - 1 else queue.lastIndex
        load(autoPlay = true)
    }

    private fun restartCurrent() {
        val p = exo
        wantPlay = true
        if (p != null && phase == Phase.READY) {
            playbackStartedAt = 0L
            p.seekTo(0)
            p.playWhenReady = true
            p.play()
            notifyState()
        } else {
            load(seek = 0, autoPlay = true)
        }
    }

    fun playAt(position: Int) {
        if (position !in queue.indices) return
        index = position
        load(autoPlay = true)
    }

    fun seekTo(ms: Long) {
        val target = ms.coerceIn(0L, if (duration > 0) duration else ms)
        position = target
        if (phase == Phase.LOADING || phase == Phase.READY) {
            runCatching { exo?.seekTo(target) }
        }
        notifyProgress()
        saveSession()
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

    fun resetHifiFallback() {
        hifiProxyFallbackFor = 0L
    }

    /** 设置变更后按当前进度重新加载当前歌曲。 */
    fun reloadKernel() {
        if (current == null) return
        val livePos = runCatching { exo?.currentPosition ?: 0L }.getOrDefault(0L)
        val shouldPlay = wantPlay
        load(seek = maxOf(position, livePos), autoPlay = shouldPlay)
    }

    fun setQuality(key: String) {
        val normalized = if (key == "vivid") "exhigh" else key
        val same = Store.quality == normalized
        if (same && (actualQuality == normalized || phase == Phase.LOADING)) return
        Store.quality = normalized
        // 允许超清母带重新尝试直链/代理，避免上一次降档结果锁死新音质
        resetHifiFallback()
        if (current != null) {
            val livePos = runCatching { exo?.currentPosition ?: 0L }.getOrDefault(0L)
            val pos = maxOf(position, livePos).coerceAtLeast(0L)
            // 保留用户的播放/暂停意图：暂停状态下切音质，加载完仍保持暂停
            val shouldPlay = wantPlay
            // 切换音质时强制去网络加载对应音质的音源，不要用本地下载的文件
            load(seek = pos, autoPlay = shouldPlay, qualityOverride = normalized, preferLocal = false)
            message("正在切换为${qualityOf(normalized).label}…")
        }
    }

    fun refreshNotificationSetting() {
        if (!Store.notificationsEnabled) {
            PlaybackService.stop(context)
        } else if (current != null) {
            PlaybackService.start(context)
            PlaybackService.refresh()
        }
    }

    /* ------------------------------ 音源解析 ------------------------------ */

    private fun cacheKey(songId: Long, quality: String): String = "$songId:$quality"

    /** 超清母带边下边播：完整缓存直接用本地，否则起本地流代理（ExoPlayer 可直接通过 HTTP Range 播放）。 */
    private fun prepareHifiStream(songId: Long, info: SongUrl): String? {
        val dir = File(context.cacheDir, "hifi").apply { mkdirs() }
        val keepPrefix = "${songId}_${info.level}"
        pruneHifiCache(dir, keepPrefix)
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

    /** 母带完整缓存上限 768MB，超出时按最近使用时间淘汰旧文件，避免长期占用手机空间。 */
    private fun pruneHifiCache(dir: File, keepPrefix: String) {
        val maxBytes = 768L * 1024L * 1024L
        val files = runCatching {
            dir.listFiles()?.filter { it.isFile && !it.name.startsWith(keepPrefix) }
        }.getOrNull() ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= maxBytes) return@forEach
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) total -= len
        }
    }

    private fun schedulePrefetch(quality: String) {
        if (quality.isBlank() || playMode == "single" || queue.size <= 1) return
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

    private fun fallbackQuality(requested: String): String? = when (requested) {
        "jymaster" -> "hires"
        "hires" -> "lossless"
        "sky", "jyeffect", "vivid" -> "lossless"
        "lossless" -> "exhigh"
        "exhigh" -> "higher"
        "higher" -> "standard"
        else -> null
    }

    /* ------------------------------ 加载主流程 ------------------------------ */

    /**
     * 唯一的播放入口。每次调用都是一轮全新的加载：
     * 取音源（本地/网络）→ 交给 ExoPlayer → READY；失败走 onSourceFailed / onEngineFailed 的重试与降级链。
     */
    private fun load(
        seek: Long = 0L,
        autoPlay: Boolean = true,
        qualityOverride: String? = null,
        preferLocal: Boolean = true,
        isRetry: Boolean = false,
    ) {
        val song = current ?: return
        cancelPrepareTimeout()
        hifiProxy?.stop()
        hifiProxy = null
        if (!isRetry) retriedCurrentLoad = false
        if (lastHistorySongId != song.id) {
            lastHistorySongId = song.id
            HistoryStore.record(song)
        }
        val requested = qualityOverride ?: Store.quality
        lastRequestedQuality = requested
        lastAutoPlay = autoPlay

        generation++
        val gen = generation
        phase = Phase.LOADING
        wantPlay = autoPlay
        isPreparing = true
        isPlaying = false
        position = seek.coerceAtLeast(0L)
        duration = song.duration
        trial = false
        actualQuality = ""
        lastError = ""
        artwork = null
        lastMetadataArtwork = null
        lyricLines = emptyList()
        lyricIndex = -1
        currentLyricLine = ""
        playbackStartedAt = 0L
        exo?.let {
            runCatching { it.stop() }
            it.clearMediaItems()
            it.playWhenReady = false
        }
        loadArtwork(song)
        loadLyrics(song.id)
        PlaybackService.start(context)
        notifyTrack()
        notifyState()
        saveSession()

        fetchExecutor.execute { resolveSource(gen, song, requested, seek, autoPlay, preferLocal) }
    }

    /** 后台线程：解析播放地址，成功后回主线程装载；失败回主线程走重试/降级。 */
    private fun resolveSource(
        gen: Int,
        song: Song,
        quality: String,
        seek: Long,
        autoPlay: Boolean,
        preferLocal: Boolean,
    ) {
        var fallbackLocal: LocalTrack? = null
        try {
            if (preferLocal) {
                val mapped = localSources[song.id]
                if (mapped != null && (mapped.name.isBlank() || mapped.name == song.name)) {
                    val track = LocalTrack(mapped.uri, mapped.qualityKey)
                    main.post {
                        if (gen == generation) beginPlayback(track.uri, track.qualityKey, false, seek, autoPlay)
                    }
                    return
                }
                fallbackLocal = Downloads.localTrack(context, song)
            }
            var info: SongUrl? = null
            var lastErr: Throwable? = null
            for (attempt in 0..1) {
                val cached = synchronized(urlCache) { urlCache.remove(cacheKey(song.id, quality)) }
                try {
                    info = cached ?: NeteaseApi.songUrl(song.id, quality)
                    if (info != null) break
                } catch (e: Throwable) {
                    lastErr = e
                    if (attempt == 0) runCatching { Thread.sleep(300L) }
                }
            }
            val got = info ?: throw (lastErr ?: IllegalStateException("无法获取音源"))
            if (gen != generation) return
            var playInfo = got
            if (got.level == "jymaster" && (!Store.hifiDirect || hifiProxyFallbackFor == song.id)) {
                val streamUrl = runCatching { prepareHifiStream(song.id, got) }.getOrNull()
                if (streamUrl != null) playInfo = got.copy(url = streamUrl)
            }
            val finalInfo = playInfo
            main.post {
                if (gen != generation) return@post
                beginPlayback(Uri.parse(finalInfo.url), finalInfo.level, finalInfo.trial, seek, autoPlay)
            }
        } catch (e: Throwable) {
            val local = fallbackLocal
            main.post {
                if (gen != generation) return@post
                if (local != null) {
                    beginPlayback(local.uri, local.qualityKey, false, seek, autoPlay)
                } else {
                    onSourceFailed(e)
                }
            }
        }
    }

    /** 主线程：把地址交给 ExoPlayer 并开始准备。 */
    private fun beginPlayback(uri: Uri, qualityKey: String, trialFlag: Boolean, seek: Long, autoPlay: Boolean) {
        val p = exo
        if (p == null) {
            phase = Phase.ERROR
            isPreparing = false
            lastError = "播放器未初始化"
            notifyState()
            return
        }
        actualQuality = qualityKey
        trial = trialFlag
        try {
            val playNow = wantPlay
            p.setMediaItem(MediaItem.fromUri(uri), seek.coerceAtLeast(0L))
            p.playWhenReady = playNow
            p.prepare()
            armPrepareTimeout()
            if (trialFlag) message("当前为试听片段")
        } catch (e: Exception) {
            onEngineFailed("初始化失败")
        }
    }

    private fun armPrepareTimeout() {
        cancelPrepareTimeout()
        val gen = generation
        val runnable = Runnable {
            if (gen == generation && phase == Phase.LOADING) {
                onEngineFailed("加载超时")
            }
        }
        prepareTimeout = runnable
        main.postDelayed(runnable, PREPARE_TIMEOUT_MS)
    }

    private fun cancelPrepareTimeout() {
        prepareTimeout?.let { main.removeCallbacks(it) }
        prepareTimeout = null
    }

    /** 音源解析失败（网络/版权/接口异常）：同音质重试一次 → 逐级降音质 → 报错。 */
    private fun onSourceFailed(e: Throwable) {
        val msg = e.message?.takeIf { it.isNotBlank() } ?: "网络异常"
        val requested = lastRequestedQuality.ifBlank { Store.quality }
        if (!retriedCurrentLoad) {
            retriedCurrentLoad = true
            message("音源获取失败（$msg），正在重试")
            load(seek = position, autoPlay = wantPlay, qualityOverride = requested, preferLocal = false, isRetry = true)
            return
        }
        val fallback = fallbackQuality(requested)
        if (fallback != null) {
            message("${qualityOf(requested).label}暂不可用，自动切换为${qualityOf(fallback).label}")
            load(seek = position, autoPlay = wantPlay, qualityOverride = fallback, preferLocal = false)
            return
        }
        fail(msg)
    }

    /** 播放器侧失败（加载超时、IO/解码错误、音源异常中断）：母带代理回退 → 刷新音源重试一次 → 降音质 → 报错。 */
    private fun onEngineFailed(reason: String) {
        cancelPrepareTimeout()
        if (phase == Phase.ERROR) return
        val requested = lastRequestedQuality.ifBlank { Store.quality }
        val songId = current?.id ?: 0L
        val pos = maxOf(position, runCatching { exo?.currentPosition ?: 0L }.getOrDefault(0L)).coerceAtLeast(0L)
        position = pos
        // 1) 超清母带：官方直链失败 → 改走本地兼容代理再试一轮
        if (requested == "jymaster" && Store.hifiDirect && hifiProxyFallbackFor != songId) {
            hifiProxyFallbackFor = songId
            message("超清母带直链失败，自动切换兼容代理")
            load(seek = pos, autoPlay = wantPlay, qualityOverride = requested, preferLocal = false)
            return
        }
        // 2) 同音质刷新一次音源地址（地址过期、网络抖动、偶发解码失败）
        if (!retriedCurrentLoad) {
            retriedCurrentLoad = true
            message("${reason}，正在重试")
            load(seek = pos, autoPlay = wantPlay, qualityOverride = requested, preferLocal = false, isRetry = true)
            return
        }
        // 3) 逐级降音质
        val fallback = fallbackQuality(requested)
        if (fallback != null) {
            message("${qualityOf(requested).label}播放失败，已切换为${qualityOf(fallback).label}")
            load(seek = pos, autoPlay = wantPlay, qualityOverride = fallback, preferLocal = false)
            return
        }
        fail("${qualityOf(requested).label}无法播放：$reason")
    }

    private fun fail(msg: String) {
        cancelPrepareTimeout()
        phase = Phase.ERROR
        wantPlay = false
        isPreparing = false
        isPlaying = false
        lastError = msg
        notifyState()
        message(msg)
    }

    /* ------------------------------ 封面 / 歌词 ------------------------------ */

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

    /* ------------------------------ 系统媒体会话 / 通知 ------------------------------ */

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
            .setState(state, position, when {
                isPlaying -> playbackSpeed
                else -> 0f
            })
            .setBufferedPosition(position)
            .build()
    }

    fun refreshMediaMetadata() {
        updateMediaSession(metadata = true)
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

    /* ------------------------------ ExoPlayer 事件 ------------------------------ */

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = exo ?: return
            when (playbackState) {
                Player.STATE_READY -> {
                    if (phase == Phase.LOADING) phase = Phase.READY
                    cancelPrepareTimeout()
                    isPreparing = false
                    if (p.duration > 0) duration = p.duration
                    if (playbackStartedAt == 0L && p.playWhenReady) playbackStartedAt = System.currentTimeMillis()
                    isPlaying = p.isPlaying
                    notifyState()
                    notifyProgress()
                }
                Player.STATE_BUFFERING -> {
                    if (phase == Phase.READY && !p.isPlaying) {
                        isPreparing = true
                        notifyState()
                    }
                }
                Player.STATE_ENDED -> onTrackEnded(p)
                else -> Unit
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            if (playing) {
                if (phase == Phase.LOADING) phase = Phase.READY
                isPreparing = false
                cancelPrepareTimeout()
                if (playbackStartedAt == 0L) playbackStartedAt = System.currentTimeMillis()
                schedulePrefetch(lastRequestedQuality)
            }
            isPlaying = playing
            notifyState()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (phase == Phase.IDLE) return
            onEngineFailed("播放出错(${error.errorCodeName})")
        }
    }

    private fun onTrackEnded(p: ExoPlayer) {
        isPreparing = false
        isPlaying = false
        val now = System.currentTimeMillis()
        val played = maxOf(position, p.currentPosition)
        val songDur = current?.duration ?: 0L
        val expected = if (trial) duration else maxOf(duration, songDur)
        val sinceStart = if (playbackStartedAt > 0L) now - playbackStartedAt else Long.MAX_VALUE
        // 音源无效 / 中途截断时 ExoPlayer 也可能直接 ENDED：交给失败链重试，避免瞬间连跳
        val early = sinceStart < 2500L ||
            (expected > 3000L && played < 1500L) ||
            (!trial && expected > 10_000L && played < expected - 5_000L)
        if (early && phase == Phase.READY) {
            onEngineFailed(if (played < 1500L) "音源异常中断" else "缓冲中断")
            return
        }
        if (sleepAtTrackEnd) {
            sleepAtTrackEnd = false
            wantPlay = false
            position = maxOf(duration, played)
            runCatching { p.playWhenReady = false }
            notifyState()
            notifyProgress()
            saveSession()
            message("睡眠定时：当前歌曲已播完，已暂停")
            return
        }
        notifyState()
        notifyProgress()
        when {
            playMode == "single" -> replayFromStart(p)
            queue.size <= 1 -> {
                if (playMode == "shuffle") {
                    position = duration
                    wantPlay = false
                    notifyState()
                    notifyProgress()
                } else {
                    replayFromStart(p)
                }
            }
            else -> {
                if (now - lastAutoNextAt < 1500L) return
                lastAutoNextAt = now
                next()
            }
        }
    }

    private fun replayFromStart(p: ExoPlayer) {
        playbackStartedAt = 0L
        wantPlay = true
        p.seekTo(0)
        p.playWhenReady = true
        p.play()
    }

    /* ------------------------------ 进度轮询 ------------------------------ */

    private val ticker = object : Runnable {
        override fun run() {
            val p = exo
            if (p != null) {
                if (sleepDeadlineMs > 0L && System.currentTimeMillis() >= sleepDeadlineMs) {
                    sleepDeadlineMs = 0L
                    sleepAtTrackEnd = false
                    val active = isPlaying || isPreparing || phase == Phase.LOADING || wantPlay || p.playWhenReady
                    if (active) {
                        pause()
                        message("睡眠定时已到，已暂停播放")
                    } else {
                        notifyState()
                    }
                    main.postDelayed(this, TICK_MS)
                    return
                }
                runCatching {
                    if (phase == Phase.READY) {
                        position = p.currentPosition.coerceAtLeast(0L)
                        if (p.duration > 0) duration = p.duration
                        if (p.isPlaying != isPlaying) isPlaying = p.isPlaying
                    }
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
                    if (phase == Phase.READY && now - lastPersist > 2000L) {
                        lastPersist = now
                        saveSession()
                    }
                }
                notifyProgress()
            }
            main.postDelayed(this, TICK_MS)
        }
    }
}