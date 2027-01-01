package com.yunting.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

object Theme {
    @JvmField
    var dark: Boolean = false
}

object C {
    val BG: Int get() = if (Theme.dark) 0xFF0F0F12.toInt() else 0xFFF6F6F8.toInt()
    val SURFACE: Int get() = if (Theme.dark) 0xFF1B1B21.toInt() else 0xFFFFFFFF.toInt()
    val SURFACE_2: Int get() = if (Theme.dark) 0xFF26262D.toInt() else 0xFFF0F0F3.toInt()
    const val RED = 0xFFEC4141.toInt()
    const val RED_DARK = 0xFFD63030.toInt()
    val TEXT: Int get() = if (Theme.dark) 0xFFF2F2F5.toInt() else 0xFF17171A.toInt()
    val MUTED: Int get() = if (Theme.dark) 0xFFA2A2AC.toInt() else 0xFF85858C.toInt()
    val FAINT: Int get() = if (Theme.dark) 0xFF777781.toInt() else 0xFFB0B0B6.toInt()
    val LINE: Int get() = if (Theme.dark) 0x24FFFFFF else 0x14000000
    val RED_SOFT: Int get() = if (Theme.dark) 0xFF3A2225.toInt() else 0xFFFFF0F0.toInt()
    const val GREEN = 0xFF35B57A.toInt()

    /** 页面渐变与玻璃面板在深色下的动态色 */
    val BG_TOP: Int get() = if (Theme.dark) 0xFF0E0E11.toInt() else 0xFFFCFCFD.toInt()
    val BG_BOTTOM: Int get() = if (Theme.dark) 0xFF141418.toInt() else 0xFFF0F0F5.toInt()
    val FADE_TOP: Int get() = if (Theme.dark) 0x00141418 else 0x00F7F7FA
    val FADE_BOTTOM: Int get() = if (Theme.dark) 0xF2141418.toInt() else 0xE6F7F7FA.toInt()
    val GLASS_TINT: Int get() = if (Theme.dark) 0xFF17171C.toInt() else 0xFFFFFFFF.toInt()
    val SWITCH_OFF: Int get() = if (Theme.dark) 0x44FFFFFF else 0x33000000
    val LYRIC_NEAR: Int get() = if (Theme.dark) 0xFFD8D8DE.toInt() else 0xFF5F5F66.toInt()
    val LYRIC_MID: Int get() = if (Theme.dark) 0xFFA8A8B2.toInt() else 0xFF8E8E95.toInt()
    val LYRIC_FAR: Int get() = if (Theme.dark) 0xFF777781.toInt() else 0xFFB6B6BC.toInt()

    fun pageGradient(): IntArray = intArrayOf(BG_TOP, BG_BOTTOM)

    /** 主界面环境背景：柔和底色叠三层彩色光晕，给液态玻璃提供可折射的层次。 */
    fun ambientBackdrop(ctx: Context): Drawable {
        val dm = ctx.resources.displayMetrics
        val radius = maxOf(dm.widthPixels, dm.heightPixels).toFloat() * 0.72f
        fun glow(color: Int, cx: Float, cy: Float, r: Float): GradientDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                colors = intArrayOf(color, Color.TRANSPARENT)
                gradientType = GradientDrawable.RADIAL_GRADIENT
                setGradientCenter(cx, cy)
                setGradientRadius(r)
            }
        val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, pageGradient())
        val layers: Array<Drawable> = if (Theme.dark) arrayOf(
            base,
            glow(0x55B3243A.toInt(), 0.86f, 0.08f, radius),
            glow(0x3A3E46C8.toInt(), 0.06f, 0.58f, radius * 0.85f),
            glow(0x2E6A2E7A.toInt(), 0.92f, 0.88f, radius * 0.80f),
        ) else arrayOf(
            base,
            glow(0x66FF7B8A.toInt(), 0.88f, 0.06f, radius),
            glow(0x4DFFC08A.toInt(), 0.04f, 0.52f, radius * 0.85f),
            glow(0x3D8AA4FF.toInt(), 0.95f, 0.86f, radius * 0.80f),
        )
        return LayerDrawable(layers)
    }
}

object UI {
    fun dp(v: Int): Int = (v * android.content.res.Resources.getSystem().displayMetrics.density).roundToInt()
    fun dp(v: Float): Int = (v * android.content.res.Resources.getSystem().displayMetrics.density).roundToInt()

    /** 是否处于横屏布局（宽明显大于高，避免小尺寸折叠屏误判） */
    fun isLandscape(ctx: Context): Boolean {
        val dm = ctx.resources.displayMetrics
        return dm.widthPixels > dm.heightPixels && dm.widthPixels >= dp(520)
    }

    fun text(
        ctx: Context,
        value: CharSequence,
        size: Float = 14f,
        color: Int = C.TEXT,
        bold: Boolean = false,
        maxLines: Int = Int.MAX_VALUE,
    ): TextView = TextView(ctx).apply {
        text = value
        textSize = size
        setTextColor(color)
        includeFontPadding = false
        this.maxLines = maxLines
        ellipsize = if (maxLines != Int.MAX_VALUE) TextUtils.TruncateAt.END else null
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        setLineSpacing(0f, 1.12f)
    }

    fun icon(ctx: Context, type: Icon, color: Int = C.TEXT, sizeDp: Int = 24): IconView =
        IconView(ctx, type, color, dp(sizeDp))

    fun round(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    fun strokeRound(color: Int, radiusDp: Int, strokeDp: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(strokeDp), strokeColor)
        }

    fun rippleBg(color: Int, radiusDp: Int, ripple: Int = 0x16111111): RippleDrawable {
        val shape = round(color, radiusDp)
        val rgb = ripple and 0x00FFFFFF
        val rippleColor = if (Theme.dark && (ripple ushr 24) < 0x40 && (rgb == 0x00111111 || rgb == 0)) {
            0x26FFFFFF
        } else ripple
        return RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null)
    }

    /** 深色模式下使用深色系统对话框主题 */
    fun dialogBuilder(ctx: Context): AlertDialog.Builder =
        if (Theme.dark) AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
        else AlertDialog.Builder(ctx)

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun column(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun card(ctx: Context, radius: Int = 16, color: Int = C.SURFACE): LinearLayout =
        column(ctx).apply {
            background = rippleBg(color, radius, 0x12111111)
        }

    fun button(
        ctx: Context,
        label: String,
        bg: Int = C.RED,
        fg: Int = Color.WHITE,
        height: Int = 44,
        textSize: Float = 14f,
        radius: Int = 22,
    ): TextView = text(ctx, label, textSize, fg, true).apply {
        gravity = Gravity.CENTER
        background = rippleBg(bg, radius, 0x22FFFFFF)
        isClickable = true
        isFocusable = true
        minHeight = dp(height)
        setPadding(dp(18), 0, dp(18), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(height),
        )
    }

    fun outlineButton(
        ctx: Context,
        label: String,
        fg: Int = C.RED,
        height: Int = 42,
        textSize: Float = 14f,
    ): TextView = text(ctx, label, textSize, fg, true).apply {
        gravity = Gravity.CENTER
        background = RippleDrawable(
            ColorStateList.valueOf(0x14EC4141),
            strokeRound(Color.TRANSPARENT, 21, 1, 0x55EC4141),
            null,
        )
        isClickable = true
        isFocusable = true
        minHeight = dp(height)
        setPadding(dp(18), 0, dp(18), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(height),
        )
    }

    fun iconButton(
        ctx: Context,
        type: Icon,
        color: Int = C.TEXT,
        sizeDp: Int = 24,
        boxDp: Int = 40,
        onClick: (() -> Unit)? = null,
    ): View = android.widget.FrameLayout(ctx).apply {
        val sz = dp(sizeDp)
        addView(icon(ctx, type, color, sizeDp), android.widget.FrameLayout.LayoutParams(sz, sz, Gravity.CENTER))
        background = rippleBg(Color.TRANSPARENT, boxDp / 2, 0x18111111)
        isClickable = onClick != null
        isFocusable = onClick != null
        layoutParams = LinearLayout.LayoutParams(dp(boxDp), dp(boxDp))
        if (onClick != null) setOnClickListener { onClick() }
    }

    fun divider(ctx: Context, left: Int = 0): View = View(ctx).apply {
        setBackgroundColor(C.LINE)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            leftMargin = dp(left)
        }
    }

    fun gap(ctx: Context, heightDp: Int): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    }

    fun hGap(ctx: Context, widthDp: Int): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1)
    }

    fun sectionHeader(ctx: Context, title: String, action: String? = null, onAction: (() -> Unit)? = null): LinearLayout =
        row(ctx).apply {
            addView(View(ctx).apply {
                background = round(C.RED, 3)
                layoutParams = LinearLayout.LayoutParams(dp(4), dp(17)).apply { rightMargin = dp(8) }
            })
            addView(text(ctx, title, 18f, C.TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (action != null) {
                addView(text(ctx, action, 12f, C.RED, true).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), dp(4), dp(6))
                    if (onAction != null) {
                        isClickable = true
                        setOnClickListener { onAction() }
                    }
                })
            }
        }

    fun toast(ctx: Context, message: String) {
        Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
    }

    fun statusBar(activity: Activity) {
        val window = activity.window
        window.statusBarColor = C.BG
        window.navigationBarColor = if (Theme.dark) C.BG else Color.WHITE
        @Suppress("DEPRECATION")
        val flags = if (Theme.dark) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        @Suppress("DEPRECATION")
        run { window.decorView.systemUiVisibility = flags }
    }

    fun showQualityDialog(
        ctx: Context,
        title: String,
        selected: String,
        onPick: (Quality) -> Unit,
    ) {
        // 统一使用液态玻璃底部选择面板（与下载音质、菜单弹层同一套玻璃材质）
        if (ctx is Activity) {
            GlassQualitySheet.show(ctx, title, selected, onPick)
            return
        }
        val labels = QUALITIES.map { q -> "${q.label}    ${q.detail}" }.toTypedArray()
        val index = QUALITIES.indexOfFirst { it.key == selected }.coerceAtLeast(0)
        dialogBuilder(ctx)
            .setTitle(title)
            .setSingleChoiceItems(labels, index) { dialog, which ->
                dialog.dismiss()
                onPick(QUALITIES[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun confirm(ctx: Context, title: String, message: String, ok: String = "确定", onOk: () -> Unit) {
        dialogBuilder(ctx)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(ok) { _, _ -> onOk() }
            .setNegativeButton("取消", null)
            .show()
    }

    fun loading(ctx: Context, message: String = "加载中…"): LinearLayout =
        row(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(40), 0, dp(40))
            addView(android.widget.ProgressBar(ctx).apply {
                indeterminateTintList = ColorStateList.valueOf(C.RED)
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(hGap(ctx, 10))
            addView(text(ctx, message, 13f, C.MUTED))
        }

    fun empty(ctx: Context, title: String, detail: String = ""): LinearLayout =
        column(ctx).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(50), dp(24), dp(50))
            addView(icon(ctx, Icon.MUSIC, C.FAINT, 42), LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            addView(gap(ctx, 12))
            addView(text(ctx, title, 15f, C.MUTED, true).apply { gravity = Gravity.CENTER })
            if (detail.isNotBlank()) {
                addView(gap(ctx, 4))
                addView(text(ctx, detail, 12f, C.FAINT).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.2f)
                })
            }
        }
}
