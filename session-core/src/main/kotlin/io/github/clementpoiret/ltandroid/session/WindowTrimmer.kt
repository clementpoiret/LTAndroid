package io.github.clementpoiret.ltandroid.session

/** Editors are asked for this many code units on each side, so a shorter tail is the real end of the document. */
private const val REQUESTED_CODE_UNITS_PER_SIDE = 2_000

internal fun TextSnapshot.reachesDocumentEnd(): Boolean =
    text.length - maxOf(selectionStart, selectionEnd) < REQUESTED_CODE_UNITS_PER_SIDE

/** Drops the partial paragraphs a fixed-size read leaves at the window edges, without ever cutting into the selection. */
object WindowTrimmer {
    private const val SENTENCE_TERMINATORS = ".?!…"

    fun trim(snapshot: TextSnapshot): TrimmedWindow {
        val text = snapshot.text
        val selectionStart = minOf(snapshot.selectionStart, snapshot.selectionEnd)
        val selectionEnd = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
        val headIsCut = snapshot.windowAbsoluteOffset > 0
        val tailIsCut = selectionStart >= 0 && !snapshot.reachesDocumentEnd()

        val headBoundary = if (headIsCut) firstBoundary(text, 1..selectionStart) else null
        val tailBoundary = if (tailIsCut) firstBoundary(text, text.length downTo maxOf(1, selectionEnd)) else null
        val start = headBoundary ?: 0
        val end = tailBoundary ?: text.length
        return TrimmedWindow(text.substring(start, end), start)
    }

    /** Every boundary directly follows a whitespace character, so it can never fall inside a surrogate pair. */
    private fun firstBoundary(
        text: String,
        candidates: IntProgression,
    ): Int? =
        candidates.firstOrNull { text[it - 1] == '\n' }
            ?: candidates.firstOrNull { it > 1 && text[it - 1].isWhitespace() && text[it - 2] in SENTENCE_TERMINATORS }
            ?: candidates.firstOrNull { text[it - 1].isWhitespace() }
}
