package com.yunting.app

import android.content.Context
import android.view.MotionEvent
import android.widget.ScrollView

/** 播放页固定布局：不跟随手指滚动，避免玻璃面板被整页滚动带变形。 */
class FixedScrollView(context: Context) : ScrollView(context) {
    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false
    override fun onTouchEvent(ev: MotionEvent?): Boolean = false
}
