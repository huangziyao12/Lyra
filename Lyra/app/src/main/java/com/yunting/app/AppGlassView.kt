package com.yunting.app

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.example.liquidglass.GlassMaterial
import com.example.liquidglass.LiquidGlassView

/** 液态玻璃兼容层：Android 8.x 等旧系统直接使用正常半透明卡片，避免 shader 变黑。 */
object GlassCompat {
    /** Android 8.0/8.1 的兼容管线在部分方形设备上会输出黑块。 */
    val legacy: Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1

    fun isLegacy(): Boolean = legacy
}

class AppGlassView(context: Context) : FrameLayout(context) {
    private val liquid: LiquidGlassView?
    private var radius = 999f
    private var tintColor = Color.WHITE
    private var tintAlpha = 0.30f

    init {
        if (!GlassCompat.legacy) {
            liquid = LiquidGlassView(context).apply {
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                isClickable = false
                enablePressEffect = false
                // 玻璃层是最底层子 View；把触摸转发给外层，同时给出按压缩放
                setOnTouchListener { _, event ->
                    if (!this@AppGlassView.isClickable || !this@AppGlassView.isEnabled) return@setOnTouchListener false
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            this@AppGlassView.animate()
                                .scaleX(0.94f).scaleY(0.94f).setDuration(80L).start()
                            true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            this@AppGlassView.animate()
                                .scaleX(1f).scaleY(1f).setDuration(160L).start()
                            this@AppGlassView.performClick()
                            true
                        }
                        android.view.MotionEvent.ACTION_CANCEL -> {
                            this@AppGlassView.animate()
                                .scaleX(1f).scaleY(1f).setDuration(160L).start()
                            true
                        }
                        else -> true
                    }
                }
            }
            addView(liquid)
        } else {
            liquid = null
            isClickable = false
        }
    }

    var cornerRadius: Float
        get() = radius
        set(value) {
            radius = value
            liquid?.cornerRadius = value
            updateLegacy()
        }

    var material: GlassMaterial?
        get() = liquid?.material
        set(value) {
            liquid?.material = value ?: GlassMaterial.REGULAR
        }

    var backdropSource: View?
        get() = liquid?.backdropSource
        set(value) {
            liquid?.backdropSource = value
        }

    var enableDynamicBackground: Boolean
        get() = liquid?.enableDynamicBackground ?: false
        set(value) { liquid?.enableDynamicBackground = value }

    var enablePressEffect: Boolean
        get() = liquid?.enablePressEffect ?: false
        set(value) { liquid?.enablePressEffect = value }

    var enableShadow: Boolean
        get() = liquid?.enableShadow ?: false
        set(value) { liquid?.enableShadow = value }

    var enableEdgeHighlight: Boolean
        get() = liquid?.enableEdgeHighlight ?: false
        set(value) { liquid?.enableEdgeHighlight = value }

    var enableChromaticDispersion: Boolean
        get() = liquid?.enableChromaticDispersion ?: false
        set(value) { liquid?.enableChromaticDispersion = value }

    var dispersionStrength: Float
        get() = liquid?.dispersionStrength ?: 0f
        set(value) { liquid?.dispersionStrength = value }

    var bevelWidth: Float
        get() = liquid?.bevelWidth ?: 0f
        set(value) { liquid?.bevelWidth = value }

    var refractionHeight: Float
        get() = liquid?.refractionHeight ?: 0f
        set(value) { liquid?.refractionHeight = value }

    var refractionFalloff: Float
        get() = liquid?.refractionFalloff ?: 2f
        set(value) { liquid?.refractionFalloff = value }

    var blurAmount: Float
        get() = liquid?.blurAmount ?: 0f
        set(value) { liquid?.blurAmount = value }

    var saturation: Float
        get() = liquid?.saturation ?: 100f
        set(value) { liquid?.saturation = value }

    var enableSensorHighlight: Boolean
        get() = liquid?.enableSensorHighlight ?: false
        set(value) { liquid?.enableSensorHighlight = value }

    var enableAdaptiveTint: Boolean
        get() = liquid?.enableAdaptiveTint ?: false
        set(value) { liquid?.enableAdaptiveTint = value }

    var overLight: Boolean
        get() = liquid?.overLight ?: true
        set(value) { liquid?.overLight = value }

    var pressScale: Float
        get() = liquid?.pressScale ?: 0.95f
        set(value) { liquid?.pressScale = value }

    fun setGlassTint(color: Int, alpha: Float) {
        tintColor = color
        tintAlpha = alpha
        liquid?.setGlassTint(color, alpha)
        updateLegacy()
    }

    private fun updateLegacy() {
        if (!GlassCompat.legacy) return
        val a = (255f * maxOf(tintAlpha, if (tintAlpha < 0.55f) 0.82f else tintAlpha))
            .toInt().coerceIn(0, 255)
        val fill = Color.argb(a, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor))
        background = UI.round(fill, radius.toInt().coerceAtLeast(1))
        elevation = 0f
        clipToOutline = false
    }
}
