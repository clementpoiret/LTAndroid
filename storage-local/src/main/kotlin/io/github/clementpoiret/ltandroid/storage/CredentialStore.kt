package io.github.clementpoiret.ltandroid.storage

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.LegacyKeysetSerialization
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.integration.android.AndroidKeystore
import com.google.crypto.tink.integration.android.AndroidKeystoreKmsClient
import com.google.crypto.tink.integration.android.SharedPrefKeysetReader
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendConfigPort
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CredentialState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.ProviderException

private val ASSOCIATED_DATA = "ltandroid.credentials.v1:credentials_v1.enc".encodeToByteArray()

/** [boundProfileKey] names the only endpoint these credentials may ever be sent to. */
@Serializable
internal data class StoredCredentialsEnvelope(
    val boundProfileKey: String,
    val credentials: BackendCredentialsDto,
) {
    companion object {
        val EMPTY = StoredCredentialsEnvelope("", BackendCredentialsDto.None)

        /** Persisted in place of unreadable credentials so that a restart still tells the user why they are gone. */
        val REENTRY_REQUIRED = StoredCredentialsEnvelope("", BackendCredentialsDto.ReentryRequired)
    }
}

@Serializable
internal sealed class BackendCredentialsDto {
    /** Being final, it also replaces the generated `toString` of every subclass, which would print the secrets. */
    final override fun toString() = "[redacted]"

    @Serializable
    @SerialName("none")
    data object None : BackendCredentialsDto()

    @Serializable
    @SerialName("reentry_required")
    data object ReentryRequired : BackendCredentialsDto()

    @Serializable
    @SerialName("premium_key")
    data class PremiumKey(
        val username: String,
        val apiKey: String,
    ) : BackendCredentialsDto()

    @Serializable
    @SerialName("basic_auth")
    data class BasicAuth(
        val username: String,
        val password: String,
    ) : BackendCredentialsDto()

    @Serializable
    @SerialName("bearer_token")
    data class BearerToken(
        val token: String,
    ) : BackendCredentialsDto()

    @Serializable
    @SerialName("custom_header")
    data class CustomHeader(
        val headerName: String,
        val headerValue: String,
    ) : BackendCredentialsDto()
}

private fun BackendCredentialsDto.toDomain(): BackendCredentials =
    when (this) {
        BackendCredentialsDto.None, BackendCredentialsDto.ReentryRequired -> BackendCredentials.None
        is BackendCredentialsDto.PremiumKey -> BackendCredentials.PremiumKey(username, apiKey)
        is BackendCredentialsDto.BasicAuth -> BackendCredentials.BasicAuth(username, password)
        is BackendCredentialsDto.BearerToken -> BackendCredentials.BearerToken(token)
        is BackendCredentialsDto.CustomHeader -> BackendCredentials.CustomHeader(headerName, headerValue)
    }

private fun BackendCredentials.toDto(): BackendCredentialsDto =
    when (this) {
        BackendCredentials.None -> BackendCredentialsDto.None
        is BackendCredentials.PremiumKey -> BackendCredentialsDto.PremiumKey(username, apiKey)
        is BackendCredentials.BasicAuth -> BackendCredentialsDto.BasicAuth(username, password)
        is BackendCredentials.BearerToken -> BackendCredentialsDto.BearerToken(token)
        is BackendCredentials.CustomHeader -> BackendCredentialsDto.CustomHeader(headerName, headerValue)
    }

/** Lazily created AEAD whose keyset is wrapped by an Android Keystore master key. Blocking; call it off the main thread. */
internal class CredentialKeyset(
    private val context: Context,
    private val prefFileName: String,
    private val keysetName: String,
    private val masterKeyAlias: String,
) {
    private var aead: Aead? = null

    /** @throws IOException when the keyset or its master key is unusable. */
    @Synchronized
    fun aead(): Aead = aead ?: load().also { aead = it }

    /**
     * For writing: reading a missing file never touches the keyset, so a damaged one can first surface here, where
     * there is no ciphertext left to lose.
     */
    @Synchronized
    fun aeadOrReset(): Aead =
        try {
            aead()
        } catch (_: IOException) {
            reset()
        }

    /** Destroys the keyset and its master key, which makes existing ciphertext undecryptable, and creates new ones. */
    @Synchronized
    fun reset(): Aead {
        aead = null
        if (!context.deleteSharedPreferences(prefFileName)) throw IOException("The keyset cannot be deleted")
        keystoreOperation { AndroidKeystore.deleteKey(masterKeyAlias) }
        return aead()
    }

    private fun load(): Aead =
        keystoreOperation {
            AeadConfig.register()
            val masterKeyUri = "android-keystore://$masterKeyAlias"
            AndroidKeysetManager
                .Builder()
                .withSharedPref(context, keysetName, prefFileName)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(masterKeyUri)
                .build()
            // The manager silently writes the keyset in clear text when the Keystore fails, and accepts it from then
            // on. Its own handle is therefore not used: this fails unless the master key protects the stored keyset.
            LegacyKeysetSerialization
                .parseEncryptedKeyset(
                    SharedPrefKeysetReader(context, keysetName, prefFileName),
                    AndroidKeystoreKmsClient().getAead(masterKeyUri),
                    byteArrayOf(),
                    RegistryConfiguration.get(),
                ).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }

    /** The Keystore reports some failures as unchecked [ProviderException]s. */
    private inline fun <T> keystoreOperation(block: () -> T): T =
        try {
            block()
        } catch (e: GeneralSecurityException) {
            throw IOException("The credential keyset is unusable", e)
        } catch (e: ProviderException) {
            throw IOException("The credential keyset is unusable", e)
        }
}

internal class EncryptedCredentialsSerializer(
    private val keyset: CredentialKeyset,
) : Serializer<StoredCredentialsEnvelope> {
    override val defaultValue = StoredCredentialsEnvelope.EMPTY

    override suspend fun readFrom(input: InputStream): StoredCredentialsEnvelope {
        val plaintext =
            try {
                keyset.aead().decrypt(input.readBytes(), ASSOCIATED_DATA)
            } catch (e: GeneralSecurityException) {
                throw CorruptionException("The stored credentials cannot be decrypted", e)
            } catch (e: IOException) {
                throw CorruptionException("The stored credentials cannot be decrypted", e)
            }
        return try {
            storageJson.decodeFromString<StoredCredentialsEnvelope>(plaintext.decodeToString())
        } catch (_: IllegalArgumentException) {
            // Deliberately without a cause: the parser quotes its input, here the decrypted credentials.
            throw CorruptionException("The stored credentials cannot be decoded")
        }
    }

    override suspend fun writeTo(
        t: StoredCredentialsEnvelope,
        output: OutputStream,
    ) {
        val plaintext = storageJson.encodeToString(t).encodeToByteArray()
        val ciphertext =
            try {
                keyset.aeadOrReset().encrypt(plaintext, ASSOCIATED_DATA)
            } catch (e: GeneralSecurityException) {
                throw IOException("The credentials cannot be encrypted", e)
            }
        output.write(ciphertext)
    }
}

/** Encrypted at-rest storage of one set of credentials. Use it through [BackendConfigRepository]. */
class CredentialStore internal constructor(
    context: Context,
    scope: CoroutineScope,
    fileName: String,
    keysetPrefFileName: String,
    keysetName: String,
    masterKeyAlias: String,
) {
    private val keyset = CredentialKeyset(context, keysetPrefFileName, keysetName, masterKeyAlias)
    private val dataStore =
        DataStoreFactory.create(
            serializer = EncryptedCredentialsSerializer(keyset),
            corruptionHandler =
                ReplaceFileCorruptionHandler {
                    // DataStore re-reads the file and overwrites it only if it is still unreadable. Deleting it here
                    // would therefore make lost credentials look like credentials that were never entered.
                    keyset.reset()
                    StoredCredentialsEnvelope.REENTRY_REQUIRED
                },
            scope = scope + Dispatchers.IO,
            produceFile = { context.dataStoreFile(fileName) },
        )

    constructor(context: Context, scope: CoroutineScope = CoroutineScope(SupervisorJob())) : this(
        context,
        scope,
        fileName = "credentials_v1.enc",
        keysetPrefFileName = "ltandroid_tink_keyset_prefs",
        keysetName = "ltandroid_cred_keyset",
        masterKeyAlias = "ltandroid_cred_master_key",
    )

    /** Credentials that stay unreadable even after resetting the keyset are reported as requiring re-entry as well. */
    internal suspend fun read(): StoredCredentialsEnvelope =
        try {
            dataStore.data.first()
        } catch (_: IOException) {
            StoredCredentialsEnvelope.REENTRY_REQUIRED
        }

    internal suspend fun write(envelope: StoredCredentialsEnvelope) {
        dataStore.updateData { envelope }
    }

    /** Persists [replacement], then runs [commit] and restores the previous credentials if it fails. */
    internal suspend fun replace(
        replacement: StoredCredentialsEnvelope,
        commit: suspend () -> Unit,
    ) {
        val previous = read()
        write(replacement)
        dataStore.commitOrRestore(previous, commit)
    }
}

/**
 * Combines the profile in [SettingsStore] with the credentials in [CredentialStore].
 *
 * The backend is ready exactly while the credential state is [CredentialState.LOADED], meaning that everything the
 * active profile needs is available; a self-hosted server without authentication needs nothing, so a damaged credential
 * store does not block it. The backend is not ready before the persisted state has been loaded, at which point the
 * runtime settings already show their persisted values, nor while the configuration is being changed.
 */
class BackendConfigRepository(
    private val settingsStore: SettingsStore,
    private val credentialStore: CredentialStore,
    scope: CoroutineScope,
) : BackendConfigPort {
    private val mutex = Mutex()
    private val profile = MutableStateFlow<BackendProfile>(BackendProfile.Unconfigured)
    private val credentialState = MutableStateFlow(CredentialState.MISSING)
    private val backendReady = MutableStateFlow(false)

    @Volatile
    private var credentials: BackendCredentials = BackendCredentials.None

    private val loading =
        scope.async {
            settingsStore.awaitLoaded()
            mutex.withLock { publish() }
        }

    override suspend fun activeProfile(): BackendProfile {
        loading.await()
        return profile.value
    }

    override suspend fun activeCredentials(): BackendCredentials {
        loading.await()
        return credentials
    }

    fun observeActiveProfile(): StateFlow<BackendProfile> = profile.asStateFlow()

    override fun isBackendReady(): Boolean = backendReady.value

    override fun observeBackendReady(): StateFlow<Boolean> = backendReady.asStateFlow()

    override fun observeCredentialState(): StateFlow<CredentialState> = credentialState.asStateFlow()

    /**
     * Credentials that are blank or of the wrong type for [profile] are not stored, which leaves the state at
     * [CredentialState.MISSING]. If either half cannot be written, the previous configuration stays active.
     *
     * @throws IllegalArgumentException when the server URL is blank or contains credentials
     * @throws IOException when the configuration cannot be written
     */
    override suspend fun updateBackend(
        profile: BackendProfile,
        credentials: BackendCredentials,
    ) {
        val storedProfile = profile.toDto()
        val envelope =
            if (credentials != BackendCredentials.None && credentials.satisfy(profile)) {
                StoredCredentialsEnvelope(profile.profileKey(), credentials.toDto())
            } else {
                StoredCredentialsEnvelope.EMPTY
            }
        change {
            // Until the profile follows, these credentials are bound to an inactive endpoint and thus never used.
            credentialStore.replace(envelope) { settingsStore.setBackendProfile(storedProfile) }
        }
    }

    override suspend fun clearCredentials() = change { credentialStore.write(StoredCredentialsEnvelope.EMPTY) }

    /**
     * Replaces the settings, erases the credentials if they belong to another endpoint, and runs [importTables]. If
     * any of this fails, the previous settings and credentials are restored.
     */
    internal suspend fun importSettings(
        imported: AppSettingsDto,
        importTables: suspend () -> Unit,
    ) = change {
        settingsStore.replaceAll(imported) { previous ->
            if (imported.activeBackendProfile == previous.activeBackendProfile) {
                importTables()
            } else {
                credentialStore.replace(StoredCredentialsEnvelope.EMPTY, commit = importTables)
            }
        }
    }

    /** Not cancellable, so that observers always end up with what was persisted. */
    private suspend fun change(block: suspend () -> Unit) {
        loading.await()
        mutex.withLock {
            withContext(NonCancellable) {
                backendReady.value = false
                try {
                    block()
                } finally {
                    publish()
                }
            }
        }
    }

    private suspend fun publish() {
        val activeProfile = settingsStore.read().activeBackendProfile.toDomain()
        val stored = credentialStore.read()
        val usable =
            if (stored.boundProfileKey == activeProfile.profileKey()) {
                stored.credentials.toDomain()
            } else {
                BackendCredentials.None
            }
        val state =
            when {
                usable.satisfy(activeProfile) -> CredentialState.LOADED
                stored == StoredCredentialsEnvelope.REENTRY_REQUIRED -> CredentialState.CORRUPTED_REQUIRES_REENTRY
                else -> CredentialState.MISSING
            }
        // Readers fetch the two separately and must not get the credentials of one endpoint with the other endpoint.
        credentials = BackendCredentials.None
        profile.value = activeProfile
        credentials = usable
        credentialState.value = state
        backendReady.value = state == CredentialState.LOADED
    }
}

private fun BackendCredentials.satisfy(profile: BackendProfile): Boolean =
    when (profile) {
        BackendProfile.Unconfigured -> false
        BackendProfile.PremiumCloud ->
            this is BackendCredentials.PremiumKey && username.isNotBlank() && apiKey.isNotBlank()
        is BackendProfile.SelfHosted ->
            when (profile.authType) {
                AuthType.NONE -> this is BackendCredentials.None
                AuthType.BASIC ->
                    this is BackendCredentials.BasicAuth && username.isNotBlank() && password.isNotBlank()
                AuthType.BEARER -> this is BackendCredentials.BearerToken && token.isNotBlank()
                AuthType.CUSTOM_HEADER ->
                    this is BackendCredentials.CustomHeader && headerName.isNotBlank() && headerValue.isNotBlank()
            }
    }
