package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry

/** Turns one piece of text into proposals in the caller's coordinates. Holds no state, so any number may run at once. */
class CheckPipeline(
    private val gateway: LanguageToolGateway,
) {
    /**
     * Proposals are relative to [windowText]. A negative [windowAbsoluteOffset] means that its position in the document
     * is unknown and leaves the absolute offsets null.
     */
    suspend fun checkText(
        windowText: String,
        windowAbsoluteOffset: Int = -1,
        activePackage: String?,
        sessionLanguageOverride: String?,
        appPolicy: AppPolicyEntry?,
        settings: RuntimeSettings,
        dictionary: List<DictionaryEntry>,
        disabledRules: List<DisabledRuleEntry>,
        ignoredKeys: Set<IgnoredMatchKey>,
    ): CheckOutcome {
        if (windowText.length > MAX_CODE_UNITS) return CheckOutcome.PayloadTooLarge

        val masked = MarkupMasker.mask(windowText)
        val resolved = LanguageResolver.resolve(sessionLanguageOverride, appPolicy, settings.languageConfig)
        val request =
            CheckRequest(
                rawText = windowText,
                segments = masked.segments.takeIf { masked.hasMarkup },
                language = resolved.language,
                preferredVariants = resolved.preferredVariants,
                motherTongue = resolved.motherTongue,
                disabledCategories = resolved.disabledCategories,
                disabledRules = disabledRules.idsFor(activePackage).toList(),
            )
        val response =
            when (val result = gateway.check(request)) {
                is GatewayResult.Success -> result.response
                is GatewayResult.Failure ->
                    return when (result.error) {
                        GatewayError.PayloadTooLarge -> CheckOutcome.PayloadTooLarge
                        else -> CheckOutcome.Failure(result.error)
                    }
            }

        val proposals =
            response.matches
                .filter { it.fits(windowText) }
                .map { it.withoutLineBreaksAtEnd(windowText) }
                .filter { it.length > 0 && !it.touches(masked.markupRanges) }
                .map { it.toProposal(windowText, windowAbsoluteOffset) }
                // The id is the identity of a match everywhere downstream, whatever a server may repeat.
                .distinctBy { it.id }
        val matches =
            MatchPostProcessor.filter(
                matches = proposals,
                dictionary = dictionary,
                disabledRules = disabledRules,
                ignoredKeys = ignoredKeys,
                activePackage = activePackage,
                languages = setOfNotNull(resolved.language, response.detectedLanguage),
            )
        return CheckOutcome.Success(matches, response.detectedLanguage)
    }

    /** Offsets come from the server, so the bounds check is written to survive integer overflow. */
    private fun RawCheckMatch.fits(text: String): Boolean =
        offset >= 0 &&
            length >= 0 &&
            length <= text.length - offset &&
            !splitsSurrogatePair(text, offset) &&
            !splitsSurrogatePair(text, offset + length)

    /** LanguageTool's AI rules count the line breaks after a word as a part of it, but not of their suggestion. */
    private fun RawCheckMatch.withoutLineBreaksAtEnd(text: String): RawCheckMatch {
        val covered = text.substring(offset, offset + length).trimEnd('\n')
        if (covered.length == length) return this
        return copy(length = covered.length, replacements = replacements.map { it.trimEnd('\n') })
    }

    private fun RawCheckMatch.touches(ranges: List<IntRange>): Boolean =
        ranges.any { offset <= it.last && it.first < offset + length }

    private fun RawCheckMatch.toProposal(
        windowText: String,
        windowAbsoluteOffset: Int,
    ): MatchProposal {
        val end = offset + length
        val documentOffset = windowAbsoluteOffset.takeIf { it >= 0 }
        return MatchProposal(
            id = "$ruleId:$offset:$end",
            windowStart = offset,
            windowEnd = end,
            absStart = documentOffset?.plus(offset),
            absEnd = documentOffset?.plus(end),
            originalText = windowText.substring(offset, end),
            leftContext = "",
            rightContext = "",
            message = message,
            shortMessage = shortMessage,
            ruleId = ruleId,
            issueType = issueType,
            categoryId = categoryId,
            replacements = replacements,
        ).withContextFrom(windowText)
    }

    companion object {
        const val MAX_CODE_UNITS = 60_000
    }
}

private fun splitsSurrogatePair(
    text: String,
    index: Int,
): Boolean = index in 1..<text.length && Character.isSurrogatePair(text[index - 1], text[index])
