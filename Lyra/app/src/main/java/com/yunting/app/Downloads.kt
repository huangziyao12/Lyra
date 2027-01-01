package com.yunting.app

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

data class DownloadRecord(
    val id: Long,
    val songId: Long,
    val name: String,
    val artists: String,
    val cover: String,
    val quality: String,
    val qualityKey: String,
    val file: String,
    val createdAt: Long,
    val paused: Boolean = false,
)

data class LocalTrack(val uri: android.net.Uri, val qualityKey: String)

data class DownloadedSong(
    val record: DownloadRecord,
    val song: Song,
    val uri: android.net.Uri,
    val qualityKey: String,
)

data class DownloadInfo(
    val status: Int,
    val progress: Int,
    val mime: String,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBps: Long = 0L,
)

object Downloads {
    const val DIR = "云听"
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: android.content.SharedPreferences
    /** 同时交给系统 DownloadManager 的任务上限：一次塞入 100+ 会让系统下载器排队卡死 */
    private const val MAX_ACTIVE = 2
    private var pumpRunning = false
    private var pumpContext: Context? = null
    private val pumpRunnable = Runnable { pumpContext?.let { pumpQueue(it) } }

    // ---------------- 实时下载速度 ----------------
    private data class SpeedSample(val bytes: Long, val at: Long, val bps: Long)
    private val speedLock = Any()
    private val speedSamples = HashMap<Long, SpeedSample>()
    /** 所有正在下载任务的总速度（字节/秒），由 statusMap 每次采样后更新。 */
    @Volatile var totalSpeedBps: Long = 0L
        private set

    private fun sampleSpeedLocked(id: Long, sofar: Long, now: Long): Long {
        val prev = speedSamples[id]
        if (prev == null || sofar < prev.bytes) {
            speedSamples[id] = SpeedSample(sofar, now, 0L)
            return 0L
        }
        val dt = now - prev.at
        if (dt < 400L) return prev.bps
        val inst = ((sofar - prev.bytes).toDouble() * 1000.0 / dt).toLong().coerceAtLeast(0L)
        val smooth = if (prev.bps > 0L) ((prev.bps * 0.5) + (inst * 0.5)).toLong() else inst
        speedSamples[id] = SpeedSample(sofar, now, smooth)
        return smooth
    }

    fun formatSpeed(bps: Long): String = when {
        bps >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB/s", bps / 1048576.0)
        bps >= 1024L -> String.format(java.util.Locale.US, "%.0f KB/s", bps / 1024.0)
        bps > 0L -> "$bps B/s"
        else -> ""
    }

    fun init(context: Context) {
        val app = context.applicationContext
        prefs = app.getSharedPreferences("yunting_downloads", Context.MODE_PRIVATE)
        pumpContext = app
    }

    // ---------------- 应用内待下载队列（持久化，避免一次全部丢给系统下载器卡住） ----------------

    private fun pendingQueue(): MutableList<Pair<Song, String>> {
        if (!::prefs.isInitialized) return ArrayList()
        val raw = prefs.getString("pending_queue", null) ?: return ArrayList()
        val out = ArrayList<Pair<Song, String>>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val song = Song(
                    id = o.optLong("songId"),
                    name = o.optString("name"),
                    artists = o.optString("artists"),
                    album = o.optString("album"),
                    cover = o.optString("cover"),
                    duration = o.optLong("duration"),
                )
                out.add(song to o.optString("qualityKey"))
            }
        } catch (_: Exception) {
        }
        return out
    }

    @Synchronized
    private fun savePending(list: List<Pair<Song, String>>) {
        if (!::prefs.isInitialized) return
        val arr = JSONArray()
        for ((song, q) in list) {
            arr.put(
                JSONObject()
                    .put("songId", song.id)
                    .put("name", song.name)
                    .put("artists", song.artists)
                    .put("album", song.album)
                    .put("cover", song.cover)
                    .put("duration", song.duration)
                    .put("qualityKey", q),
            )
        }
        prefs.edit().putString("pending_queue", arr.toString()).apply()
    }

    fun pendingCount(): Int = pendingQueue().size

    /** 按优先级依次启动待下载队列：最多同时 2 个系统下载任务，完成一个再补一个。 */
    fun pumpQueue(context: Context) {
        val app = context.applicationContext
        pumpContext = app
        if (pumpRunning) return
        pumpRunning = true
        executor.execute {
            var active = 0
            var pendingLeft = 0
            try {
                val statuses = statusMap(app)
                val activeList = records().filter { r ->
                    val st = statuses[r.id]?.status
                    !r.paused && (st == DownloadManager.STATUS_RUNNING ||
                        st == DownloadManager.STATUS_PENDING ||
                        st == DownloadManager.STATUS_PAUSED)
                }.sortedBy { it.createdAt }
                if (activeList.size > MAX_ACTIVE) {
                    // 自愈：历史上一次塞给系统的任务过多导致卡死时，只保留最早的 2 个在跑，
                    // 其余取消出系统队列并重新排进应用内待下载队列，逐个顺序继续
                    val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val queue = pendingQueue()
                    val extras = activeList.drop(MAX_ACTIVE).sortedByDescending { it.createdAt }
                    for (r in extras) {
                        MultiDownloader.cancel(r.id)
                        runCatching { dm.remove(r.id) }
                        removeRecord(r.id)
                        val song = Song(
                            id = r.songId,
                            name = r.name,
                            artists = r.artists,
                            album = "",
                            cover = r.cover,
                            duration = 0L,
                        )
                        queue.add(0, song to r.qualityKey.ifBlank { Store.quality })
                    }
                    savePending(queue)
                }
                active = minOf(activeList.size, MAX_ACTIVE)
                while (active < MAX_ACTIVE) {
                    val queue = pendingQueue()
                    if (queue.isEmpty()) break
                    val next = queue.removeAt(0)
                    savePending(queue)
                    try {
                        enqueueBlocking(app, next.first, next.second)
                        active++
                    } catch (_: Exception) {
                        // 该首失败或试听，继续尝试下一首
                    }
                }
                pendingLeft = pendingQueue().size
            } catch (_: Exception) {
                pendingLeft = pendingQueue().size
            } finally {
                pumpRunning = false
                main.removeCallbacks(pumpRunnable)
                if (pendingLeft > 0 || active > 0) {
                    main.postDelayed(pumpRunnable, 1200L)
                }
            }
        }
    }

    private fun safeName(song: Song, quality: SongUrl): String {
        val ext = when (quality.type.lowercase()) {
            "flac" -> "flac"
            "m4a", "aac" -> "m4a"
            "mp3" -> "mp3"
            else -> "mp3"
        }
        val br = when {
            quality.br >= 900_000 -> "Hi-Res"
            quality.br >= 320_000 && quality.type.equals("flac", true) -> "无损"
            quality.br >= 250_000 -> "320k"
            quality.br >= 160_000 -> "192k"
            else -> "128k"
        }
        var base = "${song.artists} - ${song.name} [$br]"
        base = base.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim()
        if (base.length > 90) base = base.take(90)
        return "$base.$ext"
    }

    private fun enqueueBlocking(context: Context, song: Song, qualityKey: String): DownloadRecord {
        val info = NeteaseApi.songUrl(song.id, qualityKey)
        if (info.trial) throw ApiException("《${song.name}》该音质仅提供试听，已跳过")
        val fileName = safeName(song, info)
        val mime = when (fileName.substringAfterLast('.').lowercase()) {
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            else -> "audio/mpeg"
        }
        // 改用应用内多线程分块下载器（每任务最多 4 条 Range 连接并行）
        val id = nextCustomId.incrementAndGet()
        val record = DownloadRecord(
            id = id,
            songId = song.id,
            name = song.name,
            artists = song.artists,
            cover = song.cover,
            quality = qualityLabel(info.level),
            qualityKey = info.level,
            file = fileName,
            createdAt = System.currentTimeMillis(),
        )
        addRecord(record)
        MultiDownloader.start(context, record, info.url, mime)
        return record
    }

    private val nextCustomId = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis() shl 10)

    fun download(context: Context, song: Song, qualityKey: String, skipExisting: Boolean = true) {
        val app = context.applicationContext
        if (skipExisting && isDownloaded(app, song)) {
            main.post { UI.toast(app, "《${song.name}》已下载，已自动跳过") }
            return
        }
        executor.execute {
            try {
                if (!skipExisting) removeExisting(app, song)
                val record = enqueueBlocking(app, song, qualityKey)
                main.post {
                    Haptics.success()
                    UI.toast(app, "已开始下载：${record.file}")
                }
            } catch (e: Exception) {
                main.post {
                    Haptics.warn()
                    UI.toast(app, e.message ?: "下载失败")
                }
            }
        }
    }

    fun downloadAll(
        context: Context,
        songs: List<Song>,
        qualityKey: String,
        skipExisting: Boolean = true,
        onProgress: (done: Int, total: Int) -> Unit,
        onFinish: (ok: Int, skipped: Int) -> Unit,
    ) {
        val app = context.applicationContext
        executor.execute {
            var ok = 0
            var skipped = 0
            val queue = pendingQueue()
            for (song in songs) {
                try {
                    if (skipExisting && isDownloaded(app, song)) {
                        skipped++
                    } else {
                        if (!skipExisting) removeExisting(app, song)
                        // 不直接 enqueue：先进入应用内待下载队列，由 pumpQueue 控制在跑任务不超过 2 个
                        if (queue.none { it.first.id == song.id && it.first.name == song.name }) {
                            queue.add(song to qualityKey)
                        }
                        ok++
                    }
                } catch (_: Exception) {
                    skipped++
                }
            }
            savePending(queue)
            main.post { onProgress(songs.size, songs.size) }
            pumpQueue(app)
            main.post { onFinish(ok, skipped) }
        }
    }

    fun status(context: Context, id: Long): DownloadInfo? {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val fromDm = runCatching {
            val cursor = dm.query(DownloadManager.Query().setFilterById(id)) ?: return@runCatching null
            try {
                if (!cursor.moveToFirst()) return@runCatching null
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val sofar = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val mime = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)).orEmpty()
                val progress = if (status == DownloadManager.STATUS_SUCCESSFUL) 100 else {
                    if (total > 0) ((sofar * 100L) / total).toInt().coerceIn(0, 100) else 0
                }
                DownloadInfo(status, progress, mime, sofar, total, 0L)
            } finally {
                cursor.close()
            }
        }.getOrNull()
        if (fromDm != null) return fromDm
        val snap = MultiDownloader.snapshot()[id]
        if (snap != null) return snap
        val rec = records().firstOrNull { it.id == id } ?: return null
        if (rec.paused) return DownloadInfo(DownloadManager.STATUS_PAUSED, 0, "")
        val f = localFile(context, rec.file)
        if (f != null) return DownloadInfo(DownloadManager.STATUS_SUCCESSFUL, 100, "", f.length(), f.length(), 0L)
        return null
    }

    /** 先找系统 Download/云听，再找应用专属目录里尚未发布成功的正式文件。 */
    private fun localFile(context: Context, fileName: String): File? {
        val pub = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "$DIR/$fileName",
        )
        if (pub.isFile && pub.length() > 0L) return pub
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val app = File(base, "$DIR/$fileName")
        if (app.isFile && app.length() > 0L) return app
        return null
    }

    private fun deleteLocalFiles(context: Context, fileName: String) {
        runCatching {
            val pub = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "$DIR/$fileName",
            )
            if (pub.exists()) pub.delete()
        }
        runCatching {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            File(base, "$DIR/$fileName").delete()
            File(base, "$DIR/$fileName.part").delete()
        }
    }

    /** 一次性读取全部下载任务状态：100+ 任务时避免逐条 query 造成卡顿。 */
    fun statusMap(context: Context): Map<Long, DownloadInfo> {
        val out = HashMap<Long, DownloadInfo>()
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = runCatching { dm.query(DownloadManager.Query()) }.getOrNull()
        if (cursor != null) {
            try {
                val idCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val statusCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                val totalCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val sofarCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val mimeCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val status = cursor.getInt(statusCol)
                    val total = cursor.getLong(totalCol)
                    val sofar = cursor.getLong(sofarCol)
                    val mime = cursor.getString(mimeCol).orEmpty()
                    val progress = if (status == DownloadManager.STATUS_SUCCESSFUL) 100 else {
                        if (total > 0) ((sofar * 100L) / total).toInt().coerceIn(0, 100) else 0
                    }
                    out[id] = DownloadInfo(status, progress, mime, sofar, total, 0L)
                }
            } catch (_: Exception) {
            } finally {
                cursor.close()
            }
        }
        // 合并应用内多线程下载器的任务与失败标记
        MultiDownloader.snapshot().forEach { (id, info) -> out[id] = info }
        // 自定义下载器已完成的任务：文件已在本地即为成功；暂停但没有系统任务的状态标为已暂停
        for (r in records()) {
            if (out.containsKey(r.id)) continue
            if (r.paused) {
                out[r.id] = DownloadInfo(DownloadManager.STATUS_PAUSED, 0, "")
                continue
            }
            val f = localFile(context, r.file)
            if (f != null) {
                out[r.id] = DownloadInfo(DownloadManager.STATUS_SUCCESSFUL, 100, "", f.length(), f.length(), 0L)
            }
        }
        val now = System.currentTimeMillis()
        var totalSpeed = 0L
        val running = HashSet<Long>()
        val updates = ArrayList<Pair<Long, DownloadInfo>>()
        for ((id, info) in out) {
            if (info.status == DownloadManager.STATUS_RUNNING) {
                running.add(id)
                val sp = synchronized(speedLock) {
                    sampleSpeedLocked(id, info.bytesDownloaded, now).also { totalSpeed += it }
                }
                if (sp != info.speedBps) updates.add(id to info.copy(speedBps = sp))
            }
        }
        updates.forEach { out[it.first] = it.second }
        synchronized(speedLock) {
            speedSamples.keys.retainAll(running)
            totalSpeedBps = totalSpeed
        }
        return out
    }

    /** 全部可播放的已下载歌曲，按下载列表顺序组成一个本地歌单。 */
    fun playable(context: Context): List<DownloadedSong> {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val out = ArrayList<DownloadedSong>()
        val statuses = statusMap(context)
        for (record in records()) {
            val info = statuses[record.id] ?: continue
            if (info.status != DownloadManager.STATUS_SUCCESSFUL) continue
            val uri = playableUri(context, record, dm) ?: continue
            val id = if (record.songId > 0L) record.songId else -record.id
            val song = Song(
                id = id,
                name = record.name,
                artists = record.artists,
                album = "",
                cover = record.cover,
                duration = 0L,
            )
            out.add(
                DownloadedSong(
                    record = record,
                    song = song,
                    uri = uri,
                    qualityKey = record.qualityKey.ifBlank { Store.quality },
                ),
            )
        }
        return out
    }

    /** 8.x 的 MediaPlayer 对 content:// 下载 URI 常认不出 FLAC，优先用真实文件路径。 */
    private fun playableUri(context: Context, record: DownloadRecord, dm: DownloadManager): Uri? {
        localFile(context, record.file)?.let { return Uri.fromFile(it) }
        return runCatching { dm.getUriForDownloadedFile(record.id) }.getOrNull()
    }

    fun localTrackByRecord(context: Context, recordId: Long): LocalTrack? {
        if (recordId <= 0L) return null
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val record = records().firstOrNull { it.id == recordId } ?: return null
        val info = status(context, recordId) ?: return null
        if (info.status != DownloadManager.STATUS_SUCCESSFUL) return null
        val uri = playableUri(context, record, dm) ?: return null
        return LocalTrack(uri, record.qualityKey.ifBlank { Store.quality })
    }

    fun localTrack(context: Context, song: Song): LocalTrack? {
        val songId = song.id
        if (songId <= 0L) return null
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        for (record in records()) {
            if (record.songId != songId) continue
            if (record.name != song.name || record.artists != song.artists) continue
            val info = status(context, record.id) ?: continue
            if (info.status != DownloadManager.STATUS_SUCCESSFUL) continue
            val uri = playableUri(context, record, dm) ?: continue
            return LocalTrack(uri, record.qualityKey.ifBlank { Store.quality })
        }
        return null
    }

    fun open(context: Context, id: Long): Boolean {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val rec = records().firstOrNull { it.id == id }
        val local = rec?.let { localFile(context, it.file) }
        val uri = local?.let { Uri.fromFile(it) } ?: dm.getUriForDownloadedFile(id) ?: return false
        val mime = dm.getMimeTypeForDownloadedFile(id) ?: when (rec?.file?.substringAfterLast('.')?.lowercase()) {
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            else -> "audio/*"
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun removeExisting(context: Context, song: Song) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val matches = records().filter {
            it.songId == song.id ||
                (it.songId <= 0L && it.name == song.name && it.artists == song.artists)
        }
        for (record in matches) {
            MultiDownloader.cancel(record.id)
            runCatching { dm.remove(record.id) }
            deleteLocalFiles(context, record.file)
            removeRecord(record.id)
        }
    }

    fun isDownloaded(context: Context, song: Song): Boolean {
        for (record in records()) {
            val match = record.songId == song.id ||
                (record.songId <= 0L && record.name == song.name && record.artists == song.artists)
            if (!match) continue
            val info = status(context, record.id) ?: continue
            if (info.status == DownloadManager.STATUS_SUCCESSFUL) return true
        }
        return false
    }

    fun requestDownload(context: Context, song: Song, qualityKey: String) {
        val app = context.applicationContext
        executor.execute {
            val downloaded = isDownloaded(app, song)
            main.post {
                if (!downloaded) {
                    download(app, song, qualityKey, skipExisting = true)
                    return@post
                }
                val activity = context as? android.app.Activity
                if (activity == null) {
                    download(app, song, qualityKey, skipExisting = true)
                    return@post
                }
                GlassMenuSheet.show(
                    activity,
                    "已下载",
                    listOf(
                        GlassMenuEntry("跳过已下载", "保留本地文件"),
                        GlassMenuEntry("强制下载", "重新下载并替换文件"),
                    ),
                ) { which ->
                    if (which == 1) download(app, song, qualityKey, skipExisting = false)
                    else main.post { UI.toast(app, "已跳过：${song.name}") }
                }
            }
        }
    }

    fun requestDownloadAll(
        context: Context,
        songs: List<Song>,
        qualityKey: String,
        onProgress: (Int, Int) -> Unit,
        onFinish: (Int, Int) -> Unit,
    ) {
        val app = context.applicationContext
        executor.execute {
            val existing = downloadedCount(app, songs)
            main.post {
                if (existing == 0) {
                    downloadAll(app, songs, qualityKey, true, onProgress, onFinish)
                    return@post
                }
                val activity = context as? android.app.Activity
                if (activity == null) {
                    downloadAll(app, songs, qualityKey, true, onProgress, onFinish)
                    return@post
                }
                GlassMenuSheet.show(
                    activity,
                    "有 $existing 首已下载",
                    listOf(
                        GlassMenuEntry("跳过已下载", "只下载未下载的歌曲"),
                        GlassMenuEntry("强制下载", "全部重新下载"),
                    ),
                ) { which ->
                    downloadAll(app, songs, qualityKey, which == 0, onProgress, onFinish)
                }
            }
        }
    }

    /** 一次读取记录+状态，计算列表里已下载首数，避免主线程逐首查询。 */
    private fun downloadedCount(context: Context, songs: List<Song>): Int {
        val recs = records()
        val okIds = HashSet<Long>()
        for (r in recs) {
            if (status(context, r.id)?.status == DownloadManager.STATUS_SUCCESSFUL) okIds.add(r.id)
        }
        var count = 0
        for (song in songs) {
            val hit = recs.any { r ->
                r.id in okIds && (r.songId == song.id ||
                    (r.songId <= 0L && r.name == song.name && r.artists == song.artists))
            }
            if (hit) count++
        }
        return count
    }

    fun pauseAll(context: Context, onDone: (Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            var count = 0
            for (record in records()) {
                if (record.paused) continue
                val info = status(app, record.id) ?: continue
                if (info.status == DownloadManager.STATUS_SUCCESSFUL) continue
                val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                MultiDownloader.cancel(record.id)
                runCatching { dm.remove(record.id) }
                updateRecord(record.copy(paused = true))
                count++
            }
            main.post { onDone(count) }
        }
    }

    fun resumeAll(context: Context, onDone: (Int, Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            var ok = 0
            var failed = 0
            for (record in records().filter { it.paused }) {
                try {
                    if (record.songId <= 0L) throw IllegalStateException("缺少歌曲信息")
                    val song = Song(
                        id = record.songId,
                        name = record.name,
                        artists = record.artists,
                        album = "",
                        cover = record.cover,
                        duration = 0L,
                    )
                    enqueueBlocking(app, song, record.qualityKey.ifBlank { Store.quality })
                    removeRecord(record.id)
                    ok++
                } catch (_: Exception) {
                    failed++
                }
            }
            main.post { onDone(ok, failed) }
        }
    }

    /** 单条暂停的下载：再点一下即从头继续下载（重新入队并移除旧的暂停记录）。 */
    fun resume(context: Context, record: DownloadRecord) {
        val app = context.applicationContext
        executor.execute {
            try {
                val song = Song(
                    id = if (record.songId > 0L) record.songId else -record.id,
                    name = record.name,
                    artists = record.artists,
                    album = "",
                    cover = record.cover,
                    duration = 0L,
                )
                val newRecord = enqueueBlocking(app, song, record.qualityKey.ifBlank { Store.quality })
                removeRecord(record.id)
                main.post {
                    Haptics.success()
                    UI.toast(app, "继续下载：${newRecord.name}")
                }
            } catch (e: Exception) {
                main.post {
                    Haptics.warn()
                    UI.toast(app, "继续下载失败：${e.message ?: "未知错误"}")
                }
            }
        }
    }

    /** 清空应用内待下载队列（不影响已在系统下载器里的任务）。 */
    fun clearPendingQueue() {
        savePending(emptyList())
    }

    /** 只删除指定的一批下载记录（按当前分页筛选后的列表），未在列表里的任务保持不动。 */
    fun removeRecords(
        context: Context,
        target: List<DownloadRecord>,
        deleteFile: Boolean,
        onDone: (Int) -> Unit,
    ) {
        val app = context.applicationContext
        executor.execute {
            val ids = target.map { it.id }.toSet()
            val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val statuses = statusMap(app)
            target.forEach {
                // 进行中/排队中的任务必须取消下载；已完成任务仅在勾选删除本地文件时才移除文件
                val done = statuses[it.id]?.status == DownloadManager.STATUS_SUCCESSFUL
                MultiDownloader.cancel(it.id)
                if (!done || deleteFile) runCatching { dm.remove(it.id) }
                if (deleteFile) deleteLocalFiles(app, it.file)
            }
            save(records().filterNot { it.id in ids })
            main.post { onDone(target.size) }
        }
    }

    fun removeAll(context: Context, deleteFile: Boolean = true, onDone: (Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val list = records()
            val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            list.forEach {
                MultiDownloader.cancel(it.id)
                if (deleteFile) {
                    runCatching { dm.remove(it.id) }
                    deleteLocalFiles(app, it.file)
                } else {
                    runCatching { dm.remove(it.id) }
                }
            }
            save(emptyList())
            main.post { onDone(list.size) }
        }
    }

    /** 删除失败的下载记录并重新入队，不改动同一首歌的其他成功记录。 */
    fun retry(context: Context, record: DownloadRecord) {
        val app = context.applicationContext
        executor.execute {
            val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            MultiDownloader.cancel(record.id)
            runCatching { dm.remove(record.id) }
            removeRecord(record.id)
            try {
                val song = Song(
                    id = if (record.songId > 0L) record.songId else -record.id,
                    name = record.name,
                    artists = record.artists,
                    album = "",
                    cover = record.cover,
                    duration = 0L,
                )
                val newRecord = enqueueBlocking(
                    app,
                    song,
                    record.qualityKey.ifBlank { Store.quality },
                )
                main.post {
                    Haptics.success()
                    UI.toast(app, "已重试下载：${newRecord.file}")
                }
            } catch (e: Exception) {
                main.post {
                    Haptics.warn()
                    UI.toast(app, "重试失败：${e.message ?: "未知错误"}")
                }
            }
        }
    }

    fun remove(context: Context, record: DownloadRecord, deleteFile: Boolean = true) {
        MultiDownloader.cancel(record.id)
        if (deleteFile) {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            runCatching { dm.remove(record.id) }
            deleteLocalFiles(context, record.file)
        }
        removeRecord(record.id)
    }

    fun records(): List<DownloadRecord> {
        if (!::prefs.isInitialized) return emptyList()
        val raw = prefs.getString("records", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<DownloadRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    DownloadRecord(
                        id = o.optLong("id"),
                        songId = o.optLong("songId"),
                        name = o.optString("name"),
                        artists = o.optString("artists"),
                        cover = o.optString("cover"),
                        quality = o.optString("quality"),
                        qualityKey = o.optString("qualityKey"),
                        file = o.optString("file"),
                        createdAt = o.optLong("createdAt"),
                        paused = o.optBoolean("paused", false),
                    ),
                )
            }
            out.sortedByDescending { it.createdAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun addRecord(record: DownloadRecord) {
        if (!::prefs.isInitialized) return
        val list = records().toMutableList()
        list.removeAll { it.id == record.id }
        list.add(0, record)
        save(list.take(300))
    }

    @Synchronized
    private fun removeRecord(id: Long) {
        if (!::prefs.isInitialized) return
        save(records().filterNot { it.id == id })
    }

    @Synchronized
    private fun updateRecord(record: DownloadRecord) {
        if (!::prefs.isInitialized) return
        save(records().map { if (it.id == record.id) record else it })
    }

    private fun save(list: List<DownloadRecord>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("songId", r.songId)
                    .put("name", r.name)
                    .put("artists", r.artists)
                    .put("cover", r.cover)
                    .put("quality", r.quality)
                    .put("qualityKey", r.qualityKey)
                    .put("file", r.file)
                    .put("createdAt", r.createdAt)
                    .put("paused", r.paused),
            )
        }
        prefs.edit().putString("records", arr.toString()).apply()
    }
}
