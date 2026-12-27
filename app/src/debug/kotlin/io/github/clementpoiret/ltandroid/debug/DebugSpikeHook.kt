package io.github.clementpoiret.ltandroid.debug

import android.content.Context
import android.content.pm.ApplicationInfo
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.SpikeOverride
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.MatchProposal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI

/** Commands reachable only through `adb shell dumpsys`, which already requires the shell or root user. */
object DebugSpikeHook {
    private const val COMMAND_TIMEOUT_MS = 1_500L
    private val loopbackHosts = setOf("127.0.0.1", "localhost")

    /** Returns true when [args] held a command, whose effect is then visible in the diagnostics printed next. */
    fun handleIfDebug(
        context: Context,
        container: AppContainer,
        args: Array<out String>,
    ): Boolean {
        check(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        when (args.firstOrNull()) {
            "spike-configure" -> configure(container, args)
            "spike-replace" -> replace(container, target = args[1], replacement = args[2])
            "spike-reset" -> container.spikeOverride.value = null
            else -> return false
        }
        return true
    }

    private fun configure(
        container: AppContainer,
        args: Array<out String>,
    ) {
        val profile =
            args.getOrNull(2)?.let { url ->
                require(URI(url).host in loopbackHosts) { "only a loopback endpoint is accepted" }
                BackendProfile.SelfHosted(url, AuthType.NONE)
            } ?: BackendProfile.Unconfigured
        container.spikeOverride.value = SpikeOverride(args[1].split(',').toSet(), profile)
    }

    /** Runs on the main thread because that is where Android delivers `dumpsys`, so it must not wait for callbacks. */
    private fun replace(
        container: AppContainer,
        target: String,
        replacement: String,
    ) {
        val outcome =
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(COMMAND_TIMEOUT_MS) { replaceLastOccurrence(container, target, replacement) }
            }
        container.spikeOverride.update { it?.copy(lastEditOutcome = outcome ?: EditOutcome.CONNECTION_LOST) }
    }

    private suspend fun replaceLastOccurrence(
        container: AppContainer,
        target: String,
        replacement: String,
    ): EditOutcome {
        val sessionId =
            container.sessionController.diagnostics.value
                .takeIf { it.activePackage != null }
                ?.sessionId ?: return EditOutcome.CONNECTION_LOST
        val snapshot =
            container.editorBridge.readSnapshot(sessionId, revision = 0) ?: return EditOutcome.SURROUNDING_TEXT_NULL
        if (snapshot.windowAbsoluteOffset < 0) return EditOutcome.OFFSET_UNKNOWN_MINUS_ONE
        val start = snapshot.text.lastIndexOf(target)
        if (start < 0) return EditOutcome.STALE_ABORTED
        val proposal =
            MatchProposal(
                id = "spike",
                windowStart = start,
                windowEnd = start + target.length,
                absStart = snapshot.windowAbsoluteOffset + start,
                absEnd = snapshot.windowAbsoluteOffset + start + target.length,
                originalText = target,
                leftContext = "",
                rightContext = "",
                message = "",
                shortMessage = null,
                ruleId = "spike",
                issueType = null,
                categoryId = null,
                replacements = listOf(replacement),
            )
        val caret = snapshot.windowAbsoluteOffset + snapshot.selectionEnd
        return container.editorBridge.applyReplacement(proposal, replacement, caret)
    }
}
