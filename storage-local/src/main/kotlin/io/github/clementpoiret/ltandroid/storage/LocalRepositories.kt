package io.github.clementpoiret.ltandroid.storage

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import io.github.clementpoiret.ltandroid.session.AppPolicyPort
import io.github.clementpoiret.ltandroid.session.DictionaryEntry
import io.github.clementpoiret.ltandroid.session.DictionaryRulePort
import io.github.clementpoiret.ltandroid.session.DisabledRuleEntry
import io.github.clementpoiret.ltandroid.session.WordNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val DICTIONARY = "personal_dictionary"
private const val POLICIES = "app_policies"
private const val DISABLED_RULES = "disabled_rules"

internal data class LocalTables(
    val dictionary: List<DictionaryWordDto>,
    val appPolicies: List<AppPolicyDto>,
    val disabledRules: List<DisabledRuleDto>,
)

/**
 * The flows are empty until [awaitLoaded] returns and reflect every write before the writing function returns. Setters
 * throw [IllegalArgumentException] for blank text and [android.database.SQLException] when the database cannot be
 * written.
 */
class LocalRepositories(
    private val database: LtLocalDatabase,
    scope: CoroutineScope,
) : DictionaryRulePort,
    AppPolicyPort {
    private val mutex = Mutex()
    private val dictionary = MutableStateFlow<List<DictionaryEntry>>(emptyList())
    private val disabledRules = MutableStateFlow<List<DisabledRuleEntry>>(emptyList())
    private val policies = MutableStateFlow<Map<String, AppPolicyEntry>>(emptyMap())
    private val loading = scope.async { retryUntilLoaded { withDatabase { refreshAll(it) } } }

    /** Returns once the flows show the persisted rows, which takes until they can be read. */
    suspend fun awaitLoaded() = loading.await()

    override fun observeDictionary(): StateFlow<List<DictionaryEntry>> = dictionary.asStateFlow()

    override fun observeDisabledRules(): StateFlow<List<DisabledRuleEntry>> = disabledRules.asStateFlow()

    override fun observePolicies(): StateFlow<Map<String, AppPolicyEntry>> = policies.asStateFlow()

    /** Surrounding whitespace, typically left by a keyboard suggestion, would keep the word from ever matching. */
    override suspend fun addWord(
        word: String,
        caseSensitive: Boolean,
        languageTag: String?,
    ) {
        val entry = DictionaryWordDto(word.trim(), languageTag, caseSensitive, System.currentTimeMillis())
        withDatabase { db ->
            db.insertWord(entry)
            refreshDictionary(db)
        }
    }

    override suspend fun removeWord(id: Long) =
        withDatabase { db ->
            db.delete(DICTIONARY, "id = ?", arrayOf(id.toString()))
            refreshDictionary(db)
        }

    override suspend fun disableRule(
        ruleId: String,
        scopePackage: String?,
    ) {
        val rule = DisabledRuleDto(ruleId, scopePackage, System.currentTimeMillis())
        withDatabase { db ->
            db.insertRule(rule)
            refreshDisabledRules(db)
        }
    }

    override suspend fun enableRule(
        ruleId: String,
        scopePackage: String?,
    ) = withDatabase { db ->
        val arguments = arrayOf(ruleId, scopePackage.orEmpty())
        db.delete(DISABLED_RULES, "rule_id = ? AND COALESCE(scope_package, '') = ?", arguments)
        refreshDisabledRules(db)
    }

    override suspend fun setEnabled(
        packageName: String,
        enabled: Boolean,
    ) = updatePolicy(packageName) { it.copy(enabled = enabled) }

    override suspend fun setForceReadOnly(
        packageName: String,
        forceReadOnly: Boolean,
    ) = updatePolicy(packageName) { it.copy(forceReadOnly = forceReadOnly) }

    override suspend fun setDefaultLanguage(
        packageName: String,
        language: String?,
    ) = updatePolicy(packageName) { it.copy(defaultLanguage = language) }

    override suspend fun setCasualChatPreset(
        packageName: String,
        enabled: Boolean,
    ) = updatePolicy(packageName) { it.copy(casualChatPreset = enabled) }

    internal suspend fun readTables(): LocalTables =
        withDatabase { db ->
            LocalTables(
                dictionary =
                    db.queryDictionary().map {
                        DictionaryWordDto(it.word, it.languageTag, it.caseSensitive, it.createdAt)
                    },
                appPolicies = db.queryPolicies(),
                disabledRules = db.queryDisabledRules(),
            )
        }

    /** Replaces every row, or none if any of them cannot be written. */
    internal suspend fun replaceTables(tables: LocalTables) =
        withDatabase { db ->
            // `BEGIN IMMEDIATE`: takes the write lock up front instead of failing halfway.
            db.beginTransactionNonExclusive()
            try {
                db.delete(DICTIONARY, null, null)
                db.delete(POLICIES, null, null)
                db.delete(DISABLED_RULES, null, null)
                tables.dictionary.forEach(db::insertWord)
                tables.appPolicies.forEach(db::replacePolicy)
                tables.disabledRules.forEach(db::insertRule)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshAll(db)
        }

    /** Replaces the whole row. As [withDatabase] admits one caller at a time, no other column can change meanwhile. */
    private suspend fun updatePolicy(
        packageName: String,
        change: (AppPolicyDto) -> AppPolicyDto,
    ) = withDatabase { db ->
        val now = System.currentTimeMillis()
        val current =
            db.queryPolicies().find { it.packageName == packageName } ?: AppPolicyDto(packageName, updatedAt = now)
        db.replacePolicy(change(current).copy(updatedAt = now))
        refreshPolicies(db)
    }

    /** As [block] cannot suspend, cancelling the caller never separates a commit from refreshing the flows. */
    private suspend fun <T> withDatabase(block: (SQLiteDatabase) -> T): T =
        mutex.withLock { withContext(Dispatchers.IO) { block(database.writableDatabase) } }

    /** Policies come last: an app must not be seen as enabled before its dictionary and disabled rules are in place. */
    private fun refreshAll(db: SQLiteDatabase) {
        refreshDictionary(db)
        refreshDisabledRules(db)
        refreshPolicies(db)
    }

    private fun refreshDictionary(db: SQLiteDatabase) {
        dictionary.value = db.queryDictionary()
    }

    private fun refreshDisabledRules(db: SQLiteDatabase) {
        disabledRules.value =
            db.queryDisabledRules().map { DisabledRuleEntry(it.ruleId, it.scopePackage, it.createdAt) }
    }

    private fun refreshPolicies(db: SQLiteDatabase) {
        policies.value =
            db.queryPolicies().associate {
                it.packageName to
                    AppPolicyEntry(
                        it.packageName,
                        it.enabled,
                        it.forceReadOnly,
                        it.defaultLanguage,
                        it.casualChatPreset,
                    )
            }
    }
}

private fun SQLiteDatabase.insertWord(entry: DictionaryWordDto) {
    val values = ContentValues()
    values.put("word", entry.word)
    values.put("normalized_key", WordNormalizer.normalize(entry.word, entry.caseSensitive))
    values.put("language_tag", entry.languageTag)
    values.put("case_sensitive", entry.caseSensitive)
    values.put("created_at", entry.createdAt)
    insertWithOnConflict(DICTIONARY, null, values, SQLiteDatabase.CONFLICT_IGNORE)
}

private fun SQLiteDatabase.insertRule(rule: DisabledRuleDto) {
    val values = ContentValues()
    values.put("rule_id", rule.ruleId)
    values.put("scope_package", rule.scopePackage)
    values.put("created_at", rule.createdAt)
    insertWithOnConflict(DISABLED_RULES, null, values, SQLiteDatabase.CONFLICT_IGNORE)
}

private fun SQLiteDatabase.replacePolicy(policy: AppPolicyDto) {
    val values = ContentValues()
    values.put("package_name", policy.packageName)
    values.put("enabled", policy.enabled)
    values.put("force_read_only", policy.forceReadOnly)
    values.put("default_language", policy.defaultLanguage)
    values.put("casual_chat_preset", policy.casualChatPreset)
    values.put("updated_at", policy.updatedAt)
    insertWithOnConflict(POLICIES, null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

private fun SQLiteDatabase.queryDictionary(): List<DictionaryEntry> {
    val columns = arrayOf("id", "word", "normalized_key", "language_tag", "case_sensitive", "created_at")
    return query(DICTIONARY, columns, null, null, null, null, "id").toList {
        DictionaryEntry(
            id = it.getLong(0),
            word = it.getString(1),
            normalizedKey = it.getString(2),
            languageTag = it.getString(3),
            caseSensitive = it.getInt(4) != 0,
            createdAt = it.getLong(5),
        )
    }
}

private fun SQLiteDatabase.queryDisabledRules(): List<DisabledRuleDto> {
    val columns = arrayOf("rule_id", "scope_package", "created_at")
    return query(DISABLED_RULES, columns, null, null, null, null, "rowid").toList {
        DisabledRuleDto(ruleId = it.getString(0), scopePackage = it.getString(1), createdAt = it.getLong(2))
    }
}

private fun SQLiteDatabase.queryPolicies(): List<AppPolicyDto> {
    val columns =
        arrayOf(
            "package_name",
            "enabled",
            "force_read_only",
            "default_language",
            "casual_chat_preset",
            "updated_at",
        )
    return query(POLICIES, columns, null, null, null, null, "package_name").toList {
        AppPolicyDto(
            packageName = it.getString(0),
            enabled = it.getInt(1) != 0,
            forceReadOnly = it.getInt(2) != 0,
            defaultLanguage = it.getString(3),
            casualChatPreset = it.getInt(4) != 0,
            updatedAt = it.getLong(5),
        )
    }
}

private inline fun <T> Cursor.toList(readRow: (Cursor) -> T): List<T> =
    use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(readRow(cursor))
        }
    }
