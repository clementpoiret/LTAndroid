package io.github.clementpoiret.ltandroid

import android.app.Application

class LTAndroidApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
