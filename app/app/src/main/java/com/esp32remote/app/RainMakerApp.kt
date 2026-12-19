package com.esp32remote.app

import android.app.Application
import com.esp32remote.app.data.AppContainer

class RainMakerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
