package io.github.clementpoiret.ltandroid.session

/** Applies the user's personal preferences to matches held in memory, so changing one never needs another request. */
object MatchPostProcessor {
    /** [languages] holds the active and detected language tags; entries for any other language are left out. */
    fun filter(
        matches: List<MatchProposal>,
        dictionary: List<DictionaryEntry>,
        disabledRules: List<DisabledRuleEntry>,
        ignoredKeys: Set<IgnoredMatchKey>,
        activePackage: String?,
        languages: Set<String>,
    ): List<MatchProposal> {
        val (caseSensitiveEntries, caseInsensitiveEntries) =
            dictionary.filter { it.appliesTo(languages) }.partition { it.caseSensitive }
        val caseSensitiveKeys = caseSensitiveEntries.mapTo(HashSet()) { it.normalizedKey }
        val caseInsensitiveKeys = caseInsensitiveEntries.mapTo(HashSet()) { it.normalizedKey }
        val disabledRuleIds = disabledRules.idsFor(activePackage)

        fun isKnownWord(word: String) =
            WordNormalizer.normalize(word, caseSensitive = true) in caseSensitiveKeys ||
                WordNormalizer.normalize(word, caseSensitive = false) in caseInsensitiveKeys

        return matches.filterNot { match ->
            match.ruleId in disabledRuleIds ||
                IgnoredMatchKey(match.ruleId, match.originalText) in ignoredKeys ||
                (match.isSpelling() && isKnownWord(match.originalText))
        }
    }

    private fun DictionaryEntry.appliesTo(languages: Set<String>) =
        languageTag == null || languages.any { it.equals(languageTag, ignoreCase = true) }
}

/** The rules that are disabled everywhere or in [activePackage]. */
internal fun List<DisabledRuleEntry>.idsFor(activePackage: String?): Set<String> =
    filter { it.scopePackage == null || it.scopePackage == activePackage }.map { it.ruleId }.toSet()
