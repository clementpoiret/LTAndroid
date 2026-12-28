package io.github.clementpoiret.ltandroid.storage

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.LegacyKeysetSerialization
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.integration.android.AndroidKeystore
import com.google.crypto.tink.integration.android.SharedPrefKeysetWriter
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CredentialState
import io.github.clementpoiret.ltandroid.session.RuntimeSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

private const val SECRET = "canary-secret-7f3a"
private const val USER = "canary-user-7f3a"
private const val ASSOCIATED_DATA = "ltandroid.credentials.v1:credentials_v1.enc"

@RunWith(AndroidJUnit4::class)
class CredentialStoreTest {
    @get:Rule
    internal val storage = StorageRule()

    private val premium = BackendProfile.PremiumCloud
    private val premiumKey = BackendCredentials.PremiumKey(USER, SECRET)
    private val bearerServer = BackendProfile.SelfHosted("https://lt.example.org", AuthType.BEARER)
    private val openServer = BackendProfile.SelfHosted("http://100.64.0.1:8010", AuthType.NONE)

    private val keysetPrefs
        get() = storage.context.getSharedPreferences(storage.keysetPrefFileName, Context.MODE_PRIVATE)

    @Test
    fun everyKindOfCredentialsSurvivesARestart() =
        runTest {
            val configurations =
                mapOf(
                    premium to premiumKey,
                    BackendProfile.SelfHosted("https://a.example", AuthType.BASIC) to
                        BackendCredentials.BasicAuth(USER, SECRET),
                    bearerServer to BackendCredentials.BearerToken(SECRET),
                    BackendProfile.SelfHosted("https://b.example/lt", AuthType.CUSTOM_HEADER) to
                        BackendCredentials.CustomHeader("X-Api-Key", SECRET),
                    openServer to BackendCredentials.None,
                )
            var app = storage.start()
            for ((profile, credentials) in configurations) {
                app.backend.updateBackend(profile, credentials)
                app.assertReady(profile, credentials)

                app = storage.restart()
                app.assertReady(profile, credentials)
            }
        }

    @Test
    fun credentialsAreNeverWrittenInClearText() =
        runTest {
            storage.start().backend.updateBackend(premium, premiumKey)

            val files = listOf(storage.credentialsFile, storage.settingsFile)
            assertTrue(files.all { it.length() > 0 })
            for (file in files) {
                val content = file.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse(content.contains(SECRET))
                assertFalse(content.contains(USER))
            }
        }

    @Test
    fun freshInstallIsNotReady() =
        runTest {
            val app = storage.start()

            assertEquals(BackendProfile.Unconfigured, app.backend.activeProfile())
            app.assertNotReady(CredentialState.MISSING)
        }

    @Test
    fun missingBlankOrMismatchedCredentialsAreNotReady() =
        runTest {
            val app = storage.start()
            val unusable =
                listOf(
                    premium to BackendCredentials.None,
                    premium to BackendCredentials.PremiumKey(USER, " "),
                    premium to BackendCredentials.PremiumKey("", SECRET),
                    premium to BackendCredentials.BearerToken(SECRET),
                    bearerServer to BackendCredentials.BearerToken(""),
                    bearerServer to BackendCredentials.BasicAuth(USER, SECRET),
                    openServer to BackendCredentials.BearerToken(SECRET),
                )
            for ((profile, credentials) in unusable) {
                app.backend.updateBackend(profile, credentials)

                assertEquals(profile, app.backend.activeProfile())
                assertEquals(BackendCredentials.None, app.backend.activeCredentials())
                assertEquals(profile == openServer, app.backend.isBackendReady())
                assertEquals(StoredCredentialsEnvelope.EMPTY, app.credentials.read())
            }
        }

    @Test
    fun backendBecomesReadyOnlyAfterPersistedRuntimeSettingsAreVisible() =
        runTest {
            val configured = storage.start()
            configured.backend.updateBackend(premium, premiumKey)
            configured.settings.setGloballyPaused(true)
            configured.settings.setCrashCircuitAcknowledgedAt(42L)
            storage.stop()

            val mayLoadSettings = CountDownLatch(1)
            val blockedThread = Executors.newSingleThreadExecutor()
            blockedThread.execute { mayLoadSettings.await() }
            val app = storage.start(CoroutineScope(SupervisorJob() + blockedThread.asCoroutineDispatcher()))

            // Real time has to pass here, which it does not on the dispatcher of the test.
            val readyTooEarly =
                withContext(Dispatchers.Default) {
                    withTimeoutOrNull(500) { app.backend.observeBackendReady().first { it } }
                }
            var settingsWhenReady: RuntimeSettings? = null
            val observer =
                launch(Dispatchers.Unconfined) {
                    app.backend.observeBackendReady().first { it }
                    settingsWhenReady = app.runtime
                }
            mayLoadSettings.countDown()
            observer.join()
            blockedThread.shutdown()

            assertNull(readyTooEarly)
            assertEquals(true, settingsWhenReady?.globallyPaused)
            assertEquals(42L, settingsWhenReady?.crashCircuitAcknowledgedAt)
            app.assertReady(premium, premiumKey)
        }

    @Test
    fun observersNeverSeeAReadyBackendWithTheCredentialsOfAnotherProfile() =
        runTest {
            val app = storage.start()
            val otherServer = BackendProfile.SelfHosted("https://other.example.org", AuthType.BEARER)
            val expected =
                mapOf(
                    bearerServer to BackendCredentials.BearerToken("first"),
                    otherServer to BackendCredentials.BearerToken("second"),
                )
            val seen = mutableSetOf<Pair<BackendProfile, BackendCredentials>>()
            val observer =
                launch(Dispatchers.Unconfined) {
                    app.backend.observeBackendReady().collect { ready ->
                        if (ready) seen += app.backend.activeProfile() to app.backend.activeCredentials()
                    }
                }

            repeat(5) { expected.forEach { (profile, credentials) -> app.backend.updateBackend(profile, credentials) } }
            observer.cancel()

            assertEquals(expected.toList().toSet(), seen)
        }

    /** Readers obtain the profile and the credentials separately, so no order of replacing them is safe by itself. */
    @Test
    fun credentialsAreWithdrawnBeforeTheProfileChanges() =
        runTest {
            val app = storage.start()
            app.backend.updateBackend(premium, premiumKey)
            app.backend.clearCredentials()
            val availableAtChange = mutableListOf<Pair<BackendProfile, BackendCredentials>>()
            val observer =
                launch(Dispatchers.Unconfined) {
                    app.backend.observeActiveProfile().collect {
                        availableAtChange += it to app.backend.activeCredentials()
                    }
                }

            app.backend.updateBackend(bearerServer, BackendCredentials.BearerToken(SECRET))
            app.backend.updateBackend(premium, premiumKey)
            app.backend.updateBackend(openServer, BackendCredentials.None)
            observer.cancel()

            assertEquals(
                listOf(premium, bearerServer, premium, openServer).map { it to BackendCredentials.None },
                availableAtChange,
            )
        }

    @Test
    fun updateCancelledMidwayStillTakesEffect() =
        runTest {
            val app = storage.start()
            app.backend.updateBackend(premium, premiumKey)
            val token = BackendCredentials.BearerToken(SECRET)
            val update = launch(start = CoroutineStart.LAZY) { app.backend.updateBackend(bearerServer, token) }
            val canceller =
                launch(Dispatchers.Unconfined) {
                    app.backend.observeBackendReady().first { ready -> !ready }
                    update.cancel()
                }

            update.join()
            canceller.join()

            assertTrue(update.isCancelled)
            app.assertReady(bearerServer, token)
            storage.restart().assertReady(bearerServer, token)
        }

    @Test
    fun credentialsBoundToAnotherProfileAreTreatedAsMissing() =
        runTest {
            val app = storage.start()
            app.backend.updateBackend(bearerServer, BackendCredentials.BearerToken("old"))
            // The state left behind when the process dies between the two writes of a configuration change.
            val otherServer = BackendProfile.SelfHosted("https://other.example.org", AuthType.BEARER)
            app.credentials.write(
                StoredCredentialsEnvelope(otherServer.profileKey(), BackendCredentialsDto.BearerToken(SECRET)),
            )

            val restarted = storage.restart()

            assertEquals(bearerServer, restarted.backend.activeProfile())
            restarted.assertNotReady(CredentialState.MISSING)
        }

    @Test
    fun configurationStaysActiveWhenEitherHalfOfAnUpdateCannotBeWritten() =
        runTest {
            val app = storage.start()
            app.backend.updateBackend(premium, premiumKey)

            for (file in listOf(storage.settingsFile, storage.credentialsFile)) {
                file.blockWrites()
                assertFailsWith<IOException> {
                    app.backend.updateBackend(bearerServer, BackendCredentials.BearerToken("new"))
                }
                file.allowWrites()
                app.assertReady(premium, premiumKey)
            }

            storage.restart().assertReady(premium, premiumKey)
        }

    @Test
    fun clearedCredentialsBlockUntilTheyAreEnteredAgain() =
        runTest {
            val app = storage.start()
            app.backend.updateBackend(premium, premiumKey)

            app.backend.clearCredentials()
            app.assertNotReady(CredentialState.MISSING)

            val restarted = storage.restart()
            restarted.assertNotReady(CredentialState.MISSING)
            restarted.backend.updateBackend(premium, premiumKey)
            restarted.assertReady(premium, premiumKey)
        }

    @Test
    fun damagedCiphertextRequiresReentry() {
        assertRecoversFrom { storage.credentialsFile.writeText("not a ciphertext") }
        assertRecoversFrom { storage.credentialsFile.writeBytes(ByteArray(0)) }
        assertRecoversFrom {
            val ciphertext = storage.credentialsFile.readBytes()
            ciphertext[ciphertext.lastIndex] = (ciphertext.last().toInt() xor 1).toByte()
            storage.credentialsFile.writeBytes(ciphertext)
        }
    }

    @Test
    fun damagedKeysetRequiresReentry() {
        assertRecoversFrom { keysetPrefs.edit().putString(storage.keysetName, "not hex").commit() }
        assertRecoversFrom { keysetPrefs.edit().putString(storage.keysetName, "ffffffffffff").commit() }
        assertRecoversFrom { keysetPrefs.edit().putInt(storage.keysetName, 1).commit() }
        assertRecoversFrom { keysetPrefs.edit().clear().commit() }
    }

    @Test
    fun lostMasterKeyRequiresReentry() {
        assertRecoversFrom { AndroidKeystore.deleteKey(storage.masterKeyAlias) }
        assertRecoversFrom {
            AndroidKeystore.deleteKey(storage.masterKeyAlias)
            AndroidKeystore.generateNewAes256GcmKey(storage.masterKeyAlias)
        }
    }

    private fun assertRecoversFrom(damage: () -> Unit) =
        runTest {
            storage.restart().backend.updateBackend(premium, premiumKey)
            storage.stop()
            val lostKeyset = keysetPrefs.getString(storage.keysetName, null)
            val sealedByLostMasterKey =
                AndroidKeystore.getAead(storage.masterKeyAlias).encrypt(byteArrayOf(1), byteArrayOf())
            damage()

            val damaged = storage.start()
            assertEquals(premium, damaged.backend.activeProfile())
            damaged.assertNotReady(CredentialState.CORRUPTED_REQUIRES_REENTRY)
            val keyset = keysetPrefs.getString(storage.keysetName, null)
            assertFalse(keyset == null || keyset == lostKeyset)
            assertThrows(GeneralSecurityException::class.java) {
                AndroidKeystore.getAead(storage.masterKeyAlias).decrypt(sealedByLostMasterKey, byteArrayOf())
            }

            val restarted = storage.restart()
            restarted.assertNotReady(CredentialState.CORRUPTED_REQUIRES_REENTRY)
            restarted.backend.updateBackend(premium, premiumKey)
            restarted.assertReady(premium, premiumKey)

            storage.restart().assertReady(premium, premiumKey)
        }

    @Test
    fun damagedKeysetWithoutStoredCredentialsDoesNotPreventEnteringThem() =
        runTest {
            keysetPrefs.edit().putString(storage.keysetName, "not hex").commit()
            val app = storage.start()

            app.backend.updateBackend(premium, premiumKey)

            app.assertReady(premium, premiumKey)
            storage.restart().assertReady(premium, premiumKey)
        }

    /** Tink writes such a keyset, and later accepts it, when the Keystore fails while the keyset is created. */
    @Test
    fun keysetStoredInClearTextIsReplacedInsteadOfUsed() =
        runTest {
            AndroidKeystore.generateNewAes256GcmKey(storage.masterKeyAlias)
            AeadConfig.register()
            LegacyKeysetSerialization.serializeKeyset(
                KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get()),
                SharedPrefKeysetWriter(storage.context, storage.keysetName, storage.keysetPrefFileName),
                InsecureSecretKeyAccess.get(),
                RegistryConfiguration.get(),
            )
            val clearTextKeyset = keysetPrefs.getString(storage.keysetName, null)
            val app = storage.start()

            app.backend.updateBackend(premium, premiumKey)

            assertNotEquals(clearTextKeyset, keysetPrefs.getString(storage.keysetName, null))
            app.assertReady(premium, premiumKey)
            storage.restart().assertReady(premium, premiumKey)
        }

    /** Another name or associated data would lose the credentials of installed apps or let device backups copy them. */
    @Test
    fun installedAppsKeepFindingTheirCredentials() =
        runTest {
            val file = File(storage.context.filesDir, "datastore/credentials_v1.enc")
            val keysetPrefFileName = "ltandroid_tink_keyset_prefs"
            val masterKeyAlias = "ltandroid_cred_master_key"
            val scope = CoroutineScope(SupervisorJob())
            try {
                CredentialStore(storage.context, scope).write(
                    StoredCredentialsEnvelope(premium.profileKey(), BackendCredentialsDto.PremiumKey(USER, SECRET)),
                )

                val keyset =
                    CredentialKeyset(storage.context, keysetPrefFileName, "ltandroid_cred_keyset", masterKeyAlias)
                val plaintext = keyset.aead().decrypt(file.readBytes(), ASSOCIATED_DATA.encodeToByteArray())
                assertTrue(plaintext.decodeToString().contains(SECRET))
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
                file.delete()
                storage.context.deleteSharedPreferences(keysetPrefFileName)
                AndroidKeystore.deleteKey(masterKeyAlias)
            }
        }

    @Test
    fun damagedCredentialsDoNotBlockAServerThatNeedsNone() =
        runTest {
            val app = storage.start()
            app.backend.updateBackend(premium, premiumKey)
            app.settings.setBackendProfile(openServer.toDto())
            storage.stop()
            storage.credentialsFile.writeText("not a ciphertext")

            storage.start().assertReady(openServer, BackendCredentials.None)
        }

    @Test
    fun serverUrlContainingCredentialsIsRejectedWithoutRepeatingIt() =
        runTest {
            val app = storage.start()
            app.backend.updateBackend(premium, premiumKey)

            for (url in listOf("https://$USER:$SECRET@lt.example.org/v2", "$USER:$SECRET@lt.example.org", " ")) {
                val failure =
                    assertFailsWith<IllegalArgumentException> {
                        app.backend.updateBackend(
                            BackendProfile.SelfHosted(url, AuthType.NONE),
                            BackendCredentials.None,
                        )
                    }
                assertFalse(failure.stackTraceToString().contains(SECRET))
            }

            app.assertReady(premium, premiumKey)
        }

    @Test
    fun storedCredentialsAreRedactedWhenPrinted() {
        val credentials =
            listOf(
                BackendCredentialsDto.PremiumKey(USER, SECRET),
                BackendCredentialsDto.BasicAuth(USER, SECRET),
                BackendCredentialsDto.BearerToken(SECRET),
                BackendCredentialsDto.CustomHeader(USER, SECRET),
            )
        for (stored in credentials) {
            val printed = StoredCredentialsEnvelope("premium_cloud", stored).toString()
            assertFalse(printed.contains(SECRET))
            assertFalse(printed.contains(USER))
        }
    }

    @Test
    fun undecodableCredentialsAreNotQuotedInTheException() =
        runTest {
            val keyset =
                CredentialKeyset(
                    storage.context,
                    storage.keysetPrefFileName,
                    storage.keysetName,
                    storage.masterKeyAlias,
                )
            val ciphertext =
                keyset.aead().encrypt(
                    """{"credentials":"$SECRET"""".encodeToByteArray(),
                    ASSOCIATED_DATA.encodeToByteArray(),
                )

            val failure =
                assertFailsWith<CorruptionException> {
                    EncryptedCredentialsSerializer(keyset).readFrom(ciphertext.inputStream())
                }

            assertEquals("The stored credentials cannot be decoded", failure.message)
            assertFalse(failure.stackTraceToString().contains(SECRET))
        }
}
