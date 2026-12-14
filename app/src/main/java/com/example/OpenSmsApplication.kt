package com.example

import android.app.Application
import com.example.service.AppContainer

class OpenSmsApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        val config = container.configStore.getConfig()
        if (config.boot) {
            container.requestStartServer(config.port)
        }
    }
}
