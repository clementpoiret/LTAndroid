package io.github.clementpoiret.ltandroid

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AppContainerTest {
    private val container = ApplicationProvider.getApplicationContext<LTAndroidApplication>().container
    private val crashCircuitWasOpen = container.crashCircuitOpen.value

    @After
    fun restoreState() {
        container.spikeOverride.value = null
        container.crashCircuitOpen.value = crashCircuitWasOpen
    }

    @Test
    fun reportsCurrentReadinessAfterSourceChangedOnlyForMoment() =
        runTest {
            container.awaitLoaded()
            val reported = mutableListOf<ServiceReadiness>()
            backgroundScope.launch {
                container.readinessChanges.collect {
                    reported += it
                    // Before the crash guard could report that it had been on.
                    container.crashCircuitOpen.value = false
                }
            }
            runCurrent()

            container.spikeOverride.value =
                SpikeOverride(setOf("org.example"), BackendProfile.SelfHosted("http://127.0.0.1", AuthType.NONE))
            launch { container.crashCircuitOpen.value = true }
            runCurrent()

            assertEquals(container.readiness(), reported.last())
        }

    @Test
    fun skipsKeyboardsAndPasswordManagersButNotWebPagesInBrowserThatFillsInPasswords() {
        container.refreshSecurityPackages()
        val found = container.securityPackages.value

        val known = setOf(OWN_PACKAGE, GBOARD, PLAY_SERVICES, PRETENDED_BROWSER)
        assertEquals(setOf(OWN_PACKAGE, GBOARD, PLAY_SERVICES), found.alwaysSkipped intersect known)
        assertEquals(setOf(PRETENDED_BROWSER), found.webPagesOnly intersect known)
    }
}

private const val OWN_PACKAGE = "io.github.clementpoiret.ltandroid.debug"
private const val PRETENDED_BROWSER = "$OWN_PACKAGE.test"
private const val GBOARD = "com.google.android.inputmethod.latin"

/** Contains Google's password manager. */
private const val PLAY_SERVICES = "com.google.android.gms"
