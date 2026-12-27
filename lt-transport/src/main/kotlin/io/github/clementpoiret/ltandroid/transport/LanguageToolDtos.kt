package io.github.clementpoiret.ltandroid.transport

import io.github.clementpoiret.ltandroid.session.AnnotationSegment
import io.github.clementpoiret.ltandroid.session.CheckResponse
import io.github.clementpoiret.ltandroid.session.RawCheckMatch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** LanguageTool answers HTTP 400 to annotations carrying `null` members, hence `explicitNulls = false`. */
internal val languageToolJson =
    Json {
        ignoreUnknownKeys = true
        isLenient = false
        explicitNulls = false
    }

@Serializable
internal class LtCheckResponseDto(
    val software: LtSoftwareDto?,
    val language: LtLanguageDto?,
    val matches: List<LtMatchDto>,
) {
    fun toCheckResponse() =
        CheckResponse(
            // Servers that do not run detection only report the language the text was checked in.
            detectedLanguage = language?.detectedLanguage?.code ?: language?.code,
            matches = matches.map { it.toRawCheckMatch() },
            serverVersion = software?.version,
        )
}

@Serializable
internal class LtSoftwareDto(
    val version: String?,
)

@Serializable
internal class LtLanguageDto(
    val code: String?,
    val detectedLanguage: LtDetectedLanguageDto?,
)

@Serializable
internal class LtDetectedLanguageDto(
    val code: String?,
    val confidence: Double?,
)

@Serializable
internal class LtMatchDto(
    val offset: Int,
    val length: Int,
    val message: String,
    val shortMessage: String?,
    val replacements: List<LtReplacementDto>,
    val rule: LtRuleDto,
) {
    fun toRawCheckMatch() =
        RawCheckMatch(
            offset = offset,
            length = length,
            message = message,
            shortMessage = shortMessage,
            ruleId = rule.id,
            issueType = rule.issueType,
            categoryId = rule.category?.id,
            replacements = replacements.map { it.value },
        )
}

@Serializable
internal class LtReplacementDto(
    val value: String,
)

@Serializable
internal class LtRuleDto(
    val id: String,
    val subId: String?,
    val issueType: String?,
    val category: LtCategoryDto?,
)

@Serializable
internal class LtCategoryDto(
    val id: String?,
)

@Serializable
private class LtAnnotationDocumentDto(
    val annotation: List<LtAnnotationItemDto>,
)

@Serializable
private class LtAnnotationItemDto(
    val text: String?,
    val markup: String?,
    val interpretAs: String?,
)

internal fun List<AnnotationSegment>.toAnnotationJson(): String {
    val items =
        map { segment ->
            when (segment) {
                is AnnotationSegment.Text ->
                    LtAnnotationItemDto(text = segment.value, markup = null, interpretAs = null)
                is AnnotationSegment.Markup ->
                    LtAnnotationItemDto(text = null, markup = segment.value, interpretAs = segment.interpretAs)
            }
        }
    return languageToolJson.encodeToString(LtAnnotationDocumentDto(items))
}
