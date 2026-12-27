package io.github.clementpoiret.ltandroid.diagnostics

import io.github.clementpoiret.ltandroid.policy.GateVerdict
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.FsmState
import io.github.clementpoiret.ltandroid.session.SessionDiagnostics
import io.github.clementpoiret.ltandroid.session.TraceEvent
import io.github.clementpoiret.ltandroid.session.VolatileTraceRingBuffer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.PrintWriter
import java.io.StringWriter

class ServiceDiagnosticsDumperTest {
    private val traces = VolatileTraceRingBuffer()
    private val service = ServiceState(bound = true, imeFlagActive = true, pillRect = RectDto(1, 2, 3, 4))
    private val session =
        SessionDiagnostics(
            sessionId = "session-1",
            fsmState = FsmState.READY,
            lastGateVerdict = GateVerdict.ALLOWED,
            lastEditOutcome = EditOutcome.APPLIED_VERIFIED,
            activePackage = "org.example.chat",
        )

    private fun dump(profile: BackendProfile = BackendProfile.PremiumCloud): String {
        val output = StringWriter()
        ServiceDiagnosticsDumper(
            serviceState = { service },
            backendProfile = { profile },
            session = { session },
            volatileMemoryEmpty = { false },
            lastProcessExitReason = { "CRASH" },
            traces = traces::snapshot,
        ).writeTo(PrintWriter(output))
        return output.toString()
    }

    private fun parse(dump: String): JsonObject = Json.parseToJsonElement(dump.lines()[1]).jsonObject

    @Test
    fun `frames one line of JSON between the delimiters`() {
        val lines = dump().trimEnd().lines()

        assertEquals(3, lines.size)
        assertEquals("LTANDROID_DIAG_JSON_BEGIN", lines.first())
        assertEquals("LTANDROID_DIAG_JSON_END", lines.last())
    }

    @Test
    fun `reports every documented field`() {
        val json = parse(dump())

        assertEquals(
            setOf(
                "serviceBound",
                "imeFlagActive",
                "dormantProfile",
                "backendType",
                "sessionId",
                "fsmState",
                "lastGateVerdict",
                "lastEditOutcome",
                "pillRect",
                "cardRect",
                "volatileTextBuffersEmpty",
                "lastProcessExitReason",
                "recentTraces",
            ),
            json.keys,
        )
        assertEquals("true", json.getValue("serviceBound").jsonPrimitive.content)
        assertEquals("PremiumCloud", json.getValue("backendType").jsonPrimitive.content)
        assertEquals("READY", json.getValue("fsmState").jsonPrimitive.content)
        assertEquals("ALLOWED", json.getValue("lastGateVerdict").jsonPrimitive.content)
        assertEquals("APPLIED_VERIFIED", json.getValue("lastEditOutcome").jsonPrimitive.content)
        assertEquals(JsonNull, json.getValue("cardRect"))
        assertEquals("CRASH", json.getValue("lastProcessExitReason").jsonPrimitive.content)
    }

    @Test
    fun `hides the self-hosted address and the package behind a denied verdict`() {
        val deniedPackage = "com.canary.bank"
        traces.record(
            TraceEvent(
                timestampMs = 1,
                sessionId = "session-1",
                checkId = 0,
                documentRevision = 0,
                fromState = FsmState.IDLE,
                toState = FsmState.EXCLUDED,
                reasonCode = "GATE",
                packageOrSentinel =
                    VolatileTraceRingBuffer.redactPackage(GateVerdict.DENIED_NOT_ALLOWLISTED, deniedPackage),
                utf16Length = 0,
                httpStatus = null,
                editOutcome = null,
            ),
        )

        val dump = dump(BackendProfile.SelfHosted("https://canary-user:canary-pass@canary-host/lt", AuthType.BASIC))

        assertFalse(dump.contains("canary"))
        val trace =
            parse(dump)
                .getValue("recentTraces")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("<non-allowlisted>", trace.getValue("packageOrSentinel").jsonPrimitive.content)
        assertEquals("SelfHosted", parse(dump).getValue("backendType").jsonPrimitive.content)
    }
}
