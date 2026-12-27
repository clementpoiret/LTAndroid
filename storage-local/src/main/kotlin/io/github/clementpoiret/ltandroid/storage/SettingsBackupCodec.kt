package io.github.clementpoiret.ltandroid.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val BACKUP_SCHEMA_VERSION = 1

@Serializable
internal data class SettingsBackupEnvelope(
    val backupSchemaVersion: Int,
    val settings: AppSettingsDto,
    val dictionary: List<DictionaryWordDto>,
    val appPolicies: List<AppPolicyDto>,
    val disabledRules: List<DisabledRuleDto>,
)

/** The document is not a backup this version can import. Nothing was modified. */
class InvalidBackupException(
    val reason: Reason,
) : Exception("The backup cannot be imported: $reason") {
    enum class Reason { MALFORMED, UNSUPPORTED_VERSION }
}

/** Converts settings, dictionary, app policies and disabled rules from and to JSON. Backups never hold credentials. */
class SettingsBackupCodec(
    private val settingsStore: SettingsStore,
    private val backendConfig: BackendConfigRepository,
    private val repositories: LocalRepositories,
) {
    /** Keeps an export from mixing old and new data while an import is running. */
    private val mutex = Mutex()

    suspend fun exportToJson(): String =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val tables = repositories.readTables()
                storageJson.encodeToString(
                    SettingsBackupEnvelope(
                        backupSchemaVersion = BACKUP_SCHEMA_VERSION,
                        settings = settingsStore.read(),
                        dictionary = tables.dictionary,
                        appPolicies = tables.appPolicies,
                        disabledRules = tables.disabledRules,
                    ),
                )
            }
        }

    /**
     * Replaces all tables and all settings but the acknowledged crashes, which are those of this device. Unpauses
     * checking, and erases the credentials if the backup names another backend profile. If any of these cannot be
     * written, the previous state is restored.
     *
     * @throws InvalidBackupException before anything is modified
     * @throws java.io.IOException when the settings or credentials cannot be written
     * @throws android.database.SQLException when the tables cannot be written
     */
    suspend fun importFromJson(json: String) =
        withContext(Dispatchers.IO) {
            val backup = decode(json)
            val tables = LocalTables(backup.dictionary, backup.appPolicies, backup.disabledRules)
            mutex.withLock {
                val settings =
                    backup.settings.copy(
                        globallyPaused = false,
                        crashCircuitAcknowledgedAt = settingsStore.read().crashCircuitAcknowledgedAt,
                    )
                backendConfig.importSettings(settings) { repositories.replaceTables(tables) }
            }
        }

    /** The version is checked first because the rest of an unknown version cannot be interpreted. */
    private fun decode(json: String): SettingsBackupEnvelope =
        try {
            val document = storageJson.parseToJsonElement(json).jsonObject
            val version = requireNotNull(document["backupSchemaVersion"]) { "Missing version" }.jsonPrimitive.int
            if (version != BACKUP_SCHEMA_VERSION) {
                throw InvalidBackupException(InvalidBackupException.Reason.UNSUPPORTED_VERSION)
            }
            storageJson.decodeFromJsonElement<SettingsBackupEnvelope>(document)
        } catch (_: IllegalArgumentException) {
            // Deliberately without a cause: the parser quotes the document, which holds personal data.
            throw InvalidBackupException(InvalidBackupException.Reason.MALFORMED)
        }
}
