package io.github.clementpoiret.ltandroid.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.database.SQLException
import android.net.Uri
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException

class UserMessage(
    @StringRes val text: Int,
    val formatArgs: List<Any> = emptyList(),
    @StringRes val actionLabel: Int? = null,
    val onAction: () -> Unit = {},
)

/** Runs work that outlives the screen that started it, and carries short messages about it to whatever screen shows. */
class UserActions(
    private val scope: CoroutineScope,
) {
    private val pending = Channel<UserMessage>(Channel.BUFFERED)
    val messages: Flow<UserMessage> = pending.receiveAsFlow()

    fun show(message: UserMessage) {
        pending.trySend(message)
    }

    fun show(
        @StringRes text: Int,
    ) = show(UserMessage(text))

    fun launch(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    /** Tells the user when [block] fails to store something. */
    fun save(block: suspend () -> Unit) =
        launch {
            try {
                block()
            } catch (_: IOException) {
                show(R.string.ui_error_saving)
            } catch (_: SQLException) {
                show(R.string.ui_error_saving)
            }
        }

    fun openAccessibilitySettings(context: Context) = open(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun openAppInfo(context: Context) {
        val app = Uri.fromParts("package", context.packageName, null)
        open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
    }

    fun openBatterySettings(context: Context) =
        open(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    private fun open(
        context: Context,
        intent: Intent,
    ) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            show(R.string.ui_error_no_settings_page)
        }
    }
}

/** System bars and camera cut-outs, which sit beside the content in landscape. */
val barInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

private val LOW_WINDOW_HEIGHT = 480.dp

/** A keyboard on a phone held sideways leaves room for little more than the field itself. */
val isKeyboardCrampingScreen: Boolean
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    get() {
        val lowHeight = with(LocalDensity.current) { LOW_WINDOW_HEIGHT.roundToPx() }
        return WindowInsets.isImeVisible && LocalWindowInfo.current.containerSize.height < lowHeight
    }

/** Keeps lines readable on wide windows. */
private val MAX_CONTENT_WIDTH = 640.dp

@Composable
fun CenteredContent(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxSize()) { content() }
    }
}

@Composable
fun ScrollingContent(content: @Composable ColumnScope.() -> Unit) {
    CenteredContent {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
fun SectionTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

val SettingsGroupShape = RoundedCornerShape(20.dp)

/**
 * Settings that belong together, with a gap between the rows. Rows must stay direct children of the group: with a
 * container around each, screen readers could not tell the position of a choice in a `Modifier.selectableGroup()`.
 */
@Composable
fun SettingsGroup(
    title: String,
    rows: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        Column(
            modifier
                .fillMaxWidth()
                .clip(SettingsGroupShape)
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            rows.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.background)
                row()
            }
        }
    }
}

@Composable
fun BodyText(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

enum class NoticeKind { INFO, SUCCESS, WARNING, ERROR }

/** A coloured card for a state the user should notice, with an optional button below the text. */
@Composable
fun Notice(
    kind: NoticeKind,
    title: String,
    text: String,
    action: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val (container, content) =
        when (kind) {
            NoticeKind.INFO -> colors.surfaceContainerHigh to colors.onSurface
            NoticeKind.SUCCESS -> colors.primaryContainer to colors.onPrimaryContainer
            NoticeKind.WARNING -> colors.tertiaryContainer to colors.onTertiaryContainer
            NoticeKind.ERROR -> colors.errorContainer to colors.onErrorContainer
        }
    val icon =
        when (kind) {
            NoticeKind.INFO -> Icons.Default.Info
            NoticeKind.SUCCESS -> Icons.Default.CheckCircle
            NoticeKind.WARNING, NoticeKind.ERROR -> Icons.Default.Warning
        }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(icon, contentDescription = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(text, style = MaterialTheme.typography.bodyMedium)
                action?.invoke()
            }
        }
    }
}

@Composable
fun AccessibilitySettingsButton(actions: UserActions) {
    val context = LocalContext.current
    OutlinedButton(onClick = { actions.openAccessibilitySettings(context) }) {
        Text(stringResource(R.string.ui_open_accessibility_settings))
    }
}

/** A row showing [value], which opens something to change it. */
@Composable
fun ValueRow(
    title: String,
    value: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        BodyText(value)
    }
}

const val DISABLED_ALPHA = 0.38f

@Composable
fun SwitchRow(
    title: String,
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            BodyText(text)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** One choice of a group that carries `Modifier.selectableGroup()`. */
@Composable
fun RadioRow(
    title: String,
    selected: Boolean,
    text: String? = null,
    onSelect: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (text != null) BodyText(text)
        }
    }
}

@Composable
fun SearchField(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.ui_clear_text))
                }
            }
        },
        singleLine = true,
        // Correcting a name or a language code while it is typed would search for something else.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
    )
}

/** Symbols missing from the small icon set that ships with Compose, taken from Google's Material Icons. */
object AppIcons {
    val Cloud =
        icon(
            "Cloud",
            "M19.35,10.04C18.67,6.59 15.64,4 12,4 9.11,4 6.6,5.64 5.35,8.04 2.34,8.36 0,10.91 0,14c0,3.31 2.69,6 " +
                "6,6h13c2.76,0 5,-2.24 5,-5 0,-2.64 -2.05,-4.78 -4.65,-4.96z",
        )
    val Apps =
        icon(
            "Apps",
            "M4,8h4V4H4v4zM10,20h4v-4h-4v4zM4,20h4v-4H4v4zM4,14h4v-4H4v4zM10,14h4v-4h-4v4zM16,4v4h4V4h-4z" +
                "M10,8h4V4h-4v4zM16,14h4v-4h-4v4zM16,20h4v-4h-4v4z",
        )
    val Spellcheck =
        icon(
            "Spellcheck",
            "M12.45,16h2.09L9.43,3H7.57L2.46,16h2.09l1.12,-3h5.64l1.14,3zM6.43,11L8.5,5.48 10.57,11H6.43z" +
                "M21.59,11.59l-8.09,8.09L9.83,16l-1.41,1.41 5.09,5.09L23,13l-1.41,-1.41z",
        )
    val Book =
        icon(
            "Book",
            "M18,2H6c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2z" +
                "M6,4h5v8l-2.5,-1.5L6,12V4z",
        )
    val Visibility =
        icon(
            "Visibility",
            "M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5c-1.73,-4.39 -6,-7.5 -11,-7.5z" +
                "M12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5z" +
                "M12,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3 3,-1.34 3,-3 -1.34,-3 -3,-3z",
        )
    val VisibilityOff =
        icon(
            "VisibilityOff",
            "M12,7c2.76,0 5,2.24 5,5 0,0.65 -0.13,1.26 -0.36,1.83l2.92,2.92c1.51,-1.26 2.7,-2.89 3.43,-4.75 " +
                "-1.73,-4.39 -6,-7.5 -11,-7.5 -1.4,0 -2.74,0.25 -3.98,0.7l2.16,2.16C10.74,7.13 11.35,7 12,7z" +
                "M2,4.27l2.28,2.28 0.46,0.46C3.08,8.3 1.78,10.02 1,12c1.73,4.39 6,7.5 11,7.5 1.55,0 3.03,-0.3 " +
                "4.38,-0.84l0.42,0.42L19.73,22 21,20.73 3.27,3 2,4.27z" +
                "M7.53,9.8l1.55,1.55c-0.05,0.21 -0.08,0.43 -0.08,0.65 0,1.66 1.34,3 3,3 0.22,0 0.44,-0.03 " +
                "0.65,-0.08l1.55,1.55c-0.67,0.33 -1.41,0.53 -2.2,0.53 -2.76,0 -5,-2.24 -5,-5 0,-0.79 0.2,-1.53 " +
                "0.53,-2.2z" +
                "M11.84,9.02l3.15,3.15 0.02,-0.16c0,-1.66 -1.34,-3 -3,-3l-0.17,0.01z",
        )

    private fun icon(
        name: String,
        pathData: String,
    ): ImageVector =
        ImageVector
            .Builder(name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(addPathNodes(pathData), fill = SolidColor(Color.Black))
            .build()
}
