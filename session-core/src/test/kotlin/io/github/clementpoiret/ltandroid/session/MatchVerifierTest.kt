package io.github.clementpoiret.ltandroid.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource

class MatchVerifierTest {
    @Test
    fun `a match is found again after the window moved over an unchanged document`() {
        // Document: "0123456789 teh cat"
        assertNull(findBlocker("teh", absStart = 11, snapshot("0123456789 teh cat", windowAbsoluteOffset = 0)))
        assertNull(findBlocker("teh", absStart = 11, snapshot("89 teh cat", windowAbsoluteOffset = 8)))
        assertNull(findBlocker("teh", absStart = 11, snapshot("teh", windowAbsoluteOffset = 11)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("blockedWrites")
    fun `a write that could corrupt the document is blocked`(
        case: String,
        expected: EditOutcome,
        expectedText: String,
        absStart: Int,
        freshSnapshot: TextSnapshot,
    ) {
        assertEquals(expected, findBlocker(expectedText, absStart, freshSnapshot))
    }

    @ParameterizedTest(name = "\"{0}\"")
    @MethodSource("replacements")
    fun `matches behind a replacement move by the length change`(
        replacement: String,
        delta: Int,
    ) {
        val before = match("aa", windowStart = 0, absStart = 50)
        val touchingBefore = match("bb", windowStart = 8, absStart = 58)
        val applied = match("cccc", windowStart = 10, absStart = 60)
        val touchingAfter = match("dd", windowStart = 14, absStart = 64)
        val after = match("ee", windowStart = 20, absStart = 70)

        val remaining =
            MatchVerifier.shiftRemainingMatches(
                listOf(before, touchingBefore, applied, touchingAfter, after),
                applied,
                replacement,
            )

        assertEquals(
            listOf(
                before,
                touchingBefore,
                match("dd", windowStart = 14 + delta, absStart = 64 + delta),
                match("ee", windowStart = 20 + delta, absStart = 70 + delta),
            ),
            remaining,
        )
    }

    @Test
    fun `matches overlapping a replacement are dropped`() {
        val applied = match("cccc", windowStart = 10, absStart = 60)
        val overlapping =
            listOf(
                match("xx", windowStart = 9, absStart = 59),
                match("xx", windowStart = 13, absStart = 63),
                match("x", windowStart = 11, absStart = 61),
                match("xxxxxx", windowStart = 9, absStart = 59),
                match("cccc", windowStart = 10, absStart = 60, ruleId = "OTHER_RULE"),
            )

        assertEquals(
            emptyList<MatchProposal>(),
            MatchVerifier.shiftRemainingMatches(overlapping, applied, replacement = "c"),
        )
    }

    @Test
    fun `matches without document offsets move only inside the window`() {
        val applied = match("teh", windowStart = 0, absStart = null)
        val after = match("cta", windowStart = 4, absStart = null)

        assertEquals(
            listOf(match("cta", windowStart = 5, absStart = null)),
            MatchVerifier.shiftRemainingMatches(listOf(applied, after), applied, replacement = "them"),
        )
    }

    private fun findBlocker(
        expectedText: String,
        absStart: Int,
        freshSnapshot: TextSnapshot,
    ) = MatchVerifier.findBlocker(expectedText, absStart, absStart + expectedText.length, freshSnapshot)

    companion object {
        @JvmStatic
        fun blockedWrites(): List<Arguments> =
            listOf(
                arguments("text before the match grew", EditOutcome.STALE_ABORTED, "teh", 2, snapshot("So a teh cat")),
                arguments(
                    "the match lies before the fresh window",
                    EditOutcome.STALE_ABORTED,
                    "teh",
                    2,
                    snapshot("eh cat", windowAbsoluteOffset = 3),
                ),
                arguments(
                    "the document ends before the match does",
                    EditOutcome.STALE_ABORTED,
                    "teh",
                    2,
                    snapshot("a te"),
                ),
                arguments(
                    "the editor stopped reporting offsets",
                    EditOutcome.OFFSET_UNKNOWN_MINUS_ONE,
                    "teh",
                    2,
                    snapshot("a teh cat", windowAbsoluteOffset = -1),
                ),
                arguments(
                    "the start splits an emoji",
                    EditOutcome.UNSAFE_BOUNDARY_ABORTED,
                    "\uDE00x",
                    1,
                    snapshot("\uD83D\uDE00x"),
                ),
                arguments(
                    "the end splits an emoji",
                    EditOutcome.UNSAFE_BOUNDARY_ABORTED,
                    "x\uD83D",
                    0,
                    snapshot("x\uD83D\uDE00"),
                ),
                arguments(
                    "the span contains an embedded object",
                    EditOutcome.UNSAFE_BOUNDARY_ABORTED,
                    "a\uFFFCb",
                    0,
                    snapshot("a\uFFFCb"),
                ),
            )

        @JvmStatic
        fun replacements(): List<Arguments> = listOf(arguments("cccccc", 2), arguments("CCCC", 0), arguments("", -4))

        private fun match(
            originalText: String,
            windowStart: Int,
            absStart: Int?,
            ruleId: String = "RULE",
        ): MatchProposal {
            val windowEnd = windowStart + originalText.length
            return MatchProposal(
                id = "$ruleId:$windowStart:$windowEnd",
                windowStart = windowStart,
                windowEnd = windowEnd,
                absStart = absStart,
                absEnd = absStart?.plus(originalText.length),
                originalText = originalText,
                leftContext = "",
                rightContext = "",
                message = "message",
                shortMessage = null,
                ruleId = ruleId,
                issueType = null,
                categoryId = null,
                replacements = emptyList(),
            )
        }

        private fun snapshot(
            text: String,
            windowAbsoluteOffset: Int = 0,
        ) = TextSnapshot(
            sessionId = "session",
            documentRevision = 1,
            text = text,
            windowAbsoluteOffset = windowAbsoluteOffset,
            selectionStart = 0,
            selectionEnd = 0,
            composingStart = -1,
            composingEnd = -1,
        )
    }
}
