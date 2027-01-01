package com.yunting.app

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

data class GlassMenuEntry(
    val label: String,
    val detail: String = "",
    val selected: Boolean = false,
)

/** 通用液态玻璃操作菜单，用于歌曲「⋯」、播放页菜单、倍速等。 */
object GlassMenuSheet {
    fun show(
        activity: Activity,
        title: String,
        entries: List<GlassMenuEntry>,
        onPick: (Int) -> Unit,
    ) {
        if (activity.isFinishing || entries.isEmpty()) return
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = FrameLayout(activity)
        val scrim = View(activity).apply {
            setBackgroundColor(0x66000000)
            isClickable = true
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        // 弹窗是独立窗口，不能折射 Activity 内容：在玻璃面板正下方放一层同尺寸的主题光晕作为折射源，
        // 深色/浅色下都能呈现真正的液态玻璃，而不是退化成纯色块
        val sheetBackdrop = View(activity).apply {
            background = C.ambientBackdrop(activity)
        }
        val panel = AppGlassView(activity).apply {
            cornerRadius = UI.dp(28).toFloat()
            material = com.example.liquidglass.GlassMaterial.REGULAR
            backdropSource = sheetBackdrop
            enableDynamicBackground = false
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.045f
            bevelWidth = UI.dp(18).toFloat()
            refractionHeight = UI.dp(10).toFloat()
            refractionFalloff = 2.2f
            blurAmount = 0.035f
            saturation = 132f
            enableSensorHighlight = true
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.24f)
            isClickable = true
        }
        val content = UI.column(activity).apply {
            setPadding(UI.dp(18), UI.dp(10), UI.dp(18), UI.dp(12))
        }
        val header = UI.row(activity)
        header.addView(UI.text(activity, title, 18f, C.TEXT, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        })
        header.addView(UI.iconButton(activity, Icon.CLOSE, C.MUTED, 18, 36) { dialog.dismiss() })
        content.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            UI.dp(48),
        ))
        val scroll = ScrollView(activity).apply { isFillViewport = true }
        content.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))
        val list = UI.column(activity)
        scroll.addView(list)
        entries.forEachIndexed { index, entry ->
            val row = UI.row(activity).apply {
                background = UI.rippleBg(
                    if (entry.selected) C.RED_SOFT else Color.TRANSPARENT,
                    14,
                    0x10111111,
                )
                setPadding(UI.dp(12), UI.dp(8), UI.dp(10), UI.dp(8))
                isClickable = true
                setOnClickListener {
                    Haptics.tap()
                    dialog.dismiss()
                    onPick(index)
                }
            }
            val texts = UI.column(activity).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(UI.text(
                activity,
                entry.label,
                14f,
                if (entry.selected) C.RED else C.TEXT,
                entry.selected,
            ))
            if (entry.detail.isNotBlank()) {
                texts.addView(UI.text(activity, entry.detail, 10.5f, C.MUTED).apply {
                    setPadding(0, UI.dp(3), 0, 0)
                })
            }
            row.addView(texts)
            if (entry.selected) row.addView(UI.icon(activity, Icon.CHECK, C.RED, 18))
            list.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UI.dp(if (entry.detail.isBlank()) 50 else 58),
            ).apply { bottomMargin = UI.dp(2) })
        }
        panel.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        val land = UI.isLandscape(activity)
        val dm = activity.resources.displayMetrics
        val panelHeight = if (land) {
            minOf(UI.dp(540), (dm.heightPixels * 0.86f).toInt())
        } else {
            minOf(UI.dp(440), (dm.heightPixels * 0.62f).toInt())
        }
        val panelLp = FrameLayout.LayoutParams(
            if (land) minOf(dm.widthPixels - UI.dp(20), UI.dp(520)) else ViewGroup.LayoutParams.MATCH_PARENT,
            panelHeight,
            if (land) Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL else Gravity.BOTTOM,
        ).apply {
            leftMargin = UI.dp(10)
            rightMargin = UI.dp(10)
            bottomMargin = UI.dp(if (land) 8 else 10)
        }
        root.addView(sheetBackdrop, FrameLayout.LayoutParams(panelLp))
        root.addView(panel, panelLp)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0f)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(0)
        }
        dialog.setOnShowListener {
            panel.alpha = 0f
            panel.translationY = UI.dp(36).toFloat()
            panel.animate().alpha(1f).translationY(0f).setDuration(170L).start()
        }
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }
}
