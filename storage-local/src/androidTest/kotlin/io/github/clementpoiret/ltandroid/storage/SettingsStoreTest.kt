package io.github.clementpoiret.ltandroid.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CheckMode
import io.github.clementpoiret.ltandroid.session.DockEdge
import io.github.clementpoiret.ltandroid.session.LanguageConfig
import io.github.clementpoiret.ltandroid.session.PillAnchor
import io.github.clementpoiret.ltandroid.session.RuntimeSettings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

private val DEFAULTS =
    RuntimeSettings(
        checkMode = CheckMode.AUTO,
        languageConfig = LanguageConfig(language = "auto", preferredVariants = listOf("en-US"), motherTongue = null),
        delimiterDebounceMs = 600L,
        composingDebounceMs = 1200L,
        minAutoCheckChars = 5,
        globallyPaused = false,
        crashCircuitAcknowledgedAt = 0L,
        pillAnchorByOrientation = emptyMap(),
    )

@RunWith(AndroidJUnit4::class)
class SettingsStoreTest {
    @get:Rule
    internal val storage = StorageRule()

    @Test
    fun freshInstallUsesDefaultsAndHasNoBackend() =
        runTest {
            val app = storage.start()
            app.settings.awaitLoaded()

            assertEquals(DEFAULTS, app.runtime)
            assertEquals(BackendProfile.Unconfigured, app.backend.activeProfile())
        }

    @Test
    fun everySettingIsVisibleWhenItsSetterReturnsAndSurvivesARestart() =
        runTest {
            val app = storage.start()
            val languages = LanguageConfig("fr", listOf("en-GB", "de-DE"), "fr")
            val expected =
                RuntimeSettings(
                    checkMode = CheckMode.MANUAL,
                    languageConfig = languages,
                    delimiterDebounceMs = 250L,
                    composingDebounceMs = 900L,
                    minAutoCheckChars = 12,
                    globallyPaused = true,
                    crashCircuitAcknowledgedAt = 1_700_000_000_000L,
                    pillAnchorByOrientation =
                        mapOf(1 to PillAnchor(DockEdge.LEFT, 0.25f), 2 to PillAnchor(DockEdge.RIGHT, 0.75f)),
                )

            app.settings.updateCheckingSettings(CheckMode.MANUAL, languages, 250L, 900L, 12)
            assertEquals(languages, app.runtime.languageConfig)
            app.settings.setGloballyPaused(true)
            assertTrue(app.runtime.globallyPaused)
            app.settings.setCrashCircuitAcknowledgedAt(1_700_000_000_000L)
            app.settings.setPillAnchor(1, PillAnchor(DockEdge.LEFT, 0.25f))
            app.settings.setPillAnchor(2, PillAnchor(DockEdge.RIGHT, 0.75f))
            assertEquals(expected, app.runtime)

            val restarted = storage.restart()
            restarted.settings.awaitLoaded()
            assertEquals(expected, restarted.runtime)
        }

    @Test
    fun unreadableFilesAreReplacedByDefaultsAndCanBeWrittenAgain() =
        runTest {
            val unreadable =
                listOf(
                    "",
                    "{not json",
                    """{"checkMode":"SOMETIMES"}""",
                    """{"activeBackendProfile":{"type":"carrier_pigeon"}}""",
                    """{"delimiterDebounceMs":0}""",
                )
            for (content in unreadable) {
                storage.stop()
                storage.settingsFile.parentFile!!.mkdirs()
                storage.settingsFile.writeText(content)

                val app = storage.start()
                app.settings.awaitLoaded()
                assertEquals(content, DEFAULTS, app.runtime)
                assertEquals(content, BackendProfile.Unconfigured, app.backend.activeProfile())

                app.settings.setGloballyPaused(true)
                val restarted = storage.restart()
                restarted.settings.awaitLoaded()
                assertEquals(content, DEFAULTS.copy(globallyPaused = true), restarted.runtime)
            }
        }

    @Test
    fun filesThatCannotBeOpenedAreLoadedOnceTheyCan() =
        runTest {
            val first = storage.start()
            first.settings.setGloballyPaused(true)
            first.repositories.setEnabled("org.example.chat", true)
            storage.stop()
            val files = listOf(storage.settingsFile, storage.context.getDatabasePath(storage.databaseName))
            files.forEach { assertTrue(it.setWritable(false) && it.setReadable(false)) }

            val app = storage.start()
            withContext(Dispatchers.Default) { delay(500) }
            assertEquals(DEFAULTS, app.runtime)
            assertTrue(app.policies.isEmpty())

            files.forEach { assertTrue(it.setWritable(true) && it.setReadable(true)) }
            app.settings.awaitLoaded()
            app.repositories.awaitLoaded()
            assertTrue(app.runtime.globallyPaused)
            assertEquals(setOf("org.example.chat"), app.policies.keys)
        }

    @Test
    fun unknownFieldsAreIgnored() =
        runTest {
            storage.settingsFile.parentFile!!.mkdirs()
            storage.settingsFile.writeText("""{"schemaVersion":1,"globallyPaused":true,"addedLater":[1]}""")

            val app = storage.start()
            app.settings.awaitLoaded()

            assertEquals(DEFAULTS.copy(globallyPaused = true), app.runtime)
        }

    @Test
    fun fileRecordsItsSchemaVersionEvenWhenItIsTheDefault() =
        runTest {
            storage.start().settings.setGloballyPaused(true)

            assertEquals(1, JSONObject(storage.settingsFile.readText()).getInt("schemaVersion"))
        }

    @Test
    fun valuesThatCouldNotBeLoadedAgainAreRejectedWithoutChangingAnything() =
        runTest {
            val app = storage.start()
            app.settings.awaitLoaded()

            assertFailsWith<IllegalArgumentException> {
                app.settings.updateCheckingSettings(CheckMode.MANUAL, LanguageConfig(), 0L, 1200L, 5)
            }
            assertFailsWith<IllegalArgumentException> {
                app.settings.updateCheckingSettings(CheckMode.MANUAL, LanguageConfig(language = " "), 600L, 1200L, 5)
            }

            assertEquals(DEFAULTS, app.runtime)
        }

    @Test
    fun pillDraggedPastTheEdgeIsStoredAtTheEdge() =
        runTest {
            val app = storage.start()

            app.settings.setPillAnchor(1, PillAnchor(DockEdge.LEFT, 1.2f))

            assertEquals(mapOf(1 to PillAnchor(DockEdge.LEFT, 1f)), app.runtime.pillAnchorByOrientation)
        }

    @Test
    fun concurrentWritersDoNotLoseEachOthersChanges() =
        runTest {
            val app = storage.start()
            val anchors = (0 until 20).associateWith { PillAnchor(DockEdge.RIGHT, it / 20f) }

            val writers =
                anchors.map { (orientation, anchor) ->
                    launch(Dispatchers.Default) { app.settings.setPillAnchor(orientation, anchor) }
                } + launch(Dispatchers.Default) { app.settings.setGloballyPaused(true) }
            writers.forEach { it.join() }

            assertEquals(DEFAULTS.copy(globallyPaused = true, pillAnchorByOrientation = anchors), app.runtime)
        }

    @Test
    fun cancelledWriterLeavesFlowAndFileInAgreement() =
        runTest {
            val app = storage.start()
            app.settings.awaitLoaded()
            withContext(Dispatchers.Default) {
                repeat(20) { attempt ->
                    val before = app.runtime.globallyPaused
                    val writer = launch(start = CoroutineStart.UNDISPATCHED) { app.settings.setGloballyPaused(!before) }
                    delay(attempt % 4L)
                    writer.cancelAndJoin()

                    // DataStore completes a write it has accepted even when nobody waits for it any more.
                    delay(50)
                    assertEquals(app.settings.read().globallyPaused, app.runtime.globallyPaused)
                }
            }
        }

    @Test
    fun failedWriteIsReportedAndNotShown() =
        runTest {
            val app = storage.start()
            app.settings.awaitLoaded()
            storage.settingsFile.blockWrites()

            assertFailsWith<IOException> { app.settings.setGloballyPaused(true) }

            assertEquals(DEFAULTS, app.runtime)
        }

    /** DataStore returns the replacement from then on, although it could not move the temporary file into place. */
    @Test
    fun replacementThatCannotBeMovedIntoPlaceIsReportedAndNotShown() =
        runTest {
            val app = storage.start()
            app.settings.awaitLoaded()
            val occupyingTheFileWhenSerialized =
                object : Map<Int, PillAnchorDto> by emptyMap() {
                    override val entries: Set<Map.Entry<Int, PillAnchorDto>>
                        get() {
                            File(storage.settingsFile, "occupied").mkdirs()
                            return emptySet()
                        }
                }
            val replacement =
                AppSettingsDto(globallyPaused = true, pillAnchorByOrientation = occupyingTheFileWhenSerialized)

            assertFailsWith<IOException> { app.settings.replaceAll(replacement) {} }

            assertEquals(DEFAULTS, app.runtime)
        }

    @Test
    fun replacementThatCannotBeUndoneIsReportedAndShown() =
        runTest {
            val app = storage.start()

            val failure =
                assertFailsWith<IllegalStateException> {
                    app.settings.replaceAll(AppSettingsDto(minAutoCheckChars = 9)) {
                        storage.settingsFile.blockWrites()
                        throw IllegalStateException()
                    }
                }

            assertTrue(failure.suppressed.single() is IOException)
            assertEquals(DEFAULTS.copy(minAutoCheckChars = 9), app.runtime)
        }
}
