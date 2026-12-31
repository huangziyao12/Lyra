package com.yunting.app

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Theme.dark = Store.darkMode
        CacheStore.init(this)
        ImageLoader.init(this)
        Haptics.init(this)
        Downloads.init(this)
        PlayerController.init(this)
    }
}
