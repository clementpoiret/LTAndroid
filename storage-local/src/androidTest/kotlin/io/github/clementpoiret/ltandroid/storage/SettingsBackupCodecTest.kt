package io.github.clementpoiret.ltandroid.storage

import android.database.sqlite.SQLiteException
import android.os.StrictMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CheckMode
import io.github.clementpoiret.ltandroid.session.CredentialState
import io.github.clementpoiret.ltandroid.session.DockEdge
import io.github.clementpoiret.ltandroid.session.LanguageConfig
import io.github.clementpoiret.ltandroid.session.PillAnchor
import io.github.clementpoiret.ltandroid.session.RuntimeSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

private const val SECRET = "canary-secret-91bd"
private const val USER = "canary-user-91bd"
private const val CHAT_APP = "org.example.chat"

@RunWith(AndroidJUnit4::class)
class SettingsBackupCodecTest {
    @get:Rule
    internal val storage = StorageRule()

    @get:Rule
    internal val otherDevice = StorageRule()

    private val server = BackendProfile.SelfHosted("https://lt.example.org/lt", AuthType.BASIC)
    private val serverLogin = BackendCredentials.BasicAuth(USER, SECRET)

    private suspend fun RunningApp.populate() {
        backend.updateBackend(server, serverLogin)
        settings.updateCheckingSettings(CheckMode.MANUAL, LanguageConfig("fr", listOf("en-GB"), "de-DE"), 300, 800, 9)
        settings.setCrashCircuitAcknowledgedAt(1_700_000_000_000L)
        settings.setPillAnchor(1, PillAnchor(DockEdge.LEFT, 0.5f))
        repositories.addWord("LanguageTool", caseSensitive = true, languageTag = "en-US")
        repositories.addWord("Yolo", caseSensitive = false, languageTag = null)
        repositories.disableRule("DASH_RULE", null)
        repositories.disableRule("DASH_RULE", CHAT_APP)
        repositories.setEnabled(CHAT_APP, true)
        repositories.setDefaultLanguage(CHAT_APP, "fr")
    }

    private data class Content(
        val profile: BackendProfile,
        val runtime: RuntimeSettings,
        val tables: LocalTables,
        val cachedWords: List<String>,
        val cachedRules: Int,
        val cachedPolicies: Any,
    )

    private suspend fun RunningApp.content(): Content {
        settings.awaitLoaded()
        repositories.awaitLoaded()
        return Content(
            profile = backend.activeProfile(),
            runtime = runtime,
            tables = repositories.readTables(),
            cachedWords = dictionary.map { it.word },
            cachedRules = disabledRules.size,
            cachedPolicies = policies,
        )
    }

    /** Makes the last statement of an import fail inside SQLite. */
    private fun RunningApp.failRuleInserts() =
        database.writableDatabase.execSQL(
            "CREATE TRIGGER fail_rules BEFORE INSERT ON disabled_rules BEGIN SELECT RAISE(ABORT, 'simulated'); END",
        )

    @Test
    fun backupRestoresEverythingExceptCredentialsOnAnotherDevice() =
        runTest {
            val source = storage.start()
            source.populate()
            // The crashes that were acknowledged are those of each device.
            val expected = source.content().let { it.copy(runtime = it.runtime.copy(crashCircuitAcknowledgedAt = 1L)) }
            val backup = source.backups.exportToJson()

            val target = otherDevice.start()
            target.repositories.addWord("replaced", caseSensitive = false, languageTag = null)
            target.repositories.setEnabled("org.example.replaced", true)
            target.settings.setCrashCircuitAcknowledgedAt(1L)
            target.backups.importFromJson(backup)

            assertEquals(expected, target.content())
            assertEquals(listOf("LanguageTool", "Yolo"), target.content().cachedWords)
            target.assertNotReady(CredentialState.MISSING)

            val restarted = otherDevice.restart()
            assertEquals(expected, restarted.content())
            restarted.assertNotReady(CredentialState.MISSING)
        }

    /** Creating the keyset writes its preferences file, so it counts as disk access as well. */
    @Test
    fun callersOnTheMainThreadNeverCauseDiskAccessThere() =
        runTest {
            withContext(Dispatchers.Main) {
                val previousPolicy = StrictMode.getThreadPolicy()
                StrictMode.setThreadPolicy(
                    StrictMode.ThreadPolicy
                        .Builder()
                        .detectDiskReads()
                        .detectDiskWrites()
                        .penaltyDeath()
                        .build(),
                )
                try {
                    val app = storage.start()
                    app.populate()
                    app.backups.importFromJson(app.backups.exportToJson())
                    app.assertReady(server, serverLogin)
                } finally {
                    StrictMode.setThreadPolicy(previousPolicy)
                }
            }
        }

    @Test
    fun importUnpausesChecking() =
        runTest {
            val app = storage.start()
            app.settings.setGloballyPaused(true)
            val backup = app.backups.exportToJson()

            app.backups.importFromJson(backup)

            assertFalse(app.runtime.globallyPaused)
            assertFalse(app.settings.read().globallyPaused)
        }

    @Test
    fun backupNeverContainsCredentials() =
        runTest {
            val app = storage.start()
            val configurations =
                mapOf(
                    BackendProfile.PremiumCloud to BackendCredentials.PremiumKey(USER, SECRET),
                    server to serverLogin,
                    BackendProfile.SelfHosted("https://b.example", AuthType.BEARER) to
                        BackendCredentials.BearerToken(SECRET),
                    BackendProfile.SelfHosted("https://c.example", AuthType.CUSTOM_HEADER) to
                        BackendCredentials.CustomHeader(USER, SECRET),
                )
            for ((profile, credentials) in configurations) {
                app.backend.updateBackend(profile, credentials)
                app.assertReady(profile, credentials)

                val backup = app.backups.exportToJson()
                assertFalse(backup.contains(SECRET))
                assertFalse(backup.contains(USER))
            }
        }

    @Test
    fun importForTheSameProfileKeepsCredentials() =
        runTest {
            val app = storage.start()
            app.populate()
            val backup = app.backups.exportToJson()
            app.repositories.addWord("added later", caseSensitive = false, languageTag = null)

            app.backups.importFromJson(backup)

            assertEquals(listOf("LanguageTool", "Yolo"), app.dictionary.map { it.word })
            app.assertReady(server, serverLogin)
        }

    @Test
    fun importForAnotherProfileErasesCredentials() =
        runTest {
            val app = storage.start()
            app.populate()
            val backup = app.backups.exportToJson()
            app.backend.updateBackend(BackendProfile.PremiumCloud, BackendCredentials.PremiumKey(USER, SECRET))
            val premiumBackup = app.backups.exportToJson()

            app.backups.importFromJson(backup)
            assertEquals(server, app.backend.activeProfile())
            app.assertNotReady(CredentialState.MISSING)

            app.backups.importFromJson(premiumBackup)
            assertEquals(BackendProfile.PremiumCloud, app.backend.activeProfile())
            app.assertNotReady(CredentialState.MISSING)
        }

    @Test
    fun databaseFailureRestoresSettingsTablesAndCredentials() =
        runTest {
            val source = otherDevice.start()
            source.repositories.disableRule("OTHER_RULE", null)
            source.backend.updateBackend(BackendProfile.PremiumCloud, BackendCredentials.None)
            val backup = source.backups.exportToJson()
            val app = storage.start()
            app.populate()
            app.settings.setGloballyPaused(true)
            val before = app.content()
            app.failRuleInserts()

            assertFailsWith<SQLiteException> { app.backups.importFromJson(backup) }

            assertEquals(before, app.content())
            app.assertReady(server, serverLogin)

            val restarted = storage.restart()
            assertEquals(before, restarted.content())
            restarted.assertReady(server, serverLogin)
        }

    @Test
    fun unwritableSettingsOrCredentialsLeaveEverythingUnchanged() =
        runTest {
            val backup = otherDevice.start().backups.exportToJson()
            val app = storage.start()
            app.populate()
            val before = app.content()

            for (file in listOf(storage.settingsFile, storage.credentialsFile)) {
                file.blockWrites()
                assertFailsWith<IOException> { app.backups.importFromJson(backup) }
                file.allowWrites()

                assertEquals(before, app.content())
                app.assertReady(server, serverLogin)
            }

            val restarted = storage.restart()
            assertEquals(before, restarted.content())
            restarted.assertReady(server, serverLogin)
        }

    @Test
    fun pauseRequestedDuringAFailingImportIsNotLost() =
        runTest {
            val app = storage.start()
            app.repositories.disableRule("DASH_RULE", null)
            val backup = app.backups.exportToJson()
            app.failRuleInserts()

            repeat(20) {
                app.settings.setGloballyPaused(false)
                val import =
                    launch(Dispatchers.Default) {
                        assertFailsWith<SQLiteException> { app.backups.importFromJson(backup) }
                    }
                val pause = launch(Dispatchers.Default) { app.settings.setGloballyPaused(true) }
                import.join()
                pause.join()

                assertTrue(app.runtime.globallyPaused)
                assertTrue(app.settings.read().globallyPaused)
            }
        }

    @Test
    fun unusableDocumentsAreRejectedBeforeAnythingChanges() =
        runTest {
            val app = storage.start()
            app.populate()
            val before = app.content()
            val valid = app.backups.exportToJson()
            val malformed = InvalidBackupException.Reason.MALFORMED
            val unsupported = InvalidBackupException.Reason.UNSUPPORTED_VERSION
            val documents =
                mapOf(
                    "" to malformed,
                    "[]" to malformed,
                    valid.dropLast(1) to malformed,
                    valid.edited { remove("backupSchemaVersion") } to malformed,
                    valid.edited { put("backupSchemaVersion", "one") } to malformed,
                    valid.edited { remove("dictionary") } to malformed,
                    valid.editedSettings { put("delimiterDebounceMs", 0) } to malformed,
                    valid.editedSettings { put("composingDebounceMs", -1) } to malformed,
                    valid.editedSettings { put("minAutoCheckChars", -1) } to malformed,
                    valid.editedSettings { put("checkMode", "SOMETIMES") } to malformed,
                    valid.editedSettings { getJSONObject("languageConfig").put("language", "") } to malformed,
                    valid.editedSettings { getJSONObject("activeBackendProfile").put("baseUrl", " ") } to malformed,
                    valid.editedSettings {
                        getJSONObject("activeBackendProfile").put("baseUrl", "https://$USER:$SECRET@lt.example.org")
                    } to malformed,
                    valid.edited { getJSONArray("dictionary").getJSONObject(0).put("word", " ") } to malformed,
                    valid.edited { getJSONArray("appPolicies").getJSONObject(0).put("packageName", "") } to malformed,
                    valid.edited { put("backupSchemaVersion", 2) } to unsupported,
                    """{"backupSchemaVersion":2,"unknown":true}""" to unsupported,
                )

            for ((document, reason) in documents) {
                assertNotEquals(valid, document)
                val failure = assertFailsWith<InvalidBackupException> { app.backups.importFromJson(document) }
                assertEquals(document, reason, failure.reason)
                assertFalse(failure.stackTraceToString().contains(SECRET))
                assertEquals(document, before, app.content())
            }
            app.assertReady(server, serverLogin)
        }

    private fun String.edited(edit: JSONObject.() -> Unit) = JSONObject(this).apply(edit).toString()

    private fun String.editedSettings(edit: JSONObject.() -> Unit) = edited { getJSONObject("settings").edit() }
}
