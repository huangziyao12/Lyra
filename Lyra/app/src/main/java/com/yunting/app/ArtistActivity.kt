package com.yunting.app

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

class ArtistActivity : Activity() {
    private var artistId = 0L
    private lateinit var body: LinearLayout
    private lateinit var glassSource: View
    private var lastOrientation = Configuration.ORIENTATION_PORTRAIT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UI.statusBar(this)
        lastOrientation = resources.configuration.orientation
        artistId = intent.getLongExtra("id", 0L)
        if (artistId <= 0L) {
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
        glassSource = body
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
        toolbar("歌手")
        body.addView(UI.loading(this, "正在加载歌手…"), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(260),
        ))
    }

    private fun load() {
        NeteaseApi.executor.execute {
            val result = runCatching { NeteaseApi.artistDetail(artistId) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                body.removeAllViews()
                result.onSuccess { render(it) }.onFailure {
                    toolbar("歌手")
                    body.addView(UI.empty(this, "歌手加载失败", it.message ?: "请检查网络"))
                }
            }
        }
    }

    private fun render(info: ArtistInfo) {
        toolbar("歌手")
        val header = UI.row(this).apply {
            setPadding(0, UI.dp(16), 0, UI.dp(12))
        }
        header.addView(CoverView(this).apply {
            setRadiusDp(22)
            load(info.avatar)
            layoutParams = LinearLayout.LayoutParams(UI.dp(104), UI.dp(104)).apply {
                rightMargin = UI.dp(16)
            }
        })
        val texts = UI.column(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(UI.text(this, info.name, 23f, C.TEXT, true, maxLines = 2))
        texts.addView(UI.text(this, "歌手 · ${info.songs.size} 首热门歌曲", 11f, C.MUTED).apply {
            setPadding(0, UI.dp(6), 0, 0)
        })
        if (info.brief.isNotBlank()) {
            texts.addView(UI.text(this, info.brief.replace('\n', ' '), 10.5f, C.FAINT, maxLines = 4).apply {
                setPadding(0, UI.dp(6), 0, 0)
            })
        }
        header.addView(texts)
        body.addView(header)

        val playRow = UI.row(this).apply {
            background = UI.rippleBg(C.RED_SOFT, 14, 0x10111111)
            setPadding(UI.dp(12), 0, UI.dp(14), 0)
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UI.dp(46))
            setOnClickListener {
                if (info.songs.isNotEmpty()) {
                    Haptics.tap()
                    PlayerController.playQueue(info.songs, 0)
                    startActivity(Intent(this@ArtistActivity, PlayerActivity::class.java))
                }
            }
        }
        playRow.addView(UI.icon(this, Icon.PLAY, C.RED, 18))
        playRow.addView(UI.text(this, "播放热门歌曲", 13f, C.RED, true).apply {
            setPadding(UI.dp(8), 0, 0, 0)
        })
        body.addView(playRow)

        if (info.albums.isNotEmpty()) {
            body.addView(UI.gap(this, 18))
            body.addView(UI.sectionHeader(this, "专辑 · ${info.albums.size}"))
            body.addView(UI.gap(this, 8))
            val albumsScroll = android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    UI.dp(164),
                )
            }
            val albumsRow = UI.row(this)
            info.albums.forEach { album ->
                val card = FrameLayout(this).apply {
                    background = UI.round(C.SURFACE, 18)
                    elevation = UI.dp(1).toFloat()
                    clipToOutline = true
                    isClickable = true
                    setOnClickListener {
                        Haptics.tap()
                        startActivity(
                            Intent(this@ArtistActivity, AlbumActivity::class.java)
                                .putExtra("id", album.id),
                        )
                    }
                    layoutParams = LinearLayout.LayoutParams(UI.dp(116), UI.dp(156)).apply {
                        rightMargin = UI.dp(10)
                    }
                }
                val inner = UI.column(this).apply {
                    setPadding(UI.dp(9), UI.dp(9), UI.dp(9), UI.dp(7))
                }
                inner.addView(CoverView(this).apply {
                    setRadiusDp(12)
                    load(album.cover)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        UI.dp(92),
                    )
                })
                inner.addView(UI.text(this, album.name, 11.5f, C.TEXT, true, maxLines = 1).apply {
                    setPadding(0, UI.dp(5), 0, 0)
                })
                inner.addView(UI.text(this, album.artist, 9.5f, C.MUTED, maxLines = 1))
                card.addView(inner, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ))
                albumsRow.addView(card)
            }
            albumsScroll.addView(albumsRow)
            body.addView(albumsScroll)
        }

        body.addView(UI.gap(this, 18))
        body.addView(UI.sectionHeader(this, "热门歌曲"))
        body.addView(UI.gap(this, 6))
        if (info.songs.isEmpty()) {
            body.addView(UI.empty(this, "暂无歌曲", "网易云没有返回该歌手的歌曲"))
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
