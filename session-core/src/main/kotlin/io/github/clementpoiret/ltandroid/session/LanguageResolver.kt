package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import java.util.Locale

/** [preferredVariants] is empty for a fixed [language] because LanguageTool rejects that combination with HTTP 400. */
data class ResolvedLanguage(
    val language: String,
    val preferredVariants: List<String>,
    val motherTongue: String?,
    val disabledCategories: List<String>,
)

object LanguageResolver {
    const val AUTO = "auto"
    private const val MAX_EXPLICIT_OPTIONS = 4

    fun resolve(
        sessionOverride: String?,
        appPolicy: AppPolicyEntry?,
        config: LanguageConfig,
    ): ResolvedLanguage {
        val language = sessionOverride ?: appPolicy?.defaultLanguage ?: config.language
        return ResolvedLanguage(
            language = language,
            preferredVariants = if (language == AUTO) config.preferredVariants else emptyList(),
            motherTongue = config.motherTongue,
            disabledCategories = if (appPolicy?.casualChatPreset == true) listOf("CASING") else emptyList(),
        )
    }

    /** Quick-switch choices: [AUTO] first, then the most specific preferences. Language tags are case-insensitive. */
    fun languageOptions(
        sessionOverride: String?,
        appPolicy: AppPolicyEntry?,
        config: LanguageConfig,
    ): List<String> {
        val preferences =
            listOfNotNull(sessionOverride, appPolicy?.defaultLanguage, config.language) +
                config.preferredVariants +
                listOfNotNull(config.motherTongue)
        return (listOf(AUTO) + preferences)
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(1 + MAX_EXPLICIT_OPTIONS)
    }
}
