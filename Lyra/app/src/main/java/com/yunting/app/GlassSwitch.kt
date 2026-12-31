package com.yunting.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout

/** 液态玻璃开关：绿色玻璃底、白色圆形滑块、回弹切换动画。 */
class GlassSwitch(context: Context) : FrameLayout(context) {
    private val track: com.example.liquidglass.LiquidGlassView
    private val fill: View
    private val thumb: View
    private var checked = false
    private var listener: ((Boolean) -> Unit)? = null
    private var animating = false

    init {
        val density = resources.displayMetrics.density
        val w = (52 * density).toInt()
        val h = (32 * density).toInt()
        layoutParams = LayoutParams(w, h).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        isClickable = true
        isFocusable = true
        contentDescription = "开关"
        val source = (context as? android.app.Activity)?.findViewById<View>(android.R.id.content)
        track = com.example.liquidglass.LiquidGlassView(context).apply {
            cornerRadius = 999f
            material = com.example.liquidglass.GlassMaterial.REGULAR
            backdropSource = source
            enableDynamicBackground = true
            enablePressEffect = false
            enableShadow = false
            enableEdgeHighlight = true
            enableChromaticDispersion = true
            dispersionStrength = 0.07f
            bevelWidth = (9 * density).toFloat()
            refractionHeight = (5 * density).toFloat()
            saturation = 170f
            enableSensorHighlight = true
            enableAdaptiveTint = false
            overLight = !Theme.dark
            setGlassTint(C.GLASS_TINT, 0.28f)
            // 玻璃层只负责绘制，不能吞掉开关的触摸事件
            isClickable = false
            isEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(track)
        fill = View(context).apply {
            background = UI.round(C.GREEN, 999)
            alpha = 0f
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(fill)
        val thumbSize = (24 * density).toInt()
        thumb = View(context).apply {
            background = UI.round(Color.WHITE, 999)
            elevation = 2f * density
            layoutParams = LayoutParams(thumbSize, thumbSize).apply {
                leftMargin = (4 * density).toInt()
                topMargin = (4 * density).toInt()
            }
        }
        addView(thumb)
        setOnClickListener {
            Haptics.tap()
            toggle()
        }
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80L).start()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
                    true
                }
                else -> true
            }
        }
    }

    var isChecked: Boolean
        get() = checked
        set(value) = setChecked(value, false)

    fun setOnCheckedChangeListener(listener: (Boolean) -> Unit) {
        this.listener = listener
    }

    fun toggle() = setChecked(!checked, true)

    fun setChecked(value: Boolean, animate: Boolean) {
        val changed = checked != value
        checked = value
        if (animate && changed) {
            Haptics.tap()
            animateState()
        } else {
            applyState()
        }
        if (changed) listener?.invoke(checked)
    }

    private fun applyState() {
        val travel = (width - thumb.width - paddingLeft - paddingRight - (8 * resources.displayMetrics.density).toInt())
        if (width == 0) post { applyState() } else {
            thumb.translationX = if (checked) travel.toFloat() else 0f
        }
        fill.alpha = if (checked) 0.85f else 0f
        contentDescription = if (checked) "已开启" else "已关闭"
    }

    private fun animateState() {
        if (width == 0) {
            post { animateState() }
            return
        }
        val travel = (width - thumb.width - (8 * resources.displayMetrics.density).toInt()).toFloat()
        ValueAnimator.ofFloat(thumb.translationX, if (checked) travel else 0f).apply {
            duration = 240L
            interpolator = OvershootInterpolator(0.9f)
            addUpdateListener { thumb.translationX = it.animatedValue as Float }
            start()
        }
        fill.animate().alpha(if (checked) 0.85f else 0f).setDuration(220L).start()
        contentDescription = if (checked) "已开启" else "已关闭"
    }
}
