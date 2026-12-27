package com.yunting.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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

object C {
    const val BG = 0xFFF6F6F8.toInt()
    const val SURFACE = 0xFFFFFFFF.toInt()
    const val SURFACE_2 = 0xFFF0F0F3.toInt()
    const val RED = 0xFFEC4141.toInt()
    const val RED_DARK = 0xFFD63030.toInt()
    const val TEXT = 0xFF17171A.toInt()
    const val MUTED = 0xFF85858C.toInt()
    const val FAINT = 0xFFB0B0B6.toInt()
    const val LINE = 0x14000000
    const val RED_SOFT = 0xFFFFF0F0.toInt()
    const val GREEN = 0xFF35B57A.toInt()
}

object UI {
    fun dp(v: Int): Int = (v * android.content.res.Resources.getSystem().displayMetrics.density).roundToInt()
    fun dp(v: Float): Int = (v * android.content.res.Resources.getSystem().displayMetrics.density).roundToInt()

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
        return RippleDrawable(ColorStateList.valueOf(ripple), shape, null)
    }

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
            addView(text(ctx, title, 18f, C.TEXT, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (action != null) {
                addView(text(ctx, action, 12f, C.MUTED).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(6), 0, dp(6))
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
        window.navigationBarColor = Color.WHITE
        @Suppress("DEPRECATION")
        var flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        @Suppress("DEPRECATION")
        run { window.decorView.systemUiVisibility = flags }
    }

    fun showQualityDialog(
        ctx: Context,
        title: String,
        selected: String,
        onPick: (Quality) -> Unit,
    ) {
        val labels = QUALITIES.map { q ->
            if (q.vip) "${q.label}    ${q.detail}" else "${q.label}    ${q.detail}"
        }.toTypedArray()
        val index = QUALITIES.indexOfFirst { it.key == selected }.coerceAtLeast(0)
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setSingleChoiceItems(labels, index) { dialog, which ->
                dialog.dismiss()
                onPick(QUALITIES[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun confirm(ctx: Context, title: String, message: String, ok: String = "确定", onOk: () -> Unit) {
        AlertDialog.Builder(ctx)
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
