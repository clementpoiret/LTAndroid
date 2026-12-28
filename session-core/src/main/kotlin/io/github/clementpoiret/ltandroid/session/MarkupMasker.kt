package io.github.clementpoiret.ltandroid.session

/** [markupRanges] are the raw offsets covered by the markup [segments], in ascending order. */
data class MaskedText(
    val segments: List<AnnotationSegment>,
    val markupRanges: List<IntRange>,
) {
    val hasMarkup: Boolean
        get() = markupRanges.isNotEmpty()
}

/**
 * Splits text into prose and markup without losing a single code unit.
 *
 * Text is untrusted and may be long, so no pattern repeats a group without a bound: such loops recurse once per
 * iteration in `java.util.regex`. Closing brackets are escaped because Android's ICU engine rejects some bare ones.
 */
object MarkupMasker {
    private const val BLANK = '\u0000'
    private const val NAME = "[\\p{L}\\p{M}\\p{N}_]+"
    private const val HANDLE = "$NAME(?:[.\\-]$NAME){0,4}"
    private const val NOT_AFTER_WORD = "(?<![\\p{L}\\p{M}\\p{N}_+\\-])"
    private const val LINK_TARGET = "[^()\\s\\x00]*"

    /** CJK and full-width punctuation follows a URL without a space and never appears unescaped inside one. */
    private const val NOT_IN_URL = "\\s\\p{Z}<>\"\\x00\\uFFFC\\u3000-\\u303F\\uFF00-\\uFFEF"
    private const val PUNCTUATION_AFTER_URL = ".,:;!?…'’”»]}*_~"

    private val fence = Regex("`{3,}")
    private val inlineCode = Regex("(?<!`)(`{1,2})(?!`)[^\\n\\x00]+?(?<!`)\\1(?!`)")
    private val link = Regex("\\[[^\\[\\]\\n]*(\\]\\($LINK_TARGET(?:\\($LINK_TARGET\\)$LINK_TARGET)?\\))")
    private val url =
        Regex("(?<![a-z0-9])(?:[a-z][a-z0-9]*://|www\\.)[/\\p{L}\\p{N}][^$NOT_IN_URL]*", RegexOption.IGNORE_CASE)
    private val mention = Regex("$NOT_AFTER_WORD@$HANDLE")
    private val channel = Regex("$NOT_AFTER_WORD#$HANDLE")
    private val embeddedObjects = Regex("\\uFFFC+")
    private val lineBreaks = Regex("\\n+")

    private val findersByPrecedence: List<(String) -> List<MarkupSpan>> =
        listOf(
            ::findFencedCode,
            { text -> inlineCode.spansIn(text, interpretAs = "word") },
            ::findLinkSyntax,
            ::findUrls,
            { text -> mention.spansIn(text, interpretAs = "Alice") },
            { text -> channel.spansIn(text, interpretAs = "word") },
            { text -> embeddedObjects.spansIn(text, interpretAs = " ") },
            // After a single line break, LanguageTool's AI rules often suggest the first word of the line twice.
            { text -> lineBreaks.spansIn(text, interpretAs = "\n\n") },
        )

    fun mask(text: String): MaskedText {
        // Claimed code units are blanked in place: offsets stay valid and later finders cannot match across them.
        val unclaimed = StringBuilder(text)
        val spans = mutableListOf<MarkupSpan>()
        for (find in findersByPrecedence) {
            for (span in find(unclaimed.toString())) {
                spans += span
                for (index in span.range) unclaimed.setCharAt(index, BLANK)
            }
        }
        spans.sortBy { it.range.first }
        return MaskedText(toSegments(text, spans), spans.map { it.range })
    }

    private fun toSegments(
        text: String,
        spans: List<MarkupSpan>,
    ): List<AnnotationSegment> =
        buildList {
            var proseStart = 0
            for (span in spans) {
                if (span.range.first > proseStart) {
                    add(AnnotationSegment.Text(text.substring(proseStart, span.range.first)))
                }
                add(AnnotationSegment.Markup(text.substring(span.range), span.interpretAs))
                proseStart = span.range.last + 1
            }
            if (proseStart < text.length) add(AnnotationSegment.Text(text.substring(proseStart)))
        }

    /** As in CommonMark, a fence closes on a run at least as long as its opening one, or else at the end of the text. */
    private fun findFencedCode(text: String): List<MarkupSpan> =
        buildList {
            val runs = fence.findAll(text).map { it.range }.iterator()
            for (opening in runs) {
                val closing = runs.asSequence().find { it.last - it.first >= opening.last - opening.first }
                add(MarkupSpan(opening.first..(closing?.last ?: text.lastIndex), interpretAs = " "))
            }
        }

    /** Only the brackets and the target are markup, so the label is still checked as part of its sentence. */
    private fun findLinkSyntax(text: String): List<MarkupSpan> =
        link
            .findAll(text)
            .flatMap { match ->
                val labelStart = match.range.first
                val target = checkNotNull(match.groups[1]).range
                listOf(MarkupSpan(labelStart..labelStart, interpretAs = ""), MarkupSpan(target, interpretAs = ""))
            }.toList()

    private fun findUrls(text: String): List<MarkupSpan> =
        url
            .findAll(text)
            .map { match ->
                val start = match.range.first
                MarkupSpan(start until start + lengthWithoutTrailingProse(match.value), interpretAs = "word")
            }.toList()

    /** A closing parenthesis belongs to the URL only when the URL also opened it. */
    private fun lengthWithoutTrailingProse(url: String): Int {
        var surplusClosing = url.count { it == ')' } - url.count { it == '(' }
        var length = url.length
        while (true) {
            val last = url[length - 1]
            when {
                last == ')' && surplusClosing > 0 -> surplusClosing--
                last !in PUNCTUATION_AFTER_URL -> return length
            }
            length--
        }
    }

    private fun Regex.spansIn(
        text: String,
        interpretAs: String,
    ): List<MarkupSpan> = findAll(text).map { MarkupSpan(it.range, interpretAs) }.toList()

    private class MarkupSpan(
        val range: IntRange,
        val interpretAs: String,
    )
}
