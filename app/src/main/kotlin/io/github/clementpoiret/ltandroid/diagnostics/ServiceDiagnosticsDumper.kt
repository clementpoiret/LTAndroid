package io.github.clementpoiret.ltandroid.diagnostics

import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.SessionDiagnostics
import io.github.clementpoiret.ltandroid.session.TraceEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.PrintWriter

@Serializable
data class RectDto(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/** What the bound service last told the rest of the app about itself. */
data class ServiceState(
    val bound: Boolean = false,
    val imeFlagActive: Boolean = false,
    val dormantProfile: Boolean = false,
    val pillRect: RectDto? = null,
    val cardRect: RectDto? = null,
)

@Serializable
data class TraceEventDto(
    val timestampMs: Long,
    val sessionId: String,
    val checkId: Long,
    val documentRevision: Long,
    val fromState: String,
    val toState: String,
    val reasonCode: String,
    val packageOrSentinel: String,
    val utf16Length: Int,
    val httpStatus: Int?,
    val editOutcome: String?,
)

@Serializable
data class DiagnosticsSnapshotDto(
    val serviceBound: Boolean,
    val imeFlagActive: Boolean,
    val dormantProfile: Boolean,
    val backendType: String,
    val sessionId: String?,
    val fsmState: String,
    val lastGateVerdict: String?,
    val lastEditOutcome: String?,
    val pillRect: RectDto?,
    val cardRect: RectDto?,
    val volatileTextBuffersEmpty: Boolean,
    val lastProcessExitReason: String?,
    val recentTraces: List<TraceEventDto>,
)

/** Serialises metadata only: none of its inputs can carry text, credentials, server addresses or denied packages. */
class ServiceDiagnosticsDumper(
    private val serviceState: () -> ServiceState,
    private val backendProfile: () -> BackendProfile,
    private val session: () -> SessionDiagnostics,
    private val volatileMemoryEmpty: () -> Boolean,
    private val lastProcessExitReason: () -> String?,
    private val traces: () -> List<TraceEvent>,
) {
    fun snapshot(): DiagnosticsSnapshotDto {
        val service = serviceState()
        val current = session()
        return DiagnosticsSnapshotDto(
            serviceBound = service.bound,
            imeFlagActive = service.imeFlagActive,
            dormantProfile = service.dormantProfile,
            backendType =
                when (backendProfile()) {
                    BackendProfile.Unconfigured -> "Unconfigured"
                    BackendProfile.PremiumCloud -> "PremiumCloud"
                    is BackendProfile.SelfHosted -> "SelfHosted"
                },
            sessionId = current.sessionId,
            fsmState = current.fsmState.name,
            lastGateVerdict = current.lastGateVerdict?.name,
            lastEditOutcome = current.lastEditOutcome?.name,
            pillRect = service.pillRect,
            cardRect = service.cardRect,
            volatileTextBuffersEmpty = volatileMemoryEmpty(),
            lastProcessExitReason = lastProcessExitReason(),
            recentTraces = traces().map { it.toDto() },
        )
    }

    fun writeTo(writer: PrintWriter) {
        writer.println(BEGIN)
        writer.println(Json.encodeToString(snapshot()))
        writer.println(END)
        writer.flush()
    }

    private fun TraceEvent.toDto() =
        TraceEventDto(
            timestampMs = timestampMs,
            sessionId = sessionId,
            checkId = checkId,
            documentRevision = documentRevision,
            fromState = fromState.name,
            toState = toState.name,
            reasonCode = reasonCode,
            packageOrSentinel = packageOrSentinel,
            utf16Length = utf16Length,
            httpStatus = httpStatus,
            editOutcome = editOutcome?.name,
        )

    companion object {
        const val BEGIN = "LTANDROID_DIAG_JSON_BEGIN"
        const val END = "LTANDROID_DIAG_JSON_END"
    }
}
