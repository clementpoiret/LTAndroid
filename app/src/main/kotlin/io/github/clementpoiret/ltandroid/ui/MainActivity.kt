package io.github.clementpoiret.ltandroid.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.TileService
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.LTAndroidApplication
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.session.BackendProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val SAVED_ROUTE = "route"
private const val SAVED_SETUP_PAGE = "setup_page"
private const val LOADING_HINT_DELAY_MS = 5_000L

enum class Route { SETUP, BACKEND, APPS, CHECKING, DICTIONARY, DIAGNOSTICS }

private val Route.showsCredentials: Boolean
    get() = this == Route.SETUP || this == Route.BACKEND

/** Holds everything that has to survive a rotation. Only the place in the app is also saved for a later restart. */
class MainViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val container = (application as LTAndroidApplication).container

    val actions = UserActions(viewModelScope)
    val backend = BackendFormState(container, actions)
    val apps = AppListState()
    val checking = CheckingSettingsState(container.settings, actions)
    val dictionary =
        DictionaryState(container, application.contentResolver, actions, onOpenBackend = { open(Route.BACKEND) })

    /** Null until the stored configuration is loaded, so that a configured user never sees a flash of the setup. */
    var route by mutableStateOf<Route?>(null)
        private set
    var setupPage by mutableStateOf(savedState[SAVED_SETUP_PAGE] ?: SetupPage.BACKEND)
        private set

    /** [requested] is the page that something outside this activity asks for. It wins over the one open last. */
    fun start(requested: Route?) {
        viewModelScope.launch {
            container.awaitLoaded()
            val profile = container.backendConfig.activeProfile()
            val start = if (profile == BackendProfile.Unconfigured) Route.SETUP else requested ?: Route.BACKEND
            when {
                requested != null -> open(start)
                route == null -> open(savedState[SAVED_ROUTE] ?: start)
            }
        }
    }

    fun open(destination: Route) {
        route = destination
        savedState[SAVED_ROUTE] = destination
    }

    private fun openSetupPage(page: SetupPage) {
        setupPage = page
        savedState[SAVED_SETUP_PAGE] = page
    }

    fun runSetupAgain() {
        openSetupPage(SetupPage.BACKEND)
        open(Route.SETUP)
    }

    fun continueSetup() {
        when (setupPage) {
            SetupPage.BACKEND -> backend.save { openSetupPage(SetupPage.APPS) }
            SetupPage.APPS -> openSetupPage(SetupPage.SERVICE)
            SetupPage.SERVICE -> openSetupPage(SetupPage.BATTERY)
            SetupPage.BATTERY -> open(Route.DIAGNOSTICS)
        }
    }

    fun goBackInSetup() {
        when (setupPage) {
            SetupPage.BACKEND -> open(Route.DIAGNOSTICS)
            SetupPage.APPS -> openSetupPage(SetupPage.BACKEND)
            SetupPage.SERVICE -> openSetupPage(SetupPage.APPS)
            SetupPage.BATTERY -> openSetupPage(SetupPage.SERVICE)
        }
    }

    fun skipSetup() = open(Route.BACKEND)

    fun openBackup() {
        dictionary.section = DictionarySection.BACKUP
        open(Route.DICTIONARY)
    }
}

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The screen to show is not known yet, and its first frame may already hold credentials.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (viewModel.route == null) {
            viewModel.start(if (savedInstanceState == null) intent.requestedRoute() else null)
        }

        val container = (application as LTAndroidApplication).container
        setContent {
            LTAndroidTheme { MainScreen(viewModel, container) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.requestedRoute()?.let(viewModel::start)
    }

    private fun Intent.requestedRoute(): Route? =
        when (action) {
            TileService.ACTION_QS_TILE_PREFERENCES -> Route.DIAGNOSTICS
            ACTION_OPEN_BACKEND -> Route.BACKEND
            else -> null
        }

    companion object {
        private const val ACTION_OPEN_BACKEND = "io.github.clementpoiret.ltandroid.action.OPEN_BACKEND"

        /** Leads to the setup instead while nothing is configured. */
        fun backendIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_BACKEND)
    }
}

private enum class Destination(
    val route: Route,
    @StringRes val label: Int,
    val icon: ImageVector,
) {
    BACKEND(Route.BACKEND, R.string.nav_backend, AppIcons.Cloud),
    APPS(Route.APPS, R.string.nav_apps, AppIcons.Apps),
    CHECKING(Route.CHECKING, R.string.nav_checking, AppIcons.Spellcheck),
    DICTIONARY(Route.DICTIONARY, R.string.nav_dictionary, AppIcons.Book),
    DIAGNOSTICS(Route.DIAGNOSTICS, R.string.nav_diagnostics, Icons.Default.Info),
}

@Composable
private fun SecureWindow(secure: Boolean) {
    val window = checkNotNull(LocalActivity.current).window
    SideEffect {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        window.setFlags(if (secure) flag else 0, flag)
    }
}

/** Empty at first, because loading usually ends before anything could be read. */
@Composable
private fun LoadingScreen() {
    var takesLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(LOADING_HINT_DELAY_MS)
        takesLong = true
    }
    Surface(Modifier.fillMaxSize()) {
        if (takesLong) {
            Box(Modifier.safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.ui_storage_unreadable),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun MainScreen(
    viewModel: MainViewModel,
    container: AppContainer,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    ShowMessages(viewModel.actions, snackbarHostState)

    // Stays while the setup is shown, so that leaving it returns to the same scroll positions.
    val stateHolder = rememberSaveableStateHolder()
    when (val route = viewModel.route) {
        null -> {
            SecureWindow(true)
            LoadingScreen()
        }
        Route.SETUP -> {
            SecureWindow(true)
            OnboardingScreen(viewModel, container, snackbarHostState)
        }
        else ->
            SettingsScaffold(route, viewModel::open, snackbarHostState) { shown ->
                stateHolder.SaveableStateProvider(shown) { SettingsScreen(shown, viewModel, container) }
            }
    }
}

/** A newer message replaces the one on screen instead of waiting for its turn. */
@Composable
private fun ShowMessages(
    actions: UserActions,
    snackbarHostState: SnackbarHostState,
) {
    val resources = LocalResources.current
    LaunchedEffect(actions) {
        actions.messages.collectLatest { message ->
            val result =
                snackbarHostState.showSnackbar(
                    message = resources.getString(message.text, *message.formatArgs.toTypedArray()),
                    actionLabel = message.actionLabel?.let(resources::getString),
                    // A message with an action would otherwise stay, and it covers the end of every list.
                    withDismissAction = message.actionLabel != null,
                    duration = if (message.actionLabel == null) SnackbarDuration.Short else SnackbarDuration.Long,
                )
            if (result == SnackbarResult.ActionPerformed) message.onAction()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsScaffold(
    route: Route,
    onOpen: (Route) -> Unit,
    snackbarHostState: SnackbarHostState,
    content: @Composable (Route) -> Unit,
) {
    val pages = updateTransition(route)
    // The page that is left stays on screen until the transition has ended.
    SecureWindow(pages.currentState.showsCredentials || pages.targetState.showsCredentials)

    val first = Destination.entries.first().route
    BackHandler(enabled = route != first) { onOpen(first) }

    val title = Destination.entries.first { it.route == route }.label
    Scaffold(
        topBar = {
            if (!isKeyboardCrampingScreen) {
                TopAppBar(
                    title = { ScreenTitle(title) },
                    windowInsets = barInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                )
            }
        },
        // The keyboard covers the bar. Leaving it out lets messages sit right above the keyboard.
        bottomBar = { if (!WindowInsets.isImeVisible) DestinationBar(route, onOpen) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        pages.AnimatedContent(Modifier.padding(padding)) { shown -> content(shown) }
    }
}

/** The old title is gone before the new one appears, because two words on top of each other are unreadable. */
@Composable
private fun ScreenTitle(
    @StringRes title: Int,
) {
    AnimatedContent(
        title,
        transitionSpec = {
            fadeIn(tween(220, delayMillis = 90)) togetherWith fadeOut(tween(90)) using SizeTransform(clip = false)
        },
    ) { shown -> Text(stringResource(shown)) }
}

@Composable
private fun DestinationBar(
    route: Route,
    onOpen: (Route) -> Unit,
) {
    NavigationBar(windowInsets = barInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)) {
        Destination.entries.forEach { destination ->
            NavigationBarItem(
                selected = destination.route == route,
                onClick = { onOpen(destination.route) },
                icon = { Icon(destination.icon, contentDescription = null) },
                label = { DestinationLabel(stringResource(destination.label)) },
            )
        }
    }
}

/** Shrinks instead of being cut off, as a fifth of a narrow screen cannot hold every label in large type. */
@Composable
private fun DestinationLabel(text: String) {
    val style = LocalTextStyle.current
    BasicText(
        text = text,
        modifier = Modifier.padding(horizontal = 2.dp),
        style = style.copy(color = LocalContentColor.current, letterSpacing = 0.sp),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = style.fontSize),
    )
}

@Composable
private fun SettingsScreen(
    route: Route,
    viewModel: MainViewModel,
    container: AppContainer,
) {
    when (route) {
        Route.SETUP -> error("The setup is shown outside the settings")
        Route.BACKEND -> BackendSettingsScreen(viewModel.backend, viewModel.actions)
        Route.APPS -> AppAllowlistScreen(viewModel.apps, container, viewModel.actions)
        Route.CHECKING -> CheckingSettingsScreen(viewModel.checking)
        Route.DICTIONARY -> DictionaryScreen(viewModel.dictionary)
        Route.DIAGNOSTICS ->
            DiagnosticsScreen(
                container = container,
                actions = viewModel.actions,
                onOpenBackend = { viewModel.open(Route.BACKEND) },
                onOpenApps = { viewModel.open(Route.APPS) },
                onRunSetup = viewModel::runSetupAgain,
            )
    }
}
