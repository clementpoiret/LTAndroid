package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class LanguageResolverTest {
    @ParameterizedTest
    @CsvSource(
        "de-DE, fr, es, de-DE",
        "auto, fr, es, auto",
        ", fr, es, fr",
        ", auto, es, auto",
        ", , es, es",
        ", , auto, auto",
    )
    fun `the session choice wins over the app default and the global language`(
        sessionOverride: String?,
        appDefault: String?,
        global: String,
        expected: String,
    ) {
        val resolved = LanguageResolver.resolve(sessionOverride, policy(appDefault), LanguageConfig(language = global))

        assertEquals(expected, resolved.language)
    }

    @Test
    fun `an app without a policy uses the global language`() {
        assertEquals("es", LanguageResolver.resolve(null, null, LanguageConfig(language = "es")).language)
    }

    @Test
    fun `preferred variants are only sent with automatic detection`() {
        val config = LanguageConfig(preferredVariants = listOf("en-GB", "de-AT"), motherTongue = "fr")

        val automatic = LanguageResolver.resolve(null, null, config)
        val fixed = LanguageResolver.resolve("en-US", null, config)

        assertEquals(ResolvedLanguage("auto", listOf("en-GB", "de-AT"), "fr", emptyList()), automatic)
        assertEquals(ResolvedLanguage("en-US", emptyList(), "fr", emptyList()), fixed)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `the casual chat preset turns off casing checks`(casualChatPreset: Boolean) {
        val policy = policy(defaultLanguage = null).copy(casualChatPreset = casualChatPreset)

        val resolved = LanguageResolver.resolve(null, policy, LanguageConfig())

        assertEquals(if (casualChatPreset) listOf("CASING") else emptyList(), resolved.disabledCategories)
    }

    @Test
    fun `options start with automatic detection and list at most four tags by specificity`() {
        val config = LanguageConfig(preferredVariants = listOf("en-US", "pt-BR", "nl"), motherTongue = "es")

        assertEquals(
            listOf("auto", "de-DE", "fr", "en-US", "pt-BR"),
            LanguageResolver.languageOptions("de-DE", policy("fr"), config),
        )
    }

    @Test
    fun `options end with the mother tongue when there is room`() {
        val config = LanguageConfig(preferredVariants = listOf("en-US"), motherTongue = "es")

        assertEquals(listOf("auto", "en-US", "es"), LanguageResolver.languageOptions(null, null, config))
    }

    @Test
    fun `options lead back to the configured language`() {
        val config = LanguageConfig(language = "fr", preferredVariants = listOf("en-US"))

        assertEquals(listOf("auto", "de-DE", "fr", "en-US"), LanguageResolver.languageOptions("de-DE", null, config))
    }

    @Test
    fun `options never repeat a tag`() {
        val config = LanguageConfig(preferredVariants = listOf("en-US", "FR", "en-us", "nl"), motherTongue = "nl")

        assertEquals(
            listOf("auto", "fr", "en-US", "nl"),
            LanguageResolver.languageOptions("auto", policy("fr"), config),
        )
    }

    private fun policy(defaultLanguage: String?) =
        AppPolicyEntry(
            packageName = "com.chat",
            enabled = true,
            forceReadOnly = false,
            defaultLanguage = defaultLanguage,
            casualChatPreset = false,
        )
}
