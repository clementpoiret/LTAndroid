package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import kotlinx.coroutines.flow.StateFlow

interface LanguageToolGateway {
    suspend fun check(request: CheckRequest): GatewayResult

    suspend fun testConnection(
        profile: BackendProfile,
        credentials: BackendCredentials,
    ): ConnectionProbeResult
}

interface BackendConfigPort {
    suspend fun activeProfile(): BackendProfile

    suspend fun activeCredentials(): BackendCredentials

    fun isBackendReady(): Boolean

    fun observeBackendReady(): StateFlow<Boolean>

    fun observeCredentialState(): StateFlow<CredentialState>

    suspend fun updateBackend(
        profile: BackendProfile,
        credentials: BackendCredentials,
    )

    suspend fun clearCredentials()
}

interface EditorBridgePort {
    /**
     * At most 2,000 code units on each side of the caret. Selected text does not extend the window, because everything in
     * it may be sent without a tap. Null when the editor does not answer.
     */
    suspend fun readSnapshot(
        sessionId: String,
        revision: Long,
    ): TextSnapshot?

    suspend fun applyReplacement(
        proposal: MatchProposal,
        replacement: String,
        originalCaretAbs: Int,
    ): EditOutcome

    suspend fun applyUndo(undo: UndoSnapshot): EditOutcome
}

interface DictionaryRulePort {
    fun observeDictionary(): StateFlow<List<DictionaryEntry>>

    fun observeDisabledRules(): StateFlow<List<DisabledRuleEntry>>

    suspend fun addWord(
        word: String,
        caseSensitive: Boolean,
        languageTag: String?,
    )

    suspend fun removeWord(id: Long)

    suspend fun disableRule(
        ruleId: String,
        scopePackage: String?,
    )

    suspend fun enableRule(
        ruleId: String,
        scopePackage: String?,
    )
}

interface AppPolicyPort {
    fun observePolicies(): StateFlow<Map<String, AppPolicyEntry>>

    suspend fun setEnabled(
        packageName: String,
        enabled: Boolean,
    )

    suspend fun setForceReadOnly(
        packageName: String,
        forceReadOnly: Boolean,
    )

    suspend fun setDefaultLanguage(
        packageName: String,
        language: String?,
    )

    suspend fun setCasualChatPreset(
        packageName: String,
        enabled: Boolean,
    )
}

interface SettingsPort {
    fun observeRuntimeSettings(): StateFlow<RuntimeSettings>

    suspend fun updateCheckingSettings(
        checkMode: CheckMode,
        languageConfig: LanguageConfig,
        delimiterDebounceMs: Long,
        composingDebounceMs: Long,
        minAutoCheckChars: Int,
    )

    suspend fun setGloballyPaused(paused: Boolean)

    suspend fun setCrashCircuitAcknowledgedAt(timestampMs: Long)

    suspend fun setPillAnchor(
        orientation: Int,
        anchor: PillAnchor,
    )
}
