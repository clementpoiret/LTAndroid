package io.github.clementpoiret.ltandroid.bridge

import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.TextSnapshot
import kotlin.math.max
import kotlin.math.min

/** Code units wanted on each side of the caret, and requested on each side of the selection. */
internal const val WINDOW_RADIUS = 2000

/** Selection indices are relative to [text]; [offset] is the document position of [text], or -1 when unknown. */
internal data class RawSurroundingText(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val offset: Int,
    /** False for an [offset] that was worked out from a selection, because the editor gave none. */
    val offsetIsReported: Boolean = offset >= 0,
) {
    /** Editors may report either end of the selection first. */
    val selectionMin: Int get() = min(selectionStart, selectionEnd)

    /** The later end, also while text is selected. */
    val caret: Int get() = max(selectionStart, selectionEnd)

    /**
     * Android gives no offset for editors that do not provide one themselves, such as Compose and web pages. They still
     * report their selection in document positions, so the text is located by [documentSelectionStart], where the
     * selection was reported or where a command of our own puts it.
     *
     * That position is not needed if there is less text before the selection than was asked for, because the text then
     * starts with the document. It may also be outdated: while a web page is busy, reports come late or never.
     */
    fun locatedBy(documentSelectionStart: Int): RawSurroundingText {
        if (offsetIsReported || selectionMin < 0 || documentSelectionStart < 0) return this
        val start = if (selectionMin < WINDOW_RADIUS) 0 else documentSelectionStart - selectionMin
        return copy(offset = start.coerceAtLeast(-1))
    }

    /** Leaves out the offset, which may have been worked out from a newer selection than the one shown here. */
    fun looksLike(other: RawSurroundingText): Boolean =
        text == other.text && selectionStart == other.selectionStart && selectionEnd == other.selectionEnd

    fun absoluteCaret(): Int? = if (offset >= 0 && caret in 0..text.length) offset + caret else null

    /**
     * The window that a caret at the end of the selection would have. Editors return the selected text on top of the
     * requested length, and some ignore that length, so using all of it could send the whole document.
     */
    fun aroundCaret(): RawSurroundingText {
        if (caret !in 0..text.length) return this
        val excess = caret - WINDOW_RADIUS
        val end = min(text.length, caret + WINDOW_RADIUS)
        if (excess <= 0) return copy(text = text.substring(0, end))
        return copy(
            text = text.substring(excess, end),
            selectionStart = WINDOW_RADIUS,
            selectionEnd = WINDOW_RADIUS,
            offset = if (offset < 0) offset else offset + excess,
        )
    }
}

/** Document-absolute positions as last reported by the editor, or -1 for what it has not reported or does not have. */
internal data class EditorSelection(
    val start: Int,
    val end: Int,
    val composingStart: Int,
    val composingEnd: Int,
) {
    /** True when the composing span shares characters with the half-open span but is not exactly that span. */
    fun composingPartlyOverlaps(
        absStart: Int,
        absEnd: Int,
    ): Boolean =
        composingStart in 0 until composingEnd &&
            absStart < composingEnd &&
            composingStart < absEnd &&
            !(composingStart == absStart && composingEnd == absEnd)

    companion object {
        /** Editors may report either end first. */
        fun of(
            selectionStart: Int,
            selectionEnd: Int,
            composingStart: Int = -1,
            composingEnd: Int = -1,
        ) = EditorSelection(
            start = min(selectionStart, selectionEnd),
            end = max(selectionStart, selectionEnd),
            composingStart = min(composingStart, composingEnd),
            composingEnd = max(composingStart, composingEnd),
        )
    }
}

/** [selection] only contributes the composing span, which the text itself does not tell. */
internal fun RawSurroundingText.toSnapshot(
    selection: EditorSelection,
    sessionId: String,
    documentRevision: Long,
): TextSnapshot =
    TextSnapshot(
        sessionId = sessionId,
        documentRevision = documentRevision,
        text = text,
        windowAbsoluteOffset = offset,
        selectionStart = insideWindow(selectionMin),
        selectionEnd = insideWindow(caret),
        composingStart = if (offset < 0) -1 else insideWindow(selection.composingStart - offset),
        composingEnd = if (offset < 0) -1 else insideWindow(selection.composingEnd - offset),
    )

private fun RawSurroundingText.insideWindow(index: Int): Int = if (index in 0..text.length) index else -1

/** Replacement of [original], which starts at document position [absStart]. */
internal data class SpanEdit(
    val absStart: Int,
    val original: String,
    val replacement: String,
) {
    val absEnd: Int get() = absStart + original.length

    /** Compares the text too. For a position that is only assumed, all of it has to be what [before] shows there. */
    fun isSelectedIn(
        surrounding: RawSurroundingText,
        before: RawSurroundingText,
    ): Boolean {
        val located = surrounding.locatedBy(absStart)
        return located.offset >= 0 &&
            located.offset + located.selectionMin == absStart &&
            located.offset + located.caret == absEnd &&
            located.text.startsWith(original, located.selectionMin) &&
            (located.offsetIsReported || located.agreesWith(before.text, before, original.length))
    }

    /** Where a caret that was at [caret] belongs once the replacement is in place. */
    fun caretAfter(caret: Int): Int =
        when {
            caret >= absEnd -> caret + replacement.length - original.length
            caret <= absStart -> caret
            else -> absStart + replacement.length
        }

    /** [before] must contain the span. The windows may start at different offsets because they follow the caret. */
    fun classify(
        before: RawSurroundingText,
        after: RawSurroundingText,
    ): EditOutcome {
        val start = absStart - before.offset
        val replacedText = before.text.replaceRange(start, start + original.length, replacement)
        val afterCommit = after.locatedBy(absStart + replacement.length)
        val beforeCommit = after.locatedBy(absStart)
        return when {
            after.agreesWith(replacedText, before, replacement.length) -> EditOutcome.APPLIED_VERIFIED
            afterCommit.agreesWith(replacedText, before, replacement.length) -> EditOutcome.APPLIED_VERIFIED
            after.agreesWith(before.text, before, original.length) -> EditOutcome.NO_OP_IGNORED
            beforeCommit.agreesWith(before.text, before, original.length) -> EditOutcome.NO_OP_IGNORED
            else -> EditOutcome.PARTIAL_OR_OFFSET_MISMATCH
        }
    }

    private fun RawSurroundingText.agreesWith(
        expectedText: String,
        before: RawSurroundingText,
        spanLength: Int,
    ): Boolean {
        val expectedEnd = before.offset + expectedText.length
        val actualEnd = offset + text.length
        val from = max(before.offset, offset)
        val to = min(expectedEnd, actualEnd)
        val coversSpan = offset >= 0 && from <= absStart && to >= absStart + spanLength
        // Comparing the overlap alone would miss text left over or lost beyond it at the end of the document.
        val endsDiffer =
            (before.reachesDocumentEnd() && actualEnd > expectedEnd) ||
                (reachesDocumentEnd() && actualEnd < expectedEnd)
        return coversSpan &&
            !endsDiffer &&
            expectedText.regionMatches(from - before.offset, text, from - offset, to - from)
    }

    private fun RawSurroundingText.reachesDocumentEnd(): Boolean = text.length - caret < WINDOW_RADIUS
}
