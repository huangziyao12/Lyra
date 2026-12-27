package com.yunting.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 触感反馈。优先使用 Android 的触觉原语，让横向线性马达发出
 * 「咔哒 / 轻点 / 成功」这类短促、干净的反馈，而不是长时间嗡嗡震。
 */
object Haptics {
    private var vibrator: Vibrator? = null
    private var enabled = true

    fun init(context: Context) {
        enabled = Store.haptics
        vibrator = try {
            @Suppress("DEPRECATION")
            val legacy = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: legacy
            } else {
                legacy
            }
        } catch (_: Exception) {
            null
        }
    }

    fun setEnabled(value: Boolean) {
        enabled = value
        Store.haptics = value
        if (!value) stopSeek()
    }

    private var seekVibrating = false

    /** 拖动进度条时使用连续低振幅震动，避免一格一格的顿挫。 */
    fun startSeek() {
        if (!enabled || seekVibrating) return
        val v = vibrator ?: return
        if (!v.hasVibrator() || !v.hasAmplitudeControl()) return
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val effect = VibrationEffect.createWaveform(
                    longArrayOf(0L, 24L, 18L),
                    intArrayOf(0, 45, 0),
                    0,
                )
                vibrateEffect(v, effect)
                seekVibrating = true
            }
        } catch (_: Exception) {
        }
    }

    fun stopSeek() {
        if (!seekVibrating) return
        seekVibrating = false
        runCatching { vibrator?.cancel() }
    }

    val isEnabled: Boolean
        get() = enabled

    val isAvailable: Boolean
        get() = try {
            vibrator?.hasVibrator() == true
        } catch (_: Exception) {
            false
        }

    fun tap() = play(
        VibrationEffect.Composition.PRIMITIVE_CLICK,
        VibrationEffect.EFFECT_CLICK,
        0.55f,
        18L,
    )

    fun tick() = play(
        VibrationEffect.Composition.PRIMITIVE_TICK,
        VibrationEffect.EFFECT_TICK,
        0.35f,
        9L,
    )

    @SuppressLint("NewApi")
    fun success() {
        val handled = composition {
            addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f, 0)
            addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f, 45)
            addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.30f, 35)
        }
        if (!handled) {
            if (!predefined(VibrationEffect.EFFECT_DOUBLE_CLICK)) fallback(24L, 160)
        }
    }

    @SuppressLint("NewApi")
    fun warn() {
        val handled = composition { addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.55f, 0) }
        if (!handled) {
            if (!predefined(VibrationEffect.EFFECT_HEAVY_CLICK)) fallback(32L, 190)
        }
    }

    /** 设置页的「测试触感」：用最通用的预置/波形方案，便于确认硬件是否工作 */
    fun test() {
        if (!enabled) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                vibrateEffect(v, VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
            } else if (Build.VERSION.SDK_INT >= 26) {
                vibrateEffect(
                    v,
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, 22L, 35L, 14L),
                        intArrayOf(0, 220, 0, 140),
                        -1,
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(longArrayOf(0L, 22L, 35L, 14L), -1)
            }
        } catch (_: Exception) {
            fallback(30L, 200)
        }
    }

    @SuppressLint("NewApi")
    private fun play(primitive: Int, predefined: Int, scale: Float, fallbackMs: Long) {
        if (!enabled) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        // 预置效果对线性马达的兼容性最好，优先使用。
        if (predefined(predefined)) return
        if (Build.VERSION.SDK_INT >= 31 && !v.areAllPrimitivesSupported(primitive)) {
            fallback(fallbackMs, 155)
            return
        }
        val handled = composition { addPrimitive(primitive, scale, 0) }
        if (!handled) fallback(fallbackMs, 155)
    }

    @SuppressLint("NewApi")
    private inline fun composition(build: VibrationEffect.Composition.() -> Unit): Boolean {
        if (!enabled) return false
        val v = vibrator ?: return false
        if (!v.hasVibrator()) return false
        return try {
            if (Build.VERSION.SDK_INT >= 30) {
                val effect = VibrationEffect.startComposition().apply(build).compose()
                vibrateEffect(v, effect)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun predefined(effectId: Int): Boolean {
        if (!enabled) return true
        val v = vibrator ?: return true
        if (!v.hasVibrator()) return true
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                vibrateEffect(v, VibrationEffect.createPredefined(effectId))
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun vibrateEffect(v: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) {
            val attrs = VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
            v.vibrate(effect, attrs)
        } else {
            v.vibrate(effect)
        }
    }

    private fun fallback(ms: Long, amplitude: Int) {
        if (!enabled) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val amp = if (v.hasAmplitudeControl()) amplitude else VibrationEffect.DEFAULT_AMPLITUDE
                vibrateEffect(v, VibrationEffect.createOneShot(ms, amp))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        } catch (_: Exception) {
        }
    }
}
