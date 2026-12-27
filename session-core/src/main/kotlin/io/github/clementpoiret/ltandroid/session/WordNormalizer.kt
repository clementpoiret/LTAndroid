package io.github.clementpoiret.ltandroid.session

import java.text.Normalizer
import java.util.Locale

/** Canonical dictionary key shared by storage and match filtering so both sides always agree. */
object WordNormalizer {
    private val typographicApostrophes = Regex("[\u2018\u2019\u02BC\uFF07]")

    fun normalize(
        word: String,
        caseSensitive: Boolean,
    ): String {
        val folded = compose(word).replace(typographicApostrophes, "'")
        // Some letters have a composed form only in lowercase, such as the one of "J\u030C".
        return if (caseSensitive) folded else compose(folded.lowercase(Locale.ROOT))
    }

    private fun compose(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)
}
