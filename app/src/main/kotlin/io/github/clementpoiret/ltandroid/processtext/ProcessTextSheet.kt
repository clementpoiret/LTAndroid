package io.github.clementpoiret.ltandroid.processtext

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.substring
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.overlay.CorrectionCardActions
import io.github.clementpoiret.ltandroid.overlay.CorrectionCardContent
import io.github.clementpoiret.ltandroid.overlay.CorrectionCardState
import io.github.clementpoiret.ltandroid.session.CheckPipeline
import io.github.clementpoiret.ltandroid.session.GatewayError
import io.github.clementpoiret.ltandroid.session.MatchProposal
import io.github.clementpoiret.ltandroid.ui.barInsets
import java.text.BreakIterator
import java.text.NumberFormat

/** Below this height the draft and the suggestions do not both fit unless they are side by side. */
private val CompactHeight = 480.dp

private val EdgePadding = 16.dp

private const val MAX_PIECE_LENGTH = 1_000

@Composable
fun ProcessTextSheet(
    viewModel: ProcessTextViewModel,
    cardActions: CorrectionCardActions,
    readOnly: Boolean,
    onAccept: () -> Unit,
    onOpenApp: () -> Unit,
    onClose: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isCompact = maxHeight < CompactHeight
        val sideBySide = isCompact && maxWidth > maxHeight
        val draftMaxHeight = if (sideBySide) maxHeight else maxHeight / 4
        val dismissLabel = stringResource(R.string.process_text_dismiss)
        Box(
            Modifier
                .fillMaxSize()
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClose)
                .semantics { contentDescription = dismissLabel },
        )
        Surface(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(barInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    // Keeps some of the other app in view, both to recognise it and to tap on it.
                    .padding(top = if (isCompact) 0.dp else 56.dp)
                    .widthIn(max = 640.dp)
                    .fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            // The box outlives a change of the status, which the animation of its size needs.
            val content = @Composable { modifier: Modifier ->
                Box(modifier.growingUpwards()) {
                    SheetContent(viewModel, cardActions, readOnly, onAccept, onOpenApp, onClose)
                }
            }
            val sheetModifier =
                Modifier
                    // Not the keyboard: it belongs to the app behind and closes while the sheet opens.
                    .windowInsetsPadding(barInsets.only(WindowInsetsSides.Bottom))
                    .padding(top = 24.dp, bottom = 8.dp)
            if (sideBySide) {
                Row(sheetModifier) {
                    TitleAndDraft(viewModel, draftMaxHeight, Modifier.weight(1f))
                    content(Modifier.weight(1f))
                }
            } else {
                Column(sheetModifier) {
                    TitleAndDraft(viewModel, draftMaxHeight, Modifier.padding(bottom = 8.dp))
                    content(Modifier.weight(1f, fill = false))
                }
            }
        }
    }
}

/** Keeps the buttons where they are while the result takes the place of the progress indicator. */
private fun Modifier.growingUpwards(): Modifier = animateContentSize(alignment = Alignment.BottomStart)

@Composable
private fun TitleAndDraft(
    viewModel: ProcessTextViewModel,
    draftMaxHeight: Dp,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = EdgePadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.process_text_label),
            modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        // Laying out a text far beyond the limit would block the screen, and nothing can be corrected in it.
        if (!viewModel.exceedsLimit) {
            Draft(
                text = viewModel.draftText,
                matches = (viewModel.status as? CheckStatus.Finished)?.matches.orEmpty(),
                modifier = Modifier.heightIn(max = draftMaxHeight),
            )
        }
    }
}

@Composable
private fun SheetContent(
    viewModel: ProcessTextViewModel,
    cardActions: CorrectionCardActions,
    readOnly: Boolean,
    onAccept: () -> Unit,
    onOpenApp: () -> Unit,
    onClose: () -> Unit,
) {
    val isChanged = viewModel.isChanged
    val closeButton = @Composable { TextButton(onClose) { Text(stringResource(R.string.overlay_action_close)) } }
    val acceptButton = @Composable {
        Button(onAccept, enabled = isChanged) {
            Text(stringResource(if (readOnly) R.string.process_text_copy else R.string.process_text_replace))
        }
    }
    when (val status = viewModel.status) {
        CheckStatus.Running ->
            Notice(
                message = { CheckingMessage() },
                buttons = {
                    closeButton()
                    if (isChanged) acceptButton()
                },
            )
        is CheckStatus.SetupRequired ->
            Notice(
                message = { SetupMessage(status.credentialsUnreadable) },
                buttons = {
                    closeButton()
                    Button(onOpenApp) { Text(stringResource(R.string.process_text_set_up)) }
                },
            )
        is CheckStatus.Failed ->
            Notice(
                message = { FailureMessage(status.error, viewModel.exceedsLimit) },
                buttons = {
                    closeButton()
                    if (status.error.isFixedInSettings()) {
                        TextButton(onOpenApp) { Text(stringResource(R.string.process_text_open_settings)) }
                    }
                    if (!viewModel.exceedsLimit) {
                        FilledTonalButton(viewModel::retry) { Text(stringResource(R.string.process_text_retry)) }
                    }
                    if (isChanged) acceptButton()
                },
            )
        is CheckStatus.Finished ->
            Suggestions(viewModel, status.matches, cardActions) {
                if (status.matches.isEmpty() && !isChanged) {
                    Button(onClose) { Text(stringResource(R.string.ui_done)) }
                } else {
                    acceptButton()
                }
            }
    }
}

@Composable
private fun Suggestions(
    viewModel: ProcessTextViewModel,
    matches: List<MatchProposal>,
    actions: CorrectionCardActions,
    button: @Composable () -> Unit,
) {
    val summary =
        if (matches.isEmpty()) {
            stringResource(R.string.overlay_card_title_none)
        } else {
            pluralStringResource(R.plurals.overlay_pill_issues, matches.size, matches.size)
        }
    CorrectionCardContent(
        state =
            CorrectionCardState(
                matches = matches,
                activeLanguage = viewModel.activeLanguage,
                languageOptions = viewModel.languageOptions,
                copyOnly = false,
                undoAvailable = viewModel.undoAvailable,
            ),
        actions = actions,
        // Announces the outcome of a check and of every correction to people who cannot see it.
        modifier = Modifier.semantics { paneTitle = summary },
        footer = {
            if (viewModel.saveFailed) SaveFailedMessage()
            Buttons { button() }
        },
    )
}

/** Only [message] scrolls, so that [buttons] stay within reach whatever the text size. */
@Composable
private fun Notice(
    message: @Composable () -> Unit,
    buttons: @Composable () -> Unit,
) {
    Column {
        Box(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = EdgePadding + 8.dp, vertical = 8.dp),
        ) {
            message()
        }
        Buttons(buttons)
    }
}

/** Shows [text] in pieces, because the marks of a long one would block the screen for seconds if all were drawn. */
@Composable
private fun Draft(
    text: String,
    matches: List<MatchProposal>,
    modifier: Modifier,
) {
    val matchStyle =
        SpanStyle(color = MaterialTheme.colorScheme.error, textDecoration = TextDecoration.Underline)
    val pieces = remember(text) { cutIntoPieces(text) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        LazyColumn(contentPadding = PaddingValues(16.dp)) {
            items(pieces) { piece ->
                val marked =
                    remember(text, piece, matches, matchStyle) { markMatches(text, piece, matches, matchStyle) }
                Text(marked, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Every piece starts on a new line, so a paragraph is cut only when it is longer than a piece. */
private fun cutIntoPieces(text: String): List<TextRange> =
    buildList {
        val lineBreaks = BreakIterator.getLineInstance()
        var start = 0
        while (text.length - start > MAX_PIECE_LENGTH) {
            val limit = start + MAX_PIECE_LENGTH
            val newline = text.lastIndexOf('\n', limit)
            if (newline >= start) {
                add(TextRange(start, newline))
                start = newline + 1
            } else {
                // Searching the whole text at once would take longer than drawing it.
                lineBreaks.setText(text.substring(start, limit))
                val length = lineBreaks.preceding(MAX_PIECE_LENGTH).takeIf { it > 0 } ?: MAX_PIECE_LENGTH
                add(TextRange(start, start + length))
                start += length
            }
        }
        if (start < text.length) add(TextRange(start, text.length))
    }

private fun markMatches(
    text: String,
    piece: TextRange,
    matches: List<MatchProposal>,
    style: SpanStyle,
): AnnotatedString =
    buildAnnotatedString {
        append(text.substring(piece))
        matches.forEach { match ->
            val start = maxOf(match.windowStart, piece.start)
            val end = minOf(match.windowEnd, piece.end)
            if (start < end) addStyle(style, start - piece.start, end - piece.start)
        }
    }

@Composable
private fun CheckingMessage() {
    Row(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        Text(stringResource(R.string.process_text_checking), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SetupMessage(credentialsUnreadable: Boolean) =
    if (credentialsUnreadable) {
        Message(R.string.process_text_reentry_title, stringResource(R.string.process_text_reentry_detail))
    } else {
        Message(R.string.process_text_setup_title, stringResource(R.string.process_text_setup_detail))
    }

@Composable
private fun Message(
    title: Int,
    detail: String,
) {
    Column(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(
            text = detail,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun SaveFailedMessage() {
    Text(
        text = stringResource(R.string.process_text_save_failed),
        modifier = Modifier.padding(horizontal = EdgePadding).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun FailureMessage(
    error: GatewayError,
    exceedsLimit: Boolean,
) = when (error) {
    GatewayError.DnsFailure, GatewayError.ConnectTimeout, GatewayError.CircuitOpen ->
        Message(R.string.process_text_offline_title, stringResource(R.string.process_text_offline_detail))
    GatewayError.TlsError ->
        Message(R.string.process_text_insecure_title, stringResource(R.string.process_text_insecure_detail))
    GatewayError.AuthFailed ->
        Message(R.string.process_text_credentials_title, stringResource(R.string.process_text_credentials_detail))
    GatewayError.RedirectBlocked, GatewayError.MalformedBody ->
        Message(R.string.process_text_unexpected_title, stringResource(R.string.process_text_unexpected_detail))
    is GatewayError.ServerError ->
        Message(
            R.string.process_text_server_error_title,
            stringResource(R.string.process_text_server_error_detail, error.code),
        )
    is GatewayError.RateLimited ->
        Message(R.string.process_text_throttled_title, waitDetail(error.retryAfterSeconds))
    GatewayError.PayloadTooLarge ->
        Message(
            R.string.process_text_too_long_title,
            if (exceedsLimit) {
                val limit = NumberFormat.getIntegerInstance().format(CheckPipeline.MAX_CODE_UNITS)
                stringResource(R.string.process_text_too_long_detail, limit)
            } else {
                stringResource(R.string.process_text_refused_long_detail)
            },
        )
}

@Composable
private fun waitDetail(seconds: Long?): String =
    if (seconds == null) {
        stringResource(R.string.process_text_throttled_detail)
    } else {
        pluralStringResource(R.plurals.process_text_throttled_seconds, seconds.toInt(), seconds.toInt())
    }

private fun GatewayError.isFixedInSettings() =
    this == GatewayError.AuthFailed ||
        this == GatewayError.TlsError ||
        this == GatewayError.RedirectBlocked ||
        this == GatewayError.MalformedBody

/** Wraps instead of squeezing the labels when large text leaves no room for them side by side. */
@Composable
private fun Buttons(buttons: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = EdgePadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        buttons()
    }
}
