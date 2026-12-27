package io.github.clementpoiret.ltandroid.policy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource

class InputPolicyEngineTest {
    private val engine = InputPolicyEngine()

    @Test
    fun `allows prose in an allowlisted app`() {
        assertEquals(GateVerdict.ALLOWED, engine.evaluate(PROSE, CONFIG) { false })
    }

    @ParameterizedTest(name = "{0} wins over every later rule")
    @MethodSource("rulesInPrecedenceOrder")
    fun `each rule wins over every later rule and never inspects the focused node`(
        expected: GateVerdict,
        context: InputContext,
        config: PolicyConfig,
    ) {
        var nodeInspected = false

        val verdict =
            engine.evaluate(context, config) {
                nodeInspected = true
                true
            }

        assertEquals(expected, verdict)
        assertFalse(nodeInspected)
    }

    @Test
    fun `denies a sensitive focused node after all metadata rules pass`() {
        assertEquals(GateVerdict.DENIED_NODE_SENSITIVE, engine.evaluate(PROSE, CONFIG) { true })
    }

    @Test
    fun `checks a browser that fills in passwords only on web pages`() {
        val config = CONFIG.copy(securityPackages = SecurityPackages(webPagesOnly = setOf(APP)))

        assertEquals(GateVerdict.DENIED_SECURITY_PACKAGE, engine.evaluate(PROSE, config) { false })
        assertEquals(GateVerdict.ALLOWED, engine.evaluate(PROSE.copy(isWebPage = true), config) { false })
        assertEquals(
            GateVerdict.DENIED_SENSITIVE_INPUT_TYPE,
            engine.evaluate(PROSE.copy(isWebPage = true, fieldKind = FieldKind.PASSWORD), config) { false },
        )
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = ["", "   "])
    fun `denies unidentified packages even when a blank name is allowlisted`(packageName: String?) {
        val config = CONFIG.copy(allowlistedPackages = setOf("", "   "))

        assertEquals(
            GateVerdict.DENIED_NOT_ALLOWLISTED,
            engine.evaluate(PROSE.copy(packageName = packageName), config) { false },
        )
    }

    @ParameterizedTest
    @EnumSource(FieldKind::class, names = ["PROSE"], mode = EnumSource.Mode.EXCLUDE)
    fun `denies every non-prose field kind including unknown`(fieldKind: FieldKind) {
        assertEquals(
            GateVerdict.DENIED_SENSITIVE_INPUT_TYPE,
            engine.evaluate(PROSE.copy(fieldKind = fieldKind), CONFIG) { false },
        )
    }

    companion object {
        private const val APP = "org.example.chat"

        private val PROSE =
            InputContext(
                packageName = APP,
                editorInfoValid = true,
                fieldKind = FieldKind.PROSE,
                isWebPage = false,
                noPersonalizedLearning = false,
                isEditable = true,
            )

        private val CONFIG =
            PolicyConfig(
                backendReady = true,
                globallyPaused = false,
                crashCircuitOpen = false,
                securityPackages = SecurityPackages(),
                allowlistedPackages = setOf(APP),
            )

        /** Starts with every rule violated, then repairs one rule per row so only precedence can explain the verdict. */
        @JvmStatic
        fun rulesInPrecedenceOrder(): List<Arguments> {
            val allBadContext =
                InputContext(
                    packageName = APP,
                    editorInfoValid = false,
                    fieldKind = FieldKind.UNKNOWN,
                    isWebPage = false,
                    noPersonalizedLearning = true,
                    isEditable = false,
                )
            val allBadConfig =
                PolicyConfig(
                    backendReady = false,
                    globallyPaused = true,
                    crashCircuitOpen = true,
                    securityPackages = SecurityPackages(alwaysSkipped = setOf(APP)),
                    allowlistedPackages = emptySet(),
                )
            val configured = allBadConfig.copy(backendReady = true)
            val healthy = configured.copy(crashCircuitOpen = false)
            val resumed = healthy.copy(globallyPaused = false)
            val validInfo = allBadContext.copy(editorInfoValid = true)
            val editable = validInfo.copy(isEditable = true)
            val prose = editable.copy(fieldKind = FieldKind.PROSE)
            return listOf(
                arguments(GateVerdict.DENIED_UNCONFIGURED, allBadContext, allBadConfig),
                arguments(GateVerdict.DENIED_CRASH_CIRCUIT_OPEN, allBadContext, configured),
                arguments(GateVerdict.DENIED_PAUSED, allBadContext, healthy),
                arguments(
                    GateVerdict.DENIED_SECURITY_PACKAGE,
                    allBadContext,
                    resumed.copy(allowlistedPackages = setOf(APP)),
                ),
                arguments(
                    GateVerdict.DENIED_NOT_ALLOWLISTED,
                    allBadContext,
                    resumed.copy(securityPackages = SecurityPackages()),
                ),
                arguments(GateVerdict.DENIED_SENSITIVE_INPUT_TYPE, allBadContext, CONFIG),
                arguments(GateVerdict.DENIED_NOT_EDITABLE, validInfo, CONFIG),
                arguments(GateVerdict.DENIED_SENSITIVE_INPUT_TYPE, editable, CONFIG),
                arguments(GateVerdict.DENIED_INCOGNITO_IME_FLAG, prose, CONFIG),
            )
        }
    }
}
