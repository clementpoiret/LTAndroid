package io.github.clementpoiret.ltandroid.policy

/** Fail-closed gate deciding whether a field may be read. The rule order is a privacy contract, not a preference. */
class InputPolicyEngine {
    /** [isNodeSensitive] triggers accessibility IPC, so it only runs once every metadata rule has passed. */
    fun evaluate(
        context: InputContext,
        config: PolicyConfig,
        isNodeSensitive: () -> Boolean,
    ): GateVerdict =
        when {
            !config.backendReady -> GateVerdict.DENIED_UNCONFIGURED
            config.crashCircuitOpen -> GateVerdict.DENIED_CRASH_CIRCUIT_OPEN
            config.globallyPaused -> GateVerdict.DENIED_PAUSED
            context.packageName in config.securityPackages.alwaysSkipped -> GateVerdict.DENIED_SECURITY_PACKAGE
            context.packageName in config.securityPackages.webPagesOnly && !context.isWebPage ->
                GateVerdict.DENIED_SECURITY_PACKAGE
            context.packageName.isNullOrBlank() || context.packageName !in config.allowlistedPackages ->
                GateVerdict.DENIED_NOT_ALLOWLISTED
            !context.editorInfoValid -> GateVerdict.DENIED_SENSITIVE_INPUT_TYPE
            !context.isEditable -> GateVerdict.DENIED_NOT_EDITABLE
            context.fieldKind != FieldKind.PROSE -> GateVerdict.DENIED_SENSITIVE_INPUT_TYPE
            context.noPersonalizedLearning -> GateVerdict.DENIED_INCOGNITO_IME_FLAG
            isNodeSensitive() -> GateVerdict.DENIED_NODE_SENSITIVE
            else -> GateVerdict.ALLOWED
        }
}
