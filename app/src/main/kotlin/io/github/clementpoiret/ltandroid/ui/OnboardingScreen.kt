package io.github.clementpoiret.ltandroid.ui

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.LTAndroidAccessibilityService
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.session.BackendProfile

enum class SetupPage { BACKEND, APPS, SERVICE, BATTERY }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    viewModel: MainViewModel,
    container: AppContainer,
    snackbarHostState: SnackbarHostState,
) {
    val page = viewModel.setupPage
    val service by container.serviceState.collectAsState()
    val configured = viewModel.backend.saved.profile != BackendProfile.Unconfigured
    // Without a backend there is nothing behind the first page, so Back leaves the app as usual.
    val canGoBack = page != SetupPage.BACKEND || configured
    BackHandler(enabled = canGoBack, onBack = viewModel::goBackInSetup)

    Scaffold(
        topBar = { if (!isKeyboardCrampingScreen) SetupTopBar(page, canGoBack, viewModel) },
        bottomBar = {
            if (!WindowInsets.isImeVisible) {
                SetupBottomBar(
                    label = continueLabel(page, viewModel.backend.isUnchanged, service.bound),
                    enabled = !viewModel.backend.saving,
                    onClick = viewModel::continueSetup,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(Modifier.padding(padding)) {
            AnimatedContent(page, transitionSpec = { slideBetweenSteps() }) { shown ->
                when (shown) {
                    SetupPage.BACKEND -> BackendPage(viewModel, configured)
                    SetupPage.APPS ->
                        AppAllowlistScreen(viewModel.apps, container, viewModel.actions) {
                            PageTitle(stringResource(R.string.setup_apps_title))
                        }
                    SetupPage.SERVICE -> ServicePage(service.bound, viewModel.actions)
                    SetupPage.BATTERY -> BatteryPage(viewModel.actions)
                }
            }
        }
    }
}

private fun AnimatedContentTransitionScope<SetupPage>.slideBetweenSteps(): ContentTransform {
    val towards = if (targetState > initialState) SlideDirection.Start else SlideDirection.End
    val enter = slideIntoContainer(towards, tween(300)) { it / 10 } + fadeIn(tween(210, delayMillis = 90))
    val exit = slideOutOfContainer(towards, tween(300)) { it / 10 } + fadeOut(tween(90))
    return enter togetherWith exit
}

@StringRes
private fun continueLabel(
    page: SetupPage,
    backendUnchanged: Boolean,
    serviceBound: Boolean,
): Int =
    when {
        page == SetupPage.BACKEND && !backendUnchanged -> R.string.setup_save_and_continue
        page == SetupPage.SERVICE && !serviceBound -> R.string.setup_later
        page == SetupPage.BATTERY -> R.string.setup_finish
        else -> R.string.ui_continue
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupTopBar(
    page: SetupPage,
    canGoBack: Boolean,
    viewModel: MainViewModel,
) {
    val pageNumber = page.ordinal + 1
    val progress = stringResource(R.string.setup_progress, pageNumber, SetupPage.entries.size)
    val shownProgress by animateFloatAsState(pageNumber.toFloat() / SetupPage.entries.size)
    Column {
        TopAppBar(
            title = { Text(stringResource(R.string.setup_title)) },
            navigationIcon = {
                if (canGoBack) {
                    IconButton(onClick = viewModel::goBackInSetup) {
                        if (page == SetupPage.BACKEND) {
                            Icon(Icons.Default.Close, stringResource(R.string.setup_close))
                        } else {
                            Icon(Icons.AutoMirrored.Default.ArrowBack, stringResource(R.string.ui_back))
                        }
                    }
                }
            },
            actions = {
                TextButton(onClick = viewModel::skipSetup) { Text(stringResource(R.string.setup_skip)) }
            },
            windowInsets = barInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
        )
        LinearProgressIndicator(
            progress = { shownProgress },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(barInsets.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp)
                    .semantics { contentDescription = progress },
        )
    }
}

@Composable
private fun SetupBottomBar(
    @StringRes label: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(barInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Button(onClick = onClick, enabled = enabled) { Text(stringResource(label)) }
    }
}

@Composable
private fun PageTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun BackendPage(
    viewModel: MainViewModel,
    configured: Boolean,
) {
    // Saving leads on to the next page. Showing its result here as well would make this page jump while it leaves.
    val configuredBefore = remember { configured }
    ScrollingContent {
        PageTitle(stringResource(R.string.setup_backend_title))
        BodyText(stringResource(R.string.setup_backend_intro))
        if (configuredBefore) SavedBackendNotice(viewModel.backend.saved)
        BackendForm(viewModel.backend)
        if (!configuredBefore) {
            TextButton(onClick = viewModel::openBackup) { Text(stringResource(R.string.setup_import)) }
        }
    }
}

@Composable
private fun ServicePage(
    bound: Boolean,
    actions: UserActions,
) {
    val context = LocalContext.current
    var listedAsEnabled by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        listedAsEnabled = isServiceListedAsEnabled(context)
        onPauseOrDispose {}
    }
    val serviceName = stringResource(R.string.accessibility_service_label)

    ScrollingContent {
        PageTitle(stringResource(R.string.setup_service_title))
        BodyText(stringResource(R.string.setup_service_intro))
        when {
            bound ->
                Notice(
                    NoticeKind.SUCCESS,
                    stringResource(R.string.service_on),
                    stringResource(R.string.service_on_text),
                )
            listedAsEnabled ->
                Notice(
                    NoticeKind.WARNING,
                    stringResource(R.string.service_not_running),
                    stringResource(R.string.service_not_running_text),
                ) { AccessibilitySettingsButton(actions) }
            else ->
                Notice(
                    NoticeKind.INFO,
                    stringResource(R.string.service_off),
                    stringResource(R.string.service_off_text),
                )
        }
        if (!bound) {
            BodyText(stringResource(R.string.setup_service_restricted))
            Instruction(1, stringResource(R.string.setup_service_try, serviceName)) {
                AccessibilitySettingsButton(actions)
            }
            Instruction(
                2,
                stringResource(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        R.string.setup_service_unlock_14
                    } else {
                        R.string.setup_service_unlock_13
                    },
                ),
            ) {
                OutlinedButton(onClick = { actions.openAppInfo(context) }) {
                    Text(stringResource(R.string.ui_open_app_info))
                }
            }
            Instruction(3, stringResource(R.string.setup_service_turn_on, serviceName))
            BodyText(stringResource(R.string.setup_service_shortcut))
        }
    }
}

/** True even while Android keeps the service from running, which only turning it off and on again resolves. */
private fun isServiceListedAsEnabled(context: Context): Boolean {
    val service = ComponentName(context, LTAndroidAccessibilityService::class.java)
    return Settings.Secure
        .getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty()
        .split(':')
        .any { ComponentName.unflattenFromString(it) == service }
}

@Composable
private fun Instruction(
    number: Int,
    text: String,
    button: @Composable () -> Unit = {},
) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(
            Modifier
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                .sizeIn(minWidth = 32.dp, minHeight = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number.toString(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyLarge)
            button()
        }
    }
}

@Composable
private fun BatteryPage(actions: UserActions) {
    val context = LocalContext.current
    var exempt by remember { mutableStateOf(isExemptFromBatteryOptimisation(context)) }
    LifecycleResumeEffect(Unit) {
        exempt = isExemptFromBatteryOptimisation(context)
        onPauseOrDispose {}
    }

    ScrollingContent {
        PageTitle(stringResource(R.string.setup_battery_title))
        BodyText(stringResource(R.string.setup_battery_intro))
        if (exempt) {
            Notice(
                NoticeKind.SUCCESS,
                stringResource(R.string.setup_battery_exempt),
                stringResource(R.string.setup_battery_exempt_text),
            )
        } else {
            Notice(
                NoticeKind.INFO,
                stringResource(R.string.setup_battery_optimised),
                stringResource(R.string.setup_battery_optimised_text),
            )
            OutlinedButton(onClick = { actions.openBatterySettings(context) }) {
                Text(stringResource(R.string.setup_battery_open))
            }
        }
    }
}

private fun isExemptFromBatteryOptimisation(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
