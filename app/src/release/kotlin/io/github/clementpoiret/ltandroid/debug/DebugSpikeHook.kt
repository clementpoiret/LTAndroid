package io.github.clementpoiret.ltandroid.debug

import android.content.Context
import io.github.clementpoiret.ltandroid.AppContainer

object DebugSpikeHook {
    @Suppress("UNUSED_PARAMETER")
    fun handleIfDebug(
        context: Context,
        container: AppContainer,
        args: Array<out String>,
    ): Boolean = false
}
