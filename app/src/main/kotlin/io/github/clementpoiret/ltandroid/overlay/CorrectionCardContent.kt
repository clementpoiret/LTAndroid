package io.github.clementpoiret.ltandroid.overlay

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.session.LanguageResolver
import io.github.clementpoiret.ltandroid.session.MatchProposal
import io.github.clementpoiret.ltandroid.session.isSpelling
import java.util.Locale

/** Servers may return dozens of spellings, the likeliest ones first. */
private const val MAX_REPLACEMENTS = 5

/** Context of at least this length was cut out of a longer text, usually in the middle of a word. */
private const val CUT_CONTEXT_LENGTH = 23

private val EdgePadding = 16.dp
private val MinHeightForFixedHeader = 240.dp

/**
 * Draws no background, so the host decides whether it lies on a floating card or on a sheet. The list of matches scrolls
 * on its own, so the host must limit the height and must not make this scrollable. [footer] always stays visible.
 */
@Composable
fun CorrectionCardContent(
    state: CorrectionCardState,
    actions: CorrectionCardActions,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null,
) {
    // Forgotten together with the card, unlike saveable state.
    var copiedText by remember { mutableStateOf<String?>(null) }
    val copy = { text: String ->
        actions.onCopy(text)
        copiedText = text
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // In landscape a header that stays in place would leave no room for the matches.
        val headerScrolls = maxHeight < MinHeightForFixedHeader
        Column {
            if (!headerScrolls) {
                CardHeader(state, actions, modifier = Modifier.padding(start = EdgePadding, end = 4.dp))
            }
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(start = EdgePadding, end = EdgePadding, bottom = EdgePadding),
            ) {
                if (headerScrolls) {
                    item { CardHeader(state, actions) { LanguageChips(state, actions) } }
                } else {
                    item { LanguageChips(state, actions, Modifier.padding(bottom = 4.dp)) }
                }
                if (state.recoveryText != null) {
                    item { RecoveryNotice(copied = copiedText == state.recoveryText) { copy(state.recoveryText) } }
                }
                if (state.copyOnly && state.matches.isNotEmpty()) {
                    item { Hint(stringResource(R.string.overlay_copy_only_hint), Modifier.padding(bottom = 8.dp)) }
                }
                itemsIndexed(state.matches, key = { _, match -> match.id }) { index, match ->
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    MatchItem(match, state.copyOnly, copiedText, actions, copy)
                }
                if (state.forceReadOnly != null) {
                    item { ForceReadOnlySwitch(state.forceReadOnly, actions::onForceReadOnlyChange) }
                }
            }
            footer?.invoke()
        }
    }
}

/** [middle] takes the room that the title and the buttons leave. */
@Composable
private fun CardHeader(
    state: CorrectionCardState,
    actions: CorrectionCardActions,
    modifier: Modifier = Modifier,
    middle: @Composable () -> Unit = {},
) {
    val count = state.matches.size
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text =
                when {
                    count > 0 -> pluralStringResource(R.plurals.overlay_card_title, count, count)
                    state.recoveryText != null -> stringResource(R.string.overlay_card_title_recovery)
                    else -> stringResource(R.string.overlay_card_title_none)
                },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Box(Modifier.weight(1f)) { middle() }
        if (state.undoAvailable) {
            TextButton(onClick = actions::onUndo) {
                ButtonIcon(painterResource(R.drawable.ic_overlay_undo))
                Text(stringResource(R.string.overlay_action_undo))
            }
        }
        IconButton(onClick = actions::onClose) {
            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.overlay_action_close))
        }
    }
}

@Composable
private fun RecoveryNotice(
    copied: Boolean,
    onCopy: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp)) {
            Text(stringResource(R.string.overlay_recovery_message), style = MaterialTheme.typography.bodyMedium)
            TextButton(
                onClick = onCopy,
                colors =
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onTertiaryContainer),
                contentPadding = PaddingValues(end = 12.dp),
            ) {
                CopyIcon(copied)
                Text(stringResource(if (copied) R.string.overlay_copied else R.string.overlay_recovery_copy))
            }
        }
    }
}

/** Lists all choices, because a menu would need a second window. Empty while there is nothing to choose. */
@Composable
private fun LanguageChips(
    state: CorrectionCardState,
    actions: CorrectionCardActions,
    modifier: Modifier = Modifier,
) {
    if (state.languageOptions.size < 2) return
    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.languageOptions.forEach { tag ->
            val name = languageName(tag)
            val description =
                if (tag == LanguageResolver.AUTO) {
                    stringResource(R.string.overlay_language_auto_description)
                } else {
                    stringResource(R.string.overlay_language_description, name)
                }
            FilterChip(
                selected = tag.equals(state.activeLanguage, ignoreCase = true),
                onClick = { actions.onSelectLanguage(tag) },
                label = { Text(name) },
                modifier = Modifier.announceTapAs(description),
            )
        }
    }
}

@Composable
private fun languageName(tag: String): String {
    if (tag == LanguageResolver.AUTO) return stringResource(R.string.overlay_language_auto)
    val displayLocale = LocalConfiguration.current.locales[0]
    val language = Locale.forLanguageTag(tag)
    val name =
        if (language.country.isEmpty() || language.variant.isNotEmpty()) {
            language.getDisplayName(displayLocale)
        } else {
            stringResource(
                R.string.overlay_language_with_country,
                language.getDisplayLanguage(displayLocale),
                language.country,
            )
        }
    return name.replaceFirstChar { it.titlecase(displayLocale) }
}

@Composable
private fun MatchItem(
    match: MatchProposal,
    copyAll: Boolean,
    copiedText: String?,
    actions: CorrectionCardActions,
    onCopy: (String) -> Unit,
) {
    val copyOnly = copyAll || match.absStart == null
    val replacements = match.replacements.take(MAX_REPLACEMENTS)
    val copyable = replacements.filter { it.isNotEmpty() }
    Column(Modifier.fillMaxWidth()) {
        Snippet(match)
        Text(
            text = match.message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
        )
        if (copyOnly && copyable.size < replacements.size) {
            Hint(stringResource(R.string.overlay_match_delete_hint))
        }
        if (copyOnly && !copyAll && copyable.isNotEmpty()) {
            Hint(stringResource(R.string.overlay_match_copy_only_hint))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (copyOnly) copyable else replacements).forEachIndexed { index, replacement ->
                val label = replacementLabel(match, replacement)
                ReplacementButton(
                    label = label,
                    description =
                        when {
                            copyOnly -> stringResource(R.string.overlay_copy_description, label)
                            replacement.isEmpty() -> label
                            else -> stringResource(R.string.overlay_replacement_description, match.originalText, label)
                        },
                    prominent = index == 0,
                    copied = if (copyOnly) replacement == copiedText else null,
                    onClick = { if (copyOnly) onCopy(replacement) else actions.onApply(match.id, replacement) },
                )
            }
        }
        FlowRow(Modifier.fillMaxWidth()) {
            SecondaryAction(
                label = stringResource(R.string.overlay_ignore),
                description = stringResource(R.string.overlay_ignore_description, match.originalText),
                onClick = { actions.onIgnoreOnce(match.id) },
            )
            // The dictionary silences no other kind of match, so offering it for them would do nothing.
            if (match.isSpelling()) {
                SecondaryAction(
                    label = stringResource(R.string.overlay_add_to_dictionary),
                    description = stringResource(R.string.overlay_add_to_dictionary_description, match.originalText),
                    onClick = { actions.onAddToDictionary(match.id) },
                )
            }
            SecondaryAction(
                label = stringResource(R.string.overlay_disable_rule),
                description = stringResource(R.string.overlay_disable_rule_description, match.originalText),
                onClick = { actions.onDisableRule(match.id) },
            )
        }
    }
}

@Composable
private fun Snippet(match: MatchProposal) {
    val colors = MaterialTheme.colorScheme
    // Weight and underline carry the meaning for people who cannot tell the colours apart.
    val highlight =
        SpanStyle(
            color = colors.onErrorContainer,
            background = colors.errorContainer,
            fontWeight = FontWeight.Bold,
            textDecoration = TextDecoration.Underline,
        )
    val snippet =
        buildAnnotatedString {
            val left = match.leftContext.onOneLine()
            val right = match.rightContext.onOneLine()
            append(if (left.length < CUT_CONTEXT_LENGTH) left.trimStart() else "…" + left.substringAfter(' '))
            withStyle(highlight) { append(match.originalText.onOneLine()) }
            append(if (right.length < CUT_CONTEXT_LENGTH) right.trimEnd() else right.substringBeforeLast(' ') + "…")
        }
    val description = stringResource(R.string.overlay_snippet_description, match.originalText, snippet.text)
    Text(
        text = snippet,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.semantics { contentDescription = description },
    )
}

private fun String.onOneLine() = replace('\n', ' ')

@Composable
private fun replacementLabel(
    match: MatchProposal,
    replacement: String,
): String =
    when {
        replacement.isEmpty() -> stringResource(R.string.overlay_replacement_delete, match.originalText)
        replacement.isBlank() -> stringResource(R.string.overlay_replacement_space)
        else -> replacement
    }

/** Gives screen reader users the context that the visible label takes from its surroundings. */
private fun Modifier.announceTapAs(label: String) = semantics { onClick(label, action = null) }

/** [copied] is null for a button that replaces instead of copying. */
@Composable
private fun ReplacementButton(
    label: String,
    description: String,
    prominent: Boolean,
    copied: Boolean?,
    onClick: () -> Unit,
) {
    val copiedDescription = stringResource(R.string.overlay_copied)
    val modifier =
        Modifier
            .announceTapAs(description)
            .semantics { if (copied == true) stateDescription = copiedDescription }
    val padding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    val content: @Composable RowScope.() -> Unit = {
        if (copied != null) CopyIcon(copied)
        Text(label)
    }
    if (prominent) {
        FilledTonalButton(onClick, modifier, contentPadding = padding, content = content)
    } else {
        OutlinedButton(onClick, modifier, contentPadding = padding, content = content)
    }
}

@Composable
private fun SecondaryAction(
    label: String,
    description: String,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.announceTapAs(description),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        contentPadding = PaddingValues(end = 16.dp),
    ) {
        Text(label)
    }
}

/** The floating card covers the confirmation that the system shows, so the button confirms the copy itself. */
@Composable
private fun CopyIcon(copied: Boolean) {
    ButtonIcon(
        if (copied) rememberVectorPainter(Icons.Default.Check) else painterResource(R.drawable.ic_overlay_copy),
    )
}

@Composable
private fun ButtonIcon(painter: Painter) {
    Icon(painter, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
}

@Composable
private fun Hint(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun ForceReadOnlySwitch(
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    HorizontalDivider(Modifier.padding(top = 8.dp))
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
                .heightIn(min = 56.dp)
                .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.overlay_force_read_only), style = MaterialTheme.typography.bodyLarge)
            Hint(stringResource(R.string.overlay_force_read_only_description))
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
