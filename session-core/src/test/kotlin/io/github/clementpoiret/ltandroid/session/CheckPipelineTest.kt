package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource

class CheckPipelineTest {
    private val gateway = FakeGateway()
    private val pipeline = CheckPipeline(gateway)

    @Test
    fun `plain text is sent without segments`() =
        runTest {
            check("I saw teh cat")

            val request = gateway.requests.single()
            assertEquals("I saw teh cat", request.rawText)
            assertNull(request.segments)
        }

    @Test
    fun `text with markup is sent as segments`() =
        runTest {
            check("Hi @bob")

            val request = gateway.requests.single()
            assertEquals("Hi @bob", request.rawText)
            assertEquals(
                listOf(AnnotationSegment.Text("Hi "), AnnotationSegment.Markup("@bob", "Alice")),
                request.segments,
            )
        }

    @Test
    fun `the request carries the resolved language and the rules disabled for the app`() =
        runTest {
            check(
                "Some text",
                appPolicy = AppPolicyEntry("com.chat", true, false, defaultLanguage = "fr", casualChatPreset = true),
                languageConfig = LanguageConfig(motherTongue = "de"),
                disabledRules =
                    listOf(
                        DisabledRuleEntry("EVERYWHERE", null, 0),
                        DisabledRuleEntry("EVERYWHERE", "com.chat", 0),
                        DisabledRuleEntry("HERE", "com.chat", 0),
                        DisabledRuleEntry("ELSEWHERE", "com.mail", 0),
                    ),
            )

            assertEquals(
                CheckRequest(
                    rawText = "Some text",
                    segments = null,
                    language = "fr",
                    preferredVariants = emptyList(),
                    motherTongue = "de",
                    disabledCategories = listOf("CASING"),
                    disabledRules = listOf("EVERYWHERE", "HERE"),
                ),
                gateway.requests.single(),
            )
        }

    @Test
    fun `a session language choice replaces automatic detection`() =
        runTest {
            check("Some text")
            check("Some text", sessionLanguageOverride = "de-DE")

            assertEquals(
                listOf("auto" to listOf("en-US"), "de-DE" to emptyList()),
                gateway.requests.map { it.language to it.preferredVariants },
            )
        }

    @Test
    fun `text at the size limit is checked and longer text is never sent`() =
        runTest {
            val limit = CheckPipeline.MAX_CODE_UNITS

            assertEquals(CheckOutcome.PayloadTooLarge, check("a".repeat(limit + 1)))
            assertEquals(emptyList<CheckRequest>(), gateway.requests)

            assertEquals(CheckOutcome.Success(emptyList(), "en-US"), check("a".repeat(limit)))
        }

    @Test
    fun `a payload the server rejects as too large is reported like an oversized text`() =
        runTest {
            gateway.result = GatewayResult.Failure(GatewayError.PayloadTooLarge)

            assertEquals(CheckOutcome.PayloadTooLarge, check("Some text"))
        }

    @Test
    fun `other gateway errors are passed on`() =
        runTest {
            gateway.result = GatewayResult.Failure(GatewayError.RateLimited(retryAfterSeconds = 30))

            assertEquals(CheckOutcome.Failure(GatewayError.RateLimited(30)), check("Some text"))
        }

    @Test
    fun `a match carries its explanation, its context and its position in the window and the document`() =
        runTest {
            respondWith(raw(offset = 6, length = 3))

            assertEquals(
                CheckOutcome.Success(
                    listOf(
                        MatchProposal(
                            id = "RULE:6:9",
                            windowStart = 6,
                            windowEnd = 9,
                            absStart = 1_006,
                            absEnd = 1_009,
                            originalText = "teh",
                            leftContext = "I saw ",
                            rightContext = " cat",
                            message = "message",
                            shortMessage = "short",
                            ruleId = "RULE",
                            issueType = "misspelling",
                            categoryId = "TYPOS",
                            replacements = listOf("the"),
                        ),
                    ),
                    detectedLanguage = "en-US",
                ),
                check("I saw teh cat", windowAbsoluteOffset = 1_000),
            )
        }

    @ParameterizedTest
    @CsvSource("-1, , ", "0, 2, 5")
    fun `document offsets are null only when the window position is unknown`(
        windowAbsoluteOffset: Int,
        absStart: Int?,
        absEnd: Int?,
    ) = runTest {
        respondWith(raw(offset = 2, length = 3))

        val match = matchesIn(check("a teh", windowAbsoluteOffset = windowAbsoluteOffset)).single()

        assertEquals(absStart to absEnd, match.absStart to match.absEnd)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unusableMatches")
    fun `malformed matches and matches touching markup are dropped`(
        case: String,
        text: String,
        offset: Int,
        length: Int,
    ) = runTest {
        respondWith(raw(offset, length), raw(offset = 0, length = 1))

        assertEquals(listOf("a"), matchesIn(check(text)).map { it.originalText })
    }

    @Test
    fun `matches next to markup and up to the end of the text are kept`() =
        runTest {
            respondWith(raw(offset = 0, length = 3), raw(offset = 7, length = 2), raw(offset = 9, length = 2))

            assertEquals(listOf("Hi ", "\uFF01 ", "😀"), matchesIn(check("Hi @bob\uFF01 😀")).map { it.originalText })
        }

    @ParameterizedTest
    @CsvSource("'\n', the.", "'\n\n', the.", "'\n', 'the\n'")
    fun `line breaks after a word are not part of its correction`(
        lineBreaks: String,
        suggestion: String,
    ) = runTest {
        respondWith(raw(offset = 2, length = 3 + lineBreaks.length, listOf(suggestion)))

        val match = matchesIn(check("a teh${lineBreaks}cat")).single()

        assertEquals("teh" to listOf(suggestion.trim()), match.originalText to match.replacements)
        assertEquals(2 to 5, match.windowStart to match.windowEnd)
    }

    @Test
    fun `a match the server repeats is reported once`() =
        runTest {
            respondWith(raw(offset = 2, length = 3), raw(offset = 2, length = 3))

            assertEquals(listOf("RULE:2:5"), matchesIn(check("a teh")).map { it.id })
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("contexts")
    fun `context snippets hold at most 24 code units and only whole emoji`(
        case: String,
        before: String,
        after: String,
        expectedLeft: String,
        expectedRight: String,
    ) = runTest {
        respondWith(raw(offset = before.length, length = 3))

        val match = matchesIn(check(before + "teh" + after)).single()

        assertEquals(expectedLeft, match.leftContext)
        assertEquals(expectedRight, match.rightContext)
    }

    @Test
    fun `personal words of the detected language and ignored matches are filtered out`() =
        runTest {
            val text = "Lignax teh cta"
            respondWith(raw(offset = 0, length = 6), raw(offset = 7, length = 3), raw(offset = 11, length = 3))

            val outcome =
                check(
                    text,
                    dictionary = listOf(DictionaryEntry(1, "lignax", "lignax", "en-US", caseSensitive = false, 0)),
                    ignoredKeys = setOf(IgnoredMatchKey("RULE", "teh")),
                )

            assertEquals(listOf("cta"), matchesIn(outcome).map { it.originalText })
        }

    @Test
    fun `personal words of the chosen language apply when none is detected`() =
        runTest {
            gateway.result = GatewayResult.Success(CheckResponse(null, listOf(raw(offset = 0, length = 6)), null))

            val outcome =
                check(
                    "Lignax",
                    sessionLanguageOverride = "fr",
                    dictionary = listOf(DictionaryEntry(1, "Lignax", "Lignax", "fr", caseSensitive = true, 0)),
                )

            assertEquals(CheckOutcome.Success(emptyList(), detectedLanguage = null), outcome)
        }

    private fun respondWith(vararg matches: RawCheckMatch) {
        gateway.result = GatewayResult.Success(CheckResponse("en-US", matches.toList(), serverVersion = null))
    }

    private fun matchesIn(outcome: CheckOutcome) = (outcome as CheckOutcome.Success).matches

    private suspend fun check(
        windowText: String,
        windowAbsoluteOffset: Int = -1,
        sessionLanguageOverride: String? = null,
        appPolicy: AppPolicyEntry? = null,
        languageConfig: LanguageConfig = LanguageConfig(),
        dictionary: List<DictionaryEntry> = emptyList(),
        disabledRules: List<DisabledRuleEntry> = emptyList(),
        ignoredKeys: Set<IgnoredMatchKey> = emptySet(),
    ) = pipeline.checkText(
        windowText = windowText,
        windowAbsoluteOffset = windowAbsoluteOffset,
        activePackage = "com.chat",
        sessionLanguageOverride = sessionLanguageOverride,
        appPolicy = appPolicy,
        settings =
            RuntimeSettings(
                checkMode = CheckMode.AUTO,
                languageConfig = languageConfig,
                delimiterDebounceMs = 600,
                composingDebounceMs = 1_200,
                minAutoCheckChars = 5,
                globallyPaused = false,
                crashCircuitAcknowledgedAt = 0,
                pillAnchorByOrientation = emptyMap(),
            ),
        dictionary = dictionary,
        disabledRules = disabledRules,
        ignoredKeys = ignoredKeys,
    )

    private class FakeGateway : LanguageToolGateway {
        val requests = mutableListOf<CheckRequest>()
        var result: GatewayResult = GatewayResult.Success(CheckResponse("en-US", emptyList(), serverVersion = null))

        override suspend fun check(request: CheckRequest): GatewayResult {
            requests += request
            return result
        }

        override suspend fun testConnection(
            profile: BackendProfile,
            credentials: BackendCredentials,
        ): ConnectionProbeResult = error("The pipeline never probes a connection")
    }

    companion object {
        private fun raw(
            offset: Int,
            length: Int,
            replacements: List<String> = listOf("the"),
        ) = RawCheckMatch(
            offset = offset,
            length = length,
            message = "message",
            shortMessage = "short",
            ruleId = "RULE",
            issueType = "misspelling",
            categoryId = "TYPOS",
            replacements = replacements,
        )

        @JvmStatic
        fun unusableMatches(): List<Arguments> =
            listOf(
                arguments("negative offset", "a teh", -1, 2),
                arguments("empty", "a teh", 2, 0),
                arguments("negative length", "a teh", 2, -1),
                arguments("past the end", "a teh", 2, 4),
                arguments("overflowing end", "a teh", 2, Int.MAX_VALUE),
                arguments("offset past the end", "a teh", Int.MAX_VALUE, 1),
                arguments("start inside an emoji", "a 😀 b", 3, 2),
                arguments("end inside an emoji", "a 😀 b", 1, 2),
                arguments("inside markup", "a `teh` b", 3, 3),
                arguments("reaching into markup", "a teh `x`", 2, 5),
                arguments("starting on the last unit of markup", "a `x` teh", 4, 5),
                arguments("around markup", "a b `x` c", 2, 7),
                arguments("on an embedded object", "a \uFFFC b", 2, 1),
                arguments("on a line break", "a\nteh", 1, 1),
                arguments("starting with a line break", "a\nteh", 1, 4),
                arguments("across a line break", "a teh\ncat", 2, 7),
            )

        @JvmStatic
        fun contexts(): List<Arguments> =
            listOf(
                arguments("short text", "I saw ", " cat", "I saw ", " cat"),
                arguments("no text", "", "", "", ""),
                arguments(
                    "long text",
                    "0123456789".repeat(3),
                    "0123456789".repeat(3),
                    "678901234567890123456789",
                    "012345678901234567890123",
                ),
                arguments(
                    "emoji across the cut",
                    "😀".repeat(20) + " ",
                    " " + "😀".repeat(20),
                    "😀".repeat(11) + " ",
                    " " + "😀".repeat(11),
                ),
                arguments("half an emoji at the edges of the text", "\uDE00 ", " \uD83D", " ", " "),
                arguments("whole emoji at the cut", "😀".repeat(20), "😀".repeat(20), "😀".repeat(12), "😀".repeat(12)),
            )
    }
}
