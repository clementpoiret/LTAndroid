package io.github.clementpoiret.ltandroid.storage

import android.content.Context
import android.database.SQLException
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import io.github.clementpoiret.ltandroid.session.CheckMode
import io.github.clementpoiret.ltandroid.session.LanguageConfig
import io.github.clementpoiret.ltandroid.session.PillAnchor
import io.github.clementpoiret.ltandroid.session.RuntimeSettings
import io.github.clementpoiret.ltandroid.session.SettingsPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val LOAD_RETRY_MS = 2_000L

/**
 * Clear-text application settings. The runtime settings flow holds the defaults until [awaitLoaded] returns and
 * reflects every write before the writing function returns. Setters throw [IllegalArgumentException] for values that
 * could not be loaded again and [IOException] when the file cannot be written.
 */
class SettingsStore internal constructor(
    context: Context,
    scope: CoroutineScope,
    fileName: String,
) : SettingsPort {
    private val dataStore =
        DataStoreFactory.create(
            serializer = AppSettingsSerializer,
            corruptionHandler = ReplaceFileCorruptionHandler { AppSettingsDto() },
            scope = scope + Dispatchers.IO,
            produceFile = { context.dataStoreFile(fileName) },
        )
    private val mutex = Mutex()
    private val runtimeSettings = MutableStateFlow(AppSettingsDto().toRuntimeSettings())
    private val loading = scope.async { retryUntilLoaded { mutex.withLock { publish(read()) } } }

    constructor(context: Context, scope: CoroutineScope) : this(context, scope, "settings_v1.json")

    /** Returns once the flows show the persisted state, which takes until it can be read. */
    suspend fun awaitLoaded() = loading.await()

    override fun observeRuntimeSettings(): StateFlow<RuntimeSettings> = runtimeSettings.asStateFlow()

    override suspend fun updateCheckingSettings(
        checkMode: CheckMode,
        languageConfig: LanguageConfig,
        delimiterDebounceMs: Long,
        composingDebounceMs: Long,
        minAutoCheckChars: Int,
    ) = update {
        it.copy(
            checkMode = checkMode,
            languageConfig = languageConfig.toDto(),
            delimiterDebounceMs = delimiterDebounceMs,
            composingDebounceMs = composingDebounceMs,
            minAutoCheckChars = minAutoCheckChars,
        )
    }

    override suspend fun setGloballyPaused(paused: Boolean) = update { it.copy(globallyPaused = paused) }

    override suspend fun setCrashCircuitAcknowledgedAt(timestampMs: Long) =
        update { it.copy(crashCircuitAcknowledgedAt = timestampMs) }

    /** A position dragged slightly past the screen edge is stored as the edge. */
    override suspend fun setPillAnchor(
        orientation: Int,
        anchor: PillAnchor,
    ) {
        val stored = PillAnchorDto(anchor.edge, anchor.normalizedY.coerceIn(0f, 1f))
        update { it.copy(pillAnchorByOrientation = it.pillAnchorByOrientation + (orientation to stored)) }
    }

    internal suspend fun read(): AppSettingsDto = dataStore.data.first()

    internal suspend fun setBackendProfile(profile: BackendProfileDto) =
        update { it.copy(activeBackendProfile = profile) }

    /**
     * Persists [replacement], then runs [commit] and restores the previous settings if it fails. Other writers wait
     * meanwhile, so restoring cannot undo, for example, a pause requested in between.
     */
    internal suspend fun replaceAll(
        replacement: AppSettingsDto,
        commit: suspend (previous: AppSettingsDto) -> Unit,
    ) = exclusively {
        val previous = read()
        // Outside the `try`: if only the last step of a write fails, DataStore already returns the unwritten value.
        dataStore.updateData { replacement }
        try {
            dataStore.commitOrRestore(previous) { commit(previous) }
        } finally {
            publish(read())
        }
    }

    private suspend fun update(transform: (AppSettingsDto) -> AppSettingsDto) =
        exclusively { publish(dataStore.updateData { transform(it) }) }

    /** Not cancellable: DataStore finishes a write even if the caller is gone, and the flow must then show it. */
    private suspend fun exclusively(block: suspend () -> Unit) =
        mutex.withLock { withContext(NonCancellable) { block() } }

    private fun publish(settings: AppSettingsDto) {
        runtimeSettings.value = settings.toRuntimeSettings()
    }
}

/**
 * A phone without free storage may be unable to open files until space is freed. Failing would take the process down
 * at every start, long after the user has forgotten about the storage.
 */
internal suspend fun <T> retryUntilLoaded(load: suspend () -> T): T {
    while (true) {
        try {
            return load()
        } catch (_: IOException) {
            delay(LOAD_RETRY_MS)
        } catch (_: SQLException) {
            delay(LOAD_RETRY_MS)
        }
    }
}

/** Runs [commit] and writes [previous] back if it fails. */
internal suspend fun <T> DataStore<T>.commitOrRestore(
    previous: T,
    commit: suspend () -> Unit,
) {
    try {
        commit()
    } catch (failure: Exception) {
        try {
            updateData { previous }
        } catch (restoreFailure: IOException) {
            failure.addSuppressed(restoreFailure)
        }
        throw failure
    }
}

private object AppSettingsSerializer : Serializer<AppSettingsDto> {
    override val defaultValue = AppSettingsDto()

    /** [IllegalArgumentException] covers both `SerializationException` and rejected field values. */
    override suspend fun readFrom(input: InputStream): AppSettingsDto {
        val json = input.readBytes().decodeToString()
        return try {
            storageJson.decodeFromString<AppSettingsDto>(json)
        } catch (e: IllegalArgumentException) {
            throw CorruptionException("The settings file cannot be decoded", e)
        }
    }

    override suspend fun writeTo(
        t: AppSettingsDto,
        output: OutputStream,
    ) = output.write(storageJson.encodeToString(t).encodeToByteArray())
}
