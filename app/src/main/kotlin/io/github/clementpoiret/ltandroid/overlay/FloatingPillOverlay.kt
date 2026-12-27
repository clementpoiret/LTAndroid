package io.github.clementpoiret.ltandroid.overlay

import android.content.Context
import android.view.MotionEvent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.session.SessionUiState
import kotlin.math.abs
import kotlin.math.hypot

internal interface FloatingPillActions {
    fun onReview()

    fun onManualCheck()

    fun onUndo()

    fun onRetry()

    fun onSignIn()

    fun onDismiss()

    fun onMoveUp()

    fun onMoveDown()

    fun onMoveAcross()
}

/** What a tap does. The label tells screen reader users, who hear it after the description of the pill. */
private class PillTap(
    val label: String,
    val action: () -> Unit,
)

@Composable
internal fun FloatingPill(
    state: SessionUiState,
    actions: FloatingPillActions,
) {
    val colors = MaterialTheme.colorScheme
    when (state) {
        SessionUiState.Hidden -> Unit
        SessionUiState.Checking ->
            Pill(
                actions = actions,
                icon = null,
                label = null,
                description = stringResource(R.string.overlay_pill_checking),
                tap = null,
                container = colors.surfaceContainerHigh,
                // Announcing every pause in typing would drown out the text being typed.
                announce = false,
            )
        is SessionUiState.ManualPrompt -> {
            val check = stringResource(R.string.overlay_action_check)
            Pill(
                actions = actions,
                icon = painterResource(R.drawable.ic_overlay_spelling),
                label = check,
                description = stringResource(R.string.overlay_pill_manual_prompt),
                tap = PillTap(check, actions::onManualCheck),
                container = colors.surfaceContainerHigh,
            )
        }
        is SessionUiState.Ready ->
            Pill(
                actions = actions,
                icon = painterResource(R.drawable.ic_overlay_spelling),
                label = state.matches.size.toString(),
                description =
                    pluralStringResource(R.plurals.overlay_pill_issues, state.matches.size, state.matches.size),
                tap = PillTap(stringResource(R.string.overlay_action_review), actions::onReview),
                container = colors.primaryContainer,
            )
        is SessionUiState.ReadOnlyFallback -> {
            val count = state.matches.size
            Pill(
                actions = actions,
                icon = painterResource(R.drawable.ic_overlay_copy),
                label = if (count > 0) count.toString() else stringResource(R.string.overlay_action_copy),
                description =
                    if (count > 0) {
                        pluralStringResource(R.plurals.overlay_pill_issues_copy, count, count)
                    } else {
                        stringResource(R.string.overlay_pill_recovery)
                    },
                tap = PillTap(stringResource(R.string.overlay_action_review), actions::onReview),
                container = colors.secondaryContainer,
            )
        }
        is SessionUiState.AllClear -> {
            val undo = stringResource(R.string.overlay_action_undo)
            Pill(
                actions = actions,
                icon = rememberVectorPainter(Icons.Default.Check),
                label = if (state.undoAvailable) undo else stringResource(R.string.overlay_pill_no_issues),
                description =
                    stringResource(
                        if (state.undoAvailable) {
                            R.string.overlay_pill_corrected
                        } else {
                            R.string.overlay_pill_no_issues_description
                        },
                    ),
                tap = PillTap(undo, actions::onUndo).takeIf { state.undoAvailable },
                container = colors.surfaceContainerHigh,
            )
        }
        is SessionUiState.Throttled -> {
            val retry = stringResource(R.string.overlay_action_retry)
            val seconds = state.retryAfterSeconds?.toInt()
            Pill(
                actions = actions,
                icon = painterResource(R.drawable.ic_overlay_wait),
                label = retry,
                description =
                    if (seconds == null) {
                        stringResource(R.string.overlay_pill_throttled)
                    } else {
                        pluralStringResource(R.plurals.overlay_pill_throttled_seconds, seconds, seconds)
                    },
                tap = PillTap(retry, actions::onRetry),
                container = colors.surfaceContainerHigh,
            )
        }
        is SessionUiState.OfflineError -> {
            val retry = stringResource(R.string.overlay_action_retry)
            Pill(
                actions = actions,
                icon =
                    if (state.retryable) {
                        painterResource(R.drawable.ic_overlay_offline)
                    } else {
                        rememberVectorPainter(Icons.Default.Warning)
                    },
                label = retry,
                description =
                    stringResource(
                        if (state.retryable) R.string.overlay_pill_offline else R.string.overlay_pill_server_problem,
                    ),
                tap = PillTap(retry, actions::onRetry),
                container = colors.errorContainer,
            )
        }
        SessionUiState.AuthError -> {
            val signIn = stringResource(R.string.overlay_action_sign_in)
            Pill(
                actions = actions,
                icon = rememberVectorPainter(Icons.Default.Lock),
                label = signIn,
                description = stringResource(R.string.overlay_pill_auth_error),
                tap = PillTap(signIn, actions::onSignIn),
                container = colors.errorContainer,
            )
        }
    }
}

/** Shows a progress indicator in place of a missing [icon]. */
@Composable
private fun Pill(
    actions: FloatingPillActions,
    icon: Painter?,
    label: String?,
    description: String,
    tap: PillTap?,
    container: Color,
    announce: Boolean = true,
) {
    // Dragging and swiping are out of reach while a screen reader is on.
    val gestureAlternatives =
        listOf(
            stringResource(R.string.overlay_pill_action_dismiss) to actions::onDismiss,
            stringResource(R.string.overlay_pill_action_move_up) to actions::onMoveUp,
            stringResource(R.string.overlay_pill_action_move_down) to actions::onMoveDown,
            stringResource(R.string.overlay_pill_action_move_across) to actions::onMoveAcross,
        ).map { (name, action) ->
            CustomAccessibilityAction(name) {
                action()
                true
            }
        }
    Surface(
        // The pill sits where a swipe would otherwise mean "back".
        modifier = Modifier.systemGestureExclusion().padding(horizontal = 4.dp).minimumInteractiveComponentSize(),
        shape = CircleShape,
        color = container,
        shadowElevation = 2.dp,
    ) {
        Row(
            modifier =
                Modifier
                    .then(
                        if (tap == null) {
                            Modifier
                        } else {
                            Modifier.clickable(onClickLabel = tap.label, role = Role.Button, onClick = tap.action)
                        },
                    ).clearAndSetSemantics {
                        contentDescription = description
                        // Voice control goes by the visible label.
                        if (label != null) text = AnnotatedString(label)
                        customActions = gestureAlternatives
                        if (announce) liveRegion = LiveRegionMode.Polite
                    }.heightIn(min = 40.dp)
                    .widthIn(min = 40.dp)
                    .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon == null) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            if (label != null) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal enum class DragAxis { VERTICAL, HORIZONTAL }

/**
 * Tells moving the pill and swiping it away from tapping it, which stays with the click handling of the pill itself. The
 * direction in which a drag starts decides what it is. Works in screen coordinates because the window follows the finger.
 */
internal class PillDragDetector(
    context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onDrag(
            axis: DragAxis,
            dx: Float,
            dy: Float,
        )

        fun onDrop(axis: DragAxis)

        fun onSwipedAway()

        fun onDragCancelled()
    }

    private val density = context.resources.displayMetrics.density
    private val dragStart = DRAG_START_DP * density
    private val swipeAway = SWIPE_AWAY_DP * density

    private var downX = 0f
    private var downY = 0f
    private var axis: DragAxis? = null

    /** 1 once letting go would dismiss the pill. */
    fun swipeProgress(dx: Float): Float = (abs(dx) / swipeAway).coerceAtMost(1f)

    /** Returns true as soon as the gesture is no longer a tap. */
    fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                axis = null
            }
            MotionEvent.ACTION_MOVE -> {
                if (axis == null && hypot(dx, dy) > dragStart) {
                    axis = if (abs(dx) > abs(dy)) DragAxis.HORIZONTAL else DragAxis.VERTICAL
                }
                axis?.let { listener.onDrag(it, dx, dy) }
            }
            MotionEvent.ACTION_UP -> {
                val dragged = axis ?: return false
                axis = null
                if (dragged == DragAxis.HORIZONTAL && abs(dx) > swipeAway) {
                    listener.onSwipedAway()
                } else {
                    listener.onDrop(dragged)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (axis != null) listener.onDragCancelled()
                axis = null
            }
        }
        return axis != null
    }

    private companion object {
        const val DRAG_START_DP = 12f
        const val SWIPE_AWAY_DP = 48f
    }
}
