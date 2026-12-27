package io.github.clementpoiret.ltandroid.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class MatchPostProcessorTest {
    @ParameterizedTest
    @CsvSource(
        "misspelling, OTHER, false",
        "grammar, TYPOS, false",
        "grammar, GRAMMAR, true",
        ", , true",
    )
    fun `dictionary words silence spelling matches only`(
        issueType: String?,
        categoryId: String?,
        kept: Boolean,
    ) {
        val match = match("Lignax").copy(issueType = issueType, categoryId = categoryId)

        assertEquals(kept, isKept(match, dictionary = listOf(entry("lignax"))))
    }

    @ParameterizedTest
    @CsvSource(
        "GitHub, true, GitHub, false",
        "GitHub, true, github, true",
        "GitHub, false, GITHUB, false",
        "l'ami, true, l\u2019ami, false",
        "caf\u00E9, false, CAFE\u0301, false",
        "GitHub, false, GitHubs, true",
    )
    fun `dictionary words compare in their normal form`(
        word: String,
        caseSensitive: Boolean,
        matchedText: String,
        kept: Boolean,
    ) {
        assertEquals(kept, isKept(match(matchedText), dictionary = listOf(entry(word, caseSensitive))))
    }

    @ParameterizedTest
    @CsvSource(
        ", false",
        "en-US, false",
        "EN-us, false",
        "fr, false",
        "de-DE, true",
        "en, true",
    )
    fun `dictionary words apply globally or to an active or detected language`(
        languageTag: String?,
        kept: Boolean,
    ) {
        val dictionary = listOf(entry("lignax").copy(languageTag = languageTag))

        assertEquals(kept, isKept(match("lignax"), dictionary = dictionary, languages = setOf("fr", "en-US")))
    }

    @ParameterizedTest
    @CsvSource(
        "RULE, , com.chat, false",
        "RULE, , , false",
        "RULE, com.chat, com.chat, false",
        "RULE, com.mail, com.chat, true",
        "RULE, com.mail, , true",
        "OTHER, , com.chat, true",
    )
    fun `disabled rules apply everywhere or in their own app`(
        disabledRuleId: String,
        scopePackage: String?,
        activePackage: String?,
        kept: Boolean,
    ) {
        val disabledRules = listOf(DisabledRuleEntry(disabledRuleId, scopePackage, createdAt = 0))

        assertEquals(kept, isKept(match("text"), disabledRules = disabledRules, activePackage = activePackage))
    }

    @ParameterizedTest
    @CsvSource(
        "RULE, teh, false",
        "RULE, Teh, true",
        "OTHER, teh, true",
    )
    fun `an ignored match hides the same text under the same rule`(
        ignoredRuleId: String,
        ignoredText: String,
        kept: Boolean,
    ) {
        val ignoredKeys = setOf(IgnoredMatchKey(ignoredRuleId, ignoredText))

        assertEquals(kept, isKept(match("teh"), ignoredKeys = ignoredKeys))
    }

    @Test
    fun `surviving matches keep their order`() {
        val matches = listOf(match("one"), match("two"), match("three"))

        val remaining =
            MatchPostProcessor.filter(
                matches = matches,
                dictionary = listOf(entry("two")),
                disabledRules = emptyList(),
                ignoredKeys = emptySet(),
                activePackage = null,
                languages = emptySet(),
            )

        assertEquals(listOf("one", "three"), remaining.map { it.originalText })
    }

    private fun isKept(
        match: MatchProposal,
        dictionary: List<DictionaryEntry> = emptyList(),
        disabledRules: List<DisabledRuleEntry> = emptyList(),
        ignoredKeys: Set<IgnoredMatchKey> = emptySet(),
        activePackage: String? = "com.chat",
        languages: Set<String> = setOf("en-US"),
    ): Boolean =
        MatchPostProcessor
            .filter(listOf(match), dictionary, disabledRules, ignoredKeys, activePackage, languages)
            .isNotEmpty()

    private fun entry(
        word: String,
        caseSensitive: Boolean = false,
    ) = DictionaryEntry(
        id = 1,
        word = word,
        normalizedKey = if (caseSensitive) word else word.lowercase(),
        languageTag = null,
        caseSensitive = caseSensitive,
        createdAt = 0,
    )

    private fun match(originalText: String) =
        MatchProposal(
            id = "RULE:0:${originalText.length}",
            windowStart = 0,
            windowEnd = originalText.length,
            absStart = null,
            absEnd = null,
            originalText = originalText,
            leftContext = "",
            rightContext = "",
            message = "message",
            shortMessage = null,
            ruleId = "RULE",
            issueType = "misspelling",
            categoryId = "TYPOS",
            replacements = emptyList(),
        )
}
