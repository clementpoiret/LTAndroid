package io.github.clementpoiret.ltandroid.session

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.Locale

class WordNormalizerTest {
    private val defaultLocale = Locale.getDefault()

    @AfterEach
    fun restoreLocale() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun `composed and decomposed spellings share one key`() {
        assertEquals("caf\u00E9", WordNormalizer.normalize("cafe\u0301", caseSensitive = true))
        assertEquals("caf\u00E9", WordNormalizer.normalize("caf\u00E9", caseSensitive = true))
    }

    @Test
    fun `letters composed only in lowercase keep one key in both cases`() {
        assertEquals("\u01F0", WordNormalizer.normalize("J\u030C", caseSensitive = false))
        assertEquals("\u01F0", WordNormalizer.normalize("\u01F0", caseSensitive = false))
    }

    @ParameterizedTest
    @ValueSource(strings = ["\u2018", "\u2019", "\u02BC", "\uFF07", "'"])
    fun `typographic apostrophes fold to the ascii one`(apostrophe: String) {
        assertEquals("l'Oréal's", WordNormalizer.normalize("l${apostrophe}Oréal${apostrophe}s", caseSensitive = true))
    }

    @Test
    fun `case is kept only for case-sensitive words`() {
        assertEquals("GitHub", WordNormalizer.normalize("GitHub", caseSensitive = true))
        assertEquals("github", WordNormalizer.normalize("GitHub", caseSensitive = false))
    }

    @Test
    fun `lowercasing does not depend on the device locale`() {
        Locale.setDefault(Locale.forLanguageTag("tr"))

        assertEquals("wifi", WordNormalizer.normalize("WIFI", caseSensitive = false))
    }
}
