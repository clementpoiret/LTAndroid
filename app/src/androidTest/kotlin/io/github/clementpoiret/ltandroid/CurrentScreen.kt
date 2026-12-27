package io.github.clementpoiret.ltandroid

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice

/**
 * Makes the next look at the screen see its current state. On a busy device, the copy that Android keeps for tests can
 * miss a change, and nothing corrects it for as long as the screen stays still.
 */
internal fun forgetScreen() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
    val flags = Configurator.getInstance().uiAutomationFlags
    InstrumentationRegistry.getInstrumentation().getUiAutomation(flags).clearCache()
}

/** Repeats [look] until it returns something other than null and false, or returns its last result after [timeoutMs]. */
internal fun <T> UiDevice.awaitOnScreen(
    timeoutMs: Long,
    look: UiDevice.() -> T,
): T =
    wait(
        {
            forgetScreen()
            it.look()
        },
        timeoutMs,
    )
