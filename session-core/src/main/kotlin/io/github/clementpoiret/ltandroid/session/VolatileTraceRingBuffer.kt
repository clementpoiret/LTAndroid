package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.GateVerdict

/** Keeps the latest events in memory only. Written by the session and read from the thread that dumps diagnostics. */
class VolatileTraceRingBuffer {
    private val events = ArrayDeque<TraceEvent>(CAPACITY)

    @Synchronized
    fun record(event: TraceEvent) {
        if (events.size == CAPACITY) events.removeFirst()
        events.addLast(event)
    }

    @Synchronized
    fun snapshot(): List<TraceEvent> = events.toList()

    companion object {
        private const val CAPACITY = 100

        /** An app the user did not enable must not be identifiable in anything that can be exported. */
        fun redactPackage(
            verdict: GateVerdict,
            packageName: String?,
        ): String =
            when (verdict) {
                GateVerdict.ALLOWED -> packageName.orEmpty()
                GateVerdict.DENIED_NOT_ALLOWLISTED -> "<non-allowlisted>"
                GateVerdict.DENIED_SECURITY_PACKAGE -> "<security-pkg>"
                GateVerdict.DENIED_INCOGNITO_IME_FLAG -> "<incognito>"
                GateVerdict.DENIED_SENSITIVE_INPUT_TYPE,
                GateVerdict.DENIED_NODE_SENSITIVE,
                -> "<sensitive-field>"
                GateVerdict.DENIED_UNCONFIGURED,
                GateVerdict.DENIED_CRASH_CIRCUIT_OPEN,
                GateVerdict.DENIED_PAUSED,
                GateVerdict.DENIED_NOT_EDITABLE,
                -> "<denied-state>"
            }
    }
}
