package com.yunting.app

import android.content.Context
import com.example.liquidglass.LiquidGlassTabBar

/** 固定亮色外观，避免内容为浅色时首帧选中/未选中图标颜色跳变。 */
class LightTabBar(context: Context) : LiquidGlassTabBar(context) {
    fun forceLightAppearance() {
        onAppearanceChanged(true)
    }

    fun forceDarkAppearance() {
        onAppearanceChanged(false)
    }
}
