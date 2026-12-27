package io.github.clementpoiret.ltandroid.session

enum class AuthType { NONE, BASIC, BEARER, CUSTOM_HEADER }

/** Backend selection. Credentials never live here so profiles can be persisted and logged by key. */
sealed interface BackendProfile {
    fun profileKey(): String

    data object Unconfigured : BackendProfile {
        override fun profileKey() = "unconfigured"
    }

    data object PremiumCloud : BackendProfile {
        override fun profileKey() = "premium_cloud"
    }

    data class SelfHosted(
        val baseUrl: String,
        val authType: AuthType,
    ) : BackendProfile {
        override fun profileKey() = "self_hosted:$baseUrl:$authType"
    }
}

sealed interface BackendCredentials {
    data object None : BackendCredentials

    data class PremiumKey(
        val username: String,
        val apiKey: String,
    ) : BackendCredentials

    data class BasicAuth(
        val username: String,
        val password: String,
    ) : BackendCredentials

    data class BearerToken(
        val token: String,
    ) : BackendCredentials

    data class CustomHeader(
        val headerName: String,
        val headerValue: String,
    ) : BackendCredentials
}

enum class CredentialState { LOADED, MISSING, CORRUPTED_REQUIRES_REENTRY }

enum class CheckMode { AUTO, MANUAL }

data class LanguageConfig(
    val language: String = "auto",
    val preferredVariants: List<String> = listOf("en-US"),
    val motherTongue: String? = null,
)

enum class DockEdge { LEFT, RIGHT }

data class PillAnchor(
    val edge: DockEdge,
    val normalizedY: Float,
)

data class RuntimeSettings(
    val checkMode: CheckMode,
    val languageConfig: LanguageConfig,
    val delimiterDebounceMs: Long,
    val composingDebounceMs: Long,
    val minAutoCheckChars: Int,
    val globallyPaused: Boolean,
    val crashCircuitAcknowledgedAt: Long,
    val pillAnchorByOrientation: Map<Int, PillAnchor>,
)

data class DictionaryEntry(
    val id: Long,
    val word: String,
    val normalizedKey: String,
    val languageTag: String?,
    val caseSensitive: Boolean,
    val createdAt: Long,
)

data class DisabledRuleEntry(
    val ruleId: String,
    val scopePackage: String?,
    val createdAt: Long,
)

sealed interface AnnotationSegment {
    val value: String

    data class Text(
        override val value: String,
    ) : AnnotationSegment

    data class Markup(
        override val value: String,
        val interpretAs: String,
    ) : AnnotationSegment
}

data class TrimmedWindow(
    val text: String,
    val trimStartOffset: Int,
)

data class CheckRequest(
    val rawText: String,
    val segments: List<AnnotationSegment>?,
    val language: String,
    val preferredVariants: List<String>,
    val motherTongue: String?,
    val disabledCategories: List<String>,
    val disabledRules: List<String>,
)

data class RawCheckMatch(
    val offset: Int,
    val length: Int,
    val message: String,
    val shortMessage: String?,
    val ruleId: String,
    val issueType: String?,
    val categoryId: String?,
    val replacements: List<String>,
)

data class CheckResponse(
    val detectedLanguage: String?,
    val matches: List<RawCheckMatch>,
    val serverVersion: String?,
)

enum class ProbeFailureKind {
    DNS,
    TIMEOUT_OR_VPN,
    TLS_OR_CA,
    REDIRECT_BLOCKED,
    AUTH_FAILED,
    HTTP_ERROR,
    MALFORMED_BODY,
}

data class ConnectionProbeResult(
    val ok: Boolean,
    val failureKind: ProbeFailureKind?,
    val httpStatus: Int?,
    val serverVersion: String?,
    val rttMs: Long,
)

sealed interface GatewayError {
    data object DnsFailure : GatewayError

    data object ConnectTimeout : GatewayError

    data object TlsError : GatewayError

    data object RedirectBlocked : GatewayError

    data object AuthFailed : GatewayError

    data object PayloadTooLarge : GatewayError

    data class RateLimited(
        val retryAfterSeconds: Long?,
    ) : GatewayError

    data class ServerError(
        val code: Int,
    ) : GatewayError

    data object MalformedBody : GatewayError

    data object CircuitOpen : GatewayError
}

sealed interface GatewayResult {
    data class Success(
        val response: CheckResponse,
    ) : GatewayResult

    data class Failure(
        val error: GatewayError,
    ) : GatewayResult
}

/** Selection and composing indices are relative to [text]; `-1` means absent or outside the window. */
data class TextSnapshot(
    val sessionId: String,
    val documentRevision: Long,
    val text: String,
    val windowAbsoluteOffset: Int,
    val selectionStart: Int,
    val selectionEnd: Int,
    val composingStart: Int,
    val composingEnd: Int,
)

/** [absStart]/[absEnd] are null when the editor does not report document offsets. */
data class MatchProposal(
    val id: String,
    val windowStart: Int,
    val windowEnd: Int,
    val absStart: Int?,
    val absEnd: Int?,
    val originalText: String,
    val leftContext: String,
    val rightContext: String,
    val message: String,
    val shortMessage: String?,
    val ruleId: String,
    val issueType: String?,
    val categoryId: String?,
    val replacements: List<String>,
)

fun MatchProposal.isSpelling() = issueType == "misspelling" || categoryId == "TYPOS"

private const val MAX_CONTEXT_CODE_UNITS = 24

/** The snippets must be taken again whenever the text around a match changes, or the user sees the old text. */
fun MatchProposal.withContextFrom(windowText: String): MatchProposal {
    val left = windowText.substring(maxOf(0, windowStart - MAX_CONTEXT_CODE_UNITS), windowStart)
    val right = windowText.substring(windowEnd, minOf(windowText.length, windowEnd + MAX_CONTEXT_CODE_UNITS))
    // Half an emoji at the cut would be shown as a replacement character.
    return copy(
        leftContext = left.trimStart { it.isLowSurrogate() },
        rightContext = right.trimEnd { it.isHighSurrogate() },
    )
}

data class IgnoredMatchKey(
    val ruleId: String,
    val matchedText: String,
)

sealed interface CheckOutcome {
    data class Success(
        val matches: List<MatchProposal>,
        val detectedLanguage: String?,
    ) : CheckOutcome

    data object PayloadTooLarge : CheckOutcome

    data class Failure(
        val error: GatewayError,
    ) : CheckOutcome
}

data class UndoSnapshot(
    val absStart: Int,
    val originalText: String,
    val replacementText: String,
)

enum class FsmState { IDLE, EXCLUDED, DEBOUNCING, CHECKING, READY, ERROR }

enum class EditOutcome {
    APPLIED_VERIFIED,
    STALE_ABORTED,
    SURROUNDING_TEXT_NULL,
    OFFSET_UNKNOWN_MINUS_ONE,
    UNSAFE_BOUNDARY_ABORTED,
    SELECTION_NOT_CONFIRMED,
    COMPOSING_LOCKED,
    NO_OP_IGNORED,
    PARTIAL_OR_OFFSET_MISMATCH,
    CONNECTION_LOST,
}

sealed interface SessionUiState {
    data object Hidden : SessionUiState

    data object Checking : SessionUiState

    data object ManualPrompt : SessionUiState

    data class Ready(
        val matches: List<MatchProposal>,
        val activeLanguage: String,
        val languageOptions: List<String>,
        val undoAvailable: Boolean,
    ) : SessionUiState

    data class AllClear(
        val undoAvailable: Boolean,
    ) : SessionUiState

    data class ReadOnlyFallback(
        val matches: List<MatchProposal>,
        val activeLanguage: String,
        val languageOptions: List<String>,
        val preEditRecoveryText: String?,
    ) : SessionUiState

    data class Throttled(
        val retryAfterSeconds: Long?,
    ) : SessionUiState

    data class OfflineError(
        val retryable: Boolean,
    ) : SessionUiState

    data object AuthError : SessionUiState
}

data class TraceEvent(
    val timestampMs: Long,
    val sessionId: String,
    val checkId: Long,
    val documentRevision: Long,
    val fromState: FsmState,
    val toState: FsmState,
    val reasonCode: String,
    val packageOrSentinel: String,
    val utf16Length: Int,
    val httpStatus: Int?,
    val editOutcome: EditOutcome?,
)
