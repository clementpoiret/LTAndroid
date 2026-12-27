package io.github.clementpoiret.ltandroid

import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.EditorBridgePort
import io.github.clementpoiret.ltandroid.session.MatchProposal
import io.github.clementpoiret.ltandroid.session.TextSnapshot
import io.github.clementpoiret.ltandroid.session.UndoSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** As long as Android waits before it calls an app unresponsive. */
private const val READ_LIMIT_MS = 5_000L
private const val READ_RETRY_DELAY_MS = 300L

/** Lets application-scoped code use the editor without holding on to an unbound service. */
class DelegatingEditorBridgePort : EditorBridgePort {
    @Volatile
    var delegate: EditorBridgePort? = null

    /** Tries again while the app is busy, because nothing else would report the text that it did not answer with. */
    override suspend fun readSnapshot(
        sessionId: String,
        revision: Long,
    ): TextSnapshot? =
        withTimeoutOrNull(READ_LIMIT_MS) {
            var snapshot = delegate?.readSnapshot(sessionId, revision)
            while (snapshot == null) {
                delay(READ_RETRY_DELAY_MS)
                snapshot = delegate?.readSnapshot(sessionId, revision)
            }
            snapshot
        }

    override suspend fun applyReplacement(
        proposal: MatchProposal,
        replacement: String,
        originalCaretAbs: Int,
    ): EditOutcome = delegate?.applyReplacement(proposal, replacement, originalCaretAbs) ?: EditOutcome.CONNECTION_LOST

    override suspend fun applyUndo(undo: UndoSnapshot): EditOutcome =
        delegate?.applyUndo(undo) ?: EditOutcome.CONNECTION_LOST
}
