package io.github.clementpoiret.ltandroid.overlay

import io.github.clementpoiret.ltandroid.session.MatchProposal

/** Everything the correction card shows, independent of whether an overlay or an activity hosts it. */
data class CorrectionCardState(
    val matches: List<MatchProposal>,
    val activeLanguage: String,
    val languageOptions: List<String>,
    /** Offers copying instead of replacing for every match. Matches without absolute offsets are always copy-only. */
    val copyOnly: Boolean,
    val undoAvailable: Boolean,
    /** Text from before an edit that did not land as intended, offered for copying. */
    val recoveryText: String? = null,
    /** The app's "never edit directly" setting, or null when the hosting surface has no app to apply it to. */
    val forceReadOnly: Boolean? = null,
)

interface CorrectionCardActions {
    fun onApply(
        matchId: String,
        replacement: String,
    )

    fun onCopy(text: String)

    fun onUndo()

    fun onIgnoreOnce(matchId: String)

    fun onAddToDictionary(matchId: String)

    fun onDisableRule(matchId: String)

    fun onSelectLanguage(tag: String)

    fun onForceReadOnlyChange(enabled: Boolean)

    fun onClose()
}
