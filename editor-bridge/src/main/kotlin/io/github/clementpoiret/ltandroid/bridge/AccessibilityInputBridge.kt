package io.github.clementpoiret.ltandroid.bridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import io.github.clementpoiret.ltandroid.policy.InputContext
import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.EditorBridgePort
import io.github.clementpoiret.ltandroid.session.MatchProposal
import io.github.clementpoiret.ltandroid.session.MatchVerifier
import io.github.clementpoiret.ltandroid.session.TextSnapshot
import io.github.clementpoiret.ltandroid.session.UndoSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val SUPPRESSION_MS = 300L
private const val SELECTION_CALLBACK_TIMEOUT_MS = 100L
private const val SETTLE_MS = 50L
private const val WRITE_OUTCOME_TIMEOUT_MS = 250L

/**
 * For an editor that does not answer at all, or still shows what it showed before a command. Neither means that it
 * refused: while a web page draws, for several hundred milliseconds at times, it does not answer or shows its old state.
 */
private const val ANSWER_TIMEOUT_MS = 1_000L

/**
 * As long as Android waits before it calls an app unresponsive. Longer than before the write, when the match is selected
 * and a key press would erase it: now only a wrong guess does harm, because it costs the user the undo.
 */
private const val WRITTEN_ANSWER_TIMEOUT_MS = 5_000L

/** Called on the main thread. */
interface EditorSessionListener {
    /** Nothing is read from the field before [allowReading] is called, on any thread. */
    fun onStartInput(
        context: InputContext,
        restarting: Boolean,
        allowReading: () -> Unit,
    )

    fun onSelectionUpdated()

    fun onFinishInput()
}

internal interface RawInputConnection {
    /** Suspends only so that a slow editor can be modelled in virtual time: the framework call blocks its thread. */
    suspend fun getSurroundingText(
        beforeLength: Int,
        afterLength: Int,
    ): RawSurroundingText?

    fun setSelection(
        start: Int,
        end: Int,
    )

    /** Replaces the selection, leaving the caret after [text]. */
    fun commitText(text: String)
}

/**
 * One input session. Every start gets its own instance, so whatever arrives late for an earlier one is recognisable.
 *
 * [editor] is shared by the consecutive sessions of an editor that restarts its input.
 */
internal class EditorField(
    val context: InputContext,
    val connection: RawInputConnection,
    val editor: Any,
    initialSelection: EditorSelection,
) {
    val selection = MutableStateFlow(initialSelection)

    @Volatile
    var closed = false

    /** The previous session may still be waiting for a text, and must not get that of a field it knows nothing about. */
    @Volatile
    var mayBeRead = false

    @Volatile
    var suppressedUntilMs = Long.MIN_VALUE

    var forwardScheduled = false
}

/** Reads and edits the focused editor of another app through the accessibility input method. */
class AccessibilityInputBridge internal constructor(
    private val listener: EditorSessionListener,
    mainDispatcher: CoroutineDispatcher,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
) : EditorBridgePort {
    constructor(listener: EditorSessionListener) :
        this(listener, Dispatchers.Main, Dispatchers.IO, SystemClock::elapsedRealtime)

    private val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val reader = SingleFlightReader(CoroutineScope(SupervisorJob() + ioDispatcher))
    private val writeLock = Mutex()

    @Volatile
    private var currentField: EditorField? = null

    fun createInputMethod(service: AccessibilityService): InputMethod = BridgeInputMethod(service)

    /** Drops the current editor without notifying the listener. A later input session attaches again. */
    fun detach() {
        replaceField(null)
    }

    internal fun startInput(
        context: InputContext,
        connection: RawInputConnection,
        restarting: Boolean,
        initialSelection: EditorSelection = EditorSelection.of(-1, -1),
    ): EditorField {
        val restarted = currentField?.takeIf { restarting && it.context == context }
        val field = EditorField(context, connection, editor = restarted?.editor ?: Any(), initialSelection)
        replaceField(field)
        listener.onStartInput(context, restarting) { field.mayBeRead = true }
        return field
    }

    internal fun finishInput(field: EditorField) {
        if (field.closed) return
        replaceField(null)
        listener.onFinishInput()
    }

    internal fun updateSelection(
        field: EditorField,
        selectionStart: Int,
        selectionEnd: Int,
        composingStart: Int,
        composingEnd: Int,
    ) {
        if (field.closed) return
        // Published before the suppression test: a running write awaits the very callbacks that it suppresses.
        field.selection.value = EditorSelection.of(selectionStart, selectionEnd, composingStart, composingEnd)
        if (clock() >= field.suppressedUntilMs) {
            listener.onSelectionUpdated()
        } else if (!field.forwardScheduled) {
            field.forwardScheduled = true
            mainScope.launch { forwardAfterSuppression(field) }
        }
    }

    // The user may have typed while callbacks were suppressed, and nothing else would report that edit.
    private suspend fun forwardAfterSuppression(field: EditorField) {
        while (clock() < field.suppressedUntilMs) {
            delay(field.suppressedUntilMs - clock())
        }
        field.forwardScheduled = false
        if (!field.closed) listener.onSelectionUpdated()
    }

    private fun replaceField(next: EditorField?) {
        val previous = currentField
        currentField = next
        // Last, so that a write never finds its field closed without finding the session that follows it.
        previous?.closed = true
    }

    /** The session that the editor of [field] went on with after restarting its input, or [field] if there is none. */
    private fun latestSession(field: EditorField): EditorField =
        currentField?.takeIf { it.editor === field.editor } ?: field

    override suspend fun readSnapshot(
        sessionId: String,
        revision: Long,
    ): TextSnapshot? {
        val field = currentField ?: return null
        val surrounding = reader.read(field)
        if (surrounding == null || field.closed) return null
        return surrounding.aroundCaret().toSnapshot(field.selection.value, sessionId, revision)
    }

    override suspend fun applyReplacement(
        proposal: MatchProposal,
        replacement: String,
        originalCaretAbs: Int,
    ): EditOutcome {
        val absStart = proposal.absStart ?: return EditOutcome.OFFSET_UNKNOWN_MINUS_ONE
        return replaceSpan(SpanEdit(absStart, proposal.originalText, replacement), originalCaretAbs)
    }

    override suspend fun applyUndo(undo: UndoSnapshot): EditOutcome {
        val edit = SpanEdit(undo.absStart, original = undo.replacementText, replacement = undo.originalText)
        return replaceSpan(edit, fallbackCaret = edit.absEnd)
    }

    private suspend fun replaceSpan(
        edit: SpanEdit,
        fallbackCaret: Int,
    ): EditOutcome =
        withContext(ioDispatcher) {
            writeLock.withLock {
                val field = currentField ?: return@withLock EditOutcome.CONNECTION_LOST
                val before = reader.read(field, ANSWER_TIMEOUT_MS)
                when {
                    field.closed -> EditOutcome.CONNECTION_LOST
                    before == null -> EditOutcome.SURROUNDING_TEXT_NULL
                    else -> findBlocker(field, before, edit) ?: write(field, before, edit, fallbackCaret)
                }
            }
        }

    private fun findBlocker(
        field: EditorField,
        before: RawSurroundingText,
        edit: SpanEdit,
    ): EditOutcome? {
        if (before.offset < 0) return EditOutcome.OFFSET_UNKNOWN_MINUS_ONE
        val selection = field.selection.value
        val snapshot = before.toSnapshot(selection, sessionId = "", documentRevision = 0)
        val blocker = MatchVerifier.findBlocker(edit.original, edit.absStart, edit.absEnd, snapshot)
        val composingLocked = selection.composingPartlyOverlaps(edit.absStart, edit.absEnd)
        return blocker ?: EditOutcome.COMPOSING_LOCKED.takeIf { composingLocked }
    }

    /**
     * The span is selected even when it is exactly the composing word: for accessibility services the framework finishes
     * the composition before committing, so a commit without a selection would insert next to the word.
     *
     * Not cancellable, because stopping halfway would leave the word selected and the next keystroke would erase it.
     */
    private suspend fun write(
        field: EditorField,
        before: RawSurroundingText,
        edit: SpanEdit,
        fallbackCaret: Int,
    ): EditOutcome =
        withContext(NonCancellable) {
            // The caret may have moved since the caller last read the text.
            val caret = before.absoluteCaret() ?: fallbackCaret
            select(field, edit.absStart, edit.absEnd)
            if (!awaitSelection(field, before, edit)) {
                placeCaret(field, caret)
                return@withContext if (field.closed) {
                    EditOutcome.CONNECTION_LOST
                } else {
                    EditOutcome.SELECTION_NOT_CONFIRMED
                }
            }
            suppressCallbacks(field)
            field.connection.commitText(edit.replacement)
            val outcome = awaitWriteOutcome(field, before, edit)
            when (outcome) {
                EditOutcome.APPLIED_VERIFIED -> placeCaret(field, edit.caretAfter(caret))
                EditOutcome.NO_OP_IGNORED -> placeCaret(field, caret)
                // The caret's place in the text is no longer known.
                else -> Unit
            }
            outcome
        }

    private fun placeCaret(
        field: EditorField,
        caret: Int,
    ) = select(latestSession(field), caret, caret)

    private fun select(
        field: EditorField,
        start: Int,
        end: Int,
    ) {
        suppressCallbacks(field)
        field.connection.setSelection(start, end)
    }

    private fun suppressCallbacks(field: EditorField) {
        field.suppressedUntilMs = clock() + SUPPRESSION_MS
    }

    /** The callback only tells when to look: what the commit will replace is read back from the editor. */
    private suspend fun awaitSelection(
        field: EditorField,
        before: RawSurroundingText,
        edit: SpanEdit,
    ): Boolean {
        // Some editors move the selection without reporting it.
        withTimeoutOrNull(SELECTION_CALLBACK_TIMEOUT_MS) {
            field.selection.first { it.start == edit.absStart && it.end == edit.absEnd }
        }
        val isSelected =
            withTimeoutOrNull(ANSWER_TIMEOUT_MS) {
                var readBack = reader.read(field, ANSWER_TIMEOUT_MS)
                while (readBack != null && !edit.isSelectedIn(readBack, before) && readBack.looksLike(before)) {
                    delay(SETTLE_MS)
                    readBack = reader.read(field, ANSWER_TIMEOUT_MS)
                }
                readBack != null && edit.isSelectedIn(readBack, before)
            }
        return !field.closed && isSelected == true
    }

    /** How long after a write to go on reading when the last read showed [answer]. */
    private fun patienceMs(answer: EditOutcome?): Long =
        when (answer) {
            null -> WRITTEN_ANSWER_TIMEOUT_MS
            EditOutcome.APPLIED_VERIFIED -> 0
            EditOutcome.NO_OP_IGNORED -> ANSWER_TIMEOUT_MS
            else -> WRITE_OUTCOME_TIMEOUT_MS
        }

    /**
     * Editors apply commits asynchronously, so anything but the expected text is only final once time is up. Some restart
     * their input in response, and the result then has to be read through the session that follows.
     */
    private suspend fun awaitWriteOutcome(
        field: EditorField,
        before: RawSurroundingText,
        edit: SpanEdit,
    ): EditOutcome {
        var answer: EditOutcome? = null
        val writtenAtMs = clock()
        withTimeoutOrNull(WRITTEN_ANSWER_TIMEOUT_MS) {
            while (!latestSession(field).closed && clock() - writtenAtMs < patienceMs(answer)) {
                delay(SETTLE_MS)
                reader.read(latestSession(field), WRITTEN_ANSWER_TIMEOUT_MS)?.let { answer = edit.classify(before, it) }
            }
        }
        val outcome = answer ?: EditOutcome.PARTIAL_OR_OFFSET_MISMATCH
        val lost =
            when (outcome) {
                EditOutcome.APPLIED_VERIFIED -> false
                // One view can hold several fields and restarts its input to switch between them, so an unfamiliar text
                // after a restart may be that of another field.
                EditOutcome.PARTIAL_OR_OFFSET_MISMATCH -> field.closed
                else -> latestSession(field).closed
            }
        return if (lost) EditOutcome.CONNECTION_LOST else outcome
    }

    private inner class BridgeInputMethod(
        service: AccessibilityService,
    ) : InputMethod(service) {
        private var field: EditorField? = null

        override fun onStartInput(
            attribute: EditorInfo,
            restarting: Boolean,
        ) {
            // The framework reports a start without a connection for windows that have no editor.
            val connection = currentInputConnection ?: return
            val context = decodeEditorInfo(attribute.packageName, attribute.inputType, attribute.imeOptions)
            // Until the first change nothing else tells where the caret is.
            val selection = EditorSelection.of(attribute.initialSelStart, attribute.initialSelEnd)
            field = startInput(context, FrameworkInputConnection(connection), restarting, selection)
        }

        override fun onUpdateSelection(
            oldSelStart: Int,
            oldSelEnd: Int,
            newSelStart: Int,
            newSelEnd: Int,
            candidatesStart: Int,
            candidatesEnd: Int,
        ) {
            field?.let { updateSelection(it, newSelStart, newSelEnd, candidatesStart, candidatesEnd) }
        }

        override fun onFinishInput() {
            field?.let(::finishInput)
            field = null
        }
    }
}

private class FrameworkInputConnection(
    private val connection: InputMethod.AccessibilityInputConnection,
) : RawInputConnection {
    override suspend fun getSurroundingText(
        beforeLength: Int,
        afterLength: Int,
    ): RawSurroundingText? =
        connection.getSurroundingText(beforeLength, afterLength, 0)?.let {
            RawSurroundingText(it.text.toString(), it.selectionStart, it.selectionEnd, it.offset)
        }

    override fun setSelection(
        start: Int,
        end: Int,
    ) = connection.setSelection(start, end)

    override fun commitText(text: String) = connection.commitText(text, 1, null)
}
