package io.github.clementpoiret.ltandroid

import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.EditText
import androidx.annotation.StringRes
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import io.github.clementpoiret.ltandroid.diagnostics.DiagnosticsSnapshotDto
import io.github.clementpoiret.ltandroid.diagnostics.RectDto
import io.github.clementpoiret.ltandroid.diagnostics.ServiceDiagnosticsDumper
import io.github.clementpoiret.ltandroid.policy.GateVerdict
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CheckMode
import io.github.clementpoiret.ltandroid.session.DockEdge
import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.FsmState
import io.github.clementpoiret.ltandroid.session.LanguageConfig
import io.github.clementpoiret.ltandroid.session.PillAnchor
import io.github.clementpoiret.ltandroid.ui.MainActivity
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.regex.Pattern

/**
 * Uses the enabled accessibility service in the harness app the way a person would: through the keyboard, the pill and
 * the card. Needs the harness app and Gboard on the device.
 */
@RunWith(AndroidJUnit4::class)
class EndToEndOverlayTest {
    private val device = UiDevice.getInstance(instrumentation)
    private val app = ApplicationProvider.getApplicationContext<LTAndroidApplication>()
    private val container = app.container
    private var server = FakeLanguageToolServer()

    private lateinit var previousStores: String
    private lateinit var previousProfile: BackendProfile
    private lateinit var previousCredentials: BackendCredentials
    private var previouslyPaused = false

    @Before
    fun startWithEmptyStoresAndAllowHarness() {
        runBlocking {
            container.settings.awaitLoaded()
            container.repositories.awaitLoaded()
            previousStores = container.backupCodec.exportToJson()
            previousProfile = container.backendConfig.activeProfile()
            previousCredentials = container.backendConfig.activeCredentials()
            previouslyPaused = settings().globallyPaused

            container.backupCodec.importFromJson(EMPTY_STORES)
            useServer(server)
            container.repositories.setEnabled(HARNESS, true)
        }
        awaitActiveService()
    }

    @After
    fun closeHarnessAndRestoreStores() {
        shell("am force-stop $HARNESS")
        runBlocking {
            container.backupCodec.importFromJson(previousStores)
            container.backendConfig.updateBackend(previousProfile, previousCredentials)
            container.settings.setGloballyPaused(previouslyPaused)
        }
        server.shutDown()
    }

    @Test
    fun sleepsUntilItIsSetUpAndWhilePaused() {
        runBlocking { container.backendConfig.updateBackend(BackendProfile.Unconfigured, BackendCredentials.None) }
        awaitState("the service to sleep") { it.dormantProfile && !it.imeFlagActive }

        runBlocking { useServer(server) }
        awaitActiveService()
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1))

        runBlocking { container.settings.setGloballyPaused(true) }
        awaitState("the service to sleep") { it.dormantProfile && !it.imeFlagActive && it.volatileTextBuffersEmpty }
        awaitNoOverlay()
        find(PROSE).text = "I recieve letters."
        SystemClock.sleep(LONGEST_TYPING_PAUSE_MS)
        assertEquals(listOf("I know teh way."), server.checkedTexts())
        // The text of an open field is rightly checked once checking resumes.
        shell("am force-stop $HARNESS")

        runBlocking { container.settings.setGloballyPaused(false) }
        awaitActiveService()
        openEditor(NATIVE_TAB, PROSE).text = "You know teh way."
        find(pill(1))
        assertEquals(listOf("I know teh way.", "You know teh way."), server.checkedTexts())
    }

    @Test
    fun checksOpenFieldOnceQuickSettingsCloseAfterCheckingWasResumedThere() {
        openEditor(NATIVE_TAB, PROSE)
        // Typed, because Android cuts a resumed service off from a field whose text the app itself has set.
        shell("input text I%sknow%steh%sway")
        find(pill(1))
        shell("cmd statusbar expand-settings")
        try {
            await("Quick Settings") {
                shell("dumpsys window").takeIf {
                    "mCurrentFocus=.* NotificationShade".toRegex() in
                        it
                }
            }
            runBlocking { container.settings.setGloballyPaused(true) }
            awaitState("the service to sleep") { it.dormantProfile && it.volatileTextBuffersEmpty }
            runBlocking { container.settings.setGloballyPaused(false) }
            // As long as somebody needs to close them.
            SystemClock.sleep(1_000)
        } finally {
            shell("cmd statusbar collapse")
        }

        find(pill(1))
    }

    @Test
    fun correctsWordThatWasJustTyped() {
        openEditor(NATIVE_TAB, PROSE).text = "I will send "
        typeOnKeyboard("teh")
        val session = awaitState("a finished check") { it.pillRect != null && it.fsmState == FsmState.READY.name }

        find(pill(1)).click()
        find(overlayText("the"))
        assertTrue(find(PROSE).isFocused)
        awaitKeyboard()

        find(overlayText("the")).click()
        find(By.copy(PROSE).text("I will send the").focused(true))
        assertEquals("The field lost its keyboard in between", session.sessionId, awaitCorrection().sessionId)

        typeOnKeyboard("n")
        find(By.copy(PROSE).text("I will send then"))
    }

    @Test
    fun correctsSeveralIssuesAfterOneCheck() {
        openEditor(NATIVE_TAB, PROSE).text = "I recieve teh letters 🎉 from teh king."
        find(pill(3)).click()

        find(overlayText("receive")).click()
        find(By.copy(PROSE).text("I receive teh letters 🎉 from teh king."))
        find(overlayText(quantity(R.plurals.overlay_card_title, 2)))
        find(overlayText("the")).click()
        find(By.copy(PROSE).text("I receive the letters 🎉 from teh king."))
        find(overlayText(quantity(R.plurals.overlay_card_title, 1)))
        find(overlayText("the")).click()
        find(By.copy(PROSE).text("I receive the letters 🎉 from the king.").focused(true))

        find(overlayText(R.string.overlay_action_undo))
        assertEquals(listOf("I recieve teh letters 🎉 from teh king."), server.checkedTexts())
    }

    @Test
    fun diagnosticsHoldNeitherTextNorCredentials() {
        runBlocking {
            container.backendConfig.updateBackend(
                BackendProfile.SelfHosted("http://127.0.0.1:${server.port}", AuthType.BASIC),
                BackendCredentials.BasicAuth("canary-user", "canary-password"),
            )
        }
        openEditor(NATIVE_TAB, PROSE).text = "The canary knows teh way."
        find(pill(1)).click()
        find(overlayText("the")).click()
        awaitCorrection()

        val dump = shell("dumpsys activity service ${service()}")
        assertTrue("The text is no longer in memory: $dump", "\"volatileTextBuffersEmpty\":false" in dump)
        listOf("canary", "teh", "127.0.0.1").forEach { assertFalse("$it is in $dump", it in dump) }
    }

    @Test
    fun undoRestoresOriginalText() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1)).click()
        find(overlayText("the")).click()
        find(By.copy(PROSE).text("I know the way."))

        find(overlayText(R.string.overlay_action_undo)).click()

        find(By.copy(PROSE).text("I know teh way.").focused(true))
        find(pill(1))
    }

    @Test
    fun onlyOffersCopyingWhenPositionIsUnknown() {
        app.getSystemService(ClipboardManager::class.java).clearPrimaryClip()
        openEditor(NO_OFFSET_TAB, NO_OFFSET).text = "I know teh way."
        find(pill(1, copyOnly = true)).click()
        find(overlayText(R.string.overlay_copy_only_hint))

        find(overlayText("the")).click()

        await("the copied correction") { clipboardText().takeIf { it == "the" } }
        find(By.copy(NO_OFFSET).text("I know teh way.").focused(true))
        awaitKeyboard()
        val state = diagnostics()
        assertTrue(
            "The diagnostics do not say why",
            state.recentTraces.any {
                it.sessionId == state.sessionId && it.editOutcome == EditOutcome.OFFSET_UNKNOWN_MINUS_ONE.name
            },
        )
    }

    @Test
    fun correctsComposeField() = assertCorrected(COMPOSE_TAB, COMPOSE)

    /** Looking for the field on the screen would tell Compose where the focus is, so this only waits. */
    @Test
    fun readsComposeFieldThatIsFocusedFromTheStart() {
        shell("am start -W -S -n $HARNESS/.HarnessActivity --es tab $COMPOSE_TAB --ez focused true")
        awaitState("an open field") { it.sessionId != null }
    }

    @Test
    fun correctsWebTextArea() = assertCorrected(WEB_TAB, WEB_TEXT_AREA)

    @Test
    fun correctsRichTextOnWebPageAndLeavesItsMentionsOut() {
        openEditor(WEB_TAB, WEB_RICH_TEXT)
        typeOnKeyboard("teh")

        find(pill(1)).click()
        // The keyboard may take the word for the start of a sentence while the page is too busy to tell it otherwise.
        find(By.pkg(app.packageName).text(Pattern.compile("[Tt]he"))).click()

        awaitCorrection()
        val check = server.checks.last()
        assertTrue(check.text, check.text.startsWith("@Alice 👋🏽") && check.text.endsWith("teh", ignoreCase = true))
        assertEquals(listOf("@Alice"), check.markup)
    }

    @Test
    fun ignoresPasswords() = assertIgnored(NATIVE_TAB, PROSE, PASSWORD, GateVerdict.DENIED_SENSITIVE_INPUT_TYPE)

    @Test
    fun ignoresNumbers() = assertIgnored(NATIVE_TAB, PROSE, NUMBER, GateVerdict.DENIED_SENSITIVE_INPUT_TYPE)

    @Test
    fun ignoresIncognitoFields() = assertIgnored(NATIVE_TAB, PROSE, INCOGNITO, GateVerdict.DENIED_INCOGNITO_IME_FLAG)

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun ignoresFieldsThatAndroidHidesFromServices() =
        assertIgnored(NATIVE_TAB, PROSE, DATA_SENSITIVE, GateVerdict.DENIED_NODE_SENSITIVE)

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun ignoresFieldsThatComposeHidesFromServices() =
        assertIgnored(COMPOSE_TAB, COMPOSE, COMPOSE_DATA_SENSITIVE, GateVerdict.DENIED_NODE_SENSITIVE)

    @Test
    fun checksOnlyWebPagesInBrowserThatFillsInPasswords() {
        container.securityPackages.update { it.copy(webPagesOnly = setOf(HARNESS)) }
        try {
            openEditor(NATIVE_TAB, PROSE).text = "My secret words"
            val denied = awaitState("a refusal") { it.lastGateVerdict == GateVerdict.DENIED_SECURITY_PACKAGE.name }
            assertNothingKept(denied)
            awaitNoOverlay()

            assertCorrected(WEB_TAB, WEB_TEXT_AREA)
        } finally {
            container.refreshSecurityPackages()
        }
    }

    @Test
    fun ignoresPasswordsOnWebPages() =
        assertIgnored(WEB_TAB, WEB_TEXT_AREA, WEB_PASSWORD, GateVerdict.DENIED_SENSITIVE_INPUT_TYPE)

    @Test
    fun ignoresAppsThatAreNotAllowed() {
        runBlocking {
            container.repositories.setEnabled("com.example.allowed", true)
            container.repositories.setEnabled(HARNESS, false)
        }
        openEditor(NATIVE_TAB, PROSE).text = "I know teh secret."

        val denied =
            awaitState("a refusal") {
                it.fsmState == FsmState.EXCLUDED.name &&
                    it.lastGateVerdict == GateVerdict.DENIED_NOT_ALLOWLISTED.name
            }
        assertNothingKept(denied)
        assertEquals("<non-allowlisted>", denied.recentTraces.last().packageOrSentinel)
        SystemClock.sleep(LONGEST_TYPING_PAUSE_MS)
        assertEquals(emptyList<String>(), server.checkedTexts())
        // The text of an open field is rightly checked once its app is allowed.
        shell("am force-stop $HARNESS")

        runBlocking { container.repositories.setEnabled(HARNESS, true) }
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1))
        assertEquals(listOf("I know teh way."), server.checkedTexts())
    }

    @Test
    fun showsNothingForEmptyFieldOrTextWithoutIssues() {
        val field = openEditor(NATIVE_TAB, PROSE)
        val empty = awaitState("an open field") { it.fsmState == FsmState.DEBOUNCING.name }
        assertNull(empty.pillRect)
        awaitNoOverlay()

        field.text = "I know the way."
        awaitState("a check without issues") { it.fsmState == FsmState.READY.name && it.pillRect == null }
        awaitNoOverlay()
        assertEquals(listOf("I know the way."), server.checkedTexts())

        field.text = "I know teh way."
        find(pill(1))
        field.clear()
        awaitState("the pill to go") { it.pillRect == null }
        awaitNoOverlay()
        assertEquals(listOf("I know the way.", "I know teh way."), server.checkedTexts())
    }

    @Test
    fun staysAboveKeyboard() {
        val lowestPosition = PillAnchor(DockEdge.RIGHT, normalizedY = 1f)
        runBlocking { container.settings.setPillAnchor(Configuration.ORIENTATION_PORTRAIT, lowestPosition) }
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1))
        assertAboveKeyboard { it.pillRect }

        closeKeyboardBelowPill()
        find(PROSE).click()
        assertAboveKeyboard { it.pillRect }

        find(pill(1)).click()
        find(overlayText("the"))
        assertAboveKeyboard { it.cardRect }
    }

    @Test
    fun forgetsTextWhenFieldIsLeft() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1)).click()
        find(overlayText("the"))
        assertFalse(diagnostics().volatileTextBuffersEmpty)

        device.pressHome()

        assertForgottenOnceLeft()
    }

    @Test
    fun forgetsTextWhenScreenWithFieldIsLeft() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1))

        find(By.desc("tab-$WEB_TAB")).click()

        assertForgottenOnceLeft()
    }

    @Test
    fun forgetsTextWhenFieldLosesFocusWithoutKeyboard() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1))
        closeKeyboardBelowPill()

        automation.findFocus(AccessibilityNodeInfo.FOCUS_INPUT).performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)

        assertForgottenOnceLeft()
    }

    @Test
    fun keepsSuggestionsWhileNotificationsCoverTheField() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1))
        val session = diagnostics().sessionId

        device.openNotification()
        await("the keyboard to close") { true.takeIf { keyboardBounds() == null } }
        // Long enough for a field that has been left to be noticed.
        SystemClock.sleep(2_000)
        shell("cmd statusbar collapse")

        awaitKeyboard()
        find(pill(1))
        assertEquals(session, diagnostics().sessionId)
    }

    @Test
    fun keepsCardWhileItIsUsedForLongerThanTheIdleLimit() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1)).click()
        val message = find(overlayText("Possible spelling mistake found.")).visibleCenter

        repeat(2) {
            SystemClock.sleep(35_000)
            device.click(message.x, message.y)
        }

        find(overlayText("the"))
    }

    @Test
    fun keepsCheckingWhenScreenIsTurnedOnAgainAtOnce() {
        openEditor(NATIVE_TAB, PROSE)
        val session = awaitState("an open field") { it.sessionId != null }.sessionId

        shell("input keyevent KEYCODE_SLEEP")
        // Faster than a person, but not within milliseconds: Android then ends the input again right after starting it.
        SystemClock.sleep(250)
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")

        awaitState("the field to be open again") { it.sessionId != null && it.sessionId != session }
        // The system may announce that the screen went off only after it is on again.
        SystemClock.sleep(1_000)
        find(PROSE).text = "I know teh way."
        find(pill(1))
    }

    @Test
    fun forgetsTextWhenPillIsSwipedAway() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        val pill = find(pill(1)).visibleCenter
        assertFalse(diagnostics().volatileTextBuffersEmpty)

        device.swipe(pill.x, pill.y, pill.x - device.displayWidth / 3, pill.y, 20)

        val dismissed = awaitState("the pill to go") { it.fsmState == FsmState.EXCLUDED.name && it.pillRect == null }
        assertNothingKept(dismissed)
        awaitNoOverlay()

        find(PROSE).text = "I recieve letters."
        assertEquals(FsmState.EXCLUDED.name, diagnostics().fsmState)

        find(NUMBER).click()
        awaitState("the field to be left") { it.lastGateVerdict != GateVerdict.ALLOWED.name }
        find(PROSE).click()
        find(pill(1))
        assertEquals(listOf("I know teh way.", "I recieve letters."), server.checkedTexts())
    }

    @Test
    fun recoversOnceServerIsReachableAgain() {
        val port = server.port
        server.shutDown()
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        val offline = overlayDescription(app.getString(R.string.overlay_pill_offline))
        find(offline)

        server = FakeLanguageToolServer(port)
        find(offline).click()
        find(pill(1))
        assertEquals(listOf("I know teh way."), server.checkedTexts())
    }

    @Test
    fun leadsToSignInDetailsWhenServerRejectsThem() {
        val settings = "${app.packageName}/${MainActivity::class.java.name}"
        shell("am start -W -a ${TileService.ACTION_QS_TILE_PREFERENCES} -n $settings")
        find(By.text(app.getString(R.string.diagnostics_last_exit)))
        server.rejectsSignIn = true
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."

        find(overlayText(R.string.overlay_action_sign_in)).click()

        find(By.text(app.getString(R.string.backend_choice)))
    }

    @Test
    fun addedWordIsNoLongerMarked() {
        openEditor(NATIVE_TAB, PROSE).text = "I recieve teh letters."
        find(pill(2)).click()
        find(overlayText("receive"))
        find(overlayText(R.string.overlay_add_to_dictionary)).click()

        find(overlayText(quantity(R.plurals.overlay_card_title, 1)))
        find(overlayText("the"))
        val words = container.repositories.observeDictionary()
        assertEquals(listOf("recieve"), words.value.map { it.word })
        assertEquals(listOf("I recieve teh letters."), server.checkedTexts())
    }

    @Test
    fun checksAgainInChosenLanguage() {
        openEditor(NATIVE_TAB, PROSE).text = "I know teh way."
        find(pill(1)).click()
        find(overlayText("English (US)")).click()

        await("a second check") { server.checks.getOrNull(1) }
        find(pill(1))
        assertEquals(listOf("auto", "en-US"), server.checks.map { it.language })
        assertEquals(listOf("I know teh way.", "I know teh way."), server.checkedTexts())
    }

    @Test
    fun manualCheckConfirmsTextWithoutIssues() {
        runBlocking {
            val current = settings()
            container.settings.updateCheckingSettings(
                CheckMode.MANUAL,
                LanguageConfig(),
                current.delimiterDebounceMs,
                current.composingDebounceMs,
                current.minAutoCheckChars,
            )
        }
        openEditor(NATIVE_TAB, PROSE).text = "I know the way."
        val check = find(overlayText(R.string.overlay_action_check))
        assertEquals(emptyList<String>(), server.checkedTexts())

        // The answer shows for 1.5 s, much of which would pass while waiting for the screen to be still.
        val configurator = Configurator.getInstance()
        val idleTimeout = configurator.waitForIdleTimeout
        configurator.waitForIdleTimeout = 0
        try {
            check.click()
            find(overlayText(R.string.overlay_pill_no_issues))
        } finally {
            configurator.waitForIdleTimeout = idleTimeout
        }
        awaitNoOverlay()
        assertEquals(listOf("I know the way."), server.checkedTexts())
    }

    private fun assertCorrected(
        tab: String,
        field: BySelector,
    ) {
        openEditor(tab, field).text = "I know teh way."

        find(pill(1)).click()
        find(overlayText("the")).click()

        find(By.copy(field).text("I know the way.").focused(true))
        awaitCorrection()
        assertEquals(listOf("I know teh way."), server.checkedTexts())
    }

    /** The check of [allowedField] at the end would come after any that [field] had caused. */
    private fun assertIgnored(
        tab: String,
        allowedField: BySelector,
        field: BySelector,
        verdict: GateVerdict,
    ) {
        openEditor(tab, allowedField)
        awaitState("an open field") { it.sessionId != null }

        focus(field).text = "1234567"
        val denied =
            awaitState("a refusal") { it.fsmState == FsmState.EXCLUDED.name && it.lastGateVerdict == verdict.name }
        assertNothingKept(denied)
        awaitNoOverlay()

        focus(allowedField).text = "I know teh way."
        find(overlayText("1"))
        assertEquals(listOf("I know teh way."), server.checkedTexts())
    }

    private fun awaitCorrection(): DiagnosticsSnapshotDto {
        val state = awaitState("a finished correction") { it.editOutcomes().isNotEmpty() }
        assertEquals(EditOutcome.APPLIED_VERIFIED.name, state.editOutcomes().first())
        return state
    }

    private fun DiagnosticsSnapshotDto.editOutcomes() =
        recentTraces.filter { it.sessionId == sessionId }.mapNotNull { it.editOutcome }

    private fun assertForgottenOnceLeft() {
        val left =
            awaitState("the field to be left") {
                it.fsmState == FsmState.IDLE.name && it.pillRect == null && it.cardRect == null
            }
        assertNothingKept(left)
        awaitNoOverlay()
    }

    private fun assertNothingKept(state: DiagnosticsSnapshotDto) {
        assertTrue(state.volatileTextBuffersEmpty)
        assertNull(state.sessionId)
        assertNull(state.pillRect)
        assertNull(state.cardRect)
    }

    private fun closeKeyboardBelowPill() {
        val keyboardTop = awaitKeyboard().top
        device.pressBack()
        awaitState("the pill to move down") { it.pillRect != null && it.pillRect.top >= keyboardTop }
    }

    /** Looks at everything anew each time, because the keyboard may still be opening. */
    private fun assertAboveKeyboard(rect: (DiagnosticsSnapshotDto) -> RectDto?) {
        await("the overlay to be above the keyboard") {
            val reported = diagnosticsOrNull()?.let(rect)?.let { Rect(it.left, it.top, it.right, it.bottom) }
            val keyboard = keyboardBounds()
            reported.takeIf {
                it != null &&
                    keyboard != null &&
                    it.bottom <= keyboard.top &&
                    it == windowBounds(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
            }
        }
    }

    // The app

    private suspend fun useServer(server: FakeLanguageToolServer) =
        container.backendConfig.updateBackend(
            BackendProfile.SelfHosted("http://127.0.0.1:${server.port}", AuthType.NONE),
            BackendCredentials.None,
        )

    private fun settings() = container.settings.observeRuntimeSettings().value

    private fun awaitActiveService() = awaitState("an active service") { it.imeFlagActive && !it.dormantProfile }

    private fun awaitState(
        description: String,
        condition: (DiagnosticsSnapshotDto) -> Boolean,
    ): DiagnosticsSnapshotDto = await(description) { diagnosticsOrNull()?.takeIf(condition) }

    // The overlay

    private fun pill(
        count: Int,
        copyOnly: Boolean = false,
    ): BySelector =
        overlayDescription(
            quantity(if (copyOnly) R.plurals.overlay_pill_issues_copy else R.plurals.overlay_pill_issues, count),
        )

    private fun overlayDescription(description: String): BySelector = By.pkg(app.packageName).desc(description)

    private fun overlayText(
        @StringRes id: Int,
    ): BySelector = overlayText(app.getString(id))

    private fun overlayText(text: String): BySelector = By.pkg(app.packageName).text(text)

    private fun quantity(
        id: Int,
        count: Int,
    ): String = app.resources.getQuantityString(id, count, count)

    private fun awaitNoOverlay() =
        assertTrue("The overlay stayed", device.awaitOnScreen(TIMEOUT_MS) { !hasObject(By.pkg(app.packageName)) })

    // The harness app

    private fun openEditor(
        tab: String,
        field: BySelector,
    ): UiObject2 {
        shell("am start -W -S -n $HARNESS/.HarnessActivity --es tab $tab")
        // In landscape the keyboard leaves so little room that a card has to be scrolled. Only set now, because Android
        // undoes it for the app opened next if the home screen, which never rotates, is showing.
        device.setOrientationNatural()
        return focus(field)
    }

    private fun focus(field: BySelector): UiObject2 {
        find(field).click()
        awaitKeyboard()
        return find(By.copy(field).focused(true))
    }

    private fun find(selector: BySelector): UiObject2 =
        device.awaitOnScreen(TIMEOUT_MS) { findObject(selector) }
            ?: throw AssertionError("Nothing on screen matches $selector. ${recentDiagnostics()}")

    // The keyboard

    /** Taps faster than the pause that starts a check, unlike looking up each key in turn. */
    private fun typeOnKeyboard(letters: String) {
        val keyboard = shell("settings get secure default_input_method").substringBefore('/')
        val keys =
            letters.map { find(By.pkg(keyboard).desc(Pattern.compile("$it", Pattern.CASE_INSENSITIVE))).visibleCenter }
        keys.forEach { device.click(it.x, it.y) }
    }

    private fun awaitKeyboard(): Rect = await("the keyboard", ::keyboardBounds)

    private fun keyboardBounds(): Rect? = windowBounds(AccessibilityWindowInfo.TYPE_INPUT_METHOD)

    private fun windowBounds(type: Int): Rect? {
        forgetScreen()
        return automation.windows.find { it.type == type }?.let { Rect().apply(it::getBoundsInScreen) }
    }

    /** Android shows the clipboard to an app without a focused window only if it holds this permission. */
    private fun clipboardText(): String? {
        automation.adoptShellPermissionIdentity("android.permission.READ_CLIPBOARD_IN_BACKGROUND")
        try {
            val clip = app.getSystemService(ClipboardManager::class.java).primaryClip
            return clip?.getItemAt(0)?.text?.toString()
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    private companion object {
        const val HARNESS = "io.github.clementpoiret.ltandroid.testharness"
        const val NATIVE_TAB = "NATIVE"
        const val NO_OFFSET_TAB = "NO_OFFSET"
        const val COMPOSE_TAB = "COMPOSE"
        const val WEB_TAB = "WEB"

        /** Generous, because an emulator on a busy computer can need more than ten seconds to draw a window. */
        const val TIMEOUT_MS = 30_000L

        /** Everything that a backup leaves out gets its default value. */
        const val EMPTY_STORES =
            """{"backupSchemaVersion": 1, "settings": {}, "dictionary": [], "appPolicies": [], "disabledRules": []}"""

        val PROSE: BySelector = By.desc("native-prose")
        val PASSWORD: BySelector = By.desc("native-password")
        val NUMBER: BySelector = By.desc("native-number")
        val INCOGNITO: BySelector = By.desc("native-incognito")
        val DATA_SENSITIVE: BySelector = By.desc("native-data-sensitive")
        val NO_OFFSET: BySelector = By.desc("no-offset")
        val COMPOSE: BySelector = By.clazz(EditText::class.java)

        /** Compose puts the description of a text field on an element of its own inside the field. */
        val COMPOSE_DATA_SENSITIVE: BySelector =
            By.clazz(EditText::class.java).hasChild(By.desc("compose-data-sensitive"))
        val WEB_TEXT_AREA: BySelector = By.hint("web-textarea")
        val WEB_PASSWORD: BySelector = By.hint("web-password")
        val WEB_RICH_TEXT: BySelector = By.hint("web-rich")

        val instrumentation = InstrumentationRegistry.getInstrumentation()

        /** Every other way to connect would turn off all accessibility services, including the one under test. */
        val automation: UiAutomation
            get() = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

        const val AUTO_ROTATION = "accelerometer_rotation"

        /** Longer than any pause in typing after which the app checks the text. */
        const val LONGEST_TYPING_PAUSE_MS = 2_000L
        const val ENABLED_SERVICES = "enabled_accessibility_services"
        var previousAutoRotation = ""
        var previousAutomationFlags = 0
        var previousServices = emptyList<String>()

        fun service() = "${instrumentation.targetContext.packageName}/${LTAndroidAccessibilityService::class.java.name}"

        @BeforeClass
        @JvmStatic
        fun turnServiceOn() {
            previousAutomationFlags = Configurator.getInstance().uiAutomationFlags
            Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
            previousAutoRotation = shell("settings get system $AUTO_ROTATION")
            previousServices = shell("settings get secure $ENABLED_SERVICES").split(':').filter { '/' in it }

            // Android gives up on a service whose process has ended until it has seen somebody turn it off.
            val others = previousServices - service()
            enableServices(others)
            // Android 17 also names every installed service in this report.
            val inUse = Regex("(Enabled|Binding|Crashed) services:.*" + Regex.escape(service()))
            await("the service to stop") {
                true.takeIf { inUse !in shell("dumpsys accessibility") && diagnosticsOrNull() == null }
            }
            enableServices(others + service())
            await("the service to start", ::diagnosticsOrNull)
        }

        @AfterClass
        @JvmStatic
        fun restoreDeviceSettings() {
            shell("settings put system $AUTO_ROTATION $previousAutoRotation")
            enableServices(previousServices)
            Configurator.getInstance().uiAutomationFlags = previousAutomationFlags
        }

        fun enableServices(services: List<String>) {
            if (services.isEmpty()) {
                shell("settings delete secure $ENABLED_SERVICES")
            } else {
                shell("settings put secure $ENABLED_SERVICES ${services.joinToString(":")}")
            }
        }

        fun shell(command: String) = UiDevice.getInstance(instrumentation).executeShellCommand(command).trim()

        fun diagnostics(): DiagnosticsSnapshotDto = checkNotNull(diagnosticsOrNull()) { "The service is not running" }

        /** Null while the service is not running or, on a busy device, does not answer in time. */
        fun diagnosticsOrNull(): DiagnosticsSnapshotDto? {
            val lines = shell("dumpsys activity service ${service()}").lines().map { it.trim() }
            val begin = lines.indexOf(ServiceDiagnosticsDumper.BEGIN)
            if (begin < 0) return null
            assertEquals(ServiceDiagnosticsDumper.END, lines[begin + 2])
            return Json.decodeFromString<DiagnosticsSnapshotDto>(lines[begin + 1]).takeIf { it.serviceBound }
        }

        fun recentDiagnostics() = diagnosticsOrNull()?.let { it.copy(recentTraces = it.recentTraces.takeLast(5)) }

        fun <T : Any> await(
            description: String,
            probe: () -> T?,
        ): T {
            val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
            while (true) {
                probe()?.let { return it }
                if (SystemClock.uptimeMillis() > deadline) {
                    throw AssertionError("Waited in vain for $description. ${recentDiagnostics()}")
                }
                SystemClock.sleep(50)
            }
        }
    }
}

/** Marks a few well-known mistakes in whatever text it receives. */
private class FakeLanguageToolServer(
    requestedPort: Int = 0,
) {
    class Check(
        val text: String,
        val markup: List<String>,
        val language: String,
    )

    val checks = CopyOnWriteArrayList<Check>()
    val port: Int get() = server.port

    @Volatile
    var rejectsSignIn = false

    private val corrections = mapOf("teh" to "the", "Teh" to "The", "recieve" to "receive")
    private val server = MockWebServer()

    init {
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path != "/v2/check") return MockResponse().setResponseCode(404)
                    if (rejectsSignIn) return MockResponse().setResponseCode(401)
                    return MockResponse().setBody(answer(read(request).also(checks::add)))
                }
            }
        server.start(InetAddress.getByName("127.0.0.1"), requestedPort)
    }

    fun checkedTexts(): List<String> = checks.map { it.text }

    fun shutDown() = server.shutdown()

    private fun read(request: RecordedRequest): Check {
        val form =
            request.body.readUtf8().split('&').associate { field ->
                val (name, value) = field.split('=').map { URLDecoder.decode(it, "UTF-8") }
                name to value
            }
        val language = form.getValue("language")
        val data = form["data"] ?: return Check(form.getValue("text"), emptyList(), language)
        val annotation = Json.parseToJsonElement(data).jsonObject.getValue("annotation")
        val segments = annotation.jsonArray.map { it.jsonObject }
        return Check(
            text = segments.joinToString("") { (it["text"] ?: it.getValue("markup")).jsonPrimitive.content },
            markup = segments.mapNotNull { it["markup"]?.jsonPrimitive?.content },
            language = language,
        )
    }

    private fun answer(check: Check): String {
        val matches =
            Regex(corrections.keys.joinToString("|", "\\b(", ")\\b")).findAll(check.text).map {
                """
                {"message": "Possible spelling mistake found.", "shortMessage": "Spelling mistake",
                 "offset": ${it.range.first}, "length": ${it.value.length},
                 "replacements": [{"value": "${corrections[it.value]}"}],
                 "rule": {"id": "MORFOLOGIK_RULE_EN_US", "issueType": "misspelling",
                          "category": {"id": "TYPOS", "name": "Possible Typo"}}}
                """
            }
        return """
            {"software": {"name": "LanguageTool", "version": "6.5", "apiVersion": 1},
             "language": {"name": "English (US)", "code": "en-US",
                          "detectedLanguage": {"name": "English (US)", "code": "en-US", "confidence": 0.99}},
             "matches": [${matches.joinToString()}]}
            """
    }
}
