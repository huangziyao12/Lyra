package com.yunting.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.example.liquidglass.GlassMaterial
import kotlin.math.min

class PlayerActivity : Activity(), PlayerController.Listener {
    private companion object {
        const val MODE_NONE = 0
        const val MODE_QUALITY = 1
        const val MODE_QUEUE = 2
        const val MODE_ADD = 3
    }

    private lateinit var cover: CoverView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var qualityChip: AppGlassView
    private lateinit var qualityChipText: TextView
    private lateinit var statusText: TextView
    private lateinit var lyricsView: LyricsView
    private lateinit var seekBar: ClimaxSeekBar
    private lateinit var timeCurrent: TextView
    private lateinit var timeTotal: TextView
    private lateinit var playIcon: IconView
    private var seeking = false
    private var lyricsToken = 0
    private var currentSongId: Long = 0L
    private val lyricCache = HashMap<Long, Lyrics>()
    private val chorusCache = HashMap<Long, Pair<Long, Long>?>()
    private var chorusStart = -1L
    private var chorusEnd = -1L
    private var chorusToken = 0
    private lateinit var upperView: View
    private lateinit var overlayHost: FrameLayout
    private lateinit var panelCard: AppGlassView
    private lateinit var panelContent: LinearLayout
    private var overlayMode = MODE_NONE
    private var addSeq = 0
    private lateinit var addInput: EditText
    private lateinit var addResults: LinearLayout
    private lateinit var modeIcon: IconView
    private lateinit var coverFrame: FrameLayout
    private lateinit var vinylView: VinylView
    private lateinit var artHost: FrameLayout
    private lateinit var titleRow: LinearLayout
    private var artColumn: LinearLayout? = null
    private var lastOrientation = Configuration.ORIENTATION_PORTRAIT
    private lateinit var heartIcon: IconView
    private var heartLiked = false
    private var lyricsOnly = false
    private var baseLyricHeight = 0
    private var compactLayout = false
    private var portraitTopPad = 60

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UI.statusBar(this)
        lastOrientation = resources.configuration.orientation
        if (PlayerController.current == null) {
            finish()
            return
        }
        PlayerController.addListener(this)
        buildUi()
        renderSong()
        updateProgress()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation
            recreate()
        }
    }

    override fun onDestroy() {
        LikedSongs.removeListener(likedListener)
        Haptics.stopSeek()
        PlayerController.removeListener(this)
        super.onDestroy()
    }

    override fun onPause() {
        PlayerController.saveSession()
        LikedSongs.removeListener(likedListener)
        Haptics.stopSeek()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        LikedSongs.addListener(likedListener)
        LikedSongs.refresh(this)
        updateHeart()
    }

    private val likedListener: () -> Unit = { runOnUiThread { updateHeart() } }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (::overlayHost.isInitialized && overlayHost.visibility == View.VISIBLE) {
            closePanel()
        } else if (lyricsOnly) {
            toggleLyricsOnly()
        } else {
            finish()
        }
    }

    private fun buildUi() {
        fun gradient(): GradientDrawable = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            C.pageGradient(),
        )
        val root = FrameLayout(this).apply { background = gradient() }
        val dm = resources.displayMetrics
        val heightDp = dm.heightPixels / dm.density
        val widthDp = dm.widthPixels / dm.density
        val landscape = UI.isLandscape(this)
        val square = kotlin.math.abs(widthDp - heightDp) < 28f
        val compact = heightDp < 760f || square
        compactLayout = compact
        val compactControls = widthDp < 340f || landscape
        val modeSize = if (compactControls) 36 else 42
        val sideSize = if (compactControls) 42 else 48
        val playSize = if (compactControls) 54 else 66
        val controlGap = if (compactControls) 4 else 6
        val coverSize = if (landscape) {
            minOf((dm.heightPixels * 0.32f).toInt(), UI.dp(180), (dm.widthPixels * 0.24f).toInt())
                .coerceAtLeast(UI.dp(96))
        } else if (compact) {
            min(dm.widthPixels - UI.dp(96), (dm.heightPixels * 0.21f).toInt())
                .coerceIn(UI.dp(96), UI.dp(170))
        } else {
            min(dm.widthPixels - UI.dp(96), (dm.heightPixels * 0.23f).toInt())
                .coerceIn(UI.dp(150), UI.dp(240))
        }
        // 竖屏歌词区尽量放大；横屏歌词区直接撑满中部内容区，避免上下留白过大
        val lyricHeight = if (landscape) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else if (compact) {
            (dm.heightPixels * 0.20f).toInt().coerceIn(UI.dp(110), UI.dp(152))
        } else {
            (dm.heightPixels * 0.27f).toInt().coerceIn(UI.dp(180), UI.dp(300))
        }
        baseLyricHeight = lyricHeight
        portraitTopPad = if (compact) 54 else 60

        val body = if (landscape) UI.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UI.dp(24), 0, UI.dp(24), 0)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        } else UI.column(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(UI.dp(24), UI.dp(portraitTopPad), UI.dp(24), UI.dp(if (compact) 216 else 8))
        }
        // 播放页整页固定不滚动：横屏用静止容器、竖屏用 FixedScrollView，
        // 避免父容器抢走歌词竖向手势，也避免整页被拖动时玻璃控件底图错位变形
        val upper: ViewGroup = if (landscape) {
            FrameLayout(this).apply {
                background = gradient()
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setPadding(0, UI.dp(50), 0, UI.dp(118))
            }
        } else {
            FixedScrollView(this).apply {
                isFillViewport = true
                background = gradient()
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        }
        artHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(coverSize, coverSize)
        }
        coverFrame = FrameLayout(this).apply {
            background = UI.round(C.SURFACE, 20)
            clipToOutline = true
            elevation = UI.dp(if (landscape) 6 else 9).toFloat()
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        cover = CoverView(this).apply {
            setRadiusDp(20)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        coverFrame.addView(cover)
        artHost.addView(coverFrame)
        vinylView = VinylView(this).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        artHost.addView(vinylView)

        titleRow = UI.row(this)
        val titleCol = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        title = UI.text(this, "", if (landscape) 18f else 21f, C.TEXT, true, maxLines = 2)
        artist = UI.text(this, "", if (landscape) 11f else 12f, C.MUTED, maxLines = 1).apply {
            setPadding(0, UI.dp(5), 0, 0)
        }
        if (landscape) {
            title.gravity = Gravity.CENTER
            artist.gravity = Gravity.CENTER
            titleRow.gravity = Gravity.CENTER
        }
        titleCol.addView(title)
        titleCol.addView(artist)
        titleRow.addView(titleCol)

        lyricsView = LyricsView(this).apply {
            setStatus("歌词加载中…")
            setStyle(Store.lyricScale, Store.lyricTranslation)
            isClickable = true
            setOnClickListener { toggleLyricsOnly() }
        }
        if (landscape) {
            // 横屏双栏：左侧封面与歌曲信息，右侧歌词区撑满整个中部高度，底部控制条压缩为横向 Dock
            val leftCol = UI.column(this).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            artColumn = leftCol
            leftCol.addView(artHost)
            leftCol.addView(UI.gap(this, 12))
            leftCol.addView(titleRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            body.addView(leftCol)
            body.addView(UI.hGap(this, 24))
            lyricsView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.75f)
            body.addView(lyricsView)
        } else {
            artColumn = null
            body.addView(artHost)
            body.addView(UI.gap(this, if (compact) 14 else 18))
            body.addView(titleRow)
            body.addView(UI.gap(this, if (compact) 8 else 10))
            lyricsView.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lyricHeight)
            body.addView(lyricsView)
        }
        upper.addView(body)
        root.addView(upper)
        upperView = upper

        // 顶部悬浮玻璃栏：圆形返回、标题、右上角菜单
        val topContent = UI.row(this)
        topContent.addView(glassIconButton(Icon.BACK, 40) { finish() })
        val titleCenter = FrameLayout(this)
        val titlePill = AppGlassView(this).apply {
            cornerRadius = UI.dp(15).toFloat()
            material = GlassMaterial.REGULAR
            backdropSource = upper
            enableDynamicBackground = true
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.05f
            bevelWidth = UI.dp(8).toFloat()
            refractionHeight = UI.dp(4).toFloat()
            blurAmount = 0.07f
            saturation = 170f
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.30f)
            setPadding(UI.dp(14), 0, UI.dp(14), 0)
        }
        titlePill.addView(UI.text(this, "正在播放", 12.5f, C.TEXT, true).apply {
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            UI.dp(30),
        ))
        titleCenter.addView(titlePill, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            UI.dp(30),
            Gravity.CENTER,
        ))
        topContent.addView(titleCenter, LinearLayout.LayoutParams(0, UI.dp(40), 1f))
        topContent.addView(glassIconButton(Icon.MORE, 40) { showPlayerMenu() })
        topContent.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(40),
        ).apply {
            leftMargin = UI.dp(12)
            rightMargin = UI.dp(12)
            topMargin = UI.dp(8)
        }
        root.addView(topContent)


        // 底部只保留播放控制，去掉整块灰色玻璃底板
        val bottom = UI.column(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(C.FADE_TOP, C.FADE_BOTTOM),
            )
            setPadding(
                if (landscape) UI.dp(28) else UI.dp(18),
                UI.dp(if (landscape) 12 else 26),
                if (landscape) UI.dp(28) else UI.dp(18),
                UI.dp(if (landscape) 8 else 12),
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            )
        }
        seekBar = ClimaxSeekBar(this).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(C.RED)
            progressBackgroundTintList = ColorStateList.valueOf(if (Theme.dark) 0x33FFFFFF else 0x1F000000)
            thumbTintList = ColorStateList.valueOf(C.RED)
            splitTrack = false
            setPadding(UI.dp(10), 0, UI.dp(10), 0)
            thumbOffset = UI.dp(8)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(if (landscape) 26 else 30))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val d = PlayerController.duration
                        timeCurrent.text = formatDuration(d * progress / 1000L)
                    }
                }

                override fun onStartTrackingTouch(bar: SeekBar?) {
                    seeking = true
                    Haptics.startSeek()
                }

                override fun onStopTrackingTouch(bar: SeekBar?) {
                    val d = PlayerController.duration
                    val target = d * (bar?.progress ?: 0) / 1000L
                    PlayerController.seekTo(target)
                    lyricsView.setTime(target)
                    Haptics.stopSeek()
                    Haptics.tap()
                    seeking = false
                }
            })
        }
        bottom.addView(seekBar)
        val times = UI.row(this)
        timeCurrent = UI.text(this, "00:00", 10.5f, C.MUTED)
        timeTotal = UI.text(this, "00:00", 10.5f, C.MUTED)
        times.addView(timeCurrent, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(timeTotal)
        bottom.addView(times)

        // 音质 + 收藏：竖屏放在播放键正上方，横屏放在控制 Dock 左侧
        val qualityRow = UI.row(this).apply {
            gravity = if (landscape) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
            setPadding(if (landscape) UI.dp(4) else 0, UI.dp(if (landscape) 2 else 6), 0, UI.dp(2))
        }
        qualityChip = AppGlassView(this).apply {
            cornerRadius = UI.dp(16).toFloat()
            material = GlassMaterial.REGULAR
            backdropSource = upper
            enableDynamicBackground = false
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = false
            enableChromaticDispersion = false
            blurAmount = 0f
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.98f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UI.dp(32))
            isClickable = true
        }
        val qualityInner = UI.row(this).apply {
            setPadding(UI.dp(12), 0, UI.dp(13), 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        qualityInner.addView(UI.icon(this, Icon.QUALITY, C.RED, 15))
        qualityChipText = UI.text(this, "", 11f, C.RED, true).apply {
            setPadding(UI.dp(6), 0, 0, 0)
        }
        qualityInner.addView(qualityChipText)
        qualityChip.addView(qualityInner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        wirePress(qualityChip, 0.97f) {
            Haptics.tap()
            changeQuality()
        }
        qualityRow.addView(qualityChip)
        qualityRow.addView(UI.hGap(this, 10))
        val heart = glassIconButton(Icon.HEART, 38) { toggleFavorite() }
        heartIcon = heart.getChildAt(heart.childCount - 1) as IconView
        heartIcon.setColor(C.RED)
        qualityRow.addView(heart)
        statusText = UI.text(this, "", 9.5f, C.MUTED).apply {
            gravity = if (landscape) Gravity.START else Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(if (landscape) UI.dp(4) else 0, 0, 0, UI.dp(2))
        }

        val controls = UI.row(this).apply { gravity = Gravity.CENTER }
        val modeButton = glassIconButton(playModeIcon(PlayerController.playMode), modeSize) {
            PlayerController.cyclePlayMode()
            updateModeText()
        }
        modeIcon = modeButton.getChildAt(modeButton.childCount - 1) as IconView
        controls.addView(modeButton)
        controls.addView(UI.hGap(this, controlGap))
        controls.addView(glassIconButton(Icon.PREV, sideSize) {
            Haptics.tap()
            PlayerController.previous()
        })
        controls.addView(UI.hGap(this, controlGap))
        val playBox = AppGlassView(this).apply {
            cornerRadius = 999f
            material = GlassMaterial.REGULAR
            backdropSource = upper
            enableDynamicBackground = true
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.05f
            bevelWidth = UI.dp(10).toFloat()
            refractionHeight = UI.dp(6).toFloat()
            blurAmount = 0.08f
            enableAdaptiveTint = false
            overLight = false
            setGlassTint(C.RED, 0.72f)
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(UI.dp(playSize), UI.dp(playSize))
        }
        wirePress(playBox, 0.92f) {
            Haptics.tap()
            PlayerController.toggle()
            updatePlayIcon()
        }
        playIcon = UI.icon(this, Icon.PLAY, Color.WHITE, if (compactControls) 25 else 29)
        playBox.addView(playIcon, FrameLayout.LayoutParams(
            UI.dp(if (compactControls) 25 else 29),
            UI.dp(if (compactControls) 25 else 29),
            Gravity.CENTER,
        ))
        controls.addView(playBox)
        controls.addView(UI.hGap(this, controlGap))
        controls.addView(glassIconButton(Icon.NEXT, sideSize) {
            Haptics.tap()
            PlayerController.next()
        })
        controls.addView(UI.hGap(this, controlGap))
        controls.addView(glassIconButton(Icon.PLAYLIST, modeSize) {
            Haptics.tap()
            showQueue()
        })
        if (landscape) {
            val dock = UI.row(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, UI.dp(2), 0, 0)
            }
            val metaCol = UI.column(this).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            metaCol.addView(qualityRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            metaCol.addView(statusText, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            dock.addView(metaCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            dock.addView(controls, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            bottom.addView(dock)
        } else {
            bottom.addView(qualityRow)
            bottom.addView(statusText)
            bottom.addView(controls)
        }
        root.addView(bottom)

        buildOverlay(root)
        setContentView(root)
    }

    private fun renderSong() {
        val song = PlayerController.current ?: return
        val previous = currentSongId
        currentSongId = song.id
        cover.load(song.cover)
        vinylView.setCover(song.cover)
        updateThemeViews()
        if (previous != 0L && previous != song.id) {
            vinylView.animateSwitch()
            artHost.animate().alpha(0.35f).setDuration(110L).withEndAction {
                artHost.animate().alpha(1f).setDuration(240L).start()
            }.start()
        }
        title.text = song.name
        updateModeText()
        artist.text = if (song.album.isBlank()) song.artists else "${song.artists} · ${song.album}"
        title.setOnClickListener { openAlbum() }
        artist.setOnClickListener { openArtist() }
        updateHeart()
        qualityChipText.text = if (PlayerController.isPreparing) "加载中" else PlayerController.qualityText
        updatePlayIcon()
        updateStatus()
        loadLyrics(song)
        loadChorus(song)
        updateProgress()
    }

    private fun toggleFavorite() {
        val song = PlayerController.current ?: return
        if (!Store.isLoggedIn) {
            UI.toast(this, "请先登录网易云账号")
            return
        }
        val target = !heartLiked
        Haptics.tap()
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.likeSong(song.id, target) }
            runOnUiThread {
                result.onSuccess {
                    heartLiked = target
                    LikedSongs.setLiked(song.id, target)
                    updateHeart()
                    heartIcon.animate().scaleX(1.25f).scaleY(1.25f).setDuration(120L).withEndAction {
                        heartIcon.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
                    }.start()
                    Haptics.success()
                }.onFailure {
                    UI.toast(this, it.message ?: "收藏失败")
                }
            }
        }
    }

    private fun updateHeart() {
        if (!::heartIcon.isInitialized) return
        val song = PlayerController.current ?: return
        heartLiked = LikedSongs.isLiked(song.id)
        heartIcon.type = if (heartLiked) Icon.HEART_FILLED else Icon.HEART
        heartIcon.setColor(if (heartLiked) C.RED else C.MUTED)
    }

    private fun toggleLyricsOnly() {
        val on = !lyricsOnly
        lyricsOnly = on
        if (UI.isLandscape(this)) {
            val artCol = artColumn
            lyricsView.animate().cancel()
            if (on) {
                // 横屏沉浸歌词：隐藏左侧封面栏，歌词继续撑满整个内容区
                artCol?.visibility = View.GONE
                lyricsView.animate().alpha(0f).setDuration(100L).withEndAction {
                    if (!lyricsOnly) return@withEndAction
                    lyricsView.setLarge(true)
                    lyricsView.alpha = 0f
                    lyricsView.animate().alpha(1f).setDuration(300L).start()
                }.start()
            } else {
                lyricsView.animate().alpha(0f).setDuration(100L).withEndAction {
                    if (lyricsOnly) return@withEndAction
                    lyricsView.setLarge(false)
                    artCol?.visibility = View.VISIBLE
                    lyricsView.alpha = 0f
                    lyricsView.animate().alpha(1f).setDuration(240L).start()
                }.start()
            }
            return
        }
        artHost.animate().cancel()
        titleRow.animate().cancel()
        lyricsView.animate().cancel()
        if (on) {
            artHost.animate().alpha(0f).setDuration(220L).withEndAction {
                if (lyricsOnly) artHost.visibility = View.GONE
            }.start()
            titleRow.animate().alpha(0f).setDuration(180L).withEndAction {
                if (lyricsOnly) titleRow.visibility = View.GONE
            }.start()
            lyricsView.animate().alpha(0f).setDuration(120L).withEndAction {
                if (!lyricsOnly) return@withEndAction
                val expanded = (
                    resources.displayMetrics.heightPixels
                        - UI.dp(portraitTopPad)
                        - UI.dp(212)
                    ).coerceAtLeast(UI.dp(240))
                lyricsView.layoutParams = lyricsView.layoutParams.apply {
                    height = expanded
                }
                lyricsView.requestLayout()
                lyricsView.setLarge(true)
                lyricsView.alpha = 0f
                lyricsView.animate().alpha(1f).setDuration(320L).start()
            }.start()
        } else {
            artHost.visibility = View.VISIBLE
            titleRow.visibility = View.VISIBLE
            artHost.alpha = 0f
            titleRow.alpha = 0f
            artHost.animate().alpha(1f).setDuration(260L).start()
            titleRow.animate().alpha(1f).setDuration(220L).start()
            lyricsView.animate().alpha(0f).setDuration(100L).withEndAction {
                if (lyricsOnly) return@withEndAction
                lyricsView.layoutParams = lyricsView.layoutParams.apply { height = baseLyricHeight }
                lyricsView.requestLayout()
                lyricsView.setLarge(false)
                lyricsView.alpha = 0f
                lyricsView.animate().alpha(1f).setDuration(260L).start()
            }.start()
        }
    }

    private fun openArtist() {
        val id = PlayerController.current?.artistId ?: 0L
        if (id <= 0L) {
            UI.toast(this, "暂无歌手信息")
            return
        }
        startActivity(Intent(this, ArtistActivity::class.java).putExtra("id", id))
    }

    private fun openAlbum() {
        val id = PlayerController.current?.albumId ?: 0L
        if (id <= 0L) {
            UI.toast(this, "暂无专辑信息")
            return
        }
        startActivity(Intent(this, AlbumActivity::class.java).putExtra("id", id))
    }

    private fun modeLabel(mode: String): String = when (mode) {
        "single" -> "单曲循环"
        "shuffle" -> "随机播放"
        else -> "列表循环"
    }

    private fun updateModeText() {
        if (::modeIcon.isInitialized) modeIcon.type = playModeIcon(PlayerController.playMode)
    }

    private fun wirePress(view: View, scale: Float = 0.90f, onClick: () -> Unit) {
        view.setOnClickListener { onClick() }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(scale).scaleY(scale).setDuration(80L).start()
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
                    v.performClick()
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
                    true
                }
                else -> true
            }
        }
    }

    private fun playModeIcon(mode: String): Icon = when (mode) {
        "single" -> Icon.REPEAT_ONE
        "shuffle" -> Icon.SHUFFLE
        else -> Icon.REPEAT
    }

    private fun glassIconButton(icon: Icon, sizeDp: Int, onClick: () -> Unit): AppGlassView {
        val size = UI.dp(sizeDp)
        val view = AppGlassView(this).apply {
            cornerRadius = 999f
            material = GlassMaterial.REGULAR
            backdropSource = upperView
            enableDynamicBackground = false
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.06f
            bevelWidth = UI.dp(9).toFloat()
            refractionHeight = UI.dp(5).toFloat()
            blurAmount = 0.08f
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.28f)
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
        wirePress(view) {
            Haptics.tap()
            onClick()
        }
        view.addView(
            UI.icon(this, icon, C.TEXT, (sizeDp * 0.42f).toInt()),
            FrameLayout.LayoutParams(
                UI.dp((sizeDp * 0.42f).toInt()),
                UI.dp((sizeDp * 0.42f).toInt()),
                Gravity.CENTER,
            ),
        )
        return view
    }

    private fun showPlayerMenu() {
        val song = PlayerController.current ?: return
        GlassMenuSheet.show(
            this,
            "播放菜单",
            listOf(
                GlassMenuEntry(
                    "播放音质",
                    "首选 ${qualityOf(Store.quality).label} · 当前 ${PlayerController.qualityText}",
                ),
                GlassMenuEntry(
                    "歌词显示",
                    "字号${lyricScaleLabel()} · 翻译${if (Store.lyricTranslation) "开" else "关"}",
                ),
                GlassMenuEntry("播放速度", "${PlayerController.playbackSpeed}x"),
                GlassMenuEntry("分享歌曲", song.name),
                GlassMenuEntry("收藏到我喜欢"),
                GlassMenuEntry("添加到歌单", "选择目标歌单"),
                GlassMenuEntry("下载", "选择下载音质"),
                GlassMenuEntry("播放队列", "${PlayerController.queue.size} 首"),
                GlassMenuEntry("查看歌手", song.artists),
                GlassMenuEntry("查看专辑", song.album.ifBlank { "暂无专辑信息" }),
                GlassMenuEntry("音效", Store.soundEffect),
                GlassMenuEntry(
                    "黑胶唱片主题",
                    if (Store.vinylTheme) "已开启，点击切回方封面" else "点击切换到旋转唱片",
                ),
                GlassMenuEntry("睡眠定时", PlayerController.sleepTimerLabel()),
            ),
        ) { which ->
            when (which) {
                0 -> showQualityPanel()
                1 -> showLyricStyleMenu()
                2 -> showSpeedMenu()
                3 -> shareSong(song)
                4 -> SongActions.favorite(this, song)
                5 -> PlaylistPicker.pick(this, listOf(song.id))
                6 -> download()
                7 -> showQueue()
                8 -> openArtist()
                9 -> openAlbum()
                10 -> showSoundEffectMenu()
                11 -> {
                    Store.vinylTheme = !Store.vinylTheme
                    updateThemeViews()
                }
                12 -> showSleepTimerMenu()
            }
        }
    }

    private fun lyricScaleLabel(): String = when {
        Store.lyricScale <= 0.95f -> "小"
        Store.lyricScale <= 1.05f -> "标准"
        Store.lyricScale <= 1.2f -> "大"
        else -> "超大"
    }

    private fun applyLyricStyle() {
        if (::lyricsView.isInitialized) {
            lyricsView.setStyle(Store.lyricScale, Store.lyricTranslation)
        }
    }

    private fun showLyricStyleMenu() {
        val scales = listOf(0.9f, 1f, 1.15f, 1.3f)
        val labels = listOf("小", "标准", "大", "超大")
        val current = scales.indexOfFirst { kotlin.math.abs(Store.lyricScale - it) < 0.02f }.coerceAtLeast(1)
        val entries = scales.mapIndexed { index, _ ->
            GlassMenuEntry(
                "字号：${labels[index]}",
                if (index == 0) "紧凑，一屏显示更多歌词" else if (index == 3) "醒目，适合投屏或远处观看" else "",
                selected = index == current,
            )
        } + GlassMenuEntry(
            "显示翻译",
            if (Store.lyricTranslation) "已开启，有中文翻译时双语显示" else "已关闭，只显示原文歌词",
            selected = Store.lyricTranslation,
        )
        GlassMenuSheet.show(this, "歌词显示", entries) { which ->
            if (which in scales.indices) {
                Store.lyricScale = scales[which]
            } else {
                Store.lyricTranslation = !Store.lyricTranslation
            }
            applyLyricStyle()
            Haptics.tap()
        }
    }

    private fun showSleepTimerMenu() {
        val label = PlayerController.sleepTimerLabel()
        val entries = listOf(
            GlassMenuEntry("关闭", if (label == "关闭") "当前未开启" else "当前：$label", selected = label == "关闭"),
            GlassMenuEntry("15 分钟后暂停", selected = label == "剩余 15 分钟"),
            GlassMenuEntry("30 分钟后暂停", selected = label == "剩余 30 分钟"),
            GlassMenuEntry("60 分钟后暂停", selected = label == "剩余 60 分钟"),
            GlassMenuEntry("播完当前歌曲后暂停", "当前歌曲结束时自动暂停，不再自动切歌", selected = label == "播完当前歌曲"),
        )
        GlassMenuSheet.show(this, "睡眠定时", entries) { which ->
            when (which) {
                0 -> PlayerController.setSleepTimer(null)
                1 -> PlayerController.setSleepTimer(15)
                2 -> PlayerController.setSleepTimer(30)
                3 -> PlayerController.setSleepTimer(60)
                4 -> PlayerController.setSleepTimer(null, atTrackEnd = true)
            }
        }
    }

    private fun showSpeedMenu() {
        val speeds = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        GlassMenuSheet.show(
            this,
            "播放速度",
            speeds.map {
                GlassMenuEntry(
                    if (it == 1f) "1.0x（正常）" else "${it}x",
                    selected = kotlin.math.abs(PlayerController.playbackSpeed - it) < 0.01f,
                )
            },
        ) { which ->
            PlayerController.setPlaybackSpeed(speeds[which])
        }
    }

    private fun showSoundEffectMenu() {
        if (!SoundEffects.isAvailable()) {
            UI.toast(this, "当前设备不支持系统音效")
            return
        }
        GlassMenuSheet.show(
            this,
            "音效",
            SoundEffects.presets.map {
                GlassMenuEntry(it, selected = it == Store.soundEffect)
            },
        ) { which ->
            val label = SoundEffects.presets[which]
            SoundEffects.setPreset(label)
            Haptics.tap()
            UI.toast(this, if (label == "关闭") "音效已关闭" else "音效：$label")
        }
    }

    private fun shareSong(song: Song) {
        val text = "${song.name} - ${song.artists}\nhttps://music.163.com/song?id=${song.id}"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(send, "分享歌曲"))
        } catch (_: Exception) {
            UI.toast(this, "没有可用的分享应用")
        }
    }

    private fun updateThemeViews() {
        if (!::coverFrame.isInitialized || !::vinylView.isInitialized) return
        val vinyl = Store.vinylTheme
        coverFrame.visibility = if (vinyl) View.GONE else View.VISIBLE
        vinylView.visibility = if (vinyl) View.VISIBLE else View.GONE
        vinylView.setPlaying(vinyl && PlayerController.isPlaying)
    }

    private fun updatePlayIcon() {
        playIcon.type = if (PlayerController.isPlaying) Icon.PAUSE else Icon.PLAY
    }

    private fun updateStatus() {
        statusText.text = when {
            PlayerController.isPreparing -> "正在加载音源…"
            PlayerController.lastError.isNotBlank() -> PlayerController.lastError
            PlayerController.trial -> "试听片段"
            else -> ""
        }
        qualityChipText.text = if (PlayerController.isPreparing) "加载中" else PlayerController.qualityText
    }

    private fun updateProgress() {
        val d = PlayerController.duration
        val p = PlayerController.position
        seekBar.setClimax(chorusStart, chorusEnd, d)
        if (!seeking && d > 0) {
            seekBar.progress = ((p * 1000L) / d).toInt().coerceIn(0, 1000)
        }
        timeCurrent.text = formatDuration(p)
        timeTotal.text = formatDuration(if (d > 0) d else PlayerController.current?.duration ?: 0L)
        lyricsView.setTime(p)
    }

    private fun loadLyrics(song: Song) {
        val cached = lyricCache[song.id]
        if (cached != null) {
            lyricsView.setLyrics(cached)
            lyricsView.setTime(PlayerController.position)
            return
        }
        lyricsToken++
        val token = lyricsToken
        lyricsView.setStatus("歌词加载中…")
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.lyrics(song.id) }
            runOnUiThread {
                if (token != lyricsToken || currentSongId != song.id || isFinishing) return@runOnUiThread
                result.onSuccess { lyrics ->
                    lyricCache[song.id] = lyrics
                    if (lyrics.lines.isEmpty()) {
                        lyricsView.setStatus("暂无歌词")
                    } else {
                        lyricsView.setLyrics(lyrics)
                        lyricsView.setTime(PlayerController.position)
                    }
                }.onFailure {
                    lyricsView.setStatus("歌词加载失败")
                }
            }
        }
    }

    private fun buildOverlay(root: FrameLayout) {
        overlayHost = FrameLayout(this).apply { visibility = View.GONE }
        val scrim = View(this).apply {
            setBackgroundColor(0x66000000)
            isClickable = true
            setOnClickListener { closePanel() }
        }
        overlayHost.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        panelCard = AppGlassView(this).apply {
            cornerRadius = UI.dp(28).toFloat()
            material = GlassMaterial.REGULAR
            backdropSource = upperView
            enableDynamicBackground = true
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.07f
            bevelWidth = UI.dp(18).toFloat()
            refractionHeight = UI.dp(10).toFloat()
            refractionFalloff = 2.2f
            blurAmount = 0.12f
            saturation = 155f
            enableSensorHighlight = true
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.24f)
            isClickable = true
        }
        panelContent = UI.column(this).apply {
            setPadding(UI.dp(18), UI.dp(10), UI.dp(18), UI.dp(12))
        }
        panelCard.addView(panelContent, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        overlayHost.addView(panelCard, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            Gravity.BOTTOM,
        ).apply {
            val side = if (UI.isLandscape(this@PlayerActivity)) {
                maxOf(UI.dp(10), (resources.displayMetrics.widthPixels - UI.dp(560)) / 2)
            } else UI.dp(10)
            leftMargin = side
            rightMargin = side
            bottomMargin = UI.dp(10)
        })
        root.addView(overlayHost, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
    }

    private fun panelHeight(): Int {
        val dm = resources.displayMetrics
        return if (UI.isLandscape(this)) {
            min((dm.heightPixels * 0.86f).toInt(), UI.dp(440))
        } else {
            min((dm.heightPixels * 0.62f).toInt(), UI.dp(560))
        }
    }

    private fun showOverlayShell() {
        val wasVisible = overlayHost.visibility == View.VISIBLE
        overlayHost.visibility = View.VISIBLE
        panelCard.layoutParams = (panelCard.layoutParams as FrameLayout.LayoutParams).apply {
            height = panelHeight()
        }
        panelCard.requestLayout()
        if (!wasVisible) {
            overlayHost.alpha = 0f
            overlayHost.animate().alpha(1f).setDuration(150L).start()
            panelCard.post {
                panelCard.translationY = panelCard.height.toFloat()
                panelCard.animate().translationY(0f).setDuration(220L).start()
            }
        }
    }

    private fun closePanel() {
        if (!::overlayHost.isInitialized || overlayHost.visibility != View.VISIBLE) return
        hideKeyboard()
        overlayMode = MODE_NONE
        overlayHost.animate().alpha(0f).setDuration(140L).withEndAction {
            overlayHost.visibility = View.GONE
            panelCard.translationY = 0f
        }.start()
    }

    private fun startPanel(title: String, onBack: (() -> Unit)? = null): LinearLayout {
        panelContent.removeAllViews()
        val header = UI.row(this)
        if (onBack != null) {
            header.addView(UI.iconButton(this, Icon.BACK, C.TEXT, 20, 36) { onBack() })
        }
        header.addView(UI.text(this, title, 18f, C.TEXT, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(UI.iconButton(this, Icon.CLOSE, C.MUTED, 18, 36) { closePanel() })
        panelContent.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(48),
        ))
        val scroll = ScrollView(this).apply { isFillViewport = true }
        panelContent.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))
        val list = UI.column(this).apply {
            setPadding(0, UI.dp(4), 0, UI.dp(4))
        }
        scroll.addView(list, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        return list
    }

    private fun showQualityPanel() {
        val song = PlayerController.current ?: return
        overlayMode = MODE_QUALITY
        showOverlayShell()
        val list = startPanel("切换音质 · 当前 ${PlayerController.qualityText}")
        QUALITIES.forEach { q ->
            val selected = Store.quality == q.key
            val row = UI.row(this).apply {
                background = UI.rippleBg(if (selected) C.RED_SOFT else Color.TRANSPARENT, 14, 0x10111111)
                setPadding(UI.dp(12), UI.dp(7), UI.dp(10), UI.dp(7))
                isClickable = true
                setOnClickListener {
                    Haptics.tap()
                    PlayerController.setQuality(q.key)
                    qualityChipText.text = "切换中…"
                    closePanel()
                }
            }
            val texts = UI.column(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(UI.text(this, q.label, 14.5f, if (selected) C.RED else C.TEXT, selected))
            texts.addView(UI.text(this, q.detail, 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            row.addView(texts)
            if (selected) row.addView(UI.icon(this, Icon.CHECK, C.RED, 19))
            list.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UI.dp(54),
            ).apply { bottomMargin = UI.dp(2) })
        }
    }

    private fun showQueuePanel() {
        overlayMode = MODE_QUEUE
        showOverlayShell()
        val list = startPanel("播放队列 · ${PlayerController.queue.size}")
        if (PlayerController.queue.isEmpty()) {
            list.addView(UI.empty(this, "播放队列是空的", "点下方「添加歌曲」搜索并加入队列"))
        } else {
            PlayerController.queue.forEachIndexed { i, song ->
                val active = i == PlayerController.index
                val row = UI.row(this).apply {
                    background = UI.rippleBg(if (active) C.RED_SOFT else Color.TRANSPARENT, 12, 0x10111111)
                    setPadding(UI.dp(8), UI.dp(6), UI.dp(4), UI.dp(6))
                    isClickable = true
                    setOnClickListener {
                        Haptics.tap()
                        PlayerController.playAt(i)
                        showQueuePanel()
                    }
                }
                row.addView(UI.text(this, (i + 1).toString(), 11f, if (active) C.RED else C.FAINT).apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(UI.dp(26), UI.dp(46))
                })
                row.addView(CoverView(this).apply {
                    setRadiusDp(8)
                    load(song.cover)
                    layoutParams = LinearLayout.LayoutParams(UI.dp(46), UI.dp(46)).apply { rightMargin = UI.dp(10) }
                })
                val texts = UI.column(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                texts.addView(UI.text(this, song.name, 13.5f, if (active) C.RED else C.TEXT, active, maxLines = 1))
                texts.addView(UI.text(this, song.artists, 10.5f, C.MUTED, maxLines = 1).apply {
                    setPadding(0, UI.dp(3), 0, 0)
                })
                row.addView(texts)
                row.addView(UI.iconButton(this, Icon.CLOSE, C.FAINT, 17, 34) {
                    Haptics.tap()
                    PlayerController.removeAt(i)
                })
                list.addView(row)
            }
        }
        val add = UI.button(this, "添加歌曲", C.RED, Color.WHITE, 44, 13.5f, 22).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(44))
            setOnClickListener {
                Haptics.tap()
                showAddPanel()
            }
        }
        panelContent.addView(add, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(44),
        ).apply { topMargin = UI.dp(8) })
    }

    private fun showAddPanel() {
        overlayMode = MODE_ADD
        showOverlayShell()
        panelContent.removeAllViews()
        val header = UI.row(this)
        header.addView(UI.iconButton(this, Icon.BACK, C.TEXT, 20, 36) {
            hideKeyboard()
            showQueuePanel()
        })
        header.addView(UI.text(this, "添加歌曲", 18f, C.TEXT, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(UI.iconButton(this, Icon.CLOSE, C.MUTED, 18, 36) { closePanel() })
        panelContent.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(48),
        ))

        val searchRow = UI.row(this)
        val searchBox = UI.row(this).apply {
            background = UI.strokeRound(C.SURFACE, 20, 1, C.LINE)
            setPadding(UI.dp(12), 0, UI.dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(42), 1f)
        }
        searchBox.addView(UI.icon(this, Icon.SEARCH, C.FAINT, 17))
        addInput = EditText(this).apply {
            hint = "搜索要加入队列的歌曲"
            textSize = 13f
            setTextColor(C.TEXT)
            setHintTextColor(C.FAINT)
            background = null
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(UI.dp(8), 0, UI.dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    searchForQueue()
                    true
                } else false
            }
        }
        searchBox.addView(addInput)
        searchRow.addView(searchBox)
        searchRow.addView(UI.hGap(this, 8))
        searchRow.addView(UI.iconButton(this, Icon.SEARCH, Color.WHITE, 19, 42) {
            searchForQueue()
        }.apply {
            background = UI.rippleBg(C.RED, 21, 0x33FFFFFF)
        })
        panelContent.addView(searchRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(42),
        ).apply { topMargin = UI.dp(2) })

        val scroll = ScrollView(this).apply { isFillViewport = true }
        panelContent.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ).apply { topMargin = UI.dp(8) })
        addResults = UI.column(this)
        scroll.addView(addResults)
        addResults.addView(UI.empty(this, "搜索歌曲加入队列", "也可以从歌单里播放整张队列"))
        addInput.post {
            addInput.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(addInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun searchForQueue() {
        val keyword = addInput.text.toString().trim()
        if (keyword.isBlank()) return
        hideKeyboard()
        val seq = ++addSeq
        addResults.removeAllViews()
        addResults.addView(UI.loading(this, "正在搜索…"))
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.search(keyword) }
            runOnUiThread {
                if (seq != addSeq || isFinishing || overlayMode != MODE_ADD) return@runOnUiThread
                addResults.removeAllViews()
                result.onSuccess { data ->
                    if (data.songs.isEmpty()) {
                        addResults.addView(UI.empty(this, "没有找到歌曲", "换个关键词试试"))
                        return@onSuccess
                    }
                    data.songs.take(30).forEach { song ->
                        val row = UI.row(this).apply {
                            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
                            setPadding(UI.dp(6), UI.dp(6), UI.dp(4), UI.dp(6))
                        }
                        row.addView(CoverView(this).apply {
                            setRadiusDp(8)
                            load(song.cover)
                            layoutParams = LinearLayout.LayoutParams(UI.dp(44), UI.dp(44)).apply { rightMargin = UI.dp(10) }
                        })
                        val texts = UI.column(this).apply {
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        texts.addView(UI.text(this, song.name, 13.5f, C.TEXT, true, maxLines = 1))
                        texts.addView(UI.text(this, song.artists, 10.5f, C.MUTED, maxLines = 1).apply {
                            setPadding(0, UI.dp(3), 0, 0)
                        })
                        row.addView(texts)
                        row.addView(UI.iconButton(this, Icon.PLUS, C.RED, 19, 36) {
                            Haptics.tap()
                            PlayerController.addToQueue(song)
                            UI.toast(this, "已加入播放队列")
                        })
                        addResults.addView(row)
                    }
                }.onFailure { e ->
                    addResults.addView(UI.empty(this, "搜索失败", e.message ?: "网络异常"))
                }
            }
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(currentFocus?.windowToken, 0)
        currentFocus?.clearFocus()
    }

    private fun loadChorus(song: Song) {
        val token = ++chorusToken
        if (chorusCache.containsKey(song.id)) {
            applyChorus(chorusCache[song.id])
            return
        }
        chorusStart = -1L
        chorusEnd = -1L
        seekBar.setClimax(-1L, -1L, 0L)
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.chorus(song.id) }.getOrNull()
            runOnUiThread {
                if (token != chorusToken || currentSongId != song.id || isFinishing) return@runOnUiThread
                chorusCache[song.id] = result
                applyChorus(result)
            }
        }
    }

    private fun applyChorus(value: Pair<Long, Long>?) {
        chorusStart = value?.first ?: -1L
        chorusEnd = value?.second ?: -1L
        seekBar.setClimax(chorusStart, chorusEnd, PlayerController.duration)
    }

    private fun changeQuality() {
        showQualityPanel()
    }

    private fun download() {
        val song = PlayerController.current ?: return
        GlassQualitySheet.show(this, "下载 · ${song.name}", Store.quality) { q ->
            Haptics.tap()
            Downloads.requestDownload(this, song, q.key)
        }
    }

    private fun showQueue() {
        showQueuePanel()
    }

    override fun onTrackChanged() {
        runOnUiThread {
            renderSong()
            if (::overlayHost.isInitialized && overlayHost.visibility == View.VISIBLE &&
                overlayMode == MODE_QUEUE
            ) {
                showQueuePanel()
            }
        }
    }

    override fun onQueueChanged() {
        runOnUiThread {
            if (::overlayHost.isInitialized && overlayHost.visibility == View.VISIBLE &&
                overlayMode == MODE_QUEUE
            ) {
                showQueuePanel()
            }
        }
    }

    override fun onPlayStateChanged() {
        runOnUiThread {
            updatePlayIcon()
            updateStatus()
            updateThemeViews()
        }
    }

    override fun onProgress() {
        runOnUiThread { updateProgress() }
    }

    override fun onMessage(message: String) {
        runOnUiThread {
            updateStatus()
            UI.toast(this, message)
        }
    }
}
