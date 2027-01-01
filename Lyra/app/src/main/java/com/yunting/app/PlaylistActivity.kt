package com.yunting.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

class PlaylistActivity : Activity(), PlayerController.Listener {
    private var playlistId: Long = 0L
    private var initialName: String = ""
    private var initialCover: String = ""

    private lateinit var listView: ListView
    private lateinit var loadingHost: FrameLayout
    private lateinit var headerTitle: TextView
    private lateinit var headerMeta: TextView
    private lateinit var headerCreator: TextView
    private lateinit var headerDesc: TextView
    private lateinit var headerCover: CoverView
    private lateinit var countText: TextView
    private lateinit var downloadAllButton: TextView
    private lateinit var favoriteButton: TextView
    private lateinit var continueButton: TextView
    private var subscribed = false
    private var isOwnPlaylist = false
    private lateinit var nowPlayingHost: LinearLayout
    private lateinit var searchRow: LinearLayout
    private lateinit var searchInput: EditText
    private var filterQuery = ""
    private var songs: List<Song> = emptyList()
    private var adapter: SongAdapter? = null
    private var loading = false
    private var selectionMode = false
    private var lastOrientation = Configuration.ORIENTATION_PORTRAIT
    private val selectedIds = linkedSetOf<Long>()
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionCount: TextView
    private lateinit var selectAllButton: TextView
    private lateinit var glassBackdrop: View

    /** 歌单页液态玻璃面板：折射固定光晕背景，不随列表滚动而变形。 */
    private fun glassPanel(radiusDp: Int): AppGlassView = AppGlassView(this).apply {
        cornerRadius = UI.dp(radiusDp).toFloat()
        material = com.example.liquidglass.GlassMaterial.REGULAR
        backdropSource = glassBackdrop
        enableDynamicBackground = false
        enablePressEffect = false
        enableShadow = false
        enableEdgeHighlight = true
        enableChromaticDispersion = true
        dispersionStrength = 0.05f
        bevelWidth = UI.dp(12).toFloat()
        refractionHeight = UI.dp(7).toFloat()
        refractionFalloff = 2.2f
        blurAmount = 0.10f
        saturation = 150f
        enableAdaptiveTint = false
        overLight = !Theme.dark
        setGlassTint(C.GLASS_TINT, 0.24f)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UI.statusBar(this)
        lastOrientation = resources.configuration.orientation
        playlistId = intent.getLongExtra("id", 0L)
        initialName = intent.getStringExtra("name").orEmpty()
        initialCover = intent.getStringExtra("cover").orEmpty()
        PlayerController.addListener(this)
        buildUi()
        load()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshContinueButton()
        updateNowPlaying()
        adapter?.notifyDataSetChanged()
    }

    override fun onDestroy() {
        PlayerController.removeListener(this)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (selectionMode) {
            exitSelection()
        } else {
            finish()
        }
    }

    private fun buildUi() {
        val root = UI.column(this).apply { background = C.ambientBackdrop(this@PlaylistActivity) }
        glassBackdrop = View(this).apply { background = C.ambientBackdrop(this@PlaylistActivity) }
        val actions = UI.row(this)
        actions.addView(UI.iconButton(this, Icon.SEARCH, C.TEXT, 21, 40) {
            Haptics.tap()
            toggleSearch()
        })
        actions.addView(UI.iconButton(this, Icon.DOWNLOAD, C.TEXT, 22, 42) {
            Haptics.tap()
            downloadAll()
        })
        actions.addView(UI.iconButton(this, Icon.MORE, C.TEXT, 22, 42) {
            Haptics.tap()
            showMoreMenu()
        })
        root.addView(topBar(this, "歌单", {
            if (selectionMode) exitSelection() else finish()
        }, actions))

        searchRow = UI.row(this).apply {
            background = UI.round(C.SURFACE, 18)
            setPadding(UI.dp(12), 0, UI.dp(10), 0)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UI.dp(48),
            ).apply {
                leftMargin = UI.dp(12)
                rightMargin = UI.dp(12)
                bottomMargin = UI.dp(6)
            }
        }
        searchRow.addView(UI.icon(this, Icon.SEARCH, C.FAINT, 18))
        searchInput = EditText(this).apply {
            hint = "搜索歌单内的歌曲、歌手"
            textSize = 13f
            setTextColor(C.TEXT)
            setHintTextColor(C.FAINT)
            background = null
            setPadding(UI.dp(9), 0, 0, 0)
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    filterQuery = s?.toString().orEmpty().trim()
                    adapter?.notifyDataSetChanged()
                    updateFilterCount()
                }
            })
        }
        searchRow.addView(searchInput)
        root.addView(searchRow)

        val frame = FrameLayout(this)
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val land = UI.isLandscape(this)
        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            setPadding(if (land) UI.dp(36) else UI.dp(8), 0, if (land) UI.dp(36) else UI.dp(8), UI.dp(24))
            clipToPadding = false
            setBackgroundColor(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
        }
        frame.addView(glassBackdrop, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        frame.addView(listView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        loadingHost = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(UI.loading(this@PlaylistActivity, "正在加载歌单…"), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ))
        }
        frame.addView(loadingHost, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val header = buildHeader()
        listView.addHeaderView(header, null, false)
        selectionBar = buildSelectionBar()
        selectionBar.visibility = View.GONE
        root.addView(selectionBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(58),
        ))
        setContentView(root)
    }

    private fun buildSelectionBar(): LinearLayout {
        val bar = UI.column(this).apply {
            background = UI.round(C.SURFACE, 0)
        }
        bar.addView(View(this).apply { setBackgroundColor(C.LINE) }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(1),
        ))
        val row = UI.row(this).apply {
            setPadding(UI.dp(12), UI.dp(7), UI.dp(8), UI.dp(7))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(56))
        }
        selectionCount = UI.text(this, "已选 0 首", 11.5f, C.TEXT, true)
        row.addView(selectionCount)
        row.addView(UI.hGap(this, 8))
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val actions = UI.row(this)
        selectAllButton = actionChip("全选") { toggleSelectAll() }
        actions.addView(selectAllButton)
        actions.addView(actionChip("下载") { batchDownload() })
        actions.addView(actionChip("收藏") { batchFavorite() })
        actions.addView(actionChip("歌单") { batchAddToPlaylist() })
        actions.addView(actionChip("删除") { batchDelete() })
        actions.addView(actionChip("取消") { exitSelection() })
        scroll.addView(actions)
        row.addView(scroll)
        bar.addView(row)
        return bar
    }

    private fun actionChip(label: String, onClick: () -> Unit): TextView =
        UI.text(this, label, 11.5f, C.TEXT, true).apply {
            gravity = Gravity.CENTER
            background = UI.rippleBg(C.SURFACE_2, 16, 0x10111111)
            setPadding(UI.dp(12), 0, UI.dp(12), 0)
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                onClick()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                UI.dp(36),
            ).apply { rightMargin = UI.dp(6) }
        }

    private fun enterSelection(song: Song) {
        selectionMode = true
        selectedIds.clear()
        selectedIds.add(song.id)
        selectionBar.visibility = View.VISIBLE
        updateSelectionUi()
        adapter?.notifyDataSetChanged()
    }

    private fun toggleSelection(song: Song) {
        if (!selectionMode) return
        if (!selectedIds.add(song.id)) selectedIds.remove(song.id)
        if (selectedIds.isEmpty()) {
            exitSelection()
        } else {
            updateSelectionUi()
            adapter?.notifyDataSetChanged()
        }
    }

    private fun updateSelectionUi() {
        selectionCount.text = "已选 ${selectedIds.size} 首"
        selectAllButton.text = if (selectedIds.size >= displaySongs().size) "取消全选" else "全选"
    }

    private fun toggleSelectAll() {
        val visible = displaySongs()
        if (selectedIds.size >= visible.size) {
            selectedIds.clear()
            exitSelection()
        } else {
            selectedIds.clear()
            visible.forEach { selectedIds.add(it.id) }
            updateSelectionUi()
            adapter?.notifyDataSetChanged()
        }
    }

    private fun exitSelection() {
        selectionMode = false
        selectedIds.clear()
        if (::selectionBar.isInitialized) selectionBar.visibility = View.GONE
        adapter?.notifyDataSetChanged()
    }

    private fun selectedSongs(): List<Song> = songs.filter { selectedIds.contains(it.id) }

    private fun batchDownload() {
        val chosen = selectedSongs()
        if (chosen.isEmpty()) {
            UI.toast(this, "请先选择歌曲")
            return
        }
        GlassQualitySheet.show(this, "下载已选 · ${chosen.size} 首", Store.quality) { q ->
            Haptics.tap()
            Downloads.requestDownloadAll(
                this,
                chosen,
                q.key,
                onProgress = { done, total ->
                    if (done == total || done % 15 == 0) UI.toast(this, "下载任务 $done/$total")
                },
                onFinish = { ok, skipped ->
                    Haptics.success()
                    UI.toast(this, "已加入 $ok 首，跳过 $skipped 首")
                },
            )
            exitSelection()
        }
    }

    private fun batchFavorite() {
        if (!Store.isLoggedIn) {
            UI.toast(this, "请先登录网易云账号")
            return
        }
        val ids = selectedSongs().map { it.id }
        if (ids.isEmpty()) {
            UI.toast(this, "请先选择歌曲")
            return
        }
        UI.toast(this, "正在收藏 ${ids.size} 首…")
        NeteaseApi.executor.execute {
            var ok = 0
            ids.forEach { id ->
                if (runCatching { NeteaseApi.likeSong(id, true) }.isSuccess) ok++
            }
            runOnUiThread {
                Haptics.success()
                UI.toast(this, "已收藏 $ok/${ids.size} 首")
                exitSelection()
            }
        }
    }

    private fun batchAddToPlaylist() {
        val ids = selectedSongs().map { it.id }
        if (ids.isEmpty()) {
            UI.toast(this, "请先选择歌曲")
            return
        }
        PlaylistPicker.pick(this, ids)
        exitSelection()
    }

    private fun batchDelete() {
        val ids = selectedSongs().map { it.id }
        if (ids.isEmpty()) {
            UI.toast(this, "请先选择歌曲")
            return
        }
        UI.confirm(this, "从歌单删除", "确定从当前歌单删除这 ${ids.size} 首歌曲吗？") {
            UI.toast(this, "正在删除…")
            NeteaseApi.executor.execute {
                val result = runCatching { NeteaseApi.removeFromPlaylist(playlistId, ids) }
                runOnUiThread {
                    result.onSuccess {
                        Haptics.success()
                        UI.toast(this, "已从歌单删除 ${ids.size} 首")
                        exitSelection()
                        load()
                    }.onFailure {
                        UI.toast(this, it.message ?: "删除失败")
                    }
                }
            }
        }
    }

    private fun buildHeader(): View {
        val content = UI.column(this).apply {
            setPadding(UI.dp(8), UI.dp(4), UI.dp(8), UI.dp(10))
            background = null
        }
        val top = UI.row(this).apply {
            setPadding(UI.dp(6), UI.dp(8), UI.dp(6), UI.dp(4))
        }
        val coverDp = if (UI.isLandscape(this)) 138 else 130
        headerCover = CoverView(this).apply {
            setRadiusDp(14)
            load(initialCover)
            layoutParams = LinearLayout.LayoutParams(UI.dp(coverDp), UI.dp(coverDp))
        }
        top.addView(headerCover)
        val info = UI.column(this).apply {
            setPadding(UI.dp(14), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerTitle = UI.text(this, initialName.ifBlank { "歌单" }, 19f, C.TEXT, true, maxLines = 3)
        info.addView(headerTitle)
        headerCreator = UI.text(this, "", 11.5f, C.MUTED, maxLines = 1).apply {
            setPadding(0, UI.dp(7), 0, 0)
        }
        info.addView(headerCreator)
        headerMeta = UI.text(this, "", 11f, C.FAINT, maxLines = 1).apply {
            setPadding(0, UI.dp(4), 0, 0)
        }
        info.addView(headerMeta)
        headerDesc = UI.text(this, "", 10.5f, C.MUTED, maxLines = 3).apply {
            setPadding(0, UI.dp(6), 0, 0)
            setLineSpacing(0f, 1.25f)
            visibility = View.GONE
        }
        info.addView(headerDesc)
        top.addView(info)
        content.addView(top)

        val buttons = UI.row(this).apply {
            setPadding(UI.dp(6), UI.dp(14), UI.dp(6), UI.dp(10))
        }
        val playAll = UI.row(this).apply {
            background = UI.rippleBg(C.RED, 22, 0x33FFFFFF)
            setPadding(UI.dp(18), 0, UI.dp(20), 0)
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(44), 1f)
            setOnClickListener {
                Haptics.tap()
                playAll()
            }
        }
        playAll.addView(UI.icon(this, Icon.PLAY, Color.WHITE, 18))
        playAll.addView(UI.text(this, "播放全部", 14f, Color.WHITE, true).apply {
            setPadding(UI.dp(8), 0, 0, 0)
        })
        buttons.addView(playAll)
        buttons.addView(UI.hGap(this, 10))
        downloadAllButton = UI.outlineButton(this, "下载全部", C.RED, 44, 13.5f).apply {
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(44), 1f)
            setOnClickListener {
                Haptics.tap()
                downloadAll()
            }
        }
        buttons.addView(downloadAllButton)
        buttons.addView(UI.hGap(this, 10))
        favoriteButton = UI.outlineButton(this, "收藏", C.RED, 44, 13.5f).apply {
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(44), 1f)
            setOnClickListener {
                Haptics.tap()
                toggleSubscribe()
            }
        }
        buttons.addView(favoriteButton)
        content.addView(buttons)

        continueButton = UI.outlineButton(this, "继续播放", C.RED, 40, 12.5f).apply {
            visibility = View.GONE
            setOnClickListener {
                Haptics.tap()
                continuePlay()
            }
        }
        content.addView(continueButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(40),
        ).apply {
            leftMargin = UI.dp(6)
            rightMargin = UI.dp(6)
            bottomMargin = UI.dp(8)
        })

        nowPlayingHost = UI.column(this)
        content.addView(nowPlayingHost)

        val countRow = UI.row(this).apply {
            setPadding(UI.dp(8), UI.dp(4), UI.dp(8), UI.dp(2))
        }
        countText = UI.text(this, "歌曲", 15f, C.TEXT, true)
        countRow.addView(countText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        countRow.addView(UI.text(this, "长按歌曲批量选择", 10.5f, C.FAINT))
        content.addView(countRow)
        val glass = glassPanel(24)
        glass.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return glass
    }

    private fun load() {
        if (loading) return
        loading = true
        loadingHost.visibility = View.VISIBLE
        loadingHost.removeAllViews()
        loadingHost.addView(UI.loading(this, "正在加载歌单…"), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ))
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.playlistDetail(playlistId) }
            runOnUiThread {
                loading = false
                if (isFinishing) return@runOnUiThread
                result.onSuccess { detail ->
                    songs = detail.songs
                    val p = detail.playlist
                    headerTitle.text = p.name
                    headerCover.load(p.cover)
                    headerCreator.text = if (p.creator.isNotBlank()) "由 ${p.creator} 创建" else ""
                    headerMeta.text = "${p.count} 首 · ${formatPlayCount(p.playCount)} 次播放"
                    subscribed = p.subscribed
                    isOwnPlaylist = p.creatorId > 0L && Store.profile()?.userId == p.creatorId
                    favoriteButton.visibility = if (isOwnPlaylist) View.GONE else View.VISIBLE
                    updateFavoriteButton()
                    if (p.description.isNotBlank()) {
                        headerDesc.text = p.description
                        headerDesc.visibility = View.VISIBLE
                    }
                    countText.text = "歌曲 · ${songs.size}"
                    adapter = SongAdapter()
                    listView.adapter = adapter
                    loadingHost.visibility = View.GONE
                    updateFilterCount()
                    refreshContinueButton()
                    updateNowPlaying()
                }.onFailure { e ->
                    loadingHost.removeAllViews()
                    loadingHost.addView(UI.empty(this, "歌单加载失败", e.message ?: "网络异常"), FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    ))
                    loadingHost.addView(UI.text(this, "重试", 13f, C.RED, true).apply {
                        gravity = Gravity.CENTER
                        isClickable = true
                        setOnClickListener {
                            loadingHost.visibility = View.VISIBLE
                            load()
                        }
                    }, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    ).apply { topMargin = UI.dp(110) })
                }
            }
        }
    }

    private fun updateFavoriteButton() {
        if (!::favoriteButton.isInitialized) return
        favoriteButton.text = if (subscribed) "已收藏" else "收藏"
    }

    private fun toggleSubscribe() {
        if (!Store.isLoggedIn) {
            UI.toast(this, "请先登录网易云账号")
            return
        }
        if (subscribed) {
            confirmTwice(
                "取消收藏",
                "确定取消收藏这个歌单？",
                "再次确认取消收藏，歌单会从“我的收藏”里移除。",
            ) { doSubscribe(false) }
        } else {
            doSubscribe(true)
        }
    }

    private fun doSubscribe(target: Boolean) {
        favoriteButton.isEnabled = false
        favoriteButton.text = if (target) "收藏中…" else "取消中…"
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.subscribePlaylist(playlistId, target) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                favoriteButton.isEnabled = true
                result.onSuccess {
                    subscribed = target
                    updateFavoriteButton()
                    Haptics.success()
                    UI.toast(this, if (target) "已收藏歌单" else "已取消收藏")
                }.onFailure {
                    updateFavoriteButton()
                    Haptics.warn()
                    UI.toast(this, it.message ?: "操作失败")
                }
            }
        }
    }

    private fun showMoreMenu() {
        val entries = ArrayList<GlassMenuEntry>()
        if (!isOwnPlaylist) {
            entries.add(
                GlassMenuEntry(
                    if (subscribed) "取消收藏" else "收藏歌单",
                    "收藏状态可在歌单页切换",
                ),
            )
        }
        if (isOwnPlaylist) {
            entries.add(GlassMenuEntry("删除歌单", "仅自己创建的歌单可删除"))
        }
        GlassMenuSheet.show(this, "歌单操作", entries) { which ->
            if (isOwnPlaylist) {
                if (which == 0) confirmDeletePlaylist()
            } else {
                if (which == 0) toggleSubscribe()
            }
        }
    }

    private fun confirmDeletePlaylist() {
        if (!isOwnPlaylist) return
        confirmTwice(
            "删除歌单",
            "确定删除《${headerTitle.text}》？删除后无法恢复。",
            "最后确认：删除《${headerTitle.text}》及其中的所有歌曲。",
        ) { deletePlaylistNow() }
    }

    private fun deletePlaylistNow() {
        UI.toast(this, "正在删除歌单…")
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.deletePlaylist(playlistId) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                result.onSuccess {
                    Haptics.success()
                    UI.toast(this, "歌单已删除")
                    finish()
                }.onFailure {
                    Haptics.warn()
                    UI.toast(this, it.message ?: "删除失败")
                }
            }
        }
    }

    /** 两级确认：第一次点继续，第二次才真正执行。 */
    private fun confirmTwice(
        title: String,
        firstMessage: String,
        secondMessage: String,
        action: () -> Unit,
    ) {
        UI.dialogBuilder(this)
            .setTitle(title)
            .setMessage(firstMessage)
            .setNegativeButton("取消", null)
            .setPositiveButton("继续") { _, _ ->
                UI.dialogBuilder(this)
                    .setTitle("再次确认")
                    .setMessage(secondMessage)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确认") { _, _ -> action() }
                    .show()
            }
            .show()
    }

    private fun playAll() {
        if (songs.isEmpty()) {
            UI.toast(this, "歌单里还没有歌曲")
            return
        }
        PlayerController.playQueue(songs, 0, playlistId = playlistId)
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun playAt(song: Song) {
        val current = PlayerController.current
        if (current?.id == song.id && current.name == song.name) {
            // 同一首歌不要重新起播，直接打开播放页继续当前进度
            startActivity(Intent(this, PlayerActivity::class.java))
            return
        }
        // 用对象身份定位，避免 API 返回 id=0 时 indexOfFirst 总是命中第一首。
        var position = songs.indexOfFirst { it === song }
        if (position < 0) {
            position = songs.indexOfFirst { it.id == song.id && it.name == song.name }
        }
        if (position < 0) return
        PlayerController.playQueue(songs, position, playlistId = playlistId)
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun displaySongs(): List<Song> {
        val q = filterQuery.trim()
        if (q.isBlank()) return songs
        return songs.filter {
            it.name.contains(q, true) ||
                it.artists.contains(q, true) ||
                it.album.contains(q, true)
        }
    }

    private fun updateFilterCount() {
        if (!::countText.isInitialized) return
        countText.text = if (filterQuery.isBlank()) {
            "歌曲 · ${songs.size}"
        } else {
            "搜索结果 · ${displaySongs().size}/${songs.size}"
        }
    }

    private fun toggleSearch() {
        val show = searchRow.visibility != View.VISIBLE
        searchRow.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            searchInput.requestFocus()
            searchInput.post {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            searchInput.setText("")
            filterQuery = ""
            adapter?.notifyDataSetChanged()
            updateFilterCount()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
        }
    }

    private fun refreshContinueButton() {
        if (!::continueButton.isInitialized) return
        val progress = Store.playlistProgress(playlistId)
        val song = progress?.let { p -> songs.firstOrNull { it.id == p.songId } }
        if (progress == null || song == null) {
            continueButton.visibility = View.GONE
        } else {
            continueButton.visibility = View.VISIBLE
            continueButton.text = "继续播放 · ${song.name}"
        }
    }

    private fun continuePlay() {
        val progress = Store.playlistProgress(playlistId) ?: return
        val position = songs.indexOfFirst { it.id == progress.songId }
        if (position < 0) {
            UI.toast(this, "上次播放的歌曲已不在歌单里")
            return
        }
        val song = songs[position]
        if (PlayerController.current?.id == progress.songId &&
            PlayerController.current?.name == song.name &&
            PlayerController.currentPlaylistId == playlistId
        ) {
            startActivity(Intent(this, PlayerActivity::class.java))
            return
        }
        PlayerController.playQueue(
            songs,
            position,
            playlistId = playlistId,
            startPosition = progress.position,
        )
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun updateNowPlaying() {
        if (!::nowPlayingHost.isInitialized) return
        nowPlayingHost.removeAllViews()
        val song = PlayerController.current ?: return
        if (songs.none { it.id == song.id && it.name == song.name }) return
        val card = UI.row(this).apply {
            background = UI.rippleBg(C.RED_SOFT, 14, 0x10111111)
            setPadding(UI.dp(8), UI.dp(7), UI.dp(10), UI.dp(7))
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                startActivity(Intent(this@PlaylistActivity, PlayerActivity::class.java))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = UI.dp(6)
                rightMargin = UI.dp(6)
                bottomMargin = UI.dp(4)
            }
        }
        card.addView(CoverView(this).apply {
            setRadiusDp(8)
            load(song.cover)
            layoutParams = LinearLayout.LayoutParams(UI.dp(42), UI.dp(42)).apply {
                rightMargin = UI.dp(10)
            }
        })
        val texts = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(UI.text(this, "正在播放", 9.5f, C.RED, true))
        texts.addView(UI.text(this, "${song.name} · ${song.artists}", 11.5f, C.TEXT, maxLines = 1).apply {
            setPadding(0, UI.dp(2), 0, 0)
        })
        card.addView(texts)
        card.addView(UI.icon(this, if (PlayerController.isPlaying) Icon.PAUSE else Icon.PLAY, C.RED, 20))
        nowPlayingHost.addView(card)
    }

    private fun downloadAll() {
        if (songs.isEmpty()) {
            UI.toast(this, "歌单里还没有歌曲")
            return
        }
        GlassQualitySheet.show(this, "下载全部 · ${songs.size} 首", Store.quality) { q ->
            Haptics.tap()
            UI.toast(this, "正在获取音源，请稍候…")
            downloadAllButton.text = "准备中…"
            Downloads.requestDownloadAll(
                this,
                songs,
                q.key,
                onProgress = { done, total ->
                    downloadAllButton.text = "加入中 $done/$total"
                    if (done == total || done % 15 == 0) {
                        UI.toast(this, "下载任务 $done/$total")
                    }
                },
                onFinish = { ok, skipped ->
                    downloadAllButton.text = "下载全部"
                    Haptics.success()
                    UI.toast(this, "已加入 $ok 首，跳过 $skipped 首（无版权/试听）")
                },
            )
        }
    }

    override fun onTrackChanged() {
        adapter?.notifyDataSetChanged()
        updateNowPlaying()
        refreshContinueButton()
    }

    override fun onPlayStateChanged() {
        adapter?.notifyDataSetChanged()
        updateNowPlaying()
    }

    private inner class SongAdapter : BaseAdapter() {
        override fun getCount(): Int = displaySongs().size
        override fun getItem(position: Int): Any = displaySongs()[position]
        override fun getItemId(position: Int): Long = displaySongs()[position].id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val song = displaySongs()[position]
            val active = PlayerController.current?.id == song.id &&
                PlayerController.current?.name == song.name
            val row = songRow(
                this@PlaylistActivity,
                song,
                index = position,
                active = active,
                selectionMode = selectionMode,
                selected = selectedIds.contains(song.id),
                onClick = {
                    if (selectionMode) toggleSelection(song) else playAt(song)
                },
                onLongClick = {
                    if (selectionMode) toggleSelection(song) else enterSelection(song)
                },
                onDownload = if (!selectionMode) {
                    {
                        GlassQualitySheet.show(this@PlaylistActivity, "下载 · ${song.name}", Store.quality) { q ->
                            Haptics.tap()
                            Downloads.requestDownload(this@PlaylistActivity, song, q.key)
                        }
                    }
                } else null,
                onMore = if (!selectionMode) {
                    {
                        SongActions.show(this@PlaylistActivity, song) {
                            adapter?.notifyDataSetChanged()
                        }
                    }
                } else null,
            ).apply {
                background = UI.rippleBg(if (active) C.RED_SOFT else Color.TRANSPARENT, 18, 0x10111111)
            }
            val tile = glassPanel(18)
            tile.addView(row, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            val wrap = FrameLayout(this@PlaylistActivity).apply {
                setPadding(0, 0, 0, UI.dp(8))
            }
            wrap.addView(tile, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            wrap.layoutParams = android.widget.AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            return wrap
        }
    }
}
