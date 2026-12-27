package io.github.clementpoiret.ltandroid

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.widget.Toast
import io.github.clementpoiret.ltandroid.bridge.SystemContextInspector
import io.github.clementpoiret.ltandroid.diagnostics.ServiceDiagnosticsDumper
import io.github.clementpoiret.ltandroid.diagnostics.ServiceState
import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import io.github.clementpoiret.ltandroid.policy.InputPolicyEngine
import io.github.clementpoiret.ltandroid.policy.PolicyConfig
import io.github.clementpoiret.ltandroid.policy.SecurityPackages
import io.github.clementpoiret.ltandroid.session.BackendConfigPort
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CheckPipeline
import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.SessionController
import io.github.clementpoiret.ltandroid.session.VolatileTraceRingBuffer
import io.github.clementpoiret.ltandroid.storage.BackendConfigRepository
import io.github.clementpoiret.ltandroid.storage.CredentialStore
import io.github.clementpoiret.ltandroid.storage.LocalRepositories
import io.github.clementpoiret.ltandroid.storage.LtLocalDatabase
import io.github.clementpoiret.ltandroid.storage.SettingsBackupCodec
import io.github.clementpoiret.ltandroid.storage.SettingsStore
import io.github.clementpoiret.ltandroid.tile.PauseQuickSettingsTileService
import io.github.clementpoiret.ltandroid.transport.LanguageToolClient
import io.github.clementpoiret.ltandroid.transport.TransportCircuitBreaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Allowlist and endpoint used only while the debug build is driven from `adb shell`. */
data class SpikeOverride(
    val allowlistedPackages: Set<String>,
    val profile: BackendProfile,
    val lastEditOutcome: EditOutcome? = null,
)

/**
 * Why checking is or is not running. When several reasons apply, the first one counts: the pause comes before all others
 * because the user chose it and must be able to end it whatever else is wrong.
 */
enum class ServiceReadiness { PAUSED, SETUP_REQUIRED, CRASH_GUARD, SERVICE_OFF, NO_APPS_ALLOWED, ACTIVE }

class AppContainer(
    context: Context,
) {
    private val appContext = context.applicationContext

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = SettingsStore(appContext, appScope)
    private val credentialStore = CredentialStore(appContext)
    val backendConfig = BackendConfigRepository(settings, credentialStore, appScope)
    private val database = LtLocalDatabase(appContext)
    val repositories = LocalRepositories(database, appScope)
    val backupCodec = SettingsBackupCodec(settings, backendConfig, repositories)
    val inspector = SystemContextInspector(appContext)

    val spikeOverride = MutableStateFlow<SpikeOverride?>(null)
    val crashCircuitOpen = MutableStateFlow(false)
    val securityPackages = MutableStateFlow(SecurityPackages())
    val serviceState = MutableStateFlow(ServiceState())
    private val startupLoaded = MutableStateFlow(false)

    @Volatile
    private var lastProcessExitReason: String? = null

    private val effectiveBackendConfig =
        object : BackendConfigPort by backendConfig {
            override suspend fun activeProfile(): BackendProfile =
                spikeOverride.value?.profile ?: backendConfig.activeProfile()

            override suspend fun activeCredentials(): BackendCredentials =
                if (spikeOverride.value != null) BackendCredentials.None else backendConfig.activeCredentials()
        }

    val editorBridge = DelegatingEditorBridgePort()
    val circuitBreaker = TransportCircuitBreaker(SystemClock::elapsedRealtime)
    val gateway = LanguageToolClient(effectiveBackendConfig, circuitBreaker)
    val checkPipeline = CheckPipeline(gateway)
    private val traces = VolatileTraceRingBuffer()

    val sessionController =
        SessionController(
            scope = appScope,
            dispatcher = Dispatchers.Default,
            clock = SystemClock::elapsedRealtime,
            policyEngine = InputPolicyEngine(),
            policyConfig = ::policyConfig,
            checkPipeline = checkPipeline,
            backendConfig = effectiveBackendConfig,
            editorBridge = editorBridge,
            dictionaryRules = repositories,
            appPolicies = repositories,
            settings = settings,
            traces = traces,
            onManualRetry = circuitBreaker::reset,
            onSaveFailed = {
                appScope.launch(Dispatchers.Main) {
                    Toast.makeText(appContext, R.string.ui_error_saving, Toast.LENGTH_LONG).show()
                }
            },
        )

    val diagnosticsDumper =
        ServiceDiagnosticsDumper(
            serviceState = serviceState::value,
            backendProfile = { spikeOverride.value?.profile ?: backendConfig.observeActiveProfile().value },
            session = {
                val session = sessionController.diagnostics.value
                session.copy(lastEditOutcome = spikeOverride.value?.lastEditOutcome ?: session.lastEditOutcome)
            },
            volatileMemoryEmpty = sessionController::isVolatileMemoryEmpty,
            lastProcessExitReason = ::lastProcessExitReason,
            traces = traces::snapshot,
        )

    /**
     * Computed only from what the sources report. The server, for one, is not ready for a moment whenever it is saved,
     * and a source that is back before anybody looked reports nothing. Had [readiness] been called in that moment, then
     * nothing would correct its result, and the service would stay dormant.
     */
    val readinessChanges: Flow<ServiceReadiness> =
        combine(
            settings.observeRuntimeSettings().map { it.globallyPaused },
            combine(startupLoaded, spikeOverride, backendConfig.observeBackendReady(), ::isBackendUsable),
            crashCircuitOpen,
            serviceState.map { it.bound },
            combine(spikeOverride, repositories.observePolicies(), ::allowedPackages),
            ::readinessOf,
        ).distinctUntilChanged()

    init {
        appScope.launch {
            settings.awaitLoaded()
            repositories.awaitLoaded()
            withContext(Dispatchers.IO) {
                val acknowledgedAt = settings.observeRuntimeSettings().value.crashCircuitAcknowledgedAt
                crashCircuitOpen.value = inspector.isCrashCircuitOpen(acknowledgedAt)
                lastProcessExitReason = inspector.lastProcessExitReason()
                refreshSecurityPackages()
            }
            startupLoaded.value = true
        }
        appScope.launch {
            val tile = ComponentName(appContext, PauseQuickSettingsTileService::class.java)
            readinessChanges.collect { TileService.requestListeningState(appContext, tile) }
        }
    }

    /**
     * Returns once the stored configuration is in effect. Until then every backend counts as not ready. While storage
     * cannot be read, for example because the phone has no space left, that takes until it can.
     */
    suspend fun awaitLoaded() {
        startupLoaded.first { it }
    }

    /**
     * Reads every source at call time instead of caching a combined value, so a gate evaluation triggered by one changed
     * source can never see an outdated copy of it. Denies everything until start-up state has been loaded.
     */
    fun policyConfig(): PolicyConfig {
        val override = spikeOverride.value
        return PolicyConfig(
            backendReady = isBackendUsable(startupLoaded.value, override, backendConfig.isBackendReady()),
            globallyPaused = settings.observeRuntimeSettings().value.globallyPaused,
            crashCircuitOpen = crashCircuitOpen.value,
            securityPackages = securityPackages.value,
            allowlistedPackages = allowedPackages(override, repositories.observePolicies().value),
        )
    }

    fun readiness(): ServiceReadiness {
        val config = policyConfig()
        return readinessOf(
            globallyPaused = config.globallyPaused,
            backendReady = config.backendReady,
            crashCircuitOpen = config.crashCircuitOpen,
            serviceBound = serviceState.value.bound,
            allowlistedPackages = config.allowlistedPackages,
        )
    }

    fun refreshSecurityPackages() {
        securityPackages.value = inspector.querySecurityPackages()
    }

    suspend fun acknowledgeCrashCircuit() {
        settings.setCrashCircuitAcknowledgedAt(System.currentTimeMillis())
        crashCircuitOpen.value = false
    }
}

private fun isBackendUsable(
    startupLoaded: Boolean,
    override: SpikeOverride?,
    storedBackendReady: Boolean,
): Boolean = startupLoaded && (override != null || storedBackendReady)

private fun allowedPackages(
    override: SpikeOverride?,
    policies: Map<String, AppPolicyEntry>,
): Set<String> = override?.allowlistedPackages ?: policies.filterValues { it.enabled }.keys

private fun readinessOf(
    globallyPaused: Boolean,
    backendReady: Boolean,
    crashCircuitOpen: Boolean,
    serviceBound: Boolean,
    allowlistedPackages: Set<String>,
): ServiceReadiness =
    when {
        globallyPaused -> ServiceReadiness.PAUSED
        !backendReady -> ServiceReadiness.SETUP_REQUIRED
        crashCircuitOpen -> ServiceReadiness.CRASH_GUARD
        !serviceBound -> ServiceReadiness.SERVICE_OFF
        allowlistedPackages.isEmpty() -> ServiceReadiness.NO_APPS_ALLOWED
        else -> ServiceReadiness.ACTIVE
    }
