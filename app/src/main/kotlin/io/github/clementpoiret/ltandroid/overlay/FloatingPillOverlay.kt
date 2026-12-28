package io.github.clementpoiret.ltandroid.overlay

import android.content.Context
import android.view.MotionEvent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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

private const val FADE_IN_STIFFNESS = 1600f
private const val FADE_OUT_STIFFNESS = 3800f
private val Overshoot = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)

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

/** What the pill shows. A missing [label] means that a check is running. */
private data class PillFace(
    val icon: Painter,
    val label: String?,
    val confirms: Boolean = false,
)

private class PillContent(
    val face: PillFace,
    val description: String,
    val tap: PillTap?,
    val container: Color,
    val announce: Boolean = true,
)

@Composable
internal fun FloatingPill(
    state: SessionUiState,
    actions: FloatingPillActions,
) {
    pillContent(state, actions)?.let { Pill(it, actions) }
}

@Composable
private fun pillContent(
    state: SessionUiState,
    actions: FloatingPillActions,
): PillContent? {
    val colors = MaterialTheme.colorScheme
    return when (state) {
        SessionUiState.Hidden -> null
        SessionUiState.Checking ->
            PillContent(
                face = PillFace(painterResource(R.drawable.ic_overlay_spelling), label = null),
                description = stringResource(R.string.overlay_pill_checking),
                tap = null,
                container = colors.surfaceContainerHigh,
                // Announcing every pause in typing would drown out the text being typed.
                announce = false,
            )
        is SessionUiState.ManualPrompt -> {
            val check = stringResource(R.string.overlay_action_check)
            PillContent(
                face = PillFace(painterResource(R.drawable.ic_overlay_spelling), check),
                description = stringResource(R.string.overlay_pill_manual_prompt),
                tap = PillTap(check, actions::onManualCheck),
                container = colors.surfaceContainerHigh,
            )
        }
        is SessionUiState.Ready ->
            PillContent(
                face = PillFace(painterResource(R.drawable.ic_overlay_spelling), state.matches.size.toString()),
                description =
                    pluralStringResource(R.plurals.overlay_pill_issues, state.matches.size, state.matches.size),
                tap = PillTap(stringResource(R.string.overlay_action_review), actions::onReview),
                container = colors.primaryContainer,
            )
        is SessionUiState.ReadOnlyFallback -> {
            val count = state.matches.size
            PillContent(
                face =
                    PillFace(
                        painterResource(R.drawable.ic_overlay_copy),
                        if (count > 0) count.toString() else stringResource(R.string.overlay_action_copy),
                    ),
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
            PillContent(
                face =
                    PillFace(
                        rememberVectorPainter(Icons.Default.Check),
                        if (state.undoAvailable) undo else stringResource(R.string.overlay_pill_no_issues),
                        confirms = true,
                    ),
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
            PillContent(
                face = PillFace(painterResource(R.drawable.ic_overlay_wait), retry),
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
            PillContent(
                face =
                    PillFace(
                        if (state.retryable) {
                            painterResource(R.drawable.ic_overlay_offline)
                        } else {
                            rememberVectorPainter(Icons.Default.Warning)
                        },
                        retry,
                    ),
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
            PillContent(
                face = PillFace(rememberVectorPainter(Icons.Default.Lock), signIn),
                description = stringResource(R.string.overlay_pill_auth_error),
                tap = PillTap(signIn, actions::onSignIn),
                container = colors.errorContainer,
            )
        }
    }
}

@Composable
private fun Pill(
    content: PillContent,
    actions: FloatingPillActions,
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
    val color by animateColorAsState(content.container, spring(stiffness = FADE_IN_STIFFNESS))
    val tap = content.tap
    Surface(
        // The pill sits where a swipe would otherwise mean "back".
        modifier = Modifier.systemGestureExclusion().padding(horizontal = 4.dp).minimumInteractiveComponentSize(),
        shape = CircleShape,
        color = color,
        contentColor = contentColorFor(content.container),
        shadowElevation = 2.dp,
    ) {
        AnimatedContent(
            targetState = content.face,
            modifier =
                Modifier
                    .then(
                        if (tap == null) {
                            Modifier
                        } else {
                            Modifier.clickable(onClickLabel = tap.label, role = Role.Button, onClick = tap.action)
                        },
                    ).clearAndSetSemantics {
                        contentDescription = content.description
                        // Voice control goes by the visible label.
                        content.face.label?.let { text = AnnotatedString(it) }
                        customActions = gestureAlternatives
                        if (content.announce) liveRegion = LiveRegionMode.Polite
                    }.heightIn(min = 40.dp)
                    .widthIn(min = 40.dp),
            contentAlignment = Alignment.Center,
            transitionSpec = {
                // The window follows the size of the pill, and moving it in every frame would make it stutter.
                fadeIn(spring(stiffness = FADE_IN_STIFFNESS)) togetherWith
                    fadeOut(spring(stiffness = FADE_OUT_STIFFNESS)) using SizeTransform { _, _ -> snap() }
            },
        ) { face -> PillFaceContent(face) }
    }
}

@Composable
private fun PillFaceContent(face: PillFace) {
    Row(
        modifier = Modifier.padding(horizontal = if (face.label == null) 8.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (face.label == null) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Icon(face.icon, contentDescription = null, modifier = Modifier.size(14.dp))
            }
        } else {
            val iconModifier = if (face.confirms) Modifier.springingUp() else Modifier
            Icon(face.icon, contentDescription = null, modifier = iconModifier.size(20.dp))
            Text(
                text = face.label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Starts late enough to be seen, because the window itself fades in after the card has closed. */
@Composable
private fun Modifier.springingUp(): Modifier {
    val scale = remember { Animatable(0f) }
    LaunchedEffect(Unit) { scale.animateTo(1f, tween(durationMillis = 300, delayMillis = 100, Overshoot)) }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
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
