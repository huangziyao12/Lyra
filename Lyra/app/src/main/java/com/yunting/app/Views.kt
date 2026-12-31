package com.yunting.app

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

fun songRow(
    ctx: Context,
    song: Song,
    index: Int? = null,
    active: Boolean = false,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
): LinearLayout {
    val row = UI.row(ctx).apply {
        background = UI.rippleBg(if (active) C.RED_SOFT else Color.TRANSPARENT, 12, 0x12111111)
        setPadding(UI.dp(6), UI.dp(6), UI.dp(4), UI.dp(6))
        isClickable = true
        isFocusable = true
        setOnClickListener {
            Haptics.tap()
            onClick()
        }
        if (onLongClick != null) {
            setOnLongClickListener {
                Haptics.tick()
                onLongClick()
                true
            }
        }
    }
    if (selectionMode) {
        val check = android.widget.FrameLayout(ctx).apply {
            background = if (selected) UI.round(C.RED, 11) else UI.strokeRound(Color.TRANSPARENT, 11, 1, C.FAINT)
            layoutParams = LinearLayout.LayoutParams(UI.dp(22), UI.dp(22)).apply {
                rightMargin = UI.dp(8)
            }
        }
        if (selected) {
            check.addView(UI.icon(ctx, Icon.CHECK, Color.WHITE, 14), android.widget.FrameLayout.LayoutParams(
                UI.dp(14), UI.dp(14), Gravity.CENTER,
            ))
        }
        row.addView(check)
    } else if (index != null) {
        row.addView(UI.text(ctx, (index + 1).toString(), 12f, if (active) C.RED else C.FAINT).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(UI.dp(26), ViewGroup.LayoutParams.MATCH_PARENT)
        })
    }
    val cover = CoverView(ctx).apply {
        setRadiusDp(8)
        load(song.cover)
        layoutParams = LinearLayout.LayoutParams(UI.dp(46), UI.dp(46)).apply {
            rightMargin = UI.dp(10)
        }
    }
    row.addView(cover)
    val texts = UI.column(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    texts.addView(UI.text(ctx, song.name, 14.5f, if (active) C.RED else C.TEXT, active, maxLines = 1))
    texts.addView(UI.text(
        ctx,
        song.artists + if (song.album.isNotBlank()) " · ${song.album}" else "",
        11.5f,
        C.MUTED,
        maxLines = 1,
    ).apply { setPadding(0, UI.dp(3), 0, 0) })
    row.addView(texts)
    if (!selectionMode && onDownload != null) {
        row.addView(UI.iconButton(ctx, Icon.DOWNLOAD, C.MUTED, 19, 34) {
            Haptics.tap()
            onDownload()
        })
    }
    if (!selectionMode && onMore != null) {
        row.addView(UI.iconButton(ctx, Icon.MORE, C.MUTED, 20, 32) {
            Haptics.tap()
            onMore()
        })
    }
    return row
}

fun playlistRow(
    ctx: Context,
    playlist: Playlist,
    onClick: () -> Unit,
): LinearLayout {
    val row = UI.row(ctx).apply {
        background = UI.rippleBg(Color.TRANSPARENT, 12, 0x12111111)
        setPadding(UI.dp(4), UI.dp(7), UI.dp(8), UI.dp(7))
        isClickable = true
        setOnClickListener {
            Haptics.tap()
            onClick()
        }
    }
    row.addView(CoverView(ctx).apply {
        setRadiusDp(10)
        load(playlist.cover)
        layoutParams = LinearLayout.LayoutParams(UI.dp(54), UI.dp(54)).apply {
            rightMargin = UI.dp(12)
        }
    })
    val texts = UI.column(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    texts.addView(UI.text(ctx, playlist.name, 14.5f, C.TEXT, true, maxLines = 2))
    val meta = buildString {
        append("${playlist.count} 首")
        if (playlist.creator.isNotBlank()) append(" · ${playlist.creator}")
        if (playlist.playCount > 0) append(" · ${formatPlayCount(playlist.playCount)}次播放")
    }
    texts.addView(UI.text(ctx, meta, 11.5f, C.MUTED, maxLines = 1).apply {
        setPadding(0, UI.dp(4), 0, 0)
    })
    row.addView(texts)
    row.addView(UI.icon(ctx, Icon.ARROW, C.FAINT, 18))
    return row
}

fun playlistGridCell(
    ctx: Context,
    playlist: Playlist,
    coverSize: Int,
    onClick: () -> Unit,
): LinearLayout {
    val cell = UI.column(ctx).apply {
        background = UI.rippleBg(Color.TRANSPARENT, 14, 0x12111111)
        isClickable = true
        isFocusable = true
        setOnClickListener {
            Haptics.tap()
            onClick()
        }
    }
    val frame = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverSize)
    }
    frame.addView(CoverView(ctx).apply {
        setRadiusDp(14)
        load(playlist.cover)
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    })
    val badge = UI.text(ctx, "▶ ${formatPlayCount(playlist.playCount)}", 9.5f, Color.WHITE, true).apply {
        setPadding(UI.dp(7), UI.dp(3), UI.dp(7), UI.dp(3))
        background = UI.round(0x70000000, 9)
    }
    frame.addView(badge, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.END or Gravity.BOTTOM,
    ).apply {
        rightMargin = UI.dp(8)
        bottomMargin = UI.dp(8)
    })
    cell.addView(frame)
    cell.addView(UI.text(ctx, playlist.name, 13.5f, C.TEXT, true, maxLines = 2).apply {
        setPadding(UI.dp(2), UI.dp(8), UI.dp(2), 0)
    })
    return cell
}

fun avatarView(ctx: Context, profile: Profile?, sizeDp: Int): FrameLayout {
    val box = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(UI.dp(sizeDp), UI.dp(sizeDp))
        background = UI.round(if (profile == null) C.RED_SOFT else C.SURFACE_2, sizeDp / 2)
    }
    if (profile != null && profile.avatar.isNotBlank()) {
        box.addView(CoverView(ctx).apply {
            setRadiusDp(sizeDp / 2)
            load(profile.avatar)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })
    } else {
        box.addView(UI.icon(ctx, if (profile == null) Icon.USER else Icon.MUSIC, C.RED, (sizeDp * 0.46f).toInt()).apply {
            layoutParams = FrameLayout.LayoutParams(
                (UI.dp(sizeDp) * 0.46f).toInt(),
                (UI.dp(sizeDp) * 0.46f).toInt(),
                Gravity.CENTER,
            )
        })
    }
    return box
}

fun topBar(ctx: Context, title: String, onBack: () -> Unit, action: View? = null): LinearLayout {
    val bar = UI.row(ctx).apply {
        setPadding(UI.dp(4), UI.dp(4), UI.dp(8), UI.dp(4))
    }
    bar.addView(UI.iconButton(ctx, Icon.BACK, C.TEXT, 24, 44) { onBack() })
    bar.addView(UI.text(ctx, title, 17f, C.TEXT, true).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    })
    if (action != null) bar.addView(action)
    return bar
}
