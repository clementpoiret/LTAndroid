package io.github.clementpoiret.ltandroid.policy

enum class FieldKind { PROSE, PASSWORD, NUMBER, PHONE, DATETIME, URI, EMAIL, UNKNOWN }

/**
 * Semantic view of an `EditorInfo`. Focused-node sensitivity is intentionally absent: it costs a cross-process call and
 * must only be queried through the lazy predicate of [InputPolicyEngine.evaluate].
 */
data class InputContext(
    val packageName: String?,
    val editorInfoValid: Boolean,
    val fieldKind: FieldKind,
    val isWebPage: Boolean,
    val noPersonalizedLearning: Boolean,
    val isEditable: Boolean,
)

data class SecurityPackages(
    /** Keyboards, password managers and this app itself. */
    val alwaysSkipped: Set<String> = emptySet(),
    /** Browsers that also fill in passwords. Their own screens show secrets in ordinary text fields. */
    val webPagesOnly: Set<String> = emptySet(),
)

data class AppPolicyEntry(
    val packageName: String,
    val enabled: Boolean,
    val forceReadOnly: Boolean,
    val defaultLanguage: String?,
    val casualChatPreset: Boolean,
)

data class PolicyConfig(
    val backendReady: Boolean,
    val globallyPaused: Boolean,
    val crashCircuitOpen: Boolean,
    val securityPackages: SecurityPackages,
    val allowlistedPackages: Set<String>,
)

enum class GateVerdict {
    ALLOWED,
    DENIED_UNCONFIGURED,
    DENIED_CRASH_CIRCUIT_OPEN,
    DENIED_PAUSED,
    DENIED_SECURITY_PACKAGE,
    DENIED_NOT_ALLOWLISTED,
    DENIED_NOT_EDITABLE,
    DENIED_SENSITIVE_INPUT_TYPE,
    DENIED_INCOGNITO_IME_FLAG,
    DENIED_NODE_SENSITIVE,
}
