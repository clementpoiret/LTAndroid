package io.github.clementpoiret.ltandroid.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import kotlin.random.Random

class MarkupMaskerTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("markupCases")
    fun `markup is masked with a placeholder that keeps the sentence readable`(
        text: String,
        expectedMarkup: List<Pair<String, String>>,
    ) {
        val masked = MarkupMasker.mask(text)

        val markup = masked.segments.filterIsInstance<AnnotationSegment.Markup>()
        assertEquals(expectedMarkup, markup.map { it.value to it.interpretAs })
        assertEquals(markup.map { it.value }, masked.markupRanges.map { text.substring(it) })
        assertEquals(text, masked.concatenated())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Plain prose, nothing else.",
            "Write to jane.doe+news@example.com or o_o-@example.org today",
            "We meet @ noon, he is #",
            "I like C# and a page#anchor",
            "An [aside] (really) and foo[0]",
            "It`s one stray backtick",
            "The awww.reaction and http:// alone",
        ],
    )
    fun `prose that only resembles markup is left alone`(text: String) {
        val masked = MarkupMasker.mask(text)

        assertFalse(masked.hasMarkup)
        assertEquals(listOf(AnnotationSegment.Text(text)), masked.segments)
    }

    @Test
    fun `empty text has no segments`() {
        assertEquals(MaskedText(emptyList(), emptyList()), MarkupMasker.mask(""))
    }

    @Test
    fun `segments and ranges follow the order of the text`() {
        val masked = MarkupMasker.mask("Hi @bob, see [the docs](http://x.io) or `run`")

        assertEquals(
            listOf(
                AnnotationSegment.Text("Hi "),
                AnnotationSegment.Markup("@bob", "Alice"),
                AnnotationSegment.Text(", see "),
                AnnotationSegment.Markup("[", ""),
                AnnotationSegment.Text("the docs"),
                AnnotationSegment.Markup("](http://x.io)", ""),
                AnnotationSegment.Text(" or "),
                AnnotationSegment.Markup("`run`", "word"),
            ),
            masked.segments,
        )
        assertEquals(listOf(3..6, 13..13, 22..35, 40..44), masked.markupRanges)
    }

    @Test
    fun `any mix of delimiters and emoji keeps every code unit`() {
        val random = Random(seed = 42)
        repeat(5_000) {
            val text = List(random.nextInt(1, 25)) { FRAGMENTS.random(random) }.joinToString("")

            val masked = MarkupMasker.mask(text)

            assertEquals(text, masked.concatenated())
            assertEquals(masked.markupRanges.sortedBy { it.first }, masked.markupRanges)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "`", "` ", "`a``b", "``a`", "```a", "```a````b", "[", "[]", "[a](", "[a](x", "[a](()", "(", ")", "@", "@a",
            "@a.", "a.", "a-", "#a-", "www.", "www.a)", "http://", "http://a(", "a://", "a", "\uFFFC", "😀@", "a\n",
        ],
    )
    fun `hostile repetition is masked in linear time`(unit: String) {
        val repeated = unit.repeat(MAX_CODE_UNITS / unit.length)
        val hostileTexts = listOf(repeated, "@$repeated", "[a](x$repeated", "http://a$repeated", "`x$repeated")

        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            for (text in hostileTexts) assertEquals(text, MarkupMasker.mask(text).concatenated())
        }
    }

    private fun MaskedText.concatenated() = segments.joinToString("") { it.value }

    companion object {
        private const val MAX_CODE_UNITS = 60_000

        private val FRAGMENTS =
            listOf(
                "`",
                "``",
                "```",
                "[",
                "]",
                "](",
                ")",
                "(",
                "@",
                "#",
                "http://",
                "www.",
                ".",
                "\n",
                " ",
                "a",
                "é",
                "😀",
                "\uFFFC",
                "\u0000",
                "-",
                "_",
            )

        @JvmStatic
        fun markupCases(): List<Arguments> =
            listOf(
                // Fenced code
                case(
                    "Run ```\nval x = `1` // @bob http://x.io\n``` now",
                    "```\nval x = `1` // @bob http://x.io\n```" to " ",
                ),
                case("````\n```\n```` done", "````\n```\n````" to " "),
                case("Look:\n```\nunfinished @code", "\n" to "\n\n", "```\nunfinished @code" to " "),
                // Inline code
                case("Call `foo(@a, #b)` twice", "`foo(@a, #b)`" to "word"),
                case("Type ``a`b`` here", "``a`b``" to "word"),
                case("`x ```y``` z`", "```y```" to " "),
                // Links
                case("[teh docs](https://x.io/a) rock", "[" to "", "](https://x.io/a)" to ""),
                case("[wiki](https://x.io/Foo_(bar)) too", "[" to "", "](https://x.io/Foo_(bar))" to ""),
                case("[ask @bob](/team)", "[" to "", "@bob" to "Alice", "](/team)" to ""),
                case("[the `run` task](/run)", "[" to "", "`run`" to "word", "](/run)" to ""),
                case("[https://x.io](https://x.io)", "[" to "", "https://x.io" to "word", "](https://x.io)" to ""),
                // URLs
                case("See https://x.io/@bob#top?a=1,2.", "https://x.io/@bob#top?a=1,2" to "word"),
                case("Is it HTTP://X.IO/a?!", "HTTP://X.IO/a" to "word"),
                case("(see www.x.io/a_(b)).", "www.x.io/a_(b)" to "word"),
                case("(on www.x.io)", "www.x.io" to "word"),
                case("Voir «www.x.io\u00A0!»", "www.x.io" to "word"),
                case("“www.x.io”, **www.y.io**", "www.x.io" to "word", "www.y.io" to "word"),
                case("请看https://x.io。谢谢", "https://x.io" to "word"),
                case("Done.https://x.io", "https://x.io" to "word"),
                // Mentions and channels
                case("@jane.doe-1. Hi", "@jane.doe-1" to "Alice"),
                case("Ask @Zoe\u0308's team (@李)", "@Zoe\u0308" to "Alice", "@李" to "Alice"),
                case("Join #dev-ops, now", "#dev-ops" to "word"),
                // Embedded objects
                case("A \uFFFC\uFFFC picture\uFFFC", "\uFFFC\uFFFC" to " ", "\uFFFC" to " "),
                case("www.x.io\uFFFC", "www.x.io" to "word", "\uFFFC" to " "),
                // Line breaks
                case("Hello,\nLittle note\n\nBye", "\n" to "\n\n", "\n\n" to "\n\n"),
                case("A backtick `opened here\nand closed` on another line", "\n" to "\n\n"),
            )

        private fun case(
            text: String,
            vararg expectedMarkup: Pair<String, String>,
        ): Arguments = arguments(text, expectedMarkup.toList())
    }
}
