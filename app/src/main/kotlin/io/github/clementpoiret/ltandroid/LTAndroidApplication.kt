package io.github.clementpoiret.ltandroid

import android.app.Application
import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi

class LTAndroidApplication : Application() {
    lateinit var container: AppContainer
        private set

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate() {
        super.onCreate()
        // Otherwise selecting text in a field hands all of it, even a shown password, to Android's text classifier,
        // which may run in another app.
        ComposeFoundationFlags.isSmartSelectionEnabled = false
        container = AppContainer(this)
    }
}
