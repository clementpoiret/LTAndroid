package io.github.clementpoiret.ltandroid.ui

import android.content.ContentResolver
import android.database.SQLException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.DictionaryEntry
import io.github.clementpoiret.ltandroid.session.DisabledRuleEntry
import io.github.clementpoiret.ltandroid.session.WordNormalizer
import io.github.clementpoiret.ltandroid.storage.InvalidBackupException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.Collator
import java.time.LocalDate

private const val BACKUP_MIME_TYPE = "application/json"

/** Many file providers do not know the JSON type and report one of the others. */
private val importMimeTypes = arrayOf(BACKUP_MIME_TYPE, "text/plain", "application/octet-stream")

/** Far above any real backup, yet small enough to be held in memory when the wrong file was chosen. */
private const val MAX_BACKUP_BYTES = 16 * 1024 * 1024

enum class DictionarySection(
    @StringRes val label: Int,
) {
    WORDS(R.string.dictionary_words),
    RULES(R.string.dictionary_rules),
    BACKUP(R.string.dictionary_backup),
}

class DictionaryState(
    private val container: AppContainer,
    private val contentResolver: ContentResolver,
    private val actions: UserActions,
    private val onOpenBackend: () -> Unit,
) {
    val words = container.repositories.observeDictionary()
    val disabledRules = container.repositories.observeDisabledRules()

    var section by mutableStateOf(DictionarySection.WORDS)
    var query by mutableStateOf("")
    var exactCase by mutableStateOf(false)

    /** Chosen, but waiting for the user to confirm that it replaces the current data. */
    var pendingImport by mutableStateOf<Uri?>(null)

    fun addWord() {
        val word = query.trim()
        actions.save {
            container.repositories.addWord(word, exactCase, languageTag = null)
            // Only now, so that a word that could not be stored does not have to be typed again.
            query = ""
            exactCase = false
            actions.show(UserMessage(R.string.dictionary_added, listOf(word)))
        }
    }

    fun removeWord(entry: DictionaryEntry) =
        actions.save {
            container.repositories.removeWord(entry.id)
            actions.show(
                UserMessage(R.string.dictionary_removed, listOf(entry.word), R.string.overlay_action_undo) {
                    actions.save {
                        container.repositories.addWord(entry.word, entry.caseSensitive, entry.languageTag)
                    }
                },
            )
        }

    fun enableRule(rule: DisabledRuleEntry) =
        actions.save {
            container.repositories.enableRule(rule.ruleId, rule.scopePackage)
            actions.show(R.string.dictionary_rule_enabled)
        }

    fun exportTo(uri: Uri) =
        actions.launch {
            try {
                val json = container.backupCodec.exportToJson()
                withContext(Dispatchers.IO) {
                    val output = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
                    output.use { it.write(json.encodeToByteArray()) }
                }
                actions.show(R.string.backup_exported)
            } catch (_: IOException) {
                actions.show(R.string.backup_export_failed)
            } catch (_: SQLException) {
                actions.show(R.string.backup_export_failed)
            }
        }

    fun importFrom(uri: Uri) =
        actions.launch {
            try {
                container.backupCodec.importFromJson(readBackup(uri))
                val profile = container.backendConfig.activeProfile()
                actions.show(
                    when {
                        profile == BackendProfile.Unconfigured -> UserMessage(R.string.backup_imported)
                        !container.backendConfig.isBackendReady() ->
                            UserMessage(
                                R.string.backup_imported_needs_backend,
                                actionLabel = R.string.backup_imported_open_backend,
                                onAction = onOpenBackend,
                            )
                        profile is BackendProfile.SelfHosted &&
                            profile.baseUrl.startsWith(
                                "http://",
                                ignoreCase = true,
                            ) ->
                            UserMessage(
                                R.string.backup_imported_unencrypted,
                                actionLabel = R.string.backup_imported_show_backend,
                                onAction = onOpenBackend,
                            )
                        else -> UserMessage(R.string.backup_imported)
                    },
                )
            } catch (e: InvalidBackupException) {
                actions.show(
                    when (e.reason) {
                        InvalidBackupException.Reason.MALFORMED -> R.string.backup_import_malformed
                        InvalidBackupException.Reason.UNSUPPORTED_VERSION -> R.string.backup_import_unsupported
                    },
                )
            } catch (_: IOException) {
                actions.show(R.string.backup_import_unreadable)
            } catch (_: SQLException) {
                actions.show(R.string.backup_import_unreadable)
            }
        }

    private suspend fun readBackup(uri: Uri): String =
        withContext(Dispatchers.IO) {
            val input = contentResolver.openInputStream(uri) ?: throw IOException("No input stream")
            val bytes = input.use { it.readNBytes(MAX_BACKUP_BYTES + 1) }
            if (bytes.size > MAX_BACKUP_BYTES) throw InvalidBackupException(InvalidBackupException.Reason.MALFORMED)
            bytes.decodeToString()
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionaryScreen(state: DictionaryState) {
    // Registered whatever section is shown, because Android may recreate the app while its file picker is open.
    val exporter =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME_TYPE)) { uri ->
            if (uri != null) state.exportTo(uri)
        }
    val importer =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> state.pendingImport = uri }

    CenteredContent {
        Column(Modifier.fillMaxSize()) {
            if (!isKeyboardCrampingScreen) {
                PrimaryTabRow(selectedTabIndex = state.section.ordinal) {
                    DictionarySection.entries.forEach { section ->
                        Tab(
                            selected = section == state.section,
                            onClick = { state.section = section },
                            text = { Text(stringResource(section.label)) },
                            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            when (state.section) {
                DictionarySection.WORDS -> WordsSection(state)
                DictionarySection.RULES -> RulesSection(state)
                DictionarySection.BACKUP ->
                    BackupSection(
                        onExport = { exporter.launch("ltandroid-backup-${LocalDate.now()}.json") },
                        onImport = { importer.launch(importMimeTypes) },
                    )
            }
        }
    }

    state.pendingImport?.let { uri ->
        ConfirmImportDialog(
            onConfirm = {
                state.pendingImport = null
                state.importFrom(uri)
            },
            onDismiss = { state.pendingImport = null },
        )
    }
}

@Composable
private fun WordsSection(state: DictionaryState) {
    val words by state.words.collectAsState()
    val query = state.query.trim()
    val sorted = remember(words) { words.sortedWith(compareBy(Collator.getInstance(), DictionaryEntry::word)) }
    val visible = sorted.filter { it.word.contains(query, ignoreCase = true) }
    val key = WordNormalizer.normalize(query, state.exactCase)
    val known = words.any { it.normalizedKey == key && it.caseSensitive == state.exactCase && it.languageTag == null }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp)) {
        item {
            Column(
                Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchField(state.query, stringResource(R.string.dictionary_search)) { state.query = it }
                if (query.isNotEmpty()) AddWord(state, query, known)
            }
        }
        items(visible, key = { it.id }) {
            // While the list is searched, rows would slide about with every letter.
            WordRow(it, if (query.isEmpty()) Modifier.animateItem() else Modifier, onRemove = { state.removeWord(it) })
        }
        if (words.isEmpty() && query.isEmpty()) {
            item {
                EmptyState(
                    stringResource(R.string.dictionary_empty),
                    stringResource(R.string.dictionary_empty_text),
                    Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun AddWord(
    state: DictionaryState,
    word: String,
    known: Boolean,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(state.exactCase, role = Role.Checkbox) { state.exactCase = it }
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = state.exactCase, onCheckedChange = null)
        Text(stringResource(R.string.dictionary_exact_case), style = MaterialTheme.typography.bodyMedium)
    }
    if (known) {
        BodyText(stringResource(R.string.dictionary_known))
    } else {
        Button(onClick = state::addWord) {
            Icon(Icons.Default.Add, contentDescription = null)
            Text(stringResource(R.string.dictionary_add, word), Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun WordRow(
    entry: DictionaryEntry,
    modifier: Modifier,
    onRemove: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(entry.word, style = MaterialTheme.typography.bodyLarge)
            val details =
                listOfNotNull(
                    entry.languageTag?.let { languageLabel(it) },
                    if (entry.caseSensitive) stringResource(R.string.dictionary_exact_case_label) else null,
                )
            if (details.isNotEmpty()) BodyText(details.joinToString(" · "))
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Default.Delete, stringResource(R.string.dictionary_remove, entry.word))
        }
    }
}

@Composable
private fun RulesSection(state: DictionaryState) {
    val rules by state.disabledRules.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp)) {
        if (rules.isEmpty()) {
            item {
                EmptyState(
                    stringResource(R.string.dictionary_rules_empty),
                    stringResource(R.string.dictionary_rules_empty_text),
                    Modifier.animateItem(),
                )
            }
        }
        items(rules, key = { "${it.ruleId}|${it.scopePackage}" }) {
            RuleRow(it, Modifier.animateItem(), onEnable = { state.enableRule(it) })
        }
    }
}

@Composable
private fun RuleRow(
    rule: DisabledRuleEntry,
    modifier: Modifier,
    onEnable: () -> Unit,
) {
    val context = LocalContext.current
    val enableDescription = stringResource(R.string.dictionary_rule_enable_description, rule.ruleId)
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(rule.ruleId, style = MaterialTheme.typography.bodyLarge)
            val scope = rule.scopePackage
            BodyText(
                if (scope == null) {
                    stringResource(R.string.dictionary_rule_everywhere)
                } else {
                    stringResource(R.string.dictionary_rule_in_app, remember(scope) { appLabel(context, scope) })
                },
            )
        }
        TextButton(onClick = onEnable, Modifier.semantics { contentDescription = enableDescription }) {
            Text(stringResource(R.string.dictionary_rule_enable))
        }
    }
}

@Composable
private fun EmptyState(
    title: String,
    text: String,
    modifier: Modifier,
) {
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        BodyText(text)
    }
}

@Composable
private fun BackupSection(
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    ScrollingContent {
        BackupCard(R.string.backup_export_title, R.string.backup_export_text) {
            Button(onClick = onExport) { Text(stringResource(R.string.backup_export)) }
        }
        BackupCard(R.string.backup_import_title, R.string.backup_import_text) {
            OutlinedButton(onClick = onImport) { Text(stringResource(R.string.backup_import)) }
        }
    }
}

@Composable
private fun BackupCard(
    @StringRes title: Int,
    @StringRes text: Int,
    button: @Composable () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth(),
        shape = SettingsGroupShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle(stringResource(title))
            BodyText(stringResource(text))
            button()
        }
    }
}

@Composable
private fun ConfirmImportDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_confirm_title)) },
        text = {
            Text(stringResource(R.string.backup_confirm_text), Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.backup_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) } },
    )
}
