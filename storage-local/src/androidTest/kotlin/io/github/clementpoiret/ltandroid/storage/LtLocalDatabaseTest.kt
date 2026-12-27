package io.github.clementpoiret.ltandroid.storage

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val SIGNAL = "org.thoughtcrime.securesms"

@RunWith(AndroidJUnit4::class)
class LtLocalDatabaseTest {
    @get:Rule
    internal val storage = StorageRule()

    private val RunningApp.words get() = dictionary.map { it.word to it.caseSensitive }
    private val RunningApp.rules get() = disabledRules.map { it.ruleId to it.scopePackage }

    @Test
    fun databaseUsesWriteAheadLoggingAndDeclaresAllTablesAndIndexes() {
        val db = storage.start().database.writableDatabase

        assertTrue(db.isWriteAheadLoggingEnabled)
        assertEquals(1, db.version)
        assertEquals(
            setOf(
                "personal_dictionary",
                "app_policies",
                "disabled_rules",
                "idx_dict_lookup",
                "idx_disabled_rules_unique",
            ),
            db.schemaObjects(),
        )
    }

    @Test
    fun spellingsDifferingInCaseCoexistOnlyWhenCaseSensitive() =
        runTest {
            val app = storage.start()

            app.repositories.addWord("apple", caseSensitive = true, languageTag = null)
            app.repositories.addWord("Apple", caseSensitive = true, languageTag = null)
            app.repositories.addWord("APPLE", caseSensitive = false, languageTag = null)
            app.repositories.addWord("aPPle", caseSensitive = false, languageTag = null)

            assertEquals(listOf("apple" to true, "Apple" to true, "APPLE" to false), app.words)
            assertEquals(listOf("apple", "Apple", "apple"), app.dictionary.map { it.normalizedKey })
        }

    @Test
    fun repeatedWordKeepsTheFirstEntryPerLanguage() =
        runTest {
            val app = storage.start()
            app.repositories.addWord("chat", caseSensitive = false, languageTag = null)
            val first = app.dictionary.single()

            app.repositories.addWord("chat", caseSensitive = false, languageTag = null)
            assertEquals(listOf(first), app.dictionary)

            app.repositories.addWord("chat", caseSensitive = false, languageTag = "fr")
            app.repositories.addWord("chat", caseSensitive = false, languageTag = "fr")
            assertEquals(listOf(null, "fr"), app.dictionary.map { it.languageTag })
        }

    @Test
    fun wordsAreTrimmedAndTheirKeyIsNormalized() =
        runTest {
            val app = storage.start()

            app.repositories.addWord(" L\u2019Oréal ", caseSensitive = false, languageTag = null)

            val entry = app.dictionary.single()
            assertEquals("L\u2019Oréal", entry.word)
            assertEquals("l'oréal", entry.normalizedKey)
        }

    @Test
    fun blankTextIsRejected() =
        runTest {
            val app = storage.start()

            assertFailsWith<IllegalArgumentException> { app.repositories.addWord(" \n", false, null) }
            assertFailsWith<IllegalArgumentException> { app.repositories.disableRule("", null) }
            assertFailsWith<IllegalArgumentException> { app.repositories.setEnabled(" ", true) }

            app.repositories.awaitLoaded()
            assertTrue(app.dictionary.isEmpty())
            assertTrue(app.disabledRules.isEmpty())
            assertTrue(app.policies.isEmpty())
        }

    @Test
    fun textThatLooksLikeSqlIsStoredVerbatim() =
        runTest {
            val app = storage.start()
            val hostile = "x'); DROP TABLE personal_dictionary; --"

            app.repositories.addWord(hostile, caseSensitive = true, languageTag = null)
            app.repositories.disableRule(hostile, hostile)
            app.repositories.setDefaultLanguage(hostile, hostile)

            assertEquals(listOf(hostile to true), app.words)
            assertEquals(listOf(hostile to hostile), app.rules)
            assertEquals(hostile, app.policies.getValue(hostile).defaultLanguage)
        }

    @Test
    fun removingAWordKeepsTheOthers() =
        runTest {
            val app = storage.start()
            app.repositories.addWord("one", caseSensitive = false, languageTag = null)
            app.repositories.addWord("two", caseSensitive = false, languageTag = null)

            app.repositories.removeWord(app.dictionary.first().id)

            assertEquals(listOf("two" to false), app.words)
        }

    @Test
    fun globalAndPerAppRulesAreIndependent() =
        runTest {
            val app = storage.start()

            app.repositories.disableRule("UPPERCASE_SENTENCE_START", null)
            app.repositories.disableRule("UPPERCASE_SENTENCE_START", null)
            app.repositories.disableRule("UPPERCASE_SENTENCE_START", SIGNAL)
            assertEquals(
                listOf("UPPERCASE_SENTENCE_START" to null, "UPPERCASE_SENTENCE_START" to SIGNAL),
                app.rules,
            )

            app.repositories.enableRule("UPPERCASE_SENTENCE_START", null)
            assertEquals(listOf("UPPERCASE_SENTENCE_START" to SIGNAL), app.rules)

            app.repositories.enableRule("UPPERCASE_SENTENCE_START", SIGNAL)
            assertTrue(app.rules.isEmpty())
        }

    @Test
    fun policySettersCreateADisabledRowAndKeepOtherColumns() =
        runTest {
            val app = storage.start()

            app.repositories.setDefaultLanguage(SIGNAL, "fr")
            val created = AppPolicyEntry(SIGNAL, enabled = false, forceReadOnly = false, "fr", casualChatPreset = false)
            assertEquals(mapOf(SIGNAL to created), app.policies)

            app.repositories.setEnabled(SIGNAL, true)
            app.repositories.setForceReadOnly(SIGNAL, true)
            app.repositories.setCasualChatPreset(SIGNAL, true)
            val changed = AppPolicyEntry(SIGNAL, enabled = true, forceReadOnly = true, "fr", casualChatPreset = true)
            assertEquals(mapOf(SIGNAL to changed), app.policies)

            app.repositories.setDefaultLanguage(SIGNAL, null)
            assertEquals(mapOf(SIGNAL to changed.copy(defaultLanguage = null)), app.policies)

            app.repositories.setEnabled("app.other", true)
            assertEquals(
                AppPolicyEntry("app.other", enabled = true, forceReadOnly = false, null, casualChatPreset = false),
                app.policies["app.other"],
            )
        }

    @Test
    fun concurrentPolicySettersDoNotLoseEachOthersChanges() =
        runTest {
            val app = storage.start()
            val packages = (1..10).map { "app.number$it" }

            packages
                .flatMap { name ->
                    listOf(
                        launch(Dispatchers.Default) { app.repositories.setEnabled(name, true) },
                        launch(Dispatchers.Default) { app.repositories.setForceReadOnly(name, true) },
                        launch(Dispatchers.Default) { app.repositories.setDefaultLanguage(name, "de-DE") },
                        launch(Dispatchers.Default) { app.repositories.setCasualChatPreset(name, true) },
                    )
                }.forEach { it.join() }

            assertEquals(
                packages.associateWith {
                    AppPolicyEntry(it, enabled = true, forceReadOnly = true, "de-DE", casualChatPreset = true)
                },
                app.policies,
            )
        }

    @Test
    fun wordWrittenByACancelledCallerIsStillShown() =
        runTest {
            val app = storage.start()
            lateinit var writer: Job
            val db = app.database.writableDatabase
            db.setCustomScalarFunction("cancel_writer") {
                writer.cancel()
                it
            }
            db.execSQL(
                "CREATE TRIGGER cancel_on_insert AFTER INSERT ON personal_dictionary " +
                    "BEGIN SELECT cancel_writer(NEW.word); END",
            )
            writer =
                launch(start = CoroutineStart.LAZY) {
                    app.repositories.addWord("late", caseSensitive = false, languageTag = null)
                }

            writer.join()

            assertTrue(writer.isCancelled)
            assertEquals(listOf("late" to false), app.words)
        }

    @Test
    fun rowsAreLoadedIntoTheFlowsAfterARestart() =
        runTest {
            val app = storage.start()
            app.repositories.addWord("LanguageTool", caseSensitive = true, languageTag = "en-US")
            app.repositories.disableRule("DASH_RULE", SIGNAL)
            app.repositories.setEnabled(SIGNAL, true)
            val dictionary = app.dictionary
            val rules = app.disabledRules
            val policies = app.policies

            val restarted = storage.restart()
            restarted.repositories.awaitLoaded()

            assertEquals(dictionary, restarted.dictionary)
            assertEquals(rules, restarted.disabledRules)
            assertEquals(policies, restarted.policies)
            assertEquals(listOf("LanguageTool" to true), restarted.words)
            assertEquals(listOf("DASH_RULE" to SIGNAL), restarted.rules)
        }

    @Test
    fun upgradeRunsTheNumberedMigrationAndKeepsRows() =
        runTest {
            storage.start().repositories.addWord("kept", caseSensitive = false, languageTag = null)
            storage.stop()

            LtLocalDatabase(storage.context, storage.databaseName, 2, mapOf(1 to ::addNoteColumn)).use { database ->
                val db = database.writableDatabase
                assertEquals(2, db.version)
                db.rawQuery("SELECT word, note FROM personal_dictionary", null).use {
                    assertTrue(it.moveToNext())
                    assertEquals("kept", it.getString(0))
                    assertEquals("none", it.getString(1))
                }
            }
        }

    @Test
    fun newDatabaseGetsTheSameSchemaAsAnUpgradedOne() {
        LtLocalDatabase(storage.context, storage.databaseName, 2, mapOf(1 to ::addNoteColumn)).use { database ->
            val db = database.writableDatabase
            assertEquals(2, db.version)
            db.rawQuery("SELECT note FROM personal_dictionary", null).use { assertEquals(0, it.count) }
        }
    }

    @Test
    fun missingMigrationFailsWithoutTouchingTheDatabase() =
        runTest {
            storage.start().repositories.addWord("kept", caseSensitive = false, languageTag = null)
            storage.stop()

            LtLocalDatabase(storage.context, storage.databaseName, 3, mapOf(1 to ::addNoteColumn)).use { database ->
                assertThrows(IllegalStateException::class.java) { database.writableDatabase }
            }

            val app = storage.start()
            app.repositories.awaitLoaded()
            assertEquals(1, app.database.readableDatabase.version)
            assertEquals(listOf("kept" to false), app.words)
        }

    private fun addNoteColumn(db: SQLiteDatabase) =
        db.execSQL("ALTER TABLE personal_dictionary ADD COLUMN note TEXT NOT NULL DEFAULT 'none'")

    private fun SQLiteDatabase.schemaObjects(): Set<String> {
        val query =
            "SELECT name FROM sqlite_master " +
                "WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'"
        return rawQuery(query, null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }
}
