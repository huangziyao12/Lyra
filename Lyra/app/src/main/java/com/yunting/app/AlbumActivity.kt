package com.yunting.app

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

class AlbumActivity : Activity() {
    private var albumId = 0L
    private var lastOrientation = Configuration.ORIENTATION_PORTRAIT
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UI.statusBar(this)
        lastOrientation = resources.configuration.orientation
        albumId = intent.getLongExtra("id", 0L)
        if (albumId <= 0L) {
            finish()
            return
        }
        val land = UI.isLandscape(this)
        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                C.pageGradient(),
            )
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        body = UI.column(this).apply {
            setPadding(
                if (land) UI.dp(72) else UI.dp(18),
                UI.dp(if (land) 10 else 16),
                if (land) UI.dp(72) else UI.dp(18),
                UI.dp(32),
            )
        }
        scroll.addView(body)
        val width = if (land) minOf(resources.displayMetrics.widthPixels, UI.dp(860)) else ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(scroll, FrameLayout.LayoutParams(
            width,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER_HORIZONTAL,
        ))
        setContentView(root)
        renderLoading()
        load()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation
            recreate()
        }
    }

    private fun toolbar(title: String) {
        val row = UI.row(this)
        row.addView(UI.iconButton(this, Icon.BACK, C.TEXT, 22, 40) { finish() })
        row.addView(UI.text(this, title, 16f, C.TEXT, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UI.dp(4), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        body.addView(row)
    }

    private fun renderLoading() {
        body.removeAllViews()
        toolbar("专辑")
        body.addView(UI.loading(this, "正在加载专辑…"), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(260),
        ))
    }

    private fun load() {
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.albumDetail(albumId) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                body.removeAllViews()
                result.onSuccess { render(it) }.onFailure {
                    toolbar("专辑")
                    body.addView(UI.empty(this, "专辑加载失败", it.message ?: "请检查网络"))
                }
            }
        }
    }

    private fun render(info: AlbumInfo) {
        toolbar("专辑")
        val header = UI.row(this).apply {
            setPadding(0, UI.dp(16), 0, UI.dp(12))
        }
        header.addView(CoverView(this).apply {
            setRadiusDp(18)
            load(info.cover)
            layoutParams = LinearLayout.LayoutParams(UI.dp(112), UI.dp(112)).apply {
                rightMargin = UI.dp(16)
            }
        })
        val texts = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(UI.text(this, info.name, 21f, C.TEXT, true, maxLines = 3))
        texts.addView(UI.text(this, info.artist, 12f, C.MUTED).apply {
            setPadding(0, UI.dp(6), 0, 0)
        })
        texts.addView(UI.text(this, "${info.songs.size} 首歌曲", 10.5f, C.FAINT).apply {
            setPadding(0, UI.dp(6), 0, 0)
        })
        header.addView(texts)
        body.addView(header)
        if (info.description.isNotBlank()) {
            body.addView(UI.text(this, info.description.replace('\n', ' '), 10.5f, C.FAINT, maxLines = 3).apply {
                setPadding(0, 0, 0, UI.dp(10))
            })
        }
        val playRow = UI.row(this).apply {
            background = UI.rippleBg(C.RED_SOFT, 14, 0x10111111)
            setPadding(UI.dp(12), 0, UI.dp(14), 0)
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(46))
            setOnClickListener {
                if (info.songs.isNotEmpty()) {
                    Haptics.tap()
                    PlayerController.playQueue(info.songs, 0)
                    startActivity(Intent(this@AlbumActivity, PlayerActivity::class.java))
                }
            }
        }
        playRow.addView(UI.icon(this, Icon.PLAY, C.RED, 18))
        playRow.addView(UI.text(this, "播放整张专辑", 13f, C.RED, true).apply {
            setPadding(UI.dp(8), 0, 0, 0)
        })
        body.addView(playRow)
        body.addView(UI.gap(this, 14))
        if (info.songs.isEmpty()) {
            body.addView(UI.empty(this, "暂无歌曲", "网易云没有返回该专辑的歌曲"))
            return
        }
        info.songs.forEachIndexed { index, song ->
            body.addView(songRow(
                this,
                song,
                index = index + 1,
                active = PlayerController.current?.id == song.id,
                onClick = {
                    PlayerController.playQueue(info.songs, index)
                    startActivity(Intent(this, PlayerActivity::class.java))
                },
                onMore = { SongActions.show(this, song) },
            ))
        }
    }
}
