package io.github.clementpoiret.ltandroid.session

object MatchVerifier {
    private const val OBJECT_REPLACEMENT_CHAR = '\uFFFC'

    /** Returns null when [expectedText] sits verbatim at its document offsets, or the reason a write must not run. */
    fun findBlocker(
        expectedText: String,
        absStart: Int,
        absEnd: Int,
        freshSnapshot: TextSnapshot,
    ): EditOutcome? {
        val text = freshSnapshot.text
        val start = absStart - freshSnapshot.windowAbsoluteOffset
        val end = absEnd - freshSnapshot.windowAbsoluteOffset
        return when {
            freshSnapshot.windowAbsoluteOffset < 0 -> EditOutcome.OFFSET_UNKNOWN_MINUS_ONE
            start < 0 || end < start || end > text.length -> EditOutcome.STALE_ABORTED
            splitsSurrogatePair(text, start) || splitsSurrogatePair(text, end) -> EditOutcome.UNSAFE_BOUNDARY_ABORTED
            text.substring(start, end).contains(OBJECT_REPLACEMENT_CHAR) -> EditOutcome.UNSAFE_BOUNDARY_ABORTED
            text.substring(start, end) != expectedText -> EditOutcome.STALE_ABORTED
            else -> null
        }
    }

    /** Drops matches overlapping the replaced half-open span and moves downstream ones by the length change. */
    fun shiftRemainingMatches(
        matches: List<MatchProposal>,
        applied: MatchProposal,
        replacement: String,
    ): List<MatchProposal> {
        val delta = replacement.length - (applied.windowEnd - applied.windowStart)
        return matches.mapNotNull { match ->
            when {
                match.windowEnd <= applied.windowStart -> match
                match.windowStart >= applied.windowEnd -> match.shiftedBy(delta)
                else -> null
            }
        }
    }

    private fun splitsSurrogatePair(
        text: String,
        index: Int,
    ): Boolean = index < text.length && text[index].isLowSurrogate()

    private fun MatchProposal.shiftedBy(delta: Int): MatchProposal {
        val start = windowStart + delta
        val end = windowEnd + delta
        return copy(
            id = "$ruleId:$start:$end",
            windowStart = start,
            windowEnd = end,
            absStart = absStart?.plus(delta),
            absEnd = absEnd?.plus(delta),
        )
    }
}
