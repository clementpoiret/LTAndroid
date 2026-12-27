package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.GateVerdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class VolatileTraceRingBufferTest {
    @Test
    fun `the last 100 events are kept in order`() {
        val traces = VolatileTraceRingBuffer()
        (1L..250L).forEach { traces.record(event(it)) }

        assertEquals((151L..250L).toList(), traces.snapshot().map { it.timestampMs })
    }

    @Test
    fun `a snapshot does not change with later events`() {
        val traces = VolatileTraceRingBuffer()
        traces.record(event(1))
        val snapshot = traces.snapshot()
        traces.record(event(2))

        assertEquals(listOf(event(1)), snapshot)
    }

    @ParameterizedTest
    @CsvSource(
        "ALLOWED, com.chat",
        "DENIED_NOT_ALLOWLISTED, <non-allowlisted>",
        "DENIED_SECURITY_PACKAGE, <security-pkg>",
        "DENIED_INCOGNITO_IME_FLAG, <incognito>",
        "DENIED_SENSITIVE_INPUT_TYPE, <sensitive-field>",
        "DENIED_NODE_SENSITIVE, <sensitive-field>",
        "DENIED_UNCONFIGURED, <denied-state>",
        "DENIED_CRASH_CIRCUIT_OPEN, <denied-state>",
        "DENIED_PAUSED, <denied-state>",
        "DENIED_NOT_EDITABLE, <denied-state>",
    )
    fun `only an allowed app is named`(
        verdict: GateVerdict,
        expected: String,
    ) {
        assertEquals(expected, VolatileTraceRingBuffer.redactPackage(verdict, "com.chat"))
    }

    @Test
    fun `an app that did not name itself is denied like any other`() {
        assertEquals(
            "<non-allowlisted>",
            VolatileTraceRingBuffer.redactPackage(GateVerdict.DENIED_NOT_ALLOWLISTED, null),
        )
    }

    private fun event(timestampMs: Long) =
        TraceEvent(
            timestampMs = timestampMs,
            sessionId = "session",
            checkId = 0,
            documentRevision = 0,
            fromState = FsmState.IDLE,
            toState = FsmState.IDLE,
            reasonCode = "TEST",
            packageOrSentinel = "",
            utf16Length = 0,
            httpStatus = null,
            editOutcome = null,
        )
}
