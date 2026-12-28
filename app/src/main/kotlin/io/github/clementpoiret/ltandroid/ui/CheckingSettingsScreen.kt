package io.github.clementpoiret.ltandroid.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.session.CheckMode
import io.github.clementpoiret.ltandroid.session.LanguageConfig
import io.github.clementpoiret.ltandroid.session.LanguageResolver
import io.github.clementpoiret.ltandroid.session.RuntimeSettings
import io.github.clementpoiret.ltandroid.session.SettingsPort
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.Collator
import java.util.Locale

/** The languages LanguageTool knows. Others can be entered by code, as servers may support more. */
val LANGUAGE_TAGS =
    listOf(
        "ar",
        "ast-ES",
        "be-BY",
        "br-FR",
        "ca-ES",
        "ca-ES-valencia",
        "da-DK",
        "de-AT",
        "de-CH",
        "de-DE",
        "el-GR",
        "en-AU",
        "en-CA",
        "en-GB",
        "en-NZ",
        "en-US",
        "en-ZA",
        "eo",
        "es",
        "es-AR",
        "fa",
        "fr",
        "fr-BE",
        "fr-CA",
        "fr-CH",
        "ga-IE",
        "gl-ES",
        "it",
        "ja-JP",
        "km-KH",
        "nl",
        "nl-BE",
        "pl-PL",
        "pt-AO",
        "pt-BR",
        "pt-MZ",
        "pt-PT",
        "ro-RO",
        "ru-RU",
        "sk-SK",
        "sl-SI",
        "sv",
        "ta-IN",
        "tl-PH",
        "uk-UA",
        "zh-CN",
    )

/** LanguageTool has to be told which variant to use for the languages of which it knows several. */
private val VARIANT_TAGS =
    LANGUAGE_TAGS
        .groupBy { it.substringBefore('-') }
        .values
        .filter { it.size > 1 }
        .flatten()
        .filter { '-' in it }

private val languageCode = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*")

private enum class CheckingDialog { DELIMITER_DELAY, COMPOSING_DELAY, MIN_LENGTH, LANGUAGE, VARIANTS, MOTHER_TONGUE }

class CheckingSettingsState(
    private val settings: SettingsPort,
    private val actions: UserActions,
) {
    val current = settings.observeRuntimeSettings()

    /** All checking settings are written together, so two quick changes must not both start from the same values. */
    private val writes = Mutex()

    fun update(change: (RuntimeSettings) -> RuntimeSettings) =
        actions.save {
            writes.withLock {
                val changed = change(current.value)
                settings.updateCheckingSettings(
                    changed.checkMode,
                    changed.languageConfig,
                    changed.delimiterDebounceMs,
                    changed.composingDebounceMs,
                    changed.minAutoCheckChars,
                )
            }
        }

    fun updateLanguages(change: (LanguageConfig) -> LanguageConfig) =
        update { it.copy(languageConfig = change(it.languageConfig)) }
}

@Composable
fun CheckingSettingsScreen(state: CheckingSettingsState) {
    val settings by state.current.collectAsState()
    var dialog by rememberSaveable { mutableStateOf<CheckingDialog?>(null) }
    val automatic = settings.checkMode == CheckMode.AUTO

    ScrollingContent {
        SettingsGroup(
            title = stringResource(R.string.checking_mode),
            modifier = Modifier.selectableGroup(),
            rows =
                listOf(
                    {
                        RadioRow(
                            title = stringResource(R.string.checking_mode_auto),
                            text = stringResource(R.string.checking_mode_auto_text),
                            selected = automatic,
                            onSelect = { state.update { it.copy(checkMode = CheckMode.AUTO) } },
                        )
                    },
                    {
                        RadioRow(
                            title = stringResource(R.string.checking_mode_manual),
                            text = stringResource(R.string.checking_mode_manual_text),
                            selected = !automatic,
                            onSelect = { state.update { it.copy(checkMode = CheckMode.MANUAL) } },
                        )
                    },
                ),
        )
        LanguageRows(settings.languageConfig, onOpen = { dialog = it })

        SettingsGroup(
            title = stringResource(R.string.checking_timing),
            rows =
                listOf(
                    {
                        ValueRow(
                            stringResource(R.string.checking_delimiter_delay),
                            stringResource(R.string.checking_milliseconds, settings.delimiterDebounceMs),
                            enabled = automatic,
                        ) { dialog = CheckingDialog.DELIMITER_DELAY }
                    },
                    {
                        ValueRow(
                            stringResource(R.string.checking_composing_delay),
                            stringResource(R.string.checking_milliseconds, settings.composingDebounceMs),
                            enabled = automatic,
                        ) { dialog = CheckingDialog.COMPOSING_DELAY }
                    },
                    {
                        ValueRow(
                            stringResource(R.string.checking_min_length),
                            if (settings.minAutoCheckChars == 0) {
                                stringResource(R.string.checking_min_length_any)
                            } else {
                                val length = settings.minAutoCheckChars
                                pluralStringResource(R.plurals.checking_characters, length, length)
                            },
                        ) { dialog = CheckingDialog.MIN_LENGTH }
                    },
                ),
        )
    }

    dialog?.let { CheckingDialogContent(it, settings, state, onDismiss = { dialog = null }) }
}

@Composable
private fun LanguageRows(
    config: LanguageConfig,
    onOpen: (CheckingDialog) -> Unit,
) {
    SettingsGroup(
        title = stringResource(R.string.checking_language_section),
        rows =
            listOf(
                {
                    ValueRow(stringResource(R.string.checking_language), languageLabel(config.language)) {
                        onOpen(CheckingDialog.LANGUAGE)
                    }
                },
                {
                    ValueRow(
                        stringResource(R.string.checking_variants),
                        config.preferredVariants
                            .map { languageLabel(it) }
                            .joinToString()
                            .ifEmpty { stringResource(R.string.checking_variants_none) },
                    ) { onOpen(CheckingDialog.VARIANTS) }
                },
                {
                    ValueRow(
                        stringResource(R.string.checking_mother_tongue),
                        config.motherTongue?.let { languageLabel(it) }
                            ?: stringResource(R.string.checking_mother_tongue_none),
                    ) { onOpen(CheckingDialog.MOTHER_TONGUE) }
                },
            ),
    )
}

@Composable
private fun CheckingDialogContent(
    dialog: CheckingDialog,
    settings: RuntimeSettings,
    state: CheckingSettingsState,
    onDismiss: () -> Unit,
) {
    val languages = settings.languageConfig
    when (dialog) {
        CheckingDialog.DELIMITER_DELAY ->
            NumberDialog(
                title = stringResource(R.string.checking_delimiter_delay),
                text = stringResource(R.string.checking_delimiter_delay_text),
                error = R.string.checking_delay_invalid,
                initial = settings.delimiterDebounceMs.toString(),
                parse = ::parseDelay,
                onConfirm = { value -> state.update { it.copy(delimiterDebounceMs = value) } },
                onDismiss = onDismiss,
            )
        CheckingDialog.COMPOSING_DELAY ->
            NumberDialog(
                title = stringResource(R.string.checking_composing_delay),
                text = stringResource(R.string.checking_composing_delay_text),
                error = R.string.checking_delay_invalid,
                initial = settings.composingDebounceMs.toString(),
                parse = ::parseDelay,
                onConfirm = { value -> state.update { it.copy(composingDebounceMs = value) } },
                onDismiss = onDismiss,
            )
        CheckingDialog.MIN_LENGTH ->
            NumberDialog(
                title = stringResource(R.string.checking_min_length),
                text = stringResource(R.string.checking_min_length_text),
                error = R.string.checking_min_length_invalid,
                initial = settings.minAutoCheckChars.toString(),
                parse = { text -> text.toIntOrNull()?.takeIf { it >= 0 } },
                onConfirm = { value -> state.update { it.copy(minAutoCheckChars = value) } },
                onDismiss = onDismiss,
            )
        CheckingDialog.LANGUAGE ->
            LanguageSheet(
                title = stringResource(R.string.checking_language),
                text = stringResource(R.string.checking_language_text),
                leading =
                    listOf(LanguageOption(LanguageResolver.AUTO, stringResource(R.string.checking_language_auto))),
                tags = LANGUAGE_TAGS,
                selected = listOf(languages.language),
                onChoose = { tag -> state.updateLanguages { it.copy(language = tag ?: LanguageResolver.AUTO) } },
                onDismiss = onDismiss,
            )
        CheckingDialog.VARIANTS ->
            LanguageSheet(
                title = stringResource(R.string.checking_variants),
                text = stringResource(R.string.checking_variants_text),
                tags = VARIANT_TAGS,
                selected = languages.preferredVariants,
                variantsOnly = true,
                onChoose = { tag ->
                    if (tag != null) {
                        state.updateLanguages { it.copy(preferredVariants = toggleVariant(it.preferredVariants, tag)) }
                    }
                },
                onDismiss = onDismiss,
            )
        CheckingDialog.MOTHER_TONGUE ->
            LanguageSheet(
                title = stringResource(R.string.checking_mother_tongue),
                text = stringResource(R.string.checking_mother_tongue_text),
                leading = listOf(LanguageOption(null, stringResource(R.string.checking_mother_tongue_none))),
                tags = LANGUAGE_TAGS,
                selected = listOf(languages.motherTongue),
                onChoose = { tag -> state.updateLanguages { it.copy(motherTongue = tag) } },
                onDismiss = onDismiss,
            )
    }
}

private fun parseDelay(text: String): Long? = text.toLongOrNull()?.takeIf { it > 0 }

/** LanguageTool uses a single variant for each language it detects. */
private fun toggleVariant(
    variants: List<String>,
    tag: String,
): List<String> =
    if (tag in variants) {
        variants - tag
    } else {
        variants.filterNot { it.substringBefore('-') == tag.substringBefore('-') } + tag
    }

@Composable
private fun <T : Any> NumberDialog(
    title: String,
    text: String,
    @StringRes error: Int,
    initial: String,
    parse: (String) -> T?,
    onConfirm: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    var digits by rememberSaveable { mutableStateOf(initial) }
    val value = parse(digits.trim())
    val save = {
        if (value != null) {
            onConfirm(value)
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(text)
                OutlinedTextField(
                    value = digits,
                    onValueChange = { digits = it },
                    label = { Text(title) },
                    supportingText = if (value == null) ({ Text(stringResource(error)) }) else null,
                    isError = value == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    // On a phone held sideways the keyboard covers the buttons below.
                    keyboardActions = KeyboardActions(onDone = { save() }),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = save, enabled = value != null) { Text(stringResource(R.string.ui_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) } },
    )
}

/** Named by Android in the phone's language. Codes it does not know are shown as they are. */
@Composable
fun languageLabel(tag: String): String =
    if (tag == LanguageResolver.AUTO) stringResource(R.string.checking_language_auto) else languageName(tag)

private fun languageName(tag: String): String =
    Locale
        .forLanguageTag(tag)
        .displayName
        .replaceFirstChar { it.titlecase(Locale.getDefault()) }
        .ifEmpty { tag }

class LanguageOption(
    val tag: String?,
    val label: String,
)

/**
 * Lists [leading] and [tags] with a search field that also accepts other language codes. With [variantsOnly] several
 * entries can be selected and codes need a region. Otherwise the sheet closes after a choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanguageSheet(
    title: String,
    tags: List<String>,
    selected: List<String?>,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit,
    text: String? = null,
    leading: List<LanguageOption> = emptyList(),
    variantsOnly: Boolean = false,
) {
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val close: () -> Unit = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } }
    val choose = { tag: String? ->
        onChoose(tag)
        if (!variantsOnly) close()
    }
    var search by remember { mutableStateOf("") }
    val query = search.trim()
    val options =
        remember(tags, selected) {
            val known = leading.map { it.tag }
            leading +
                (tags + selected.filterNotNull().filter { it !in known })
                    .distinct()
                    .map { LanguageOption(it, languageName(it)) }
                    .sortedWith(compareBy(Collator.getInstance(), LanguageOption::label))
        }
    val visible =
        options.filter { it.label.contains(query, ignoreCase = true) || it.tag.orEmpty().contains(query, true) }
    val newCode =
        query
            .takeIf { languageCode.matches(it) }
            ?.let { Locale.forLanguageTag(it).toLanguageTag() }
            ?.takeIf { code -> options.none { it.tag == code } && (!variantsOnly || '-' in code) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // The full list would otherwise reach the top edge, with its handle under the camera.
        modifier = Modifier.statusBarsPadding(),
        sheetState = sheetState,
    ) {
        LazyColumn(Modifier.imePadding()) {
            item {
                Column(
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SectionTitle(title, Modifier.weight(1f))
                        if (variantsOnly) {
                            TextButton(onClick = close) { Text(stringResource(R.string.ui_done)) }
                        }
                    }
                    if (text != null) BodyText(text)
                    SearchField(search, stringResource(R.string.language_search)) { search = it }
                }
            }
            if (newCode != null) {
                item {
                    LanguageRow(
                        LanguageOption(null, stringResource(R.string.language_use_code, newCode)),
                        selected = false,
                        multiple = variantsOnly,
                        onClick = {
                            search = ""
                            choose(newCode)
                        },
                    )
                }
            }
            items(visible, key = { it.tag.orEmpty() }) { option ->
                LanguageRow(option, option.tag in selected, variantsOnly) { choose(option.tag) }
            }
            if (visible.isEmpty() && newCode == null) {
                item { BodyText(stringResource(R.string.language_none_found, query), Modifier.padding(16.dp)) }
            }
        }
    }
}

@Composable
private fun LanguageRow(
    option: LanguageOption,
    selected: Boolean,
    multiple: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (multiple) {
                    Modifier.toggleable(selected, role = Role.Checkbox) { onClick() }
                } else {
                    Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)
                },
            ).heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (multiple) {
            Checkbox(checked = selected, onCheckedChange = null)
        } else {
            RadioButton(selected = selected, onClick = null)
        }
        Text(option.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (option.tag != null && option.tag != LanguageResolver.AUTO) BodyText(option.tag)
    }
}
