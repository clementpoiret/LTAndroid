package io.github.clementpoiret.ltandroid.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import io.github.clementpoiret.ltandroid.session.LanguageResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

private val ICON_SIZE = 40.dp

/** [info] is null for an allowed app that has no launcher icon, for example after restoring a backup. */
private class ListedApp(
    val packageName: String,
    val label: String,
    private val info: ApplicationInfo?,
) {
    /** Kept after the first use, because rows are created again whenever they scroll back into view. */
    var icon: ImageBitmap? = null
        private set

    fun loadIcon(
        packageManager: PackageManager,
        sizePx: Int,
    ): ImageBitmap? {
        icon = info?.loadIcon(packageManager)?.toBitmap(sizePx, sizePx)?.asImageBitmap()
        return icon
    }
}

/** Allowed apps come first. Their order is fixed once loaded, so that no row moves while the user aims for a switch. */
private fun loadApps(
    packageManager: PackageManager,
    allowedPackages: Set<String>,
): List<ListedApp> {
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val installed =
        packageManager
            .queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0))
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .map { ListedApp(it.packageName, it.loadLabel(packageManager).toString(), it) }
    val withoutLauncher = allowedPackages - installed.map { it.packageName }.toSet()
    val byLabel = compareBy(Collator.getInstance(), ListedApp::label)
    return (installed + withoutLauncher.map { ListedApp(it, label = it, info = null) })
        .sortedWith(compareByDescending<ListedApp> { it.packageName in allowedPackages }.then(byLabel))
}

/** The search text lives outside the composition, so that it survives a rotation without being saved. */
class AppListState {
    var query by mutableStateOf("")
}

@Composable
fun AppAllowlistScreen(
    state: AppListState,
    container: AppContainer,
    actions: UserActions,
    header: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val policies by container.repositories.observePolicies().collectAsState()
    val securityPackages by container.securityPackages.collectAsState()
    var apps by remember { mutableStateOf<List<ListedApp>?>(null) }
    var optionsPackage by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val allowed = policies.values.filter { it.enabled }.mapTo(mutableSetOf()) { it.packageName }
        apps =
            withContext(Dispatchers.IO) {
                container.refreshSecurityPackages()
                loadApps(context.packageManager, allowed)
            }
    }

    val listed = apps
    if (listed == null) {
        val loading = stringResource(R.string.ui_loading)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
        }
        return
    }

    val query = state.query.trim()
    val visible = listed.filter { it.label.contains(query, ignoreCase = true) }
    CenteredContent {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp)) {
            item {
                Column(
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    header?.invoke()
                    Notice(
                        kind = NoticeKind.INFO,
                        title = stringResource(R.string.apps_intro_title),
                        text = stringResource(R.string.apps_intro),
                    )
                    SearchField(state.query, stringResource(R.string.apps_search)) { state.query = it }
                    SectionTitle(allowedCount(policies, securityPackages.alwaysSkipped))
                }
            }
            items(visible, key = { it.packageName }) { app ->
                AppRow(
                    app = app,
                    policy = policies[app.packageName],
                    excludedBecause =
                        when (app.packageName) {
                            context.packageName -> R.string.apps_own
                            in securityPackages.alwaysSkipped -> R.string.apps_security
                            else -> null
                        },
                    onAllowedChange = {
                        actions.save { container.repositories.setEnabled(app.packageName, it) }
                    },
                    onOpenOptions = { optionsPackage = app.packageName },
                )
            }
            if (visible.isEmpty()) {
                item { BodyText(stringResource(R.string.apps_none_found, query), Modifier.padding(16.dp)) }
            }
        }
    }

    val optionsApp = listed.find { it.packageName == optionsPackage }
    val optionsPolicy = policies[optionsPackage]
    if (optionsApp != null && optionsPolicy != null) {
        AppOptionsSheet(optionsApp, optionsPolicy, container, actions, onDismiss = { optionsPackage = null })
    }
}

@Composable
private fun allowedCount(
    policies: Map<String, AppPolicyEntry>,
    securityPackages: Set<String>,
): String {
    val count = policies.values.count { it.enabled && it.packageName !in securityPackages }
    return if (count == 0) {
        stringResource(R.string.apps_none_allowed)
    } else {
        pluralStringResource(R.plurals.apps_allowed_count, count, count)
    }
}

@Composable
private fun AppRow(
    app: ListedApp,
    policy: AppPolicyEntry?,
    excludedBecause: Int?,
    onAllowedChange: (Boolean) -> Unit,
    onOpenOptions: () -> Unit,
) {
    val allowed = excludedBecause == null && policy?.enabled == true
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(
                value = allowed,
                enabled = excludedBecause == null,
                role = Role.Switch,
                onValueChange = onAllowedChange,
            ).heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app, Modifier.alpha(if (excludedBecause == null) 1f else DISABLED_ALPHA))
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            when {
                excludedBecause != null -> BodyText(stringResource(excludedBecause))
                app.label == app.packageName -> BodyText(stringResource(R.string.apps_not_installed))
                allowed -> policySummary(policy)?.let { BodyText(it) }
            }
        }
        if (allowed) {
            IconButton(onClick = onOpenOptions) {
                Icon(Icons.Default.Settings, stringResource(R.string.apps_options, app.label))
            }
        }
        Switch(checked = allowed, onCheckedChange = null, enabled = excludedBecause == null)
    }
}

/** Names the options that differ from their defaults, or returns null if none does. */
@Composable
private fun policySummary(policy: AppPolicyEntry): String? {
    val changed =
        listOfNotNull(
            if (policy.forceReadOnly) stringResource(R.string.apps_copy_only) else null,
            policy.defaultLanguage?.let { languageLabel(it) },
            if (policy.casualChatPreset) stringResource(R.string.apps_casual) else null,
        )
    return changed.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun AppIcon(
    app: ListedApp,
    modifier: Modifier,
) {
    val packageManager = LocalContext.current.packageManager
    val sizePx = with(LocalDensity.current) { ICON_SIZE.roundToPx() }
    val icon by produceState(app.icon, app) {
        if (value == null) value = withContext(Dispatchers.IO) { app.loadIcon(packageManager, sizePx) }
    }
    Box(modifier.size(ICON_SIZE)) {
        icon?.let { Image(it, contentDescription = null, Modifier.fillMaxSize()) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppOptionsSheet(
    app: ListedApp,
    policy: AppPolicyEntry,
    container: AppContainer,
    actions: UserActions,
    onDismiss: () -> Unit,
) {
    val repositories = container.repositories
    var choosingLanguage by remember { mutableStateOf(false) }
    if (choosingLanguage) {
        LanguageSheet(
            title = stringResource(R.string.apps_language_title, app.label),
            leading =
                listOf(
                    LanguageOption(null, stringResource(R.string.apps_language_default)),
                    LanguageOption(LanguageResolver.AUTO, stringResource(R.string.checking_language_auto)),
                ),
            tags = LANGUAGE_TAGS,
            selected = listOf(policy.defaultLanguage),
            onChoose = { actions.save { repositories.setDefaultLanguage(app.packageName, it) } },
            onDismiss = { choosingLanguage = false },
        )
        return
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding(),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionTitle(
                stringResource(R.string.apps_options, app.label),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SwitchRow(
                stringResource(R.string.apps_copy_only),
                stringResource(R.string.apps_copy_only_text),
                policy.forceReadOnly,
            ) { actions.save { repositories.setForceReadOnly(app.packageName, it) } }
            SwitchRow(
                stringResource(R.string.apps_casual),
                stringResource(R.string.apps_casual_text),
                policy.casualChatPreset,
            ) { actions.save { repositories.setCasualChatPreset(app.packageName, it) } }
            ValueRow(
                stringResource(R.string.apps_language),
                policy.defaultLanguage?.let { languageLabel(it) } ?: stringResource(R.string.apps_language_default),
            ) { choosingLanguage = true }
        }
    }
}

/** Resolves the name of an app for display, or returns the package name if it is not installed. */
fun appLabel(
    context: Context,
    packageName: String,
): String =
    try {
        val info = context.packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        info.loadLabel(context.packageManager).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }
