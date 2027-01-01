package com.yunting.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.app.AlertDialog
import android.content.res.Configuration
import android.app.DownloadManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.content.res.ColorStateList
import android.widget.Switch
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.core.content.ContextCompat
import com.example.liquidglass.GlassMaterial
import com.example.liquidglass.LiquidGlassTabBar
import java.util.Calendar

class MainActivity : Activity(), PlayerController.Listener {
    private companion object {
        const val TAB_HOME = 0
        const val TAB_SEARCH = 1
        const val TAB_DOWNLOAD = 2
        const val TAB_MINE = 3
    }

    private lateinit var content: FrameLayout
    /** 固定不滚动的环境背景，专门给滚动页里的液态玻璃卡片做折射源，避免随滚动拉伸变形。 */
    private lateinit var glassBackdrop: View
    private lateinit var miniBar: AppGlassView
    private var navPanel: View? = null
    private val railItems = mutableListOf<Triple<View, IconView, TextView>>()
    private var lastOrientation = Configuration.ORIENTATION_PORTRAIT
    private var syncingTabBar = false
    private lateinit var miniCover: CoverView
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlay: IconView
    private lateinit var miniPlayBox: View
    private var tab = 0

    private var homeView: View? = null
    private var homeGrid: LinearLayout? = null
    private var homeSongs: LinearLayout? = null
    private var homeRefresh: SwipeRefreshLayout? = null
    private var homeUpdatedText: TextView? = null
    private var homeOffset = 0
    private var fmLoading = false
    private var homeLoading = false
    private var homeLoaded = false

    private var searchView: View? = null
    private var searchInput: EditText? = null
    private var searchResults: LinearLayout? = null
    private var searchSeq = 0
    private var searchFilterRow: LinearLayout? = null
    private var searchFilter = "歌曲"
    private var lastSearchResult: SearchResult? = null
    private val searchFilterChips = LinkedHashMap<String, TextView>()
    private val searchFilters = listOf("歌曲", "歌手", "专辑", "歌单")

    private var mineView: View? = null
    private var mineAvatarHost: FrameLayout? = null
    private var mineName: TextView? = null
    private var mineMeta: TextView? = null
    private var minePlaylistHost: LinearLayout? = null
    private var mineCount: TextView? = null
    private var mineFetching = false
    private var minePlaylistsCache: List<Playlist> = emptyList()
    private var mineFetchedAt = 0L
    private var lastLogged = false
    private var downloadView: View? = null
    private var downloadHost: LinearLayout? = null
    private var downloadCount: TextView? = null
    private var downloadSelectionBar: LinearLayout? = null
    private var downloadSelectionCount: TextView? = null
    private var downloadConvertButton: TextView? = null
    private var downloadPauseAllButton: TextView? = null
    private var downloadSelectionMode = false
    private var downloadConverting = false
    /** 下载页分页：0 = 当前下载，1 = 已下载 */
    private var downloadTab = 0
    private var downloadTabCurrent: TextView? = null
    private var downloadTabDone: TextView? = null
    private var downloadPage = 0
    private var downloadRenderSignature = ""
    private var downloadScroll: ScrollView? = null
    private var downloadTopPager: LinearLayout? = null
    private var downloadBottomPager: LinearLayout? = null
    private val downloadSelected = linkedSetOf<Long>()
    private val downloadHandler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UI.statusBar(this)
        lastOrientation = resources.configuration.orientation
        PlayerController.init(this)
        PlayerController.addListener(this)
        lastLogged = Store.isLoggedIn
        buildRoot()
        val initialTab = savedInstanceState?.getInt("tab", TAB_HOME) ?: TAB_HOME
        showTab(initialTab.coerceIn(TAB_HOME, TAB_MINE))
        updateMini()
        if (Build.VERSION.SDK_INT <= 28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 8)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
        }
        UpdateChecker.check(this)
    }

    override fun onResume() {
        super.onResume()
        UpdateChecker.onResume(this)
        LikedSongs.refresh(this)
        val logged = Store.isLoggedIn
        if (logged != lastLogged) {
            lastLogged = logged
            homeView = null
            mineView = null
            minePlaylistsCache = emptyList()
            mineFetchedAt = 0L
            when (tab) {
                TAB_HOME -> showTab(TAB_HOME)
                TAB_MINE -> showTab(TAB_MINE)
            }
        } else if (tab == TAB_MINE && System.currentTimeMillis() - mineFetchedAt > 30_000L) {
            loadMine(force = false)
        }
        updateMini()
        downloadHandler.removeCallbacks(downloadTicker)
        downloadHandler.postDelayed(downloadTicker, 900L)
    }

    override fun onPause() {
        PlayerController.saveSession()
        downloadHandler.removeCallbacks(downloadTicker)
        super.onPause()
    }

    override fun onDestroy() {
        PlayerController.removeListener(this)
        downloadHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation
            // 横竖屏使用不同的导航与内容布局，重建以套用新布局并保留当前 Tab
            recreate()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (tab != TAB_HOME) {
            showTab(TAB_HOME)
        } else {
            super.onBackPressed()
        }
    }

    private fun buildRoot() {
        val land = UI.isLandscape(this)
        val root = FrameLayout(this).apply { background = C.ambientBackdrop(this@MainActivity) }
        glassBackdrop = View(this).apply {
            background = C.ambientBackdrop(this@MainActivity)
        }
        root.addView(glassBackdrop, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        content = FrameLayout(this).apply {
            background = C.ambientBackdrop(this@MainActivity)
            if (land) setPadding(UI.dp(88), 0, 0, 0)
        }
        root.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val bottom = UI.column(this).apply {
            setPadding(
                if (land) UI.dp(4) else UI.dp(12),
                0,
                if (land) UI.dp(8) else UI.dp(12),
                if (land) UI.dp(6) else UI.dp(10),
            )
            clipChildren = false
        }
        miniBar = buildMini()
        miniBar.visibility = View.GONE
        bottom.addView(miniBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(if (land) 58 else 64),
        ).apply {
            bottomMargin = UI.dp(if (land) 6 else 8)
        })
        if (land) {
            val rail = buildLandscapeRail()
            navPanel = rail
            root.addView(rail, FrameLayout.LayoutParams(
                UI.dp(68),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL,
            ).apply {
                leftMargin = UI.dp(10)
            })
        } else {
            navPanel = buildNav()
            bottom.addView(navPanel, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        root.addView(bottom, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ).apply {
            if (land) {
                leftMargin = UI.dp(90)
                rightMargin = UI.dp(6)
                bottomMargin = UI.dp(4)
            }
        })
        setContentView(root)
        miniBar.backdropSource = content
        setNavBackdrop(content)
    }

    /** 横屏左侧液态玻璃导航栏，替代底部横向 Tab，释放纵向空间给内容。 */
    private fun buildLandscapeRail(): View {
        railItems.clear()
        if (!GlassCompat.legacy) {
            // 与竖屏底部导航同一套：玻璃滴可上下拖动选择、松手弹性吸附、透镜放大
            val rail = VerticalTabRail(this).apply {
                cornerRadius = UI.dp(32).toFloat()
                material = GlassMaterial.REGULAR
                backdropSource = content
                enableDynamicBackground = true
                enablePressEffect = false
                enableShadow = false
                enableEdgeHighlight = true
                enableChromaticDispersion = true
                dispersionStrength = 0.06f
                bevelWidth = UI.dp(12).toFloat()
                refractionHeight = UI.dp(7).toFloat()
                refractionFalloff = 2.2f
                blurAmount = 0.04f
                saturation = 132f
                enableSensorHighlight = true
                enableAdaptiveTint = false
                setGlassTint(C.GLASS_TINT, 0.32f)
                selectedTintColor = C.RED
                normalTintColor = C.MUTED
                setTabs(
                    listOf(
                        VerticalTabRail.TabItem(
                            "首页",
                            ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_home),
                        ),
                        VerticalTabRail.TabItem(
                            "搜索",
                            ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_search),
                        ),
                        VerticalTabRail.TabItem(
                            "下载",
                            ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_download),
                        ),
                        VerticalTabRail.TabItem(
                            "我的",
                            ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_user),
                        ),
                    ),
                )
                onTabSelected = { index ->
                    if (!syncingTabBar) showTab(index)
                }
                forceDarkMode(Theme.dark)
            }
            return rail
        }
        // Android 8.1 旧系统回退：普通玻璃底卡片 + 点击项
        val rail = AppGlassView(this).apply {
            cornerRadius = UI.dp(32).toFloat()
            material = GlassMaterial.REGULAR
            backdropSource = content
            enableDynamicBackground = true
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.06f
            bevelWidth = UI.dp(12).toFloat()
            refractionHeight = UI.dp(7).toFloat()
            refractionFalloff = 2.2f
            blurAmount = 0.04f
            saturation = 132f
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.32f)
        }
        val column = UI.column(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(UI.dp(6), UI.dp(10), UI.dp(6), UI.dp(10))
        }
        val tabs = listOf(
            Triple(Icon.HOME, "首页", 0),
            Triple(Icon.SEARCH, "搜索", 1),
            Triple(Icon.DOWNLOAD, "下载", 2),
            Triple(Icon.USER, "我的", 3),
        )
        tabs.forEach { (icon, label, index) ->
            val item = UI.column(this).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, UI.dp(8), 0, UI.dp(6))
                isClickable = true
                setOnClickListener { showTab(index) }
            }
            val iconView = UI.icon(this, icon, C.MUTED, 23)
            item.addView(iconView, LinearLayout.LayoutParams(UI.dp(23), UI.dp(23)))
            val labelView = UI.text(this, label, 9.5f, C.MUTED, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, UI.dp(4), 0, 0)
            }
            item.addView(labelView)
            column.addView(item, LinearLayout.LayoutParams(UI.dp(54), UI.dp(52)))
            if (index < tabs.lastIndex) {
                column.addView(UI.gap(this, 2))
            }
            railItems.add(Triple(item, iconView, labelView))
        }
        rail.addView(column, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        return rail
    }

    private fun buildMini(): AppGlassView {
        val bar = AppGlassView(this).apply {
            cornerRadius = 999f
            material = GlassMaterial.REGULAR
            enableDynamicBackground = true
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.06f
            bevelWidth = UI.dp(16).toFloat()
            refractionHeight = UI.dp(9).toFloat()
            refractionFalloff = 2.2f
            blurAmount = 0.04f
            saturation = 145f
            enableSensorHighlight = true
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.18f)
        }
        val inner = UI.row(this).apply {
            setPadding(UI.dp(8), UI.dp(7), UI.dp(6), UI.dp(7))
        }
        val left = UI.row(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                openPlayer()
            }
        }
        miniCover = CoverView(this).apply {
            setRadiusDp(24)
            layoutParams = LinearLayout.LayoutParams(UI.dp(48), UI.dp(48))
        }
        left.addView(miniCover)
        val texts = UI.column(this).apply {
            setPadding(UI.dp(10), 0, UI.dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        miniTitle = UI.text(this, "", 13.5f, C.TEXT, true, maxLines = 1)
        miniArtist = UI.text(this, "", 10.5f, C.MUTED, maxLines = 1).apply {
            setPadding(0, UI.dp(3), 0, 0)
        }
        texts.addView(miniTitle)
        texts.addView(miniArtist)
        left.addView(texts)
        inner.addView(left)

        miniPlayBox = FrameLayout(this).apply {
            background = UI.rippleBg(Color.TRANSPARENT, 20, 0x18111111)
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                bounce(miniBar)
                PlayerController.toggle()
                updateMini()
            }
            layoutParams = LinearLayout.LayoutParams(UI.dp(40), UI.dp(40))
        }
        miniPlay = UI.icon(this, Icon.PLAY, C.TEXT, 24)
        (miniPlayBox as FrameLayout).addView(miniPlay, FrameLayout.LayoutParams(UI.dp(24), UI.dp(24), Gravity.CENTER))
        inner.addView(miniPlayBox)
        inner.addView(UI.iconButton(this, Icon.NEXT, C.TEXT, 23, 40) {
            Haptics.tap()
            bounce(miniBar)
            PlayerController.next()
        })
        bar.addView(inner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        return bar
    }

    private fun bounce(view: View) {
        view.animate().cancel()
        view.animate().scaleX(0.975f).scaleY(0.975f).setDuration(80L)
            .withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(180L).start()
            }.start()
    }

    private fun setNavBackdrop(view: View) {
        when (val bar = navPanel) {
            is LightTabBar -> bar.backdropSource = view
            is VerticalTabRail -> bar.backdropSource = view
            else -> {}
        }
    }

    private fun setNavIndex(index: Int) {
        when (val bar = navPanel) {
            is LightTabBar -> bar.selectedIndex = index
            is VerticalTabRail -> bar.selectedIndex = index
            is LegacyTabBar -> bar.selectedIndex = index
            else -> {}
        }
        railItems.forEachIndexed { i, (box, icon, label) ->
            val active = i == index
            box.background = if (active) UI.round(C.RED_SOFT, 18) else null
            icon.setColor(if (active) C.RED else C.MUTED)
            label.setTextColor(if (active) C.RED else C.MUTED)
        }
    }

    private fun buildNav(): View {
        if (GlassCompat.legacy) {
            return LegacyTabBar(this).apply {
                selectedTintColor = C.RED
                onTabSelected = { index -> if (!syncingTabBar) showTab(index) }
            }
        }
        val bar = LightTabBar(this).apply {
            cornerRadius = 999f
            material = GlassMaterial.REGULAR
            enableDynamicBackground = true
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.07f
            bevelWidth = UI.dp(16).toFloat()
            refractionHeight = UI.dp(9).toFloat()
            refractionFalloff = 2.2f
            blurAmount = 0.04f
            saturation = 132f
            enableSensorHighlight = true
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.34f)
            selectedTintColor = C.RED
            setTabs(
                listOf(
                    LiquidGlassTabBar.TabItem(
                        "首页",
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_home),
                    ),
                    LiquidGlassTabBar.TabItem(
                        "搜索",
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_search),
                    ),
                    LiquidGlassTabBar.TabItem(
                        "下载",
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_download),
                    ),
                    LiquidGlassTabBar.TabItem(
                        "我的",
                        ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_tab_user),
                    ),
                ),
            )
            onTabSelected = { index ->
                if (!syncingTabBar) {
                    showTab(index)
                }
            }
            if (Theme.dark) forceDarkAppearance() else forceLightAppearance()
        }
        return bar
    }

    private fun showTab(index: Int, focusSearch: Boolean = false) {
        if (index != tab) Haptics.tap()
        tab = index
        content.removeAllViews()
        val view = when (index) {
            TAB_HOME -> homeView ?: buildHome().also { homeView = it }
            TAB_SEARCH -> searchView ?: buildSearch().also { searchView = it }
            TAB_DOWNLOAD -> downloadView ?: buildDownloads().also { downloadView = it }
            else -> mineView ?: buildMine().also { mineView = it }
        }
        val land = UI.isLandscape(this)
        val contentWidth = if (land) {
            val avail = resources.displayMetrics.widthPixels - UI.dp(88)
            minOf(avail, UI.dp(960))
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }
        content.addView(view, FrameLayout.LayoutParams(
            contentWidth,
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (land) Gravity.CENTER_HORIZONTAL else Gravity.START,
        ))
        syncingTabBar = true
        setNavIndex(index)
        syncingTabBar = false
        if (index == TAB_MINE) loadMine(force = false)
        if (index == TAB_DOWNLOAD) renderDownloads()
        if (index == TAB_SEARCH && focusSearch) {
            searchInput?.post {
                searchInput?.requestFocus()
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    // ---------------- 首页 ----------------

    /** 主页液态玻璃卡片：与播放页、导航栏同一套玻璃参数。 */
    private fun glassSurface(
        radiusDp: Int,
        tintColor: Int = C.GLASS_TINT,
        tintAlpha: Float = 0.30f,
        dispersion: Float = 0.05f,
        bevelDp: Int = 12,
        refractionDp: Int = 7,
    ): AppGlassView = AppGlassView(this).apply {
        cornerRadius = UI.dp(radiusDp).toFloat()
        material = GlassMaterial.REGULAR
        // 指向固定背景层而不是会随 ScrollView 滚动的 content：
        // 卡片只折射静态光晕底，滑动/回弹时不会把上一帧的滚动内容拉长变形
        backdropSource = glassBackdrop
        enableDynamicBackground = false
        enablePressEffect = false
        enableShadow = false
        enableEdgeHighlight = true
        enableChromaticDispersion = true
        dispersionStrength = dispersion
        bevelWidth = UI.dp(bevelDp).toFloat()
        refractionHeight = UI.dp(refractionDp).toFloat()
        refractionFalloff = 2.2f
        blurAmount = 0.035f
        saturation = 132f
        enableAdaptiveTint = false
        overLight = !Theme.dark
        setGlassTint(tintColor, tintAlpha)
    }

    private fun buildHome(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = UI.column(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(16), if (UI.isLandscape(this@MainActivity)) UI.dp(84) else UI.dp(158))
        }

        // 顶部问候玻璃卡：问候语 + 标题 + 头像
        val headerCard = glassSurface(26, tintAlpha = 0.26f, dispersion = 0.06f, bevelDp = 14, refractionDp = 8)
        val headerInner = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(14), UI.dp(12), UI.dp(14))
        }
        val titles = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(UI.text(this, greeting(), 11.5f, C.MUTED))
        titles.addView(UI.text(this, "发现好音乐", 25f, C.TEXT, true).apply {
            setPadding(0, UI.dp(3), 0, 0)
        })
        headerInner.addView(titles)
        val avatar = avatarView(this, Store.profile(), 42).apply {
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                showTab(TAB_MINE)
            }
        }
        headerInner.addView(avatar)
        headerCard.addView(headerInner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        body.addView(headerCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        // 搜索胶囊
        val searchPill = glassSurface(999, tintAlpha = 0.24f, dispersion = 0.06f, bevelDp = 10, refractionDp = 6).apply {
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                showTab(1, focusSearch = true)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UI.dp(48),
            ).apply { topMargin = UI.dp(14) }
        }
        val searchInner = UI.row(this).apply {
            setPadding(UI.dp(16), 0, UI.dp(16), 0)
        }
        searchInner.addView(UI.icon(this, Icon.SEARCH, C.RED, 19))
        searchInner.addView(UI.text(this, "搜索歌曲、歌手、专辑、歌单", 13f, C.MUTED).apply {
            setPadding(UI.dp(10), 0, 0, 0)
        })
        searchPill.addView(searchInner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        body.addView(searchPill)

        // 私人 FM 红色液态玻璃卡
        val fmCard = glassSurface(22, tintColor = C.RED, tintAlpha = 0.68f, dispersion = 0.08f, bevelDp = 14, refractionDp = 8).apply {
            isClickable = true
            setOnClickListener { openPrivateFm() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UI.dp(68),
            ).apply { topMargin = UI.dp(14) }
        }
        val fmInner = UI.row(this).apply {
            setPadding(UI.dp(18), UI.dp(12), UI.dp(16), UI.dp(12))
        }
        val fmTexts = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        fmTexts.addView(UI.text(this, "私人 FM", 16f, Color.WHITE, true))
        fmTexts.addView(UI.text(this, "根据你的口味连续推荐，点击直接播放", 10.5f, 0xE6FFFFFF.toInt()).apply {
            setPadding(0, UI.dp(3), 0, 0)
        })
        fmInner.addView(fmTexts)
        val fmPlay = FrameLayout(this).apply {
            background = UI.round(0x33FFFFFF, 19)
            layoutParams = LinearLayout.LayoutParams(UI.dp(38), UI.dp(38))
        }
        fmPlay.addView(UI.icon(this, Icon.PLAY, Color.WHITE, 20), FrameLayout.LayoutParams(
            UI.dp(20), UI.dp(20), Gravity.CENTER,
        ))
        fmInner.addView(fmPlay)
        fmCard.addView(fmInner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        body.addView(fmCard)

        // 听歌识曲玻璃卡
        val recognizeCard = glassSurface(20, tintAlpha = 0.28f, dispersion = 0.05f, bevelDp = 12, refractionDp = 6).apply {
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                startActivity(Intent(this@MainActivity, RecognizeActivity::class.java))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UI.dp(62),
            ).apply { topMargin = UI.dp(12) }
        }
        val recInner = UI.row(this).apply {
            setPadding(UI.dp(14), UI.dp(10), UI.dp(14), UI.dp(10))
        }
        val micBadge = FrameLayout(this).apply {
            background = UI.round(C.RED_SOFT, 19)
            layoutParams = LinearLayout.LayoutParams(UI.dp(38), UI.dp(38))
        }
        micBadge.addView(UI.icon(this, Icon.MIC, C.RED, 20), FrameLayout.LayoutParams(
            UI.dp(20), UI.dp(20), Gravity.CENTER,
        ))
        recInner.addView(micBadge)
        val recTexts = UI.column(this).apply {
            setPadding(UI.dp(11), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        recTexts.addView(UI.text(this, "听歌识曲", 14f, C.TEXT, true))
        recTexts.addView(UI.text(this, "听一段正在播放的音乐，识别歌曲", 10f, C.MUTED).apply {
            setPadding(0, UI.dp(3), 0, 0)
        })
        recInner.addView(recTexts)
        recInner.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        recognizeCard.addView(recInner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        body.addView(recognizeCard)

        // 推荐歌单：标题在外，歌单网格装进一整块液态玻璃面板
        body.addView(UI.gap(this, 22))
        body.addView(UI.sectionHeader(this, "推荐歌单"))
        body.addView(UI.gap(this, 10))
        val playlistPanel = glassSurface(26, tintAlpha = 0.28f, dispersion = 0.05f, bevelDp = 14, refractionDp = 8)
        val playlistInner = UI.column(this).apply {
            setPadding(UI.dp(12), UI.dp(12), UI.dp(12), UI.dp(4))
        }
        homeUpdatedText = UI.text(this, "下拉刷新推荐", 10.5f, C.FAINT).apply {
            setPadding(UI.dp(2), 0, 0, UI.dp(10))
        }
        playlistInner.addView(homeUpdatedText)
        homeGrid = UI.column(this).apply {
            addView(UI.loading(this@MainActivity, "正在挑选好歌单…"))
        }
        playlistInner.addView(homeGrid)
        playlistPanel.addView(playlistInner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        body.addView(playlistPanel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        // 新歌速递：列表装进一整块液态玻璃面板
        body.addView(UI.gap(this, 20))
        body.addView(UI.sectionHeader(this, "新歌速递"))
        body.addView(UI.gap(this, 10))
        val songsPanel = glassSurface(24, tintAlpha = 0.28f, dispersion = 0.04f, bevelDp = 12, refractionDp = 7)
        val songsInner = UI.column(this).apply {
            setPadding(UI.dp(6), UI.dp(6), UI.dp(6), UI.dp(6))
        }
        homeSongs = UI.column(this)
        songsInner.addView(homeSongs)
        songsPanel.addView(songsInner, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        body.addView(songsPanel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))

        body.addView(UI.gap(this, 16))
        body.addView(UI.text(this, "音乐来自网易云 · 仅用于个人学习与试听", 10.5f, C.FAINT).apply {
            gravity = Gravity.CENTER
        })
        scroll.addView(body)
        val refresh = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(C.RED)
            setProgressBackgroundColorSchemeColor(C.SURFACE)
            setOnRefreshListener {
                loadHome(force = true)
            }
            addView(scroll, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            setOnChildScrollUpCallback { _, _ -> scroll.canScrollVertically(-1) }
        }
        homeRefresh = refresh
        loadHome(force = false)
        return refresh
    }

    private fun greeting(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when {
            hour < 5 -> "夜深了，注意休息"
            hour < 9 -> "早上好"
            hour < 12 -> "上午好"
            hour < 14 -> "中午好"
            hour < 18 -> "下午好"
            else -> "晚上好"
        }
    }

    private fun openPrivateFm() {
        if (fmLoading) return
        fmLoading = true
        UI.toast(this, "正在加载私人 FM…")
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.privateFm() }
            runOnUiThread {
                fmLoading = false
                result.onSuccess { songs ->
                    if (songs.isEmpty()) {
                        UI.toast(this, "私人 FM 暂时没有歌曲，请稍后再试")
                    } else {
                        Haptics.success()
                        PlayerController.playQueue(songs, 0)
                        startActivity(Intent(this, PlayerActivity::class.java))
                    }
                }.onFailure {
                    UI.toast(this, it.message ?: "私人 FM 加载失败")
                }
            }
        }
    }

    private fun loadHome(force: Boolean) {
        if (homeLoading) {
            homeRefresh?.isRefreshing = false
            return
        }
        if (!force && homeLoaded) {
            homeRefresh?.isRefreshing = false
            return
        }
        if (force) {
            CacheStore.clearApi()
            homeOffset += 3
        }
        homeLoading = true
        homeGrid?.removeAllViews()
        homeGrid?.addView(UI.loading(this, "正在挑选好歌单…"))
        homeSongs?.removeAllViews()
        NeteaseApi.executor.execute {
            var lists: List<Playlist> = emptyList()
            var songs: List<Song> = emptyList()
            var error: String? = null
            try {
                lists = NeteaseApi.personalizedPlaylists()
                songs = NeteaseApi.newSongs()
            } catch (e: Exception) {
                error = e.message ?: "加载失败"
            }
            runOnUiThread {
                homeLoading = false
                homeRefresh?.isRefreshing = false
                if (isFinishing) return@runOnUiThread
                if (error != null && lists.isEmpty()) {
                    homeLoaded = false
                    homeGrid?.removeAllViews()
                    homeGrid?.addView(UI.empty(this, "歌单加载失败", error))
                    homeGrid?.addView(UI.text(this, "点击重试", 13f, C.RED, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, UI.dp(6), 0, UI.dp(18))
                        isClickable = true
                        setOnClickListener { loadHome(force = true) }
                    })
                    return@runOnUiThread
                }
                homeLoaded = true
                renderHome(lists, songs)
            }
        }
    }

    private fun renderHome(sourceLists: List<Playlist>, sourceSongs: List<Song>) {
        val grid = homeGrid ?: return
        grid.removeAllViews()
        val lists = if (sourceLists.isEmpty()) sourceLists else {
            val off = homeOffset % sourceLists.size
            sourceLists.drop(off) + sourceLists.take(off)
        }
        val songs = if (sourceSongs.isEmpty()) sourceSongs else {
            val off = homeOffset % sourceSongs.size
            sourceSongs.drop(off) + sourceSongs.take(off)
        }
        homeUpdatedText?.text = "更新于 " + android.text.format.DateFormat.format(
            "HH:mm", System.currentTimeMillis(),
        ) + " · 下拉刷新"
        val land = UI.isLandscape(this)
        val availW = resources.displayMetrics.widthPixels - if (land) UI.dp(88) else 0
        val screen = if (land) minOf(availW, UI.dp(960)) else availW
        val columns = if (land) 4 else 2
        val gap = UI.dp(12)
        // 屏幕宽度减去页面左右 16dp、玻璃面板左右 12dp 内边距
        val cover = (screen - UI.dp(56) - gap * (columns - 1)) / columns
        for (chunk in lists.take(16).chunked(columns)) {
            val row = UI.row(this)
            for ((idx, p) in chunk.withIndex()) {
                val cell = playlistGridCell(this, p, cover) { openPlaylist(p) }
                row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = if (idx < columns - 1) gap else 0
                })
            }
            for (i in chunk.size until columns) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply {
                    rightMargin = if (i < columns - 1) gap else 0
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = UI.dp(14) })
        }
        val songBox = homeSongs ?: return
        songBox.removeAllViews()
        songs.take(8).forEachIndexed { i, song ->
            songBox.addView(songRow(
                this,
                song,
                onClick = {
                    PlayerController.playQueue(songs, i)
                    openPlayer()
                },
                onDownload = { promptDownload(song) },
                onMore = { SongActions.show(this, song) },
            ))
            if (i < minOf(songs.size, 8) - 1) {
                songBox.addView(View(this).apply {
                    background = UI.round(C.LINE, 0)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        1,
                    ).apply {
                        leftMargin = UI.dp(56)
                        rightMargin = UI.dp(8)
                    }
                })
            }
        }
    }

    // ---------------- 搜索 ----------------

    private fun buildSearch(): View {
        val root = UI.column(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(16), 0)
        }
        root.addView(UI.text(this, "搜索", 26f, C.TEXT, true))
        root.addView(UI.gap(this, 14))

        val barRow = UI.row(this)
        val bar = UI.row(this).apply {
            background = UI.strokeRound(C.SURFACE, 24, 1, C.LINE)
            setPadding(UI.dp(14), 0, UI.dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(46), 1f)
            elevation = UI.dp(1).toFloat()
        }
        bar.addView(UI.icon(this, Icon.SEARCH, C.FAINT, 18))
        val input = EditText(this).apply {
            hint = "搜索歌曲、歌手、专辑、歌单"
            textSize = 13.5f
            setTextColor(C.TEXT)
            setHintTextColor(C.FAINT)
            background = null
            setPadding(UI.dp(10), 0, UI.dp(4), 0)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    doSearch()
                    true
                } else {
                    false
                }
            }
        }
        searchInput = input
        bar.addView(input)
        barRow.addView(bar)
        barRow.addView(UI.hGap(this, 10))
        val searchBtn = FrameLayout(this).apply {
            background = UI.rippleBg(C.RED, 23, 0x33FFFFFF)
            isClickable = true
            setOnClickListener { doSearch() }
            layoutParams = LinearLayout.LayoutParams(UI.dp(46), UI.dp(46))
        }
        searchBtn.addView(UI.icon(this, Icon.SEARCH, Color.WHITE, 21), FrameLayout.LayoutParams(
            UI.dp(21), UI.dp(21), Gravity.CENTER,
        ))
        barRow.addView(searchBtn)
        root.addView(barRow)
        searchFilterRow = buildSearchFilters()
        searchFilterRow?.visibility = View.GONE
        root.addView(searchFilterRow)
        root.addView(UI.gap(this, 10))

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        searchResults = UI.column(this).apply {
            setPadding(0, 0, 0, if (UI.isLandscape(this@MainActivity)) UI.dp(84) else UI.dp(168))
        }
        scroll.addView(searchResults)
        root.addView(scroll)
        showSearchLanding()
        return root
    }

    private fun showSearchLanding() {
        val host = searchResults ?: return
        searchFilterRow?.visibility = View.GONE
        lastSearchResult = null
        host.removeAllViews()

        fun addChips(words: List<String>) {
            val scroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
            }
            val row = UI.row(this)
            for (word in words) {
                val chip = UI.text(this, word, 12.5f, C.TEXT).apply {
                    background = UI.rippleBg(C.SURFACE, 18, 0x10111111)
                    setPadding(UI.dp(14), UI.dp(8), UI.dp(14), UI.dp(8))
                    isClickable = true
                    setOnClickListener {
                        Haptics.tap()
                        searchInput?.setText(word)
                        searchInput?.setSelection(word.length)
                        doSearch()
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { rightMargin = UI.dp(8) }
                }
                row.addView(chip)
            }
            scroll.addView(row)
            host.addView(scroll)
        }

        val history = Store.searchHistory()
        if (history.isNotEmpty()) {
            val header = UI.row(this).apply {
                setPadding(0, UI.dp(4), 0, UI.dp(10))
            }
            header.addView(UI.text(this, "搜索历史", 15f, C.TEXT, true), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            ))
            header.addView(UI.text(this, "清空", 12f, C.MUTED).apply {
                setPadding(UI.dp(12), UI.dp(2), UI.dp(4), UI.dp(2))
                isClickable = true
                setOnClickListener {
                    Haptics.tap()
                    Store.clearSearchHistory()
                    showSearchLanding()
                }
            })
            host.addView(header)
            addChips(history)
            host.addView(UI.gap(this, 22))
        }

        host.addView(UI.text(this, "热门搜索", 15f, C.TEXT, true).apply {
            setPadding(0, UI.dp(4), 0, UI.dp(10))
        })
        val hot = listOf("周杰伦", "晴天", "陈奕迅", "华语经典", "纯音乐", "林俊杰", "告五人")
        addChips(hot)
        host.addView(UI.gap(this, 28))
        host.addView(UI.text(this, "搜索你喜欢的音乐", 20f, C.TEXT, true))
        host.addView(UI.gap(this, 8))
        host.addView(UI.text(this, "支持歌曲、歌手、专辑与歌单搜索。登录后可查看自己的歌单。", 12.5f, C.MUTED).apply {
            setLineSpacing(0f, 1.3f)
        })
    }

    private fun appVersionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    private fun glassResultCard(height: Int, onClick: () -> Unit): FrameLayout =
        FrameLayout(this).apply {
            background = UI.rippleBg(C.SURFACE, 16, 0x10111111)
            elevation = UI.dp(1).toFloat()
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                onClick()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UI.dp(height),
            ).apply { bottomMargin = UI.dp(7) }
        }

    private fun searchArtistRow(artist: ArtistSummary): View {
        val card = glassResultCard(64) {
            if (artist.id > 0L) {
                startActivity(Intent(this, ArtistActivity::class.java).putExtra("id", artist.id))
            }
        }
        val row = UI.row(this).apply {
            setPadding(UI.dp(9), UI.dp(8), UI.dp(12), UI.dp(8))
        }
        row.addView(CoverView(this).apply {
            setRadiusDp(23)
            load(artist.avatar)
            layoutParams = LinearLayout.LayoutParams(UI.dp(46), UI.dp(46)).apply {
                rightMargin = UI.dp(11)
            }
        })
        val texts = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(UI.text(this, artist.name, 14f, C.TEXT, true, maxLines = 1))
        texts.addView(UI.text(this, "歌手 · ${artist.albumSize} 张专辑", 10f, C.MUTED).apply {
            setPadding(0, UI.dp(3), 0, 0)
        })
        row.addView(texts)
        row.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        card.addView(row, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        return card
    }

    private fun searchAlbumRow(album: AlbumSummary): View {
        val card = glassResultCard(64) {
            if (album.id > 0L) {
                startActivity(Intent(this, AlbumActivity::class.java).putExtra("id", album.id))
            }
        }
        val row = UI.row(this).apply {
            setPadding(UI.dp(9), UI.dp(8), UI.dp(12), UI.dp(8))
        }
        row.addView(CoverView(this).apply {
            setRadiusDp(9)
            load(album.cover)
            layoutParams = LinearLayout.LayoutParams(UI.dp(46), UI.dp(46)).apply {
                rightMargin = UI.dp(11)
            }
        })
        val texts = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(UI.text(this, album.name, 14f, C.TEXT, true, maxLines = 1))
        texts.addView(UI.text(this, "专辑 · ${album.artist}", 10f, C.MUTED, maxLines = 1).apply {
            setPadding(0, UI.dp(3), 0, 0)
        })
        row.addView(texts)
        row.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        card.addView(row, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        return card
    }

    private fun buildSearchFilters(): LinearLayout {
        val row = UI.row(this).apply {
            setPadding(0, UI.dp(2), 0, UI.dp(2))
        }
        for (label in searchFilters) {
            val chip = UI.text(this, label, 12.5f, C.MUTED, true).apply {
                gravity = Gravity.CENTER
                background = UI.rippleBg(C.SURFACE, 18, 0x10111111)
                setPadding(UI.dp(16), 0, UI.dp(16), 0)
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    UI.dp(34),
                ).apply { rightMargin = UI.dp(8) }
                setOnClickListener {
                    Haptics.tap()
                    searchFilter = label
                    renderSearchFilters()
                    lastSearchResult?.let { renderSearchResult(it) }
                }
            }
            searchFilterChips[label] = chip
            row.addView(chip)
        }
        return row
    }

    private fun renderSearchFilters() {
        searchFilterChips.forEach { (label, chip) ->
            val selected = label == searchFilter
            chip.setTextColor(if (selected) Color.WHITE else C.MUTED)
            chip.background = UI.rippleBg(
                if (selected) C.RED else C.SURFACE,
                18,
                0x10111111,
            )
        }
    }

    private fun renderSearchResult(data: SearchResult) {
        val host = searchResults ?: return
        host.removeAllViews()
        when (searchFilter) {
            "歌手" -> {
                if (data.artists.isEmpty()) {
                    host.addView(UI.empty(this, "没有找到歌手", "换个关键词试试"))
                } else {
                    host.addView(UI.text(this, "歌手 · ${data.artists.size}", 15f, C.TEXT, true).apply {
                        setPadding(0, UI.dp(2), 0, UI.dp(8))
                    })
                    data.artists.forEach { host.addView(searchArtistRow(it)) }
                }
            }
            "专辑" -> {
                if (data.albums.isEmpty()) {
                    host.addView(UI.empty(this, "没有找到专辑", "换个关键词试试"))
                } else {
                    host.addView(UI.text(this, "专辑 · ${data.albums.size}", 15f, C.TEXT, true).apply {
                        setPadding(0, UI.dp(2), 0, UI.dp(8))
                    })
                    data.albums.forEach { host.addView(searchAlbumRow(it)) }
                }
            }
            "歌单" -> {
                if (data.playlists.isEmpty()) {
                    host.addView(UI.empty(this, "没有找到歌单", "换个关键词试试"))
                } else {
                    host.addView(UI.text(this, "歌单 · ${data.playlists.size}", 15f, C.TEXT, true).apply {
                        setPadding(0, UI.dp(2), 0, UI.dp(8))
                    })
                    data.playlists.forEach { host.addView(playlistRow(this, it) { openPlaylist(it) }) }
                }
            }
            else -> {
                if (data.songs.isEmpty()) {
                    host.addView(UI.empty(this, "没有找到歌曲", "换个关键词或切到歌手/专辑"))
                } else {
                    host.addView(UI.text(this, "歌曲 · ${data.songs.size}", 15f, C.TEXT, true).apply {
                        setPadding(0, UI.dp(2), 0, UI.dp(6))
                    })
                    data.songs.forEachIndexed { i, song ->
                        host.addView(songRow(
                            this,
                            song,
                            active = PlayerController.current?.id == song.id,
                            onClick = {
                                if (PlayerController.current?.id == song.id &&
                                    PlayerController.current?.name == song.name
                                ) {
                                    openPlayer()
                                } else {
                                    PlayerController.playQueue(data.songs, i)
                                    openPlayer()
                                }
                            },
                            onDownload = { promptDownload(song) },
                            onMore = { SongActions.show(this, song) },
                        ))
                    }
                }
            }
        }
    }

    private fun doSearch() {
        val keyword = searchInput?.text?.toString()?.trim().orEmpty()
        val host = searchResults ?: return
        if (keyword.isBlank()) {
            showSearchLanding()
            return
        }
        Store.addSearchHistory(keyword)
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(searchInput?.windowToken, 0)
        val seq = ++searchSeq
        searchFilterRow?.visibility = View.GONE
        host.removeAllViews()
        host.addView(UI.loading(this, "正在搜索「$keyword」…"))
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.search(keyword) }
            runOnUiThread {
                if (seq != searchSeq || isFinishing) return@runOnUiThread
                host.removeAllViews()
                result.onSuccess { data ->
                    lastSearchResult = data
                    searchFilter = "歌曲"
                    searchFilterRow?.visibility = View.VISIBLE
                    renderSearchFilters()
                    renderSearchResult(data)
                }.onFailure { e ->
                    searchFilterRow?.visibility = View.GONE
                    host.addView(UI.empty(this, "搜索失败", e.message ?: "网络异常"))
                    host.addView(UI.text(this, "重试", 13f, C.RED, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, UI.dp(4), 0, UI.dp(16))
                        isClickable = true
                        setOnClickListener { doSearch() }
                    })
                }
            }
        }
    }

    // ---------------- 我的 ----------------

    private fun buildMine(): View {
        val scroll = ScrollView(this)
        val body = UI.column(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(16), if (UI.isLandscape(this@MainActivity)) UI.dp(84) else UI.dp(168))
        }
        body.addView(UI.text(this, "我的", 26f, C.TEXT, true))
        body.addView(UI.gap(this, 16))
        if (!Store.isLoggedIn) {
            mineAvatarHost = null
            mineName = null
            mineMeta = null
            minePlaylistHost = null
            mineCount = null
            body.addView(loginCard())
            body.addView(UI.gap(this, 22))
            body.addView(historySection())
            body.addView(UI.gap(this, 24))
            body.addView(UI.sectionHeader(this, "设置"))
            body.addView(UI.gap(this, 8))
            body.addView(settingsCard())
            body.addView(UI.gap(this, 24))
            body.addView(UI.text(this, "Lyra ${appVersionName()} · 第三方网易云客户端\n歌曲版权归网易云音乐及版权方所有", 10.5f, C.FAINT).apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.4f)
            })
            return scroll.apply { addView(body) }
        }
        val profile = Store.profile()
        val profileCard = UI.row(this).apply {
            background = UI.round(C.SURFACE, 18)
            setPadding(UI.dp(14), UI.dp(14), UI.dp(10), UI.dp(14))
            elevation = UI.dp(1).toFloat()
        }
        val avatarHost = FrameLayout(this)
        mineAvatarHost = avatarHost
        if (profile != null) {
            avatarHost.addView(avatarView(this, profile, 62))
        } else {
            avatarHost.addView(avatarView(this, null, 62))
        }
        profileCard.addView(avatarHost)
        val texts = UI.column(this).apply {
            setPadding(UI.dp(12), 0, UI.dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        mineName = UI.text(this, profile?.nickname ?: "网易云用户", 18f, C.TEXT, true, maxLines = 1)
        mineMeta = UI.text(this, if (profile != null) "ID：${profile.userId}" else "正在同步资料…", 11f, C.MUTED, maxLines = 1)
        texts.addView(mineName)
        texts.addView(mineMeta)
        if (profile?.signature?.isNotBlank() == true) {
            texts.addView(UI.text(this, profile.signature, 11f, C.FAINT, maxLines = 1).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
        }
        profileCard.addView(texts)
        profileCard.addView(UI.iconButton(this, Icon.LOGOUT, C.MUTED, 21, 40) {
            UI.confirm(this, "退出登录", "退出后不会删除本地下载的歌曲。") {
                Store.logout()
                LikedSongs.clear()
                lastLogged = false
                homeView = null
                mineView = null
                minePlaylistsCache = emptyList()
                mineFetchedAt = 0L
                showTab(TAB_HOME)
            }
        })
        body.addView(profileCard)
        body.addView(UI.gap(this, 22))
        val header = UI.sectionHeader(this, "我的歌单", "＋ 新建") { createPlaylistDialog() }
        mineCount = UI.text(this, "", 11f, C.FAINT)
        header.addView(UI.hGap(this, 6))
        header.addView(mineCount)
        body.addView(header)
        body.addView(UI.gap(this, 4))
        val host = UI.column(this)
        minePlaylistHost = host
        body.addView(host)
        if (minePlaylistsCache.isEmpty()) {
            host.addView(UI.loading(this, "正在同步歌单…"))
        } else {
            renderMinePlaylists(minePlaylistsCache)
        }
        body.addView(UI.gap(this, 22))
        body.addView(historySection())
        body.addView(UI.gap(this, 24))
        body.addView(UI.sectionHeader(this, "设置"))
        body.addView(UI.gap(this, 8))
        body.addView(settingsCard())
        body.addView(UI.gap(this, 24))
        body.addView(UI.text(this, "Lyra ${appVersionName()} · 第三方网易云客户端\n歌曲版权归网易云音乐及版权方所有", 10.5f, C.FAINT).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.4f)
        })
        scroll.addView(body)
        return scroll
    }

    private fun historySection(): View {
        val column = UI.column(this)
        column.addView(UI.sectionHeader(this, "最近播放"))
        column.addView(UI.gap(this, 6))
        val history = HistoryStore.songs()
        if (history.isEmpty()) {
            column.addView(UI.empty(this, "还没有播放记录", "播放过的歌曲会出现在这里"))
            return column
        }
        history.take(10).forEachIndexed { index, song ->
            column.addView(songRow(
                this,
                song,
                active = PlayerController.current?.id == song.id,
                onClick = {
                    if (PlayerController.current?.id == song.id &&
                        PlayerController.current?.name == song.name
                    ) {
                        openPlayer()
                    } else {
                        PlayerController.playQueue(history, index)
                        openPlayer()
                    }
                },
                onMore = { SongActions.show(this, song) },
            ))
        }
        return column
    }

    private fun loginCard(): View {
        val card = UI.column(this).apply {
            background = UI.round(C.RED_SOFT, 20)
            setPadding(UI.dp(20), UI.dp(20), UI.dp(20), UI.dp(20))
        }
        val iconBox = FrameLayout(this).apply {
            background = UI.round(C.RED, 24)
            layoutParams = LinearLayout.LayoutParams(UI.dp(48), UI.dp(48))
        }
        iconBox.addView(UI.icon(this, Icon.USER, Color.WHITE, 24), FrameLayout.LayoutParams(
            UI.dp(24), UI.dp(24), Gravity.CENTER,
        ))
        card.addView(iconBox)
        card.addView(UI.gap(this, 14))
        card.addView(UI.text(this, "登录网易云账号", 20f, C.TEXT, true))
        card.addView(UI.gap(this, 6))
        card.addView(UI.text(this, "同步你的歌单与收藏，解锁会员音质。\n登录信息只保存在本机。", 12f, C.MUTED).apply {
            setLineSpacing(0f, 1.35f)
        })
        card.addView(UI.gap(this, 16))
        val btn = UI.button(this, "立即登录", C.RED, Color.WHITE, 44, 14f, 22)
        btn.layoutParams = LinearLayout.LayoutParams(UI.dp(130), UI.dp(44))
        btn.setOnClickListener {
            Haptics.tap()
            startActivity(Intent(this, LoginActivity::class.java))
        }
        card.addView(btn)
        return card
    }

    private fun settingsSwitch(initial: Boolean, onChange: (Boolean) -> Unit): Switch =
        Switch(this).apply {
            isChecked = initial
            showText = false
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackTintList = ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf(),
                ),
                intArrayOf(C.GREEN, C.SWITCH_OFF),
            )
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }

    private fun settingsCard(): View {
        // 整块设置区使用液态玻璃卡片：折射固定光晕背景层，滚动时不变形
        val card = UI.column(this).apply {
            background = null
            setPadding(0, UI.dp(8), 0, UI.dp(8))
        }
        fun groupLabel(title: String): View = UI.text(this@MainActivity, "●  $title", 11f, C.RED, true).apply {
            setPadding(UI.dp(18), UI.dp(14), UI.dp(16), UI.dp(4))
            letterSpacing = 0.04f
        }
        card.addView(groupLabel("播放与音质"))
        val qualityRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(14), UI.dp(14), UI.dp(14))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                UI.showQualityDialog(this@MainActivity, "默认音质", Store.quality) { q ->
                    Haptics.tap()
                    PlayerController.setQuality(q.key)
                    UI.toast(this@MainActivity, "默认音质已设为${q.label}")
                    mineView = null
                    if (tab == TAB_MINE) showTab(TAB_MINE)
                }
            }
        }
        qualityRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "默认音质", 14.5f, C.TEXT))
            addView(UI.text(this@MainActivity, "切换歌曲与下载时优先使用", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        qualityRow.addView(UI.text(this, qualityOf(Store.quality).label, 12.5f, C.MUTED))
        qualityRow.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        card.addView(qualityRow)
        card.addView(UI.divider(this, 16))

        card.addView(groupLabel("更新与安装"))
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val updateRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(14), UI.dp(14), UI.dp(14))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                UpdateChecker.check(this@MainActivity, manual = true)
            }
        }
        updateRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "检查更新", 14.5f, C.TEXT))
            addView(UI.text(this@MainActivity, "自动检查 GitHub Releases / 蓝奏云最新安装包", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        updateRow.addView(UI.text(this, "v$versionName", 12.5f, C.MUTED))
        updateRow.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        card.addView(updateRow)
        card.addView(UI.divider(this, 16))

        fun updateSourceLabel(mode: String): String = when (mode) {
            "github" -> "GitHub Releases"
            "lanzou" -> "蓝奏云"
            else -> "自动（GitHub + 蓝奏云兜底）"
        }
        val sourceValue = UI.text(this, updateSourceLabel(Store.updateSource), 12.5f, C.MUTED)
        val sourceRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                val modes = listOf("auto", "github", "lanzou")
                GlassMenuSheet.show(
                    this@MainActivity,
                    "更新下载源",
                    listOf(
                        GlassMenuEntry(
                            "自动（推荐）",
                            "GitHub 镜像加速优先，失败自动改用蓝奏云",
                            Store.updateSource == "auto",
                        ),
                        GlassMenuEntry(
                            "GitHub Releases",
                            "只从 GitHub Release 附件下载（镜像加速）",
                            Store.updateSource == "github",
                        ),
                        GlassMenuEntry(
                            "蓝奏云",
                            "自动模拟电脑访问蓝奏云分享目录下载",
                            Store.updateSource == "lanzou",
                        ),
                    ),
                ) { which ->
                    Store.updateSource = modes.getOrElse(which) { "auto" }
                    UpdateChecker.onSourceChanged()
                    sourceValue.text = updateSourceLabel(Store.updateSource)
                    Haptics.tap()
                    UI.toast(this@MainActivity, "更新下载源：${sourceValue.text}")
                }
            }
        }
        sourceRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "更新下载源", 14.5f, C.TEXT))
            addView(UI.text(this@MainActivity, "选择检查更新与下载安装包使用的渠道", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        sourceRow.addView(sourceValue)
        sourceRow.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        card.addView(sourceRow)
        card.addView(UI.divider(this, 16))

        val installValue = UI.text(
            this,
            if (Store.thirdPartyInstaller) "第三方安装器" else "系统安装器",
            12.5f,
            C.MUTED,
        )
        val installRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                GlassMenuSheet.show(
                    this@MainActivity,
                    "更新安装方式",
                    listOf(
                        GlassMenuEntry(
                            "系统安装器",
                            "直接调系统安装界面",
                            !Store.thirdPartyInstaller,
                        ),
                        GlassMenuEntry(
                            "第三方安装器",
                            "下载完分享 APK 给 MT 管理器等",
                            Store.thirdPartyInstaller,
                        ),
                    ),
                ) { which ->
                    Store.thirdPartyInstaller = which == 1
                    installValue.text = if (Store.thirdPartyInstaller) "第三方安装器" else "系统安装器"
                    Haptics.tap()
                    UI.toast(this@MainActivity, "更新安装：${installValue.text}")
                }
            }
        }
        installRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "更新安装", 14.5f, C.TEXT))
            addView(UI.text(this@MainActivity, "系统安装或分享给第三方安装器", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        installRow.addView(installValue)
        installRow.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        card.addView(installRow)

        card.addView(groupLabel("交互与音效"))
        val hapticRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(14), UI.dp(14), UI.dp(14))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
        }
        hapticRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "触感反馈", 14.5f, C.TEXT))
            addView(UI.text(this@MainActivity, "播放、切歌与拖动进度时的线性马达反馈", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val hapticSwitch = settingsSwitch(Haptics.isEnabled) { next ->
            Haptics.setEnabled(next)
            if (next) Haptics.tap()
        }
        hapticRow.addView(hapticSwitch)
        hapticRow.setOnClickListener { hapticSwitch.toggle() }
        card.addView(hapticRow)
        card.addView(UI.divider(this, 16))
        val hapticTestRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                if (!Haptics.isEnabled) {
                    UI.toast(this@MainActivity, "请先开启触感反馈")
                } else if (!Haptics.isAvailable) {
                    UI.toast(this@MainActivity, "未检测到振动马达")
                } else {
                    Haptics.test()
                    UI.toast(this@MainActivity, "已触发测试震动；若无感，请检查系统触感设置")
                }
            }
        }
        hapticTestRow.addView(UI.text(this, "测试触感", 13f, C.MUTED), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
        ))
        hapticTestRow.addView(UI.text(this, "点按测试", 12f, C.RED, true))
        card.addView(hapticTestRow)
        card.addView(UI.divider(this, 16))
        val btRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
        }
        btRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "蓝牙歌词", 14f, C.TEXT))
            addView(UI.text(this@MainActivity, "车载/蓝牙设备显示当前歌词（占用歌手栏）", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val btSwitch = settingsSwitch(Store.btLyrics) { next ->
            Store.btLyrics = next
            Haptics.tap()
            PlayerController.refreshMediaMetadata()
        }
        btRow.addView(btSwitch)
        btRow.setOnClickListener { btSwitch.toggle() }
        card.addView(btRow)
        card.addView(UI.divider(this, 16))
        val effectValue = UI.text(this, Store.soundEffect, 12.5f, C.MUTED)
        val effectRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                if (!SoundEffects.isAvailable()) {
                    UI.toast(this@MainActivity, "当前设备不支持系统音效")
                    return@setOnClickListener
                }
                GlassMenuSheet.show(
                    this@MainActivity,
                    "音效",
                    SoundEffects.presets.map { GlassMenuEntry(it, selected = it == Store.soundEffect) },
                ) { which ->
                    val label = SoundEffects.presets[which]
                    SoundEffects.setPreset(label)
                    effectValue.text = label
                    Haptics.tap()
                }
            }
        }
        effectRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "音效", 14f, C.TEXT))
            addView(UI.text(this@MainActivity, "均衡器与低音增强", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        effectRow.addView(effectValue)
        effectRow.addView(UI.icon(this, Icon.ARROW, C.FAINT, 16))
        card.addView(effectRow)

        card.addView(groupLabel("通知与显示"))
        val notifRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                try {
                    startActivity(
                        android.content.Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                    )
                } catch (_: Exception) {
                    UI.toast(this@MainActivity, "请在系统设置中允许 Lyra 通知")
                }
            }
        }
        notifRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "通知 / 灵动岛", 14f, C.TEXT))
            addView(UI.text(this@MainActivity, "允许通知后显示媒体岛、锁屏与蓝牙控制", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        notifRow.addView(UI.text(this, "系统设置", 12f, C.RED, true))
        card.addView(notifRow)
        card.addView(UI.divider(this, 16))
        val notificationSwitch = settingsSwitch(Store.notificationsEnabled) { next ->
            Store.notificationsEnabled = next
            PlayerController.refreshNotificationSetting()
            Haptics.tap()
            UI.toast(
                this@MainActivity,
                if (next) "播放通知已开启" else "播放通知已关闭，后台播放可能被系统回收",
            )
        }
        val notificationRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener { notificationSwitch.toggle() }
        }
        notificationRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "显示播放通知", 14f, C.TEXT))
            addView(UI.text(this@MainActivity, "关闭后不显示媒体通知与锁屏控制", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        notificationRow.addView(notificationSwitch)
        card.addView(notificationRow)

        card.addView(groupLabel("存储与外观"))
        val cacheValue = UI.text(this, CacheStore.formatSize(CacheStore.sizeBytes()), 12f, C.MUTED)
        val cacheRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener {
                UI.confirm(this@MainActivity, "清除缓存", "清除歌单、歌词、封面图片的本地缓存？") {
                    CacheStore.clear()
                    ImageLoader.clearMemory()
                    cacheValue.text = CacheStore.formatSize(CacheStore.sizeBytes())
                    Haptics.tap()
                    UI.toast(this@MainActivity, "缓存已清除")
                }
            }
        }
        cacheRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "清除缓存", 14f, C.TEXT))
            addView(UI.text(this@MainActivity, "歌单、歌词与封面图片", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        cacheRow.addView(cacheValue)
        card.addView(cacheRow)
        card.addView(UI.divider(this, 16))
        val dirRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(14), UI.dp(14), UI.dp(14))
        }
        dirRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "下载位置", 14.5f, C.TEXT))
            addView(UI.text(this@MainActivity, "Download/云听", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        dirRow.addView(UI.text(this, "系统下载", 12f, C.FAINT))
        card.addView(dirRow)
        card.addView(UI.divider(this, 16))
        val darkSwitch = settingsSwitch(Store.darkMode) { checked ->
            if (Store.darkMode != checked) {
                Store.darkMode = checked
                Theme.dark = checked
                Haptics.tap()
                recreate()
            }
        }
        val darkRow = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(14), UI.dp(12))
            background = UI.rippleBg(Color.TRANSPARENT, 12, 0x10111111)
            isClickable = true
            setOnClickListener { darkSwitch.toggle() }
        }
        darkRow.addView(UI.column(this).apply {
            addView(UI.text(this@MainActivity, "深色模式", 14.5f, C.TEXT))
            addView(UI.text(this@MainActivity, "夜间使用更护眼，降低屏幕亮度刺激", 10.5f, C.MUTED).apply {
                setPadding(0, UI.dp(3), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        darkRow.addView(darkSwitch)
        card.addView(darkRow)
        card.addView(UI.divider(this, 16))
        val about = UI.row(this).apply {
            setPadding(UI.dp(16), UI.dp(14), UI.dp(14), UI.dp(14))
        }
        about.addView(UI.text(this, "关于 Lyra", 14.5f, C.TEXT), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
        ))
        about.addView(UI.text(this, appVersionName().ifBlank { "-" }, 12f, C.FAINT))
        card.addView(about)
        val glass = glassSurface(24, tintAlpha = 0.26f, dispersion = 0.05f, bevelDp = 14, refractionDp = 8)
        glass.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        return glass
    }

    private fun createPlaylistDialog() {
        if (!Store.isLoggedIn) {
            UI.toast(this, "请先登录网易云账号")
            return
        }
        val input = EditText(this).apply {
            hint = "歌单名称"
            textSize = 15f
            setTextColor(C.TEXT)
            setHintTextColor(C.FAINT)
            setPadding(UI.dp(20), UI.dp(8), UI.dp(20), UI.dp(8))
            isSingleLine = true
        }
        val dialog = UI.dialogBuilder(this)
            .setTitle("新建歌单")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("创建", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                if (name.isBlank()) {
                    UI.toast(this, "请输入歌单名称")
                    return@setOnClickListener
                }
                dialog.dismiss()
                UI.toast(this, "正在创建…")
                NeteaseApi.executor.execute {
                    val result = runCatching { NeteaseApi.createPlaylist(name) }
                    runOnUiThread {
                        result.onSuccess { playlist ->
                            Haptics.success()
                            UI.toast(this, "已创建歌单「${playlist?.name ?: name}」")
                            mineFetchedAt = 0L
                            minePlaylistsCache = emptyList()
                            loadMine(force = true)
                        }.onFailure {
                            Haptics.warn()
                            UI.toast(this, it.message ?: "创建歌单失败")
                        }
                    }
                }
            }
            input.requestFocus()
        }
        dialog.show()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun loadMine(force: Boolean) {
        if (!Store.isLoggedIn || mineFetching) return
        if (!force && System.currentTimeMillis() - mineFetchedAt < 30_000L) {
            if (minePlaylistsCache.isNotEmpty()) renderMinePlaylists(minePlaylistsCache)
            return
        }
        mineFetching = true
        NeteaseApi.executor.execute {
            var profile = Store.profile()
            var lists: List<Playlist> = emptyList()
            var error: String? = null
            try {
                val acc = NeteaseApi.account()
                if (acc.profile != null) profile = acc.profile
                if (profile != null) lists = NeteaseApi.userPlaylists(profile.userId)
            } catch (e: Exception) {
                error = e.message
            }
            runOnUiThread {
                mineFetching = false
                if (isFinishing) return@runOnUiThread
                if (!Store.isLoggedIn) return@runOnUiThread
                if (profile != null) {
                    Store.saveProfile(profile)
                    updateMineProfile(profile)
                }
                if (error == null && profile != null) {
                    minePlaylistsCache = lists
                    mineFetchedAt = System.currentTimeMillis()
                    renderMinePlaylists(lists)
                } else if (minePlaylistHost?.childCount == 1 && lists.isEmpty()) {
                    minePlaylistHost?.removeAllViews()
                    minePlaylistHost?.addView(UI.empty(this, "歌单同步失败", error ?: "请检查网络"))
                }
            }
        }
    }

    private fun updateMineProfile(profile: Profile) {
        mineName?.text = profile.nickname
        mineMeta?.text = "ID：${profile.userId}"
        val host = mineAvatarHost ?: return
        host.removeAllViews()
        host.addView(avatarView(this, profile, 62))
    }

    private fun renderMinePlaylists(lists: List<Playlist>) {
        val host = minePlaylistHost ?: return
        host.removeAllViews()
        mineCount?.text = "${lists.size} 个"
        if (lists.isEmpty()) {
            host.addView(UI.empty(this, "还没有歌单", "在网易云 App 里创建歌单后会同步到这里"))
            return
        }
        lists.forEach { p ->
            val item = playlistRow(this, p) { openPlaylist(p) }
            item.background = UI.rippleBg(Color.TRANSPARENT, 18, 0x10111111)
            val tile = glassSurface(20, tintAlpha = 0.24f, dispersion = 0.05f, bevelDp = 12, refractionDp = 6)
            tile.addView(item, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            host.addView(tile, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = UI.dp(10) })
        }
    }

    // ---------------- 下载 ----------------

    private var downloadPumpTick = 0
    private val downloadTicker = object : Runnable {
        override fun run() {
            if (!isFinishing) {
                // 不论当前在哪个页面都持续推进待下载队列，保证切到后台/别的页面也逐个下载
                if (downloadPumpTick++ % 3 == 0) Downloads.pumpQueue(this@MainActivity)
                if (tab == TAB_DOWNLOAD && !downloadSelectionMode && !downloadConverting) {
                    renderDownloads()
                }
            }
            downloadHandler.postDelayed(this, 900L)
        }
    }

    private fun buildDownloads(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = UI.column(this).apply {
            setPadding(UI.dp(16), UI.dp(12), UI.dp(16), if (UI.isLandscape(this@MainActivity)) UI.dp(84) else UI.dp(168))
        }
        body.addView(UI.text(this, "下载", 26f, C.TEXT, true))
        body.addView(UI.text(this, "保存到系统 Download/云听", 11.5f, C.MUTED).apply {
            setPadding(0, UI.dp(5), 0, 0)
        })
        body.addView(UI.gap(this, 18))
        val header = UI.row(this)
        header.addView(UI.text(this, "下载列表", 17f, C.TEXT, true), LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
        ))
        downloadCount = UI.text(this, "", 11f, C.FAINT)
        header.addView(downloadCount)
        body.addView(header)
        body.addView(UI.gap(this, 8))
        // 分页：当前下载 / 已下载
        val tabs = UI.row(this).apply {
            background = UI.round(C.SURFACE_2, 18)
            setPadding(UI.dp(4), UI.dp(4), UI.dp(4), UI.dp(4))
        }
        fun makeTab(label: String, index: Int): TextView = UI.text(this, label, 13f, C.MUTED, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener {
                if (downloadTab != index) {
                    downloadTab = index
                    downloadPage = 0
                    downloadRenderSignature = ""
                    Haptics.tap()
                    renderDownloads()
                }
            }
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(38), 1f)
        }
        val tabCurrent = makeTab("当前下载", 0)
        val tabDone = makeTab("已下载", 1)
        downloadTabCurrent = tabCurrent
        downloadTabDone = tabDone
        tabs.addView(tabCurrent)
        tabs.addView(tabDone)
        body.addView(tabs)
        body.addView(UI.gap(this, 8))
        val tools = UI.row(this)
        downloadPauseAllButton = smallAction("全部暂停") { togglePauseAllDownloads() }
        tools.addView(downloadPauseAllButton)
        tools.addView(smallAction("全部删除") { confirmDeleteAllDownloads() })
        body.addView(tools)
        body.addView(UI.gap(this, 4))
        // 分页条置顶常驻，上一页 / 页码 / 下一页始终可见，不必滑到列表底部
        val topPager = UI.column(this)
        downloadTopPager = topPager
        body.addView(topPager)
        downloadSelectionBar = buildDownloadSelectionBar()
        downloadSelectionBar?.visibility = View.GONE
        body.addView(downloadSelectionBar)
        downloadHost = UI.column(this)
        body.addView(downloadHost)
        val bottomPager = UI.column(this)
        downloadBottomPager = bottomPager
        body.addView(bottomPager)
        downloadScroll = scroll
        scroll.addView(body)
        return scroll
    }

    /** 切换下载列表页码：重建当前页并回到列表顶部。 */
    private fun goDownloadPage(target: Int) {
        if (target == downloadPage || target < 0) return
        downloadPage = target
        downloadRenderSignature = ""
        Haptics.tap()
        renderDownloads()
        downloadScroll?.smoothScrollTo(0, 0)
    }

    /** 填充分页条：上一页 · 当前页码/总页数 · 下一页。 */
    private fun fillDownloadPager(container: LinearLayout?, page: Int, totalPages: Int, total: Int, tabName: String) {
        container ?: return
        container.removeAllViews()
        if (total == 0) return
        val pager = UI.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = UI.round(C.SURFACE_2, 14)
            setPadding(UI.dp(4), UI.dp(3), UI.dp(4), UI.dp(3))
        }
        val prev = UI.text(this, "‹ 上一页", 12.5f, if (page > 0) C.RED else C.FAINT, true).apply {
            gravity = Gravity.CENTER
            isClickable = page > 0
            setOnClickListener { if (page > 0) goDownloadPage(page - 1) }
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(36), 1f)
        }
        val info = UI.text(this, "第 ${page + 1} / $totalPages 页 · $tabName ${total} 条", 11.5f, C.MUTED, true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(36), 1.7f)
        }
        val next = UI.text(this, "下一页 ›", 12.5f, if (page < totalPages - 1) C.RED else C.FAINT, true).apply {
            gravity = Gravity.CENTER
            isClickable = page < totalPages - 1
            setOnClickListener { if (page < totalPages - 1) goDownloadPage(page + 1) }
            layoutParams = LinearLayout.LayoutParams(0, UI.dp(36), 1f)
        }
        pager.addView(prev)
        pager.addView(info)
        pager.addView(next)
        container.addView(pager, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = UI.dp(4); bottomMargin = UI.dp(4) })
    }

    private fun buildDownloadSelectionBar(): LinearLayout {
        val bar = UI.column(this).apply {
            background = UI.round(C.SURFACE_2, 14)
            setPadding(UI.dp(10), UI.dp(6), UI.dp(8), UI.dp(6))
        }
        val row = UI.row(this)
        downloadSelectionCount = UI.text(this, "已选 0 首", 11.5f, C.TEXT, true)
        row.addView(downloadSelectionCount, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
        ))
        row.addView(smallAction("全选") { toggleSelectAllDownloads() })
        row.addView(smallAction("转码 MP3") { convertSelectedDownloads() }.apply {
            downloadConvertButton = this
            setTextColor(C.RED)
        })
        row.addView(smallAction("删除") { deleteSelectedDownloads() }.apply {
            setTextColor(C.RED)
        })
        row.addView(smallAction("取消") { exitDownloadSelection() })
        bar.addView(row)
        return bar
    }

    private fun smallAction(label: String, onClick: () -> Unit): TextView =
        UI.text(this, label, 11f, C.TEXT, true).apply {
            gravity = Gravity.CENTER
            background = UI.rippleBg(C.SURFACE, 14, 0x10111111)
            setPadding(UI.dp(10), 0, UI.dp(10), 0)
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                onClick()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                UI.dp(32),
            ).apply { leftMargin = UI.dp(6) }
        }

    private fun enterDownloadSelection(record: DownloadRecord) {
        downloadSelectionMode = true
        downloadSelected.clear()
        downloadSelected.add(record.id)
        downloadSelectionBar?.visibility = View.VISIBLE
        updateDownloadSelectionUi()
        renderDownloads()
    }

    private fun toggleDownloadSelection(record: DownloadRecord) {
        if (!downloadSelected.add(record.id)) downloadSelected.remove(record.id)
        if (downloadSelected.isEmpty()) {
            exitDownloadSelection()
        } else {
            updateDownloadSelectionUi()
            renderDownloads()
        }
    }

    private fun exitDownloadSelection() {
        downloadSelectionMode = false
        downloadSelected.clear()
        downloadSelectionBar?.visibility = View.GONE
        downloadRenderSignature = ""
        if (downloadHost != null) renderDownloads()
    }

    private fun updateDownloadSelectionUi() {
        downloadSelectionCount?.text = "已选 ${downloadSelected.size} 首"
        downloadConvertButton?.text = if (downloadConverting) "转换中…" else "转码 MP3"
        downloadConvertButton?.alpha = if (downloadConverting) 0.55f else 1f
    }

    private fun toggleSelectAllDownloads() {
        val all = Downloads.records()
        if (downloadSelected.size >= all.size) {
            downloadSelected.clear()
            exitDownloadSelection()
        } else {
            downloadSelected.clear()
            all.forEach { downloadSelected.add(it.id) }
            updateDownloadSelectionUi()
            renderDownloads()
        }
    }

    private fun togglePauseAllDownloads() {
        val records = Downloads.records()
        val hasRunning = records.any { record ->
            if (record.paused) return@any false
            val status = Downloads.status(this, record.id)?.status
            status == DownloadManager.STATUS_RUNNING ||
                status == DownloadManager.STATUS_PENDING ||
                status == DownloadManager.STATUS_PAUSED
        }
        if (hasRunning) {
            Downloads.pauseAll(this) { count ->
                Haptics.tap()
                UI.toast(this, if (count > 0) "已暂停 $count 个下载" else "没有进行中的下载")
                renderDownloads()
            }
        } else {
            Downloads.resumeAll(this) { ok, failed ->
                Haptics.success()
                UI.toast(this, "已开始 $ok 个下载" + if (failed > 0) "，$failed 个失败" else "")
                renderDownloads()
            }
        }
    }

    private fun confirmDeleteAllDownloads() {
        val records = Downloads.records()
        val statusMap = Downloads.statusMap(this)
        val onCurrentTab = downloadTab == 0
        val target = records.filter { r ->
            val done = statusMap[r.id]?.status == DownloadManager.STATUS_SUCCESSFUL
            if (onCurrentTab) !done else done
        }
        val queued = if (onCurrentTab) Downloads.pendingCount() else 0
        if (target.isEmpty() && queued == 0) {
            UI.toast(this, if (onCurrentTab) "当前下载列表是空的" else "已下载列表是空的")
            return
        }
        val tabName = if (onCurrentTab) "当前下载" else "已下载"
        GlassMenuSheet.show(
            this,
            "全部删除 · $tabName",
            listOf(
                GlassMenuEntry("只删除记录", "保留 Download/云听 里的文件${if (queued > 0) "，同时清空排队 $queued 首" else ""}"),
                GlassMenuEntry("同时删除本地文件", "只处理「$tabName」列表里的 ${target.size} 个下载"),
            ),
        ) { which ->
            val deleteFile = which == 1
            if (onCurrentTab) Downloads.clearPendingQueue()
            Downloads.removeRecords(this, target, deleteFile) { count ->
                Haptics.success()
                UI.toast(this, "已删除 $count 个$tabName")
                downloadRenderSignature = ""
                exitDownloadSelection()
            }
        }
    }

    private fun deleteSelectedDownloads() {
        val records = Downloads.records().filter { downloadSelected.contains(it.id) }
        if (records.isEmpty()) {
            UI.toast(this, "请先选择下载")
            return
        }
        GlassMenuSheet.show(
            this,
            "删除已选 · ${records.size} 个",
            listOf(
                GlassMenuEntry("只删除记录", "保留本地文件"),
                GlassMenuEntry("同时删除本地文件", "从 Download/云听 删除 MP3/FLAC"),
            ),
        ) { which ->
            val deleteFile = which == 1
            NeteaseApi.executor.execute {
                records.forEach { Downloads.remove(this, it, deleteFile) }
                runOnUiThread {
                    Haptics.success()
                    UI.toast(this, "已删除 ${records.size} 个下载")
                    exitDownloadSelection()
                }
            }
        }
    }

    private fun convertSelectedDownloads() {
        if (downloadConverting) return
        val completed = Downloads.records().filter { downloadSelected.contains(it.id) }
        if (completed.isEmpty()) {
            UI.toast(this, "请先选择已下载的歌曲")
            return
        }
        downloadConverting = true
        updateDownloadSelectionUi()
        Mp3Converter.convertAll(
            this,
            completed,
            onProgress = { done, total ->
                downloadConvertButton?.text = "转换 $done/$total"
            },
            onFinish = { ok, failed ->
                downloadConverting = false
                Haptics.success()
                UI.toast(this, "MP3 已保存到 Download/云听/mp3（成功 $ok，失败 $failed）")
                exitDownloadSelection()
            },
        )
    }

    private fun renderDownloads() {
        val host = downloadHost ?: return
        val records = Downloads.records()
        val statusMap = Downloads.statusMap(this)
        val entries = records.map { it to statusMap[it.id] }
        val active = entries.filter { it.second?.status != DownloadManager.STATUS_SUCCESSFUL }
        val done = entries.filter { it.second?.status == DownloadManager.STATUS_SUCCESSFUL }
        val queued = Downloads.pendingCount()
        val totalSpeed = Downloads.totalSpeedBps
        val speedLabel = if (totalSpeed > 0L) " · 总速度 ${Downloads.formatSpeed(totalSpeed)}" else ""
        downloadCount?.text = if (records.isEmpty() && queued == 0) "" else "${done.size} 首已完成 · 排队 $queued$speedLabel"
        // 分页样式
        fun styleTab(tab: TextView?, label: String, selected: Boolean) {
            tab ?: return
            tab.text = label
            tab.setTextColor(if (selected) C.RED else C.MUTED)
            tab.background = UI.round(if (selected) C.SURFACE else Color.TRANSPARENT, 14)
        }
        styleTab(downloadTabCurrent, "当前下载 · ${active.size}", downloadTab == 0)
        styleTab(downloadTabDone, "已下载 · ${done.size}", downloadTab == 1)
        val hasRunning = active.any { record ->
            !record.first.paused && (record.second?.status == DownloadManager.STATUS_RUNNING ||
                record.second?.status == DownloadManager.STATUS_PENDING ||
                record.second?.status == DownloadManager.STATUS_PAUSED)
        }
        val hasPaused = records.any { it.paused }
        downloadPauseAllButton?.text = when {
            hasRunning -> "全部暂停"
            hasPaused -> "全部开始"
            else -> "全部暂停"
        }
        // 每页 20 条分页渲染：100+ 下载任务时只创建当前页的视图，避免长列表卡顿
        val shown = if (downloadTab == 0) active else done
        val pageSize = 20
        val totalPages = maxOf(1, (shown.size + pageSize - 1) / pageSize)
        if (downloadPage >= totalPages) downloadPage = totalPages - 1
        if (downloadPage < 0) downloadPage = 0
        val pageStart = downloadPage * pageSize
        val pageItems = shown.subList(pageStart, minOf(pageStart + pageSize, shown.size))
        val sig = buildString {
            append(downloadTab).append('|').append(downloadPage).append('|')
            append(queued).append('|').append(totalSpeed / 1024L).append('|')
            append(downloadSelectionMode).append('|').append(downloadSelected.size).append('|')
            pageItems.forEach { (r, i) ->
                append(r.id).append(':').append(r.paused).append(':')
                    .append(i?.status).append(':').append(i?.progress).append(':')
                    .append(i?.speedBps?.div(1024L)).append(';')
            }
        }
        if (sig == downloadRenderSignature) return
        downloadRenderSignature = sig
        host.removeAllViews()
        downloadTopPager?.removeAllViews()
        downloadBottomPager?.removeAllViews()
        if (records.isEmpty()) {
            host.addView(UI.empty(this, "还没有下载", "在歌曲或歌单里选择音质，下载后会出现在这里"))
            return
        }
        if (downloadTab == 0) {
            if (active.isEmpty()) {
                host.addView(UI.empty(this, "暂无进行中的下载", "点击上方「已下载」查看已完成的歌曲"))
                return
            }
        } else {
            if (done.isEmpty()) {
                host.addView(UI.empty(this, "暂无已下载歌曲", "下载完成的歌曲会出现在这里"))
                return
            }
            val doneHeader = UI.row(this)
            doneHeader.addView(sectionTitle("已下载 · ${done.size}"), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            ))
            doneHeader.addView(UI.text(this, "播放全部", 11.5f, C.RED, true).apply {
                setPadding(UI.dp(10), UI.dp(6), UI.dp(4), UI.dp(6))
                isClickable = true
                setOnClickListener {
                    Haptics.tap()
                    playAllDownloaded()
                }
            })
            host.addView(doneHeader)
        }
        // 顶部与底部各一条分页条：始终显示「上一页 / 第 x / y 页 / 下一页」
        val tabName = if (downloadTab == 0) "当前下载" else "已下载"
        fillDownloadPager(downloadTopPager, downloadPage, totalPages, shown.size, tabName)
        pageItems.forEach { (record, info) -> addDownloadRow(host, record, info) }
        fillDownloadPager(downloadBottomPager, downloadPage, totalPages, shown.size, tabName)
    }

    private fun sectionTitle(text: String): TextView =
        UI.text(this, text, 15f, C.TEXT, true).apply {
            setPadding(UI.dp(4), UI.dp(4), 0, UI.dp(8))
        }

    private fun addDownloadRow(host: LinearLayout, record: DownloadRecord, info: DownloadInfo?) {
        val completed = info?.status == DownloadManager.STATUS_SUCCESSFUL
        val selected = downloadSelected.contains(record.id)
        val row = UI.row(this).apply {
            background = UI.rippleBg(
                if (selected) C.RED_SOFT else C.SURFACE,
                16,
                0x10111111,
            )
            setPadding(UI.dp(8), UI.dp(8), UI.dp(10), UI.dp(8))
            isClickable = true
            setOnClickListener {
                Haptics.tap()
                when {
                    downloadSelectionMode -> toggleDownloadSelection(record)
                    completed -> playDownloaded(record)
                    record.paused -> Downloads.resume(this@MainActivity, record)
                    else -> UI.toast(this@MainActivity, statusText(info).first)
                }
            }
            setOnLongClickListener {
                Haptics.tick()
                if (downloadSelectionMode) toggleDownloadSelection(record) else enterDownloadSelection(record)
                true
            }
        }
        if (downloadSelectionMode) {
            val check = FrameLayout(this).apply {
                background = if (selected) UI.round(C.RED, 11) else UI.strokeRound(Color.TRANSPARENT, 11, 1, C.FAINT)
                layoutParams = LinearLayout.LayoutParams(UI.dp(22), UI.dp(22)).apply {
                    rightMargin = UI.dp(8)
                }
            }
            if (selected) check.addView(UI.icon(this, Icon.CHECK, Color.WHITE, 14), FrameLayout.LayoutParams(
                UI.dp(14), UI.dp(14), Gravity.CENTER,
            ))
            row.addView(check)
        }
        row.addView(CoverView(this).apply {
            setRadiusDp(10)
            load(record.cover)
            layoutParams = LinearLayout.LayoutParams(UI.dp(50), UI.dp(50)).apply {
                rightMargin = UI.dp(11)
            }
        })
        val texts = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(UI.text(this, record.name, 14f, C.TEXT, true, maxLines = 1))
        texts.addView(UI.text(this, record.artists, 11f, C.MUTED, maxLines = 1).apply {
            setPadding(0, UI.dp(3), 0, 0)
        })
        val (status, color) = if (record.paused && !completed) {
            "已暂停" to C.MUTED
        } else {
            statusText(info)
        }
        texts.addView(UI.text(this, "$status · ${record.quality}", 10.5f, color, maxLines = 1).apply {
            setPadding(0, UI.dp(4), 0, 0)
        })
        // 当前下载进度条：仅对未完成且非失败的下载显示
        if (!completed && info?.status != DownloadManager.STATUS_FAILED) {
            val progress = if (info?.status == DownloadManager.STATUS_SUCCESSFUL) 100 else (info?.progress ?: 0).coerceIn(0, 100)
            val bar = android.widget.ProgressBar(
                this,
                null,
                android.R.attr.progressBarStyleHorizontal,
            ).apply {
                max = 100
                this.progress = progress
                progressTintList = ColorStateList.valueOf(if (record.paused) C.FAINT else C.RED)
                progressBackgroundTintList = ColorStateList.valueOf(
                    if (Theme.dark) 0x26FFFFFF else 0x16000000,
                )
                minimumHeight = UI.dp(4)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    UI.dp(4),
                ).apply {
                    topMargin = UI.dp(6)
                    rightMargin = UI.dp(4)
                }
            }
            texts.addView(bar)
        }
        row.addView(texts)
        if (!downloadSelectionMode) {
            if (completed) {
                row.addView(UI.iconButton(this, Icon.DOWNLOAD, C.FAINT, 18, 32) {
                    val song = Song(
                        id = record.songId,
                        name = record.name,
                        artists = record.artists,
                        album = "",
                        cover = record.cover,
                        duration = 0L,
                    )
                    GlassQualitySheet.show(this, "重新下载 · ${record.name}", Store.quality) { q ->
                        Downloads.requestDownload(this, song, q.key)
                    }
                })
            } else if (info?.status == DownloadManager.STATUS_FAILED) {
                row.addView(UI.text(this, "重试", 10.5f, C.RED, true).apply {
                    setPadding(UI.dp(6), UI.dp(8), 0, UI.dp(8))
                    isClickable = true
                    setOnClickListener {
                        Haptics.tap()
                        Downloads.retry(this@MainActivity, record)
                    }
                })
            }
            row.addView(UI.text(this, "移除", 10.5f, C.FAINT).apply {
                setPadding(UI.dp(6), UI.dp(8), 0, UI.dp(8))
                isClickable = true
                setOnClickListener {
                    Haptics.tap()
                    UI.confirm(this@MainActivity, "移除下载记录", "只移除列表记录，不会删除 Download/云听 里的文件。") {
                        Downloads.remove(this@MainActivity, record)
                        renderDownloads()
                    }
                }
            })
        }
        host.addView(row, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = UI.dp(8) })
    }

    private fun playDownloaded(record: DownloadRecord) {
        val raw = Downloads.playable(this)
        if (raw.none { it.record.id == record.id }) {
            UI.toast(this, "没有找到可播放的本地文件")
            return
        }
        val tracks = dedupeDownloaded(raw, record.id)
        val index = tracks.indexOfFirst { it.record.id == record.id }
        if (index < 0) {
            UI.toast(this, "没有找到可播放的本地文件")
            return
        }
        playDownloadedTracks(tracks, index)
    }

    private fun playAllDownloaded() {
        val tracks = dedupeDownloaded(Downloads.playable(this), 0L)
        if (tracks.isEmpty()) {
            UI.toast(this, "还没有可播放的已下载歌曲")
            return
        }
        playDownloadedTracks(tracks, 0)
    }

    /** 同一首歌下载了多个音质时只保留一首；点某条记录时优先使用该条文件。 */
    private fun dedupeDownloaded(
        raw: List<DownloadedSong>,
        preferredRecordId: Long,
    ): List<DownloadedSong> {
        val bySong = LinkedHashMap<Long, DownloadedSong>()
        for (track in raw) {
            val old = bySong[track.song.id]
            if (old == null || track.record.id == preferredRecordId) {
                bySong[track.song.id] = track
            }
        }
        return bySong.values.toList()
    }

    private fun playDownloadedTracks(tracks: List<DownloadedSong>, startIndex: Int) {
        val sources = tracks.associate {
            it.song.id to LocalSource(it.uri, it.qualityKey, it.song.name)
        }
        PlayerController.playQueue(
            tracks.map { it.song },
            startIndex,
            localSourceMap = sources,
        )
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun statusText(info: DownloadInfo?): Pair<String, Int> = when (info?.status) {
        DownloadManager.STATUS_SUCCESSFUL -> "已完成" to C.GREEN
        DownloadManager.STATUS_RUNNING -> {
            val sp = Downloads.formatSpeed(info.speedBps)
            val size = if (info.totalBytes > 0L) {
                String.format(
                    java.util.Locale.US,
                    " · %.1f/%.1f MB",
                    info.bytesDownloaded / 1048576.0,
                    info.totalBytes / 1048576.0,
                )
            } else ""
            ("下载中 ${info.progress}%" + if (sp.isNotEmpty()) " · $sp" else "") + size to C.RED
        }
        DownloadManager.STATUS_PENDING -> "等待下载" to C.MUTED
        DownloadManager.STATUS_PAUSED -> "已暂停" to C.MUTED
        DownloadManager.STATUS_FAILED -> "下载失败" to C.RED
        else -> "文件已移除" to C.FAINT
    }

    // ---------------- 播放与跳转 ----------------

    private fun openPlaylist(p: Playlist) {
        startActivity(Intent(this, PlaylistActivity::class.java).apply {
            putExtra("id", p.id)
            putExtra("name", p.name)
            putExtra("cover", p.cover)
            putExtra("count", p.count)
        })
    }

    private fun openPlayer() {
        if (PlayerController.current == null) return
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun promptDownload(song: Song) {
        GlassQualitySheet.show(this, "下载 · ${song.name}", Store.quality) { q ->
            Haptics.tap()
            Downloads.requestDownload(this, song, q.key)
        }
    }

    private fun updateMini() {
        val song = PlayerController.current
        if (song == null) {
            miniBar.visibility = View.GONE
            return
        }
        miniBar.visibility = View.VISIBLE
        miniCover.load(song.cover)
        miniTitle.text = song.name
        miniArtist.text = when {
            PlayerController.isPreparing -> "正在缓冲… · ${song.artists}"
            PlayerController.lastError.isNotBlank() -> "播放失败 · 点按查看"
            else -> "${song.artists} · ${PlayerController.qualityText}"
        }
        miniPlay.type = if (PlayerController.isPlaying) Icon.PAUSE else Icon.PLAY
    }

    override fun onTrackChanged() = updateMini()
    override fun onPlayStateChanged() = updateMini()
    override fun onProgress() = Unit
    override fun onMessage(message: String) {
        UI.toast(this, message)
    }
}
