package com.yunting.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/** Android 8.1 等旧系统的普通底部导航，替代会黑屏的 LiquidGlassTabBar。 */
class LegacyTabBar(context: Context) : FrameLayout(context) {
    private val items = listOf(
        "首页" to R.drawable.ic_tab_home,
        "搜索" to R.drawable.ic_tab_search,
        "下载" to R.drawable.ic_tab_download,
        "我的" to R.drawable.ic_tab_user,
    )
    private val icons = ArrayList<ImageView>()
    private val labels = ArrayList<android.widget.TextView>()
    private var selected = 0

    var onTabSelected: ((Int) -> Unit)? = null
    var selectedTintColor: Int = C.RED
        set(value) {
            field = value
            updateColors()
        }

    var selectedIndex: Int
        get() = selected
        set(value) {
            selected = value.coerceIn(0, items.lastIndex)
            updateColors()
        }

    var backdropSource: View?
        get() = null
        set(_: View?) {}

    init {
        background = GradientDrawable().apply {
            setColor(0xF2FFFFFF.toInt())
            cornerRadius = UI.dp(26).toFloat()
        }
        elevation = UI.dp(4).toFloat()
        setPadding(UI.dp(6), UI.dp(5), UI.dp(6), UI.dp(5))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        items.forEachIndexed { index, (label, iconRes) ->
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener {
                    if (selected != index) {
                        Haptics.tap()
                        selectedIndex = index
                        onTabSelected?.invoke(index)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(0, UI.dp(52), 1f)
            }
            val icon = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                layoutParams = LinearLayout.LayoutParams(UI.dp(22), UI.dp(22))
            }
            val text = android.widget.TextView(context).apply {
                text = label
                textSize = 10f
                gravity = Gravity.CENTER
                setPadding(0, UI.dp(3), 0, 0)
            }
            cell.addView(icon)
            cell.addView(text)
            icons.add(icon)
            labels.add(text)
            row.addView(cell)
        }
        addView(row, LayoutParams(
            LayoutParams.MATCH_PARENT,
            UI.dp(52),
            Gravity.CENTER,
        ))
        updateColors()
    }

    private fun updateColors() {
        val active = selectedTintColor
        val inactive = C.MUTED
        icons.forEachIndexed { i, icon ->
            icon.setColorFilter(if (i == selected) active else inactive)
        }
        labels.forEachIndexed { i, label ->
            label.setTextColor(if (i == selected) active else inactive)
            label.typeface = android.graphics.Typeface.create(
                if (i == selected) "sans-serif-medium" else "sans-serif",
                android.graphics.Typeface.NORMAL,
            )
        }
    }

    fun forceLightAppearance() {
        background = GradientDrawable().apply {
            setColor(0xF2FFFFFF.toInt())
            cornerRadius = UI.dp(26).toFloat()
        }
    }
}
