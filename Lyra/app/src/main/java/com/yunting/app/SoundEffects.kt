package com.yunting.app

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer

/** 鲸云式音效：均衡器预设 + 低音增强，挂在 ExoPlayer 的音频会话上。 */
object SoundEffects {
    val presets = listOf("关闭", "流行", "摇滚", "古典", "人声", "低音增强", "耳机音效", "3D环绕")

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var available = false
    private var sessionId = 0

    fun init(context: Context, audioSessionId: Int) {
        sessionId = audioSessionId
        if (audioSessionId == 0) return
        runCatching {
            equalizer = Equalizer(0, audioSessionId).apply { enabled = false }
        }
        runCatching {
            bassBoost = BassBoost(0, audioSessionId).apply { enabled = false }
        }
        runCatching {
            virtualizer = Virtualizer(0, audioSessionId).apply { enabled = false }
        }
        available = equalizer != null
        if (available) apply(Store.soundEffect, notify = false)
    }

    fun isAvailable(): Boolean = available

    fun current(): String = Store.soundEffect

    fun setPreset(label: String) {
        Store.soundEffect = label
        apply(label, notify = false)
    }

    private fun apply(label: String, notify: Boolean) {
        val eq = equalizer ?: return
        val bass = bassBoost
        val virtual = virtualizer
        try {
            virtual?.enabled = false
            if (label == "关闭") {
                eq.enabled = false
                bass?.enabled = false
                return
            }
            eq.enabled = true
            val target = when (label) {
                "流行" -> listOf("pop", "流行")
                "摇滚" -> listOf("rock", "摇滚")
                "古典" -> listOf("classical", "古典")
                "人声" -> listOf("vocal", "人声", "pop")
                "低音增强" -> listOf("bass", "低音")
                "耳机音效" -> listOf("vocal", "人声", "pop")
                "3D环绕" -> emptyList()
                else -> emptyList()
            }
            var presetIndex = -1
            for (i in 0 until eq.numberOfPresets.toInt()) {
                val name = eq.getPresetName(i.toShort()).lowercase()
                if (target.any { name.contains(it) }) {
                    presetIndex = i
                    break
                }
            }
            val bands = eq.numberOfBands.toInt()
            if (presetIndex >= 0) {
                eq.usePreset(presetIndex.toShort())
            } else {
                val levels = when (label) {
                    "流行" -> intArrayOf(3, 1, 0, 2, 4)
                    "摇滚" -> intArrayOf(5, 2, -1, 3, 5)
                    "古典" -> intArrayOf(4, 2, -1, 3, 4)
                    "人声" -> intArrayOf(-2, 1, 4, 3, 0)
                    "低音增强" -> intArrayOf(6, 4, 0, 0, 0)
                    "耳机音效" -> intArrayOf(1, 2, 3, 2, 1)
                    "3D环绕" -> intArrayOf(0, 0, 0, 0, 0)
                    else -> intArrayOf(0, 0, 0, 0, 0)
                }
                val range = eq.bandLevelRange
                for (b in 0 until bands) {
                    val db = levels.getOrElse(b) { 0 }
                    val level = (db * 100).coerceIn(range[0].toInt(), range[1].toInt())
                    eq.setBandLevel(b.toShort(), level.toShort())
                }
            }
            if (bass != null) {
                val strength = if (label == "低音增强") 800.toShort() else 0.toShort()
                bass.setStrength(strength)
                bass.enabled = strength > 0
            }
            if (virtual != null && (label == "耳机音效" || label == "3D环绕")) {
                runCatching {
                    virtual.setStrength(if (label == "3D环绕") 1000.toShort() else 700.toShort())
                    virtual.enabled = true
                }
            }
            eq.enabled = true
        } catch (_: Exception) {
            available = false
        }
    }
}
