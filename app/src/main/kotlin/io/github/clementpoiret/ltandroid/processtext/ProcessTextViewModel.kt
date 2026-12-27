package io.github.clementpoiret.ltandroid.processtext

import android.database.SQLException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.session.CheckOutcome
import io.github.clementpoiret.ltandroid.session.CheckPipeline
import io.github.clementpoiret.ltandroid.session.CredentialState
import io.github.clementpoiret.ltandroid.session.GatewayError
import io.github.clementpoiret.ltandroid.session.IgnoredMatchKey
import io.github.clementpoiret.ltandroid.session.LanguageResolver
import io.github.clementpoiret.ltandroid.session.MatchPostProcessor
import io.github.clementpoiret.ltandroid.session.MatchProposal
import io.github.clementpoiret.ltandroid.session.MatchVerifier
import io.github.clementpoiret.ltandroid.session.withContextFrom
import io.github.clementpoiret.ltandroid.storage.LocalRepositories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the check of the current draft stands. */
sealed interface CheckStatus {
    data object Running : CheckStatus

    data class SetupRequired(
        val credentialsUnreadable: Boolean,
    ) : CheckStatus

    data class Finished(
        val matches: List<MatchProposal>,
        val detectedLanguage: String?,
    ) : CheckStatus

    data class Failed(
        val error: GatewayError,
    ) : CheckStatus
}

/** Outlives a rotation in memory only: saved instance state would hand the text to another process. */
class ProcessTextViewModel(
    private val container: AppContainer,
    private var initialText: String,
) : ViewModel() {
    var draftText by mutableStateOf(initialText)
        private set
    var status by mutableStateOf<CheckStatus>(CheckStatus.Running)
        private set
    var saveFailed by mutableStateOf(false)
        private set

    private var undo by mutableStateOf<Undo?>(null)
    private var languageOverride by mutableStateOf<String?>(null)
    private var ignoredKeys = emptySet<IgnoredMatchKey>()
    private var checkJob: Job? = null

    private class Undo(
        val draftText: String,
        val language: String,
        val result: CheckStatus.Finished,
    )

    val isChanged get() = draftText != initialText
    val exceedsLimit get() = draftText.length > CheckPipeline.MAX_CODE_UNITS
    val undoAvailable get() = undo != null
    val activeLanguage get() = LanguageResolver.resolve(languageOverride, null, languageConfig).language

    /** Leaves out the override, which is always one of these, so that the choices keep their order when one is tapped. */
    val languageOptions get() = LanguageResolver.languageOptions(null, null, languageConfig)

    private val languageConfig
        get() =
            container.settings
                .observeRuntimeSettings()
                .value.languageConfig

    init {
        // Opening this page is a request to try now. While the service is off, nothing else notices that a network is
        // back and lifts the pause that follows several failures.
        retry()
    }

    fun retry() {
        container.circuitBreaker.reset()
        check()
    }

    fun selectLanguage(tag: String) {
        languageOverride = tag
        check()
    }

    fun applyReplacement(
        matchId: String,
        replacement: String,
    ) {
        val result = status as? CheckStatus.Finished ?: return
        val match = result.matches.find { it.id == matchId } ?: return
        undo = Undo(draftText, activeLanguage, result)
        draftText = draftText.replaceRange(match.windowStart, match.windowEnd, replacement)
        val remaining = MatchVerifier.shiftRemainingMatches(result.matches, match, replacement)
        status = result.copy(matches = remaining.map { it.withContextFrom(draftText) })
    }

    fun undoReplacement() {
        val previous = undo ?: return
        undo = null
        draftText = previous.draftText
        if (previous.language == activeLanguage) {
            checkJob?.cancel()
            status = previous.result
            hideUnwantedMatches()
        } else {
            check()
        }
    }

    fun ignoreOnce(matchId: String) {
        val match = findMatch(matchId) ?: return
        ignoredKeys += IgnoredMatchKey(match.ruleId, match.originalText)
        hideUnwantedMatches()
    }

    /** Names and jargon are what people add, so the word counts in every language and in any capitalisation. */
    fun addToDictionary(matchId: String) =
        save(matchId) { addWord(it.originalText, caseSensitive = false, languageTag = null) }

    fun disableRule(matchId: String) = save(matchId) { disableRule(it.ruleId, scopePackage = null) }

    override fun onCleared() {
        initialText = ""
        draftText = ""
        status = CheckStatus.Running
        undo = null
        ignoredKeys = emptySet()
    }

    private fun check() {
        checkJob?.cancel()
        status = CheckStatus.Running
        checkJob =
            viewModelScope.launch {
                awaitBackend()
                status = checkDraft()
            }
    }

    /** Also covers a user who leaves to set up the app and then comes back to this text. */
    private suspend fun awaitBackend() {
        container.settings.awaitLoaded()
        container.repositories.awaitLoaded()
        // Suspends until the stored profile and credentials have been read.
        container.backendConfig.activeProfile()
        if (container.backendConfig.isBackendReady()) return
        val credentialState = container.backendConfig.observeCredentialState().value
        status = CheckStatus.SetupRequired(credentialState == CredentialState.CORRUPTED_REQUIRES_REENTRY)
        container.backendConfig.observeBackendReady().first { it }
        status = CheckStatus.Running
    }

    private suspend fun checkDraft(): CheckStatus {
        val text = draftText
        val language = languageOverride
        val ignored = ignoredKeys
        val outcome =
            withContext(Dispatchers.Default) {
                container.checkPipeline.checkText(
                    windowText = text,
                    windowAbsoluteOffset = 0,
                    activePackage = null,
                    sessionLanguageOverride = language,
                    appPolicy = null,
                    settings = container.settings.observeRuntimeSettings().value,
                    dictionary = container.repositories.observeDictionary().value,
                    disabledRules = container.repositories.observeDisabledRules().value,
                    ignoredKeys = ignored,
                )
            }
        return when (outcome) {
            is CheckOutcome.Success -> CheckStatus.Finished(outcome.matches, outcome.detectedLanguage)
            is CheckOutcome.Failure -> CheckStatus.Failed(outcome.error)
            CheckOutcome.PayloadTooLarge -> CheckStatus.Failed(GatewayError.PayloadTooLarge)
        }
    }

    private fun findMatch(id: String) = (status as? CheckStatus.Finished)?.matches?.find { it.id == id }

    private fun save(
        matchId: String,
        write: suspend LocalRepositories.(MatchProposal) -> Unit,
    ) {
        val match = findMatch(matchId) ?: return
        viewModelScope.launch {
            try {
                // Closing the sheet right after the tap must not lose the user's choice.
                withContext(NonCancellable) { container.repositories.write(match) }
                saveFailed = false
                hideUnwantedMatches()
            } catch (_: SQLException) {
                saveFailed = true
            }
        }
    }

    private fun hideUnwantedMatches() {
        val result = status as? CheckStatus.Finished ?: return
        val matches =
            MatchPostProcessor.filter(
                matches = result.matches,
                dictionary = container.repositories.observeDictionary().value,
                disabledRules = container.repositories.observeDisabledRules().value,
                ignoredKeys = ignoredKeys,
                activePackage = null,
                languages = setOfNotNull(activeLanguage, result.detectedLanguage),
            )
        status = result.copy(matches = matches)
    }
}
