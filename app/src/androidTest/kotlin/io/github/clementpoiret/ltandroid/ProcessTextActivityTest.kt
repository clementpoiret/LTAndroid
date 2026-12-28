package io.github.clementpoiret.ltandroid

import android.app.Activity
import android.app.Instrumentation.ActivityResult
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import io.github.clementpoiret.ltandroid.processtext.ProcessTextActivity
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.LanguageConfig
import io.github.clementpoiret.ltandroid.session.RuntimeSettings
import io.github.clementpoiret.ltandroid.ui.MainActivity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Every test runs while checking is paused, because the text selection menu has to work regardless. */
@RunWith(AndroidJUnit4::class)
class ProcessTextActivityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = ApplicationProvider.getApplicationContext<LTAndroidApplication>()
    private val container = app.container
    private val server = MockWebServer()

    private lateinit var previousProfile: BackendProfile
    private lateinit var previousCredentials: BackendCredentials
    private lateinit var previousWords: Set<Long>
    private lateinit var previousSettings: RuntimeSettings

    @Before
    fun pauseCheckingAndConfigureServer() =
        runBlocking {
            container.settings.awaitLoaded()
            container.repositories.awaitLoaded()
            previousProfile = container.backendConfig.activeProfile()
            previousCredentials = container.backendConfig.activeCredentials()
            previousWords = wordIds()
            previousSettings = settings()
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            container.settings.setGloballyPaused(true)
            configureLanguages(LanguageConfig())
            configureServer()
        }

    @After
    fun restoreState() =
        runBlocking {
            device.setOrientationNatural()
            device.unfreezeRotation()
            (wordIds() - previousWords).forEach { container.repositories.removeWord(it) }
            container.backendConfig.updateBackend(previousProfile, previousCredentials)
            container.settings.setGloballyPaused(previousSettings.globallyPaused)
            configureLanguages(previousSettings.languageConfig)
            server.shutdown()
        }

    @Test
    fun returnsCorrectedTextOfStyledSelection() {
        server.enqueue(answer(TEXT, "recieve" to "receive", "tommorow" to "tomorrow"))
        val selection = SpannableString(TEXT)
        selection.setSpan(StyleSpan(Typeface.BOLD), 0, 6, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

        launch(selection).use { scenario ->
            find(disabled(R.string.process_text_replace))
            tap("receive")
            find(By.text("I will receive it tommorow 🎉."))
            find(
                By.desc(
                    app.getString(
                        R.string.overlay_snippet_description,
                        "tommorow",
                        "I will receive it tommorow 🎉.",
                    ),
                ),
            )
            // Only lands on the right word if the first correction moved the others along.
            tap("tomorrow")
            find(By.text("I will receive it tomorrow 🎉."))
            tap(R.string.process_text_replace)

            val result = scenario.awaitResult()
            assertEquals(Activity.RESULT_OK, result.resultCode)
            assertEquals("I will receive it tomorrow 🎉.", result.returnedText())
        }
        assertEquals(TEXT, takeForm()["text"])
    }

    @Test
    fun copiesCorrectedTextOfReadOnlySelection() {
        server.enqueue(answer(TEXT, "recieve" to "receive"))

        launch(TEXT, readOnly = true).use { scenario ->
            tap("receive")
            tap(R.string.process_text_copy)

            val result = scenario.awaitResult()
            assertEquals(Activity.RESULT_CANCELED, result.resultCode)
            assertNull(result.returnedText())
        }
        val clip = clipboard()
        assertEquals("I will receive it tommorow 🎉.", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }

    @Test
    fun returnsNothingWhenNoIssuesAreFound() {
        server.enqueue(answer(TEXT))

        launch(TEXT).use { scenario ->
            find(R.string.overlay_card_title_none)
            tap(R.string.ui_done)

            assertEquals(Activity.RESULT_CANCELED, scenario.awaitResult().resultCode)
        }
    }

    @Test
    fun discardsCorrectionsWhenTappedOutside() {
        server.enqueue(answer(TEXT, "recieve" to "receive"))

        launch(TEXT).use { scenario ->
            tap("receive")
            find(By.text("I will receive it tommorow 🎉."))
            device.click(device.displayWidth / 2, 150)

            val result = scenario.awaitResult()
            assertEquals(Activity.RESULT_CANCELED, result.resultCode)
            assertNull(result.returnedText())
        }
    }

    @Test
    fun closesAtOnceForBlankOrMissingSelection() {
        for (selection in listOf(" \n ", "", null)) {
            launch(selection).use { assertEquals(Activity.RESULT_CANCELED, it.awaitResult().resultCode) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun checksAsSoonAsMissingSetupIsCompleted() {
        runBlocking { container.backendConfig.updateBackend(BackendProfile.Unconfigured, BackendCredentials.None) }
        server.enqueue(answer(TEXT, "recieve" to "receive"))

        launch(TEXT).use {
            find(R.string.process_text_setup_title)
            find(R.string.process_text_set_up)
            assertEquals(0, server.requestCount)

            runBlocking { configureServer() }
            find(By.text("receive"))
        }
    }

    @Test
    fun namesTheLimitInsteadOfSendingLongerText() {
        launch("word ".repeat(12_000) + "x").use { scenario ->
            find(By.textContains("60,000"))
            assertFalse(isShown(R.string.process_text_retry))
            tap(R.string.overlay_action_close)

            assertEquals(Activity.RESULT_CANCELED, scenario.awaitResult().resultCode)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun checksTextOfMaximumLengthAndManyLines() {
        val text = "a\n".repeat(30_000)
        server.enqueue(answer(text))

        launch(text).use { find(R.string.overlay_card_title_none) }

        val data = Json.parseToJsonElement(takeForm().getValue("data")).jsonObject
        val segments = data.getValue("annotation").jsonArray.map { it.jsonObject }
        assertEquals(text, segments.joinToString("") { (it["text"] ?: it.getValue("markup")).jsonPrimitive.content })
    }

    @Test
    fun staysResponsiveWithThousandsOfIssuesInOneParagraph() {
        val text = "recieve ".repeat(7_499) + "tommorow"
        val answer = answer(text, "recieve" to "receive", "tommorow" to "tomorrow")
        server.enqueue(answer.setHeadersDelay(4, TimeUnit.SECONDS))

        launch(text).use {
            // Leaves out the time that the start of the activity takes.
            find(R.string.process_text_checking)
            val longestFreezeMs =
                longestFreezeMs {
                    tap("receive")
                    find(R.string.overlay_action_undo)
                }
            assertTrue("The app froze the screen for $longestFreezeMs ms", longestFreezeMs < 1_000)
        }
    }

    @Test
    fun checksDraftAgainInChosenLanguage() {
        server.enqueue(answer(TEXT, "recieve" to "receive"))
        server.enqueue(answer("I will receive it tommorow 🎉.", "tommorow" to "tomorrow"))

        launch(TEXT).use {
            tap("receive")
            tap("English (US)")
            find(By.text("tomorrow"))
        }

        assertEquals("auto", takeForm()["language"])
        val secondCheck = takeForm()
        assertEquals("en-US", secondCheck["language"])
        assertEquals("I will receive it tommorow 🎉.", secondCheck["text"])
    }

    @Test
    fun offersLanguageFromSettingsAgainAfterSwitching() {
        runBlocking { configureLanguages(LanguageConfig(language = "fr")) }
        repeat(3) { server.enqueue(answer(TEXT)) }

        launch(TEXT).use {
            find(selected("French"))
            tap("English (US)")
            find(selected("English (US)"))
            tap("French")
            find(selected("French"))
        }

        assertEquals(listOf("fr", "en-US", "fr"), List(3) { takeForm()["language"] })
    }

    @Test
    fun undoRestoresTextAndSuggestion() {
        server.enqueue(answer(TEXT, "recieve" to "receive", "tommorow" to "tomorrow"))

        launch(TEXT).use {
            tap("receive")
            find(By.text("I will receive it tommorow 🎉."))
            tap(R.string.overlay_action_undo)

            find(By.text(TEXT))
            find(By.text("receive"))
            find(By.text("tomorrow"))
            assertFalse(isShown(R.string.overlay_action_undo))
            find(disabled(R.string.process_text_replace))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun rotationKeepsDraftWithoutSavingOrSendingItAgain() {
        server.enqueue(answer(TEXT, "recieve" to "receive", "tommorow" to "tomorrow"))

        launch(TEXT).use { scenario ->
            tap("receive")
            find(By.text("I will receive it tommorow 🎉."))
            val saved = Bundle()
            scenario.onActivity { instrumentation.callActivityOnSaveInstanceState(it, saved) }
            assertFalse(saved.marshalledText().contains("I will rec"))

            scenario.awaitRecreation(Configuration.ORIENTATION_LANDSCAPE) { device.setOrientationLeft() }

            find(By.text("I will receive it tommorow 🎉."))
            tap("tomorrow")
            find(By.text("I will receive it tomorrow 🎉."))
            // Before the page closes: Android keeps the rotation that the home screen covers for the app opened next.
            scenario.awaitRecreation(Configuration.ORIENTATION_PORTRAIT) { device.setOrientationNatural() }
            tap(R.string.process_text_replace)
            assertEquals("I will receive it tomorrow 🎉.", scenario.awaitResult().returnedText())
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun keepsTextOutOfScreenshots() {
        server.enqueue(answer(TEXT))

        launch(TEXT).use { scenario ->
            scenario.onActivity { activity ->
                val secure = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
                assertEquals(WindowManager.LayoutParams.FLAG_SECURE, secure)
            }
        }
    }

    @Test
    fun checksAgainAfterRejectedCredentials() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(answer(TEXT, "recieve" to "receive"))

        launch(TEXT).use {
            find(R.string.process_text_credentials_title)
            tap(R.string.process_text_retry)
            find(By.text("receive"))
        }
    }

    /** While the accessibility service is off, nothing else lifts the pause that follows repeated failures. */
    @Test
    fun triesTheServerAgainForEveryNewSelection() {
        repeat(3) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            launch(TEXT).use { find(R.string.process_text_offline_title) }
        }
        server.enqueue(answer(TEXT, "recieve" to "receive"))

        launch(TEXT).use { find(By.text("receive")) }
    }

    @Test
    fun opensBackendSettingsWhateverPageWasOpenLast() {
        server.enqueue(MockResponse().setResponseCode(401))

        ActivityScenario.launch(MainActivity::class.java).use {
            tap(R.string.nav_dictionary)
            find(R.string.dictionary_words)
            launch(TEXT).use {
                tap(R.string.process_text_open_settings)
                find(R.string.backend_choice)
            }
        }
    }

    @Test
    fun addedWordIsNoLongerMarkedAnywhere() {
        val text = "Zorblax met Zorblax."
        server.enqueue(answer(text, "Zorblax" to "Sorbet"))

        launch(text).use {
            tap(R.string.overlay_add_to_dictionary)
            find(R.string.overlay_card_title_none)
        }
        val words =
            container.repositories
                .observeDictionary()
                .value
                .map { it.word }
        assertEquals(1, words.count { it == "Zorblax" })
    }

    private suspend fun configureServer() =
        container.backendConfig.updateBackend(
            BackendProfile.SelfHosted("http://127.0.0.1:${server.port}", AuthType.NONE),
            BackendCredentials.None,
        )

    private fun wordIds(): Set<Long> =
        container.repositories
            .observeDictionary()
            .value
            .mapTo(mutableSetOf()) { it.id }

    private suspend fun configureLanguages(languages: LanguageConfig) {
        val settings = settings()
        container.settings.updateCheckingSettings(
            settings.checkMode,
            languages,
            settings.delimiterDebounceMs,
            settings.composingDebounceMs,
            settings.minAutoCheckChars,
        )
    }

    private fun settings(): RuntimeSettings = container.settings.observeRuntimeSettings().value

    private fun launch(
        selection: CharSequence?,
        readOnly: Boolean = false,
    ): ActivityScenario<ProcessTextActivity> =
        ActivityScenario.launchActivityForResult(
            Intent(app, ProcessTextActivity::class.java)
                .setAction(Intent.ACTION_PROCESS_TEXT)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_PROCESS_TEXT, selection)
                .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, readOnly),
        )

    /** Marks every occurrence of each mistake. */
    private fun answer(
        text: String,
        vararg corrections: Pair<String, String>,
    ): MockResponse {
        val matches =
            corrections.flatMap { (mistake, correction) ->
                Regex.fromLiteral(mistake).findAll(text).map {
                    """
                    {"message": "Possible spelling mistake", "shortMessage": "", "offset": ${it.range.first},
                     "length": ${mistake.length}, "replacements": [{"value": "$correction"}],
                     "rule": {"id": "SPELLING", "issueType": "misspelling", "category": {"id": "TYPOS"}}}
                    """
                }
            }
        return MockResponse().setBody("""{"language": {"code": "en-US"}, "matches": [${matches.joinToString()}]}""")
    }

    private fun takeForm(): Map<String, String> {
        val request = checkNotNull(server.takeRequest(TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "No request arrived" }
        return request.body.readUtf8().split('&').associate { field ->
            val (name, value) = field.split('=').map { URLDecoder.decode(it, "UTF-8") }
            name to value
        }
    }

    private fun tap(label: Int) = find(label).click()

    private fun tap(label: String) = find(By.text(label)).click()

    private fun disabled(label: Int): BySelector = By.enabled(false).hasChild(By.text(app.getString(label)))

    private fun selected(language: String): BySelector = By.checked(true).hasChild(By.text(language))

    private fun find(label: Int): UiObject2 = find(By.text(app.getString(label)))

    private fun find(selector: BySelector): UiObject2 =
        checkNotNull(
            device.awaitOnScreen(TIMEOUT_MS) { findObject(selector) },
        ) { "Nothing on screen matches $selector" }

    private fun isShown(label: Int): Boolean {
        forgetScreen()
        return device.hasObject(By.text(app.getString(label)))
    }

    /**
     * The longest time for which the main thread's own work kept it from reacting to the user while [block] ran. Leaves
     * out the time in which other programs had the processor, which says nothing about the app.
     */
    private fun longestFreezeMs(block: () -> Unit): Long {
        val handler = Handler(Looper.getMainLooper())
        val longest = AtomicLong()
        val probe =
            object : Runnable {
                private var previous: Long? = null

                override fun run() {
                    val now = SystemClock.currentThreadTimeMillis()
                    longest.set(maxOf(longest.get(), now - (previous ?: now)))
                    previous = now
                    handler.postDelayed(this, 10)
                }
            }
        handler.post(probe)
        block()
        handler.removeCallbacks(probe)
        return longest.get()
    }

    /** What is looked for afterwards may also be on the page as it was before [rotate]. */
    private fun ActivityScenario<ProcessTextActivity>.awaitRecreation(
        orientation: Int,
        rotate: () -> Unit,
    ) {
        lateinit var previous: ProcessTextActivity
        onActivity { previous = it }
        rotate()
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        var recreated = false
        while (!recreated) {
            check(SystemClock.uptimeMillis() < deadline) { "The page did not rotate" }
            SystemClock.sleep(20)
            onActivity { recreated = it !== previous && it.resources.configuration.orientation == orientation }
        }
    }

    /** Closing a scenario while its activity is still being destroyed would block for 45 seconds. */
    private fun ActivityScenario<*>.awaitResult(): ActivityResult {
        val received = result
        while (state != Lifecycle.State.DESTROYED) SystemClock.sleep(20)
        return received
    }

    private fun ActivityResult.returnedText(): String? =
        resultData?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()

    /** The form in which saved state leaves the process. */
    private fun Bundle.marshalledText(): String {
        val parcel = Parcel.obtain()
        parcel.writeBundle(this)
        val bytes = parcel.marshall()
        parcel.recycle()
        return bytes.toString(Charsets.UTF_16LE)
    }

    /** Android shows the clipboard to an app without a focused window only if it holds this permission. */
    private fun clipboard(): ClipData {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity("android.permission.READ_CLIPBOARD_IN_BACKGROUND")
        try {
            return checkNotNull(app.getSystemService(ClipboardManager::class.java).primaryClip)
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    private companion object {
        const val TEXT = "I will recieve it tommorow 🎉."

        /** Generous, because an emulator on a busy computer can need more than ten seconds to draw a window. */
        const val TIMEOUT_MS = 30_000L
    }
}
