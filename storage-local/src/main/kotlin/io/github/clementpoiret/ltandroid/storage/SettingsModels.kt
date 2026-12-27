package io.github.clementpoiret.ltandroid.storage

import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CheckMode
import io.github.clementpoiret.ltandroid.session.DockEdge
import io.github.clementpoiret.ltandroid.session.LanguageConfig
import io.github.clementpoiret.ltandroid.session.PillAnchor
import io.github.clementpoiret.ltandroid.session.RuntimeSettings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Defaults are written out so that changing one later cannot alter existing files or hide their schema version. */
internal val storageJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

private const val SETTINGS_SCHEMA_VERSION = 1

/** The `init` checks run on construction and on decoding, so files, backups and setters obey the same rules. */
@Serializable
internal data class AppSettingsDto(
    val schemaVersion: Int = SETTINGS_SCHEMA_VERSION,
    val activeBackendProfile: BackendProfileDto = BackendProfileDto.Unconfigured,
    val globallyPaused: Boolean = false,
    val crashCircuitAcknowledgedAt: Long = 0L,
    val languageConfig: LanguageConfigDto = LanguageConfigDto(),
    val checkMode: CheckMode = CheckMode.AUTO,
    val delimiterDebounceMs: Long = 600L,
    val composingDebounceMs: Long = 1200L,
    val minAutoCheckChars: Int = 5,
    val pillAnchorByOrientation: Map<Int, PillAnchorDto> = emptyMap(),
) {
    init {
        require(schemaVersion == SETTINGS_SCHEMA_VERSION) { "Unsupported settings schema version" }
        require(crashCircuitAcknowledgedAt >= 0) { "The crash acknowledgement time must not be negative" }
        require(delimiterDebounceMs > 0) { "The delimiter debounce must be positive" }
        require(composingDebounceMs > 0) { "The composing debounce must be positive" }
        require(minAutoCheckChars >= 0) { "The minimum text length must not be negative" }
    }

    fun toRuntimeSettings() =
        RuntimeSettings(
            checkMode = checkMode,
            languageConfig = languageConfig.toDomain(),
            delimiterDebounceMs = delimiterDebounceMs,
            composingDebounceMs = composingDebounceMs,
            minAutoCheckChars = minAutoCheckChars,
            globallyPaused = globallyPaused,
            crashCircuitAcknowledgedAt = crashCircuitAcknowledgedAt,
            pillAnchorByOrientation = pillAnchorByOrientation.mapValues { it.value.toDomain() },
        )
}

@Serializable
internal sealed interface BackendProfileDto {
    fun toDomain(): BackendProfile

    @Serializable
    @SerialName("unconfigured")
    data object Unconfigured : BackendProfileDto {
        override fun toDomain() = BackendProfile.Unconfigured
    }

    @Serializable
    @SerialName("premium_cloud")
    data object PremiumCloud : BackendProfileDto {
        override fun toDomain() = BackendProfile.PremiumCloud
    }

    @Serializable
    @SerialName("self_hosted")
    data class SelfHosted(
        val baseUrl: String,
        val authType: AuthType,
    ) : BackendProfileDto {
        init {
            require(baseUrl.isNotBlank()) { "The server URL must not be blank" }
            // Settings are stored and exported in clear text, so credentials embedded in the URL would leak.
            val authority = baseUrl.substringAfter("://").takeWhile { it !in "/?#" }
            require('@' !in authority) { "The server URL must not contain a user name or password" }
        }

        override fun toDomain() = BackendProfile.SelfHosted(baseUrl, authType)
    }
}

internal fun BackendProfile.toDto(): BackendProfileDto =
    when (this) {
        BackendProfile.Unconfigured -> BackendProfileDto.Unconfigured
        BackendProfile.PremiumCloud -> BackendProfileDto.PremiumCloud
        is BackendProfile.SelfHosted -> BackendProfileDto.SelfHosted(baseUrl, authType)
    }

@Serializable
internal data class LanguageConfigDto(
    val language: String = "auto",
    val preferredVariants: List<String> = listOf("en-US"),
    val motherTongue: String? = null,
) {
    init {
        require(language.isNotBlank()) { "The language must not be blank" }
        require(preferredVariants.none { it.isBlank() }) { "Preferred variants must not be blank" }
        require(motherTongue?.isBlank() != true) { "The mother tongue must not be blank" }
    }

    fun toDomain() = LanguageConfig(language, preferredVariants, motherTongue)
}

internal fun LanguageConfig.toDto() = LanguageConfigDto(language, preferredVariants, motherTongue)

@Serializable
internal data class PillAnchorDto(
    val edge: DockEdge,
    val normalizedY: Float,
) {
    init {
        require(normalizedY in 0f..1f) { "The normalized pill position must be between 0 and 1" }
    }

    fun toDomain() = PillAnchor(edge, normalizedY)
}

@Serializable
internal data class DictionaryWordDto(
    val word: String,
    val languageTag: String? = null,
    val caseSensitive: Boolean = false,
    val createdAt: Long,
) {
    init {
        require(word.isNotBlank()) { "A dictionary word must not be blank" }
        require(languageTag?.isBlank() != true) { "The language of a dictionary word must not be blank" }
    }
}

@Serializable
internal data class AppPolicyDto(
    val packageName: String,
    val enabled: Boolean = false,
    val forceReadOnly: Boolean = false,
    val defaultLanguage: String? = null,
    val casualChatPreset: Boolean = false,
    val updatedAt: Long,
) {
    init {
        require(packageName.isNotBlank()) { "The package name must not be blank" }
        require(defaultLanguage?.isBlank() != true) { "The default language of an app must not be blank" }
    }
}

@Serializable
internal data class DisabledRuleDto(
    val ruleId: String,
    val scopePackage: String? = null,
    val createdAt: Long,
) {
    init {
        require(ruleId.isNotBlank()) { "The rule id must not be blank" }
        require(scopePackage?.isBlank() != true) { "The scope of a disabled rule must not be blank" }
    }
}
