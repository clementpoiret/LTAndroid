package io.github.clementpoiret.ltandroid.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class WindowTrimmerTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("headCases")
    fun `a head cut mid-document is dropped up to the best boundary before the caret`(
        case: String,
        beforeCaret: String,
        afterCaret: String,
        expectedText: String,
    ) {
        assertTrimsTo(expectedText, snapshot(beforeCaret, afterCaret, windowAbsoluteOffset = 7))
    }

    @ParameterizedTest
    @ValueSource(ints = [0, -1])
    fun `the head is kept when the window starts the document or its position is unknown`(windowAbsoluteOffset: Int) {
        assertTrimsTo("ial line\nNext", snapshot("ial line\nNext", "", windowAbsoluteOffset))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tailCases")
    fun `a tail that fills the requested size is dropped after the best boundary behind the caret`(
        case: String,
        beforeCaret: String,
        keptTail: String,
        droppedTail: String,
    ) {
        assertTrimsTo(beforeCaret + keptTail, snapshot(beforeCaret, keptTail + droppedTail))
    }

    @Test
    fun `a tail shorter than the requested size ends the document and is kept`() {
        val tail = " end.\n" + "x".repeat(1_993)

        assertTrimsTo("The$tail", snapshot("The", tail))
        assertTrimsTo("The end.\n", snapshot("The", tail + "x"))
    }

    @Test
    fun `both edges are trimmed together`() {
        val expected = "Kept before. Kept after.\n"

        val trimmed =
            WindowTrimmer.trim(
                snapshot("cut off\nKept before.", " Kept after.\n" + "x".repeat(2_000), windowAbsoluteOffset = 500),
            )

        assertEquals(TrimmedWindow(expected, trimStartOffset = 8), trimmed)
    }

    @Test
    fun `text inside a reversed selection survives`() {
        val text = "cut\nselected\ntext\n" + "x".repeat(2_000)
        val snapshot = snapshot(text, "", windowAbsoluteOffset = 9).copy(selectionStart = 17, selectionEnd = 4)

        assertTrimsTo("selected\ntext\n", snapshot)
    }

    @Test
    fun `an unknown selection leaves the window untouched`() {
        val text = "cut\nparagraph\n" + "x".repeat(4_000)
        val snapshot = snapshot(text, "", windowAbsoluteOffset = 9).copy(selectionStart = -1, selectionEnd = -1)

        assertTrimsTo(text, snapshot)
    }

    @Test
    fun `surrogate pairs next to both edges stay whole`() {
        val before = "😀😀 " + "😀".repeat(900)
        val after = "😀".repeat(900) + " " + "😀".repeat(200)

        val expected = "😀".repeat(1_800) + " "
        assertTrimsTo(expected, snapshot(before, after, windowAbsoluteOffset = 50))
    }

    private fun assertTrimsTo(
        expectedText: String,
        snapshot: TextSnapshot,
    ) {
        val trimmed = WindowTrimmer.trim(snapshot)

        assertEquals(expectedText, trimmed.text)
        assertTrue(snapshot.text.startsWith(expectedText, trimmed.trimStartOffset))
    }

    private fun snapshot(
        beforeCaret: String,
        afterCaret: String,
        windowAbsoluteOffset: Int = 0,
    ) = TextSnapshot(
        sessionId = "session",
        documentRevision = 1,
        text = beforeCaret + afterCaret,
        windowAbsoluteOffset = windowAbsoluteOffset,
        selectionStart = beforeCaret.length,
        selectionEnd = beforeCaret.length,
        composingStart = -1,
        composingEnd = -1,
    )

    companion object {
        private val LONG_WORD = "x".repeat(2_000)

        @JvmStatic
        fun headCases(): List<Arguments> =
            listOf(
                arguments("first line break", "tial. One\nTwo\nThree", "", "Two\nThree"),
                arguments("line break right before the caret", "tial\n", "Next", "Next"),
                arguments(
                    "sentence when the line break is behind the caret",
                    "tial one. Two th",
                    "ree\n",
                    "Two three\n",
                ),
                arguments("whitespace when no sentence ends", "tial 3.14 words only", "", "3.14 words only"),
                arguments(
                    "nothing when there is no boundary",
                    "https://exam",
                    "ple.com is up",
                    "https://example.com is up",
                ),
                arguments("nothing when the caret is at the start", "", "one. Two\n", "one. Two\n"),
            )

        @JvmStatic
        fun tailCases(): List<Arguments> =
            listOf(
                arguments("last line break", "One", " two\nthree\n", "four. $LONG_WORD"),
                arguments(
                    "sentence when the line break is before the caret",
                    "One\ntwo",
                    " three! ",
                    "four $LONG_WORD",
                ),
                arguments("whitespace when no sentence ends", "One", " two ", "3.14$LONG_WORD"),
                arguments("nothing when there is no boundary", "One two", LONG_WORD, ""),
                arguments("nothing when the last paragraph is complete", "", "One\n$LONG_WORD\n", ""),
            )
    }
}
