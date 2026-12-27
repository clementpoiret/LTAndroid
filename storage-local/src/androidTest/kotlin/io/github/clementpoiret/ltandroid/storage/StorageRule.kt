package io.github.clementpoiret.ltandroid.storage

import android.content.Context
import androidx.datastore.dataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.google.crypto.tink.integration.android.AndroidKeystore
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CredentialState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import java.io.File
import java.util.UUID

/** Storage with file, keyset and database names of its own. Only one [RunningApp] can be open at a time. */
internal class StorageRule : ExternalResource() {
    val context: Context = ApplicationProvider.getApplicationContext()
    private val id = UUID.randomUUID().toString()
    val settingsFile: File = context.dataStoreFile("settings_$id.json")
    val credentialsFile: File = context.dataStoreFile("credentials_$id.enc")
    val databaseName = "local_$id.db"
    val keysetPrefFileName = "keyset_prefs_$id"
    val keysetName = "keyset_$id"
    val masterKeyAlias = "master_key_$id"
    private var running: RunningApp? = null

    fun start(settingsScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)): RunningApp {
        check(running == null)
        return RunningApp(this, settingsScope).also { running = it }
    }

    /** Leaves only what was persisted, like the death of the process. */
    fun stop() {
        running?.close()
        running = null
    }

    fun restart(): RunningApp {
        stop()
        return start()
    }

    override fun after() {
        stop()
        listOf(settingsFile, credentialsFile).forEach { file ->
            file.deleteRecursively()
            file.temporaryFile().deleteRecursively()
        }
        context.deleteDatabase(databaseName)
        context.deleteSharedPreferences(keysetPrefFileName)
        AndroidKeystore.deleteKey(masterKeyAlias)
    }
}

internal class RunningApp(
    rule: StorageRule,
    private val settingsScope: CoroutineScope,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(rule.context, settingsScope, rule.settingsFile.name)
    val credentials =
        CredentialStore(
            rule.context,
            scope,
            rule.credentialsFile.name,
            rule.keysetPrefFileName,
            rule.keysetName,
            rule.masterKeyAlias,
        )
    val backend = BackendConfigRepository(settings, credentials, scope)
    val database = LtLocalDatabase(rule.context, rule.databaseName)
    val repositories = LocalRepositories(database, scope)
    val backups = SettingsBackupCodec(settings, backend, repositories)

    val runtime get() = settings.observeRuntimeSettings().value
    val dictionary get() = repositories.observeDictionary().value
    val disabledRules get() = repositories.observeDisabledRules().value
    val policies get() = repositories.observePolicies().value

    fun close() {
        runBlocking { listOf(scope, settingsScope).forEach { it.coroutineContext[Job]!!.cancelAndJoin() } }
        database.close()
    }
}

/** While a non-empty directory occupies the path of DataStore's temporary file, every write fails with an I/O error. */
internal fun File.blockWrites() {
    File(temporaryFile(), "occupied").mkdirs()
}

internal fun File.allowWrites() {
    temporaryFile().deleteRecursively()
}

private fun File.temporaryFile() = File("$absolutePath.tmp")

/** [org.junit.Assert.assertThrows] cannot call suspending functions. */
internal suspend inline fun <reified T : Throwable> assertFailsWith(block: suspend () -> Unit): T {
    try {
        block()
    } catch (failure: Throwable) {
        if (failure is T) return failure
        throw failure
    }
    throw AssertionError("Expected ${T::class.java.simpleName}")
}

internal suspend fun RunningApp.assertReady(
    profile: BackendProfile,
    credentials: BackendCredentials,
) {
    assertEquals(profile, backend.activeProfile())
    assertEquals(profile, backend.observeActiveProfile().value)
    assertEquals(credentials, backend.activeCredentials())
    assertEquals(CredentialState.LOADED, backend.observeCredentialState().value)
    assertTrue(backend.isBackendReady())
}

internal suspend fun RunningApp.assertNotReady(expected: CredentialState) {
    assertEquals(BackendCredentials.None, backend.activeCredentials())
    assertEquals(expected, backend.observeCredentialState().value)
    assertFalse(backend.isBackendReady())
}
