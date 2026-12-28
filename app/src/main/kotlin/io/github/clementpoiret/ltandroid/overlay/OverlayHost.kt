package io.github.clementpoiret.ltandroid.overlay

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.PersistableBundle
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.clementpoiret.ltandroid.AppContainer
import io.github.clementpoiret.ltandroid.R
import io.github.clementpoiret.ltandroid.diagnostics.RectDto
import io.github.clementpoiret.ltandroid.session.DockEdge
import io.github.clementpoiret.ltandroid.session.PillAnchor
import io.github.clementpoiret.ltandroid.session.SessionUiState
import io.github.clementpoiret.ltandroid.ui.LTAndroidTheme
import io.github.clementpoiret.ltandroid.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.math.roundToInt

/** These never change while a window exists: gaining focus even once would close the keyboard of the app below. */
private const val WINDOW_FLAGS =
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
        WindowManager.LayoutParams.FLAG_SECURE

/** Chat apps put their message field, with the send button at its end, right above the keyboard. */
private const val GAP_ABOVE_KEYBOARD_DP = 72

/** Taken even if the keyboard leaves less, as it does in landscape when it shows a text field of its own on top. */
private const val MIN_ROOM_ABOVE_KEYBOARD_DP = 120
private const val MAX_CARD_WIDTH_DP = 480
private const val MAX_CARD_HEIGHT_DP = 440
private const val MIN_SWIPE_ALPHA = 0.3f
private const val FADE_DELAY_MS = 50L
private const val FADE_MS = 100L
private const val CARD_START_SCALE = 0.8f
private const val CARD_GROWTH_MS = 200
private val THRESHOLD_FEEDBACK =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
    } else {
        HapticFeedbackConstants.CONTEXT_CLICK
    }

/** How far a screen reader action moves the pill, as a share of the height of the screen. */
private const val MOVE_STEP = 0.15f

/**
 * Shows the pill, or the card in its place, in a small window of its own above the app that is being typed in. All
 * functions must be called on the main thread.
 */
class OverlayHost(
    private val service: AccessibilityService,
    private val container: AppContainer,
    private val scope: CoroutineScope,
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val controller = container.sessionController

    /** Holds every reference to the shown text, so dropping it releases all of them at once. */
    private var window: OverlayWindow? = null

    val isShowing: Boolean get() = window != null

    /** The screen without system bars and cut-outs. Cached because asking for the insets is a cross-process call. */
    private var safeArea = Rect()
    private var inputMethodBounds: Rect? = null

    /** Where the pill was dropped, until the settings contain it. */
    private var unsavedAnchor: PillAnchor? = null

    private val configurationListener =
        object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = onSurroundingsChanged()

            @Deprecated("Android still requires it")
            override fun onLowMemory() = Unit
        }

    init {
        service.registerComponentCallbacks(configurationListener)
    }

    fun render(state: SessionUiState) {
        val current = window
        if (state == SessionUiState.Hidden) {
            hide()
        } else if (current != null) {
            current.update(state)
        } else {
            safeArea = measureSafeArea()
            window = OverlayWindow(state).takeIf { it.show() }
        }
    }

    fun updateInputMethodBounds(bounds: Rect?) {
        inputMethodBounds = bounds
        onSurroundingsChanged()
    }

    fun detach() {
        service.unregisterComponentCallbacks(configurationListener)
        hide()
    }

    private fun hide() {
        window?.remove()
        window = null
        container.serviceState.update { it.copy(pillRect = null, cardRect = null) }
    }

    private fun onSurroundingsChanged() {
        val current = window ?: return
        safeArea = measureSafeArea()
        current.placeAgain()
    }

    private fun measureSafeArea(): Rect {
        val metrics = windowManager.currentWindowMetrics
        val types =
            WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.navigationBars()
        return Rect(metrics.bounds).apply { inset(metrics.windowInsets.getInsets(types)) }
    }

    /** A floating keyboard is ignored: it can be anywhere, so there may be no room above it. */
    private fun areaAboveKeyboard(): Rect {
        val keyboardTop = inputMethodBounds?.takeIf { it.bottom >= safeArea.bottom }?.top ?: safeArea.bottom
        val highestBottom = safeArea.top + dp(MIN_ROOM_ABOVE_KEYBOARD_DP)
        return Rect(safeArea).apply { bottom = minOf(bottom, maxOf(keyboardTop, highestBottom)) }
    }

    private fun dp(value: Int): Int = (value * service.resources.displayMetrics.density).roundToInt()

    private fun orientation(): Int = service.resources.configuration.orientation

    private fun pillAnchor(): PillAnchor? =
        unsavedAnchor ?: container.settings
            .observeRuntimeSettings()
            .value.pillAnchorByOrientation[orientation()]

    private fun movePill(anchor: PillAnchor) {
        unsavedAnchor = anchor
        window?.placeAgain()
        scope.launch {
            try {
                container.settings.setPillAnchor(orientation(), anchor)
            } catch (e: IOException) {
                Toast.makeText(service, R.string.overlay_pill_move_not_saved, Toast.LENGTH_LONG).show()
            }
            if (unsavedAnchor === anchor) unsavedAnchor = null
            window?.placeAgain()
        }
    }

    /** Exists from the moment something is shown until nothing is. */
    private inner class OverlayWindow(
        initialState: SessionUiState,
    ) : PillDragDetector.Listener,
        FloatingPillActions,
        CorrectionCardActions {
        private val state = MutableStateFlow(initialState)
        private val cardOpen = MutableStateFlow(false)
        private val lifecycleOwner = OverlayLifecycleOwner()
        private val dragDetector = PillDragDetector(service, this)
        private val root =
            OverlayRoot(service, dragDetector, ::limits, ::isInPlace, cardOpen::value, ::closeCard, ::keepSession)

        /** Where the current drag started and where it has taken the pill. */
        private var dragOrigin: Point? = null
        private var dragPosition: Point? = null

        /** Whether the finger has felt that letting go would now hide the pill. */
        private var hidingFelt = false

        /** True from the end of a drag until the pill is on its way to where it belongs. */
        private var gliding = false

        /** True from a change between pill and card until a frame has been drawn in which neither is visible. */
        private var blankFrameDue = false

        /** On the screen, at the moment the card replaced the pill. */
        private var pillCentre = Offset.Zero

        /** True from a tap on a suggestion until its outcome is shown. */
        private var applying = false

        private val params =
            WindowManager
                .LayoutParams(
                    WRAP_CONTENT,
                    WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WINDOW_FLAGS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    // Makes x and y screen coordinates. The insets are part of [safeArea] instead.
                    fitInsetsTypes = 0
                    title = service.getString(R.string.overlay_window_title)
                    windowAnimations = R.style.Animation_LTAndroid_Pill
                }

        /** Returns false if the system has already disconnected the service, which it only hears about afterwards. */
        fun show(): Boolean {
            lifecycleOwner.start()
            root.setViewTreeLifecycleOwner(lifecycleOwner)
            root.setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            root.addView(
                ComposeView(service).apply {
                    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                    setContent { LTAndroidTheme { PillOrCard() } }
                },
            )
            root.viewTreeObserver.addOnPreDrawListener(::place)
            return try {
                windowManager.addView(root, params)
                true
            } catch (e: WindowManager.BadTokenException) {
                lifecycleOwner.destroy()
                false
            }
        }

        fun update(newState: SessionUiState) {
            if (applying && matchCount(newState) < matchCount(state.value)) {
                root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            }
            applying = false
            state.value = newState
            if (newState !is SessionUiState.Ready && newState !is SessionUiState.ReadOnlyFallback) closeCard()
        }

        fun remove() {
            lifecycleOwner.destroy()
            windowManager.removeViewImmediate(root)
        }

        /** Every other state says nothing about whether a correction worked. */
        private fun matchCount(state: SessionUiState): Int =
            when (state) {
                is SessionUiState.Ready -> state.matches.size
                is SessionUiState.AllClear -> 0
                else -> Int.MAX_VALUE
            }

        /** The next frame computes size and position anew. */
        fun placeAgain() {
            root.requestLayout()
        }

        @Composable
        private fun PillOrCard() {
            val shownState by state.collectAsState()
            val open by cardOpen.collectAsState()
            val card = if (open) cardState(shownState) else null
            if (card == null) {
                FloatingPill(shownState, this)
            } else {
                val title = stringResource(R.string.overlay_card_pane_title)
                Surface(
                    modifier = Modifier.growingOutOfPill().padding(8.dp).semantics { paneTitle = title },
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 6.dp,
                ) {
                    CorrectionCardContent(card, this, Modifier.padding(top = 4.dp))
                }
            }
        }

        @Composable
        private fun Modifier.growingOutOfPill(): Modifier {
            val growth = remember { Animatable(CARD_START_SCALE) }
            LaunchedEffect(Unit) {
                growth.animateTo(1f, tween(CARD_GROWTH_MS, FADE_DELAY_MS.toInt(), LinearOutSlowInEasing))
            }
            return graphicsLayer {
                scaleX = growth.value
                scaleY = growth.value
                transformOrigin =
                    TransformOrigin(
                        ((pillCentre.x - params.x) / size.width).coerceIn(0f, 1f),
                        ((pillCentre.y - params.y) / size.height).coerceIn(0f, 1f),
                    )
            }
        }

        @Composable
        private fun cardState(state: SessionUiState): CorrectionCardState? {
            val session by controller.diagnostics.collectAsState()
            val policies by container.repositories.observePolicies().collectAsState()
            val forceReadOnly = policies[session.activePackage]?.forceReadOnly
            return when (state) {
                is SessionUiState.Ready ->
                    CorrectionCardState(
                        matches = state.matches,
                        activeLanguage = state.activeLanguage,
                        languageOptions = state.languageOptions,
                        copyOnly = false,
                        undoAvailable = state.undoAvailable,
                        forceReadOnly = forceReadOnly,
                    )
                is SessionUiState.ReadOnlyFallback ->
                    CorrectionCardState(
                        matches = state.matches,
                        activeLanguage = state.activeLanguage,
                        languageOptions = state.languageOptions,
                        copyOnly = true,
                        undoAvailable = false,
                        recoveryText = state.preEditRecoveryText,
                        forceReadOnly = forceReadOnly,
                    )
                else -> null
            }
        }

        // Size and position

        private fun limits(): Size {
            val area = areaAboveKeyboard()
            return if (cardOpen.value) {
                Size(minOf(area.width(), dp(MAX_CARD_WIDTH_DP)), minOf(area.height(), dp(MAX_CARD_HEIGHT_DP)))
            } else {
                Size(area.width(), area.height())
            }
        }

        private fun targetPosition(): Point = dragPosition ?: dockedPosition()

        private fun isInPlace(): Boolean = targetPosition().equals(params.x, params.y)

        /** Returns false, which skips the frame that is about to be drawn, if the window has to move first. */
        private fun place(): Boolean {
            if (isInPlace()) {
                gliding = false
                blankFrameDue = false
                reportBounds()
                return true
            }
            if (blankFrameDue) {
                // A window that moves keeps its last picture for a moment, so the card would flash where the pill goes.
                blankFrameDue = false
                placeAgain()
                return true
            }
            val target = targetPosition()
            params.x = target.x
            params.y = target.y
            // By now an empty frame has replaced the card, so only the pill can fade out.
            if (!cardOpen.value) params.windowAnimations = R.style.Animation_LTAndroid_Pill
            // Otherwise the pill would trail behind the finger.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) params.setCanPlayMoveAnimation(gliding)
            gliding = false
            windowManager.updateViewLayout(root, params)
            return false
        }

        private fun dockedPosition(): Point {
            val area = areaAboveKeyboard()
            val size = root.contentSize
            val anchor = pillAnchor()
            val x = if (anchor?.edge == DockEdge.LEFT) area.left else area.right - size.width
            val y =
                when {
                    cardOpen.value -> area.bottom - size.height
                    anchor == null -> area.bottom - size.height - dp(GAP_ABOVE_KEYBOARD_DP)
                    else -> safeArea.top + (anchor.normalizedY * (safeArea.height() - size.height)).roundToInt()
                }
            return within(area, x, y)
        }

        private fun within(
            area: Rect,
            x: Int,
            y: Int,
        ) = Point(
            x.coerceIn(area.left, maxOf(area.left, area.right - root.contentSize.width)),
            y.coerceIn(area.top, maxOf(area.top, area.bottom - root.contentSize.height)),
        )

        private fun anchorAt(position: Point): PillAnchor {
            val size = root.contentSize
            val leftHalf = position.x + size.width / 2 < safeArea.centerX()
            return PillAnchor(
                edge = if (leftHalf) DockEdge.LEFT else DockEdge.RIGHT,
                normalizedY = (position.y - safeArea.top).toFloat() / (safeArea.height() - size.height),
            )
        }

        private fun reportBounds() {
            val bounds = RectDto(params.x, params.y, params.x + root.width, params.y + root.height)
            container.serviceState.update {
                if (cardOpen.value) {
                    it.copy(pillRect = null, cardRect = bounds)
                } else {
                    it.copy(pillRect = bounds, cardRect = null)
                }
            }
        }

        // Dragging

        override fun onDrag(
            axis: DragAxis,
            dx: Float,
            dy: Float,
        ) {
            val origin = dragOrigin ?: Point(params.x, params.y).also { dragOrigin = it }
            val y = if (axis == DragAxis.VERTICAL) origin.y + dy.roundToInt() else origin.y
            dragPosition = within(areaAboveKeyboard(), origin.x + dx.roundToInt(), y)
            if (axis == DragAxis.HORIZONTAL) {
                val progress = dragDetector.swipeProgress(dx)
                root.alpha = 1f - (1f - MIN_SWIPE_ALPHA) * progress
                if (progress == 1f && !hidingFelt) {
                    hidingFelt = true
                    root.performHapticFeedback(THRESHOLD_FEEDBACK)
                }
            }
            gliding = false
            place()
        }

        override fun onDrop(axis: DragAxis) {
            val position = dragPosition
            onDragCancelled()
            if (axis == DragAxis.VERTICAL && position != null) movePill(anchorAt(position))
        }

        override fun onSwipedAway() = controller.onSwipeDismiss()

        override fun onDragCancelled() {
            dragOrigin = null
            dragPosition = null
            hidingFelt = false
            root.alpha = 1f
            gliding = true
            placeAgain()
        }

        /** Without this the card would vanish from under somebody who reads it for longer than the idle limit. */
        private fun keepSession() = controller.onSuggestionsUsed()

        // Pill

        override fun onReview() = setCardOpen(true)

        override fun onManualCheck() = controller.onManualCheck()

        override fun onRetry() = controller.onRetry()

        override fun onSignIn() =
            service.startActivity(MainActivity.backendIntent(service).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        override fun onDismiss() = controller.onSwipeDismiss()

        override fun onMoveUp() = moveBy(-MOVE_STEP)

        override fun onMoveDown() = moveBy(MOVE_STEP)

        override fun onMoveAcross() {
            val anchor = anchorAt(dockedPosition())
            movePill(anchor.copy(edge = if (anchor.edge == DockEdge.LEFT) DockEdge.RIGHT else DockEdge.LEFT))
        }

        private fun moveBy(step: Float) {
            val anchor = anchorAt(dockedPosition())
            movePill(anchor.copy(normalizedY = (anchor.normalizedY + step).coerceIn(0f, 1f)))
        }

        // Card

        private fun closeCard() = setCardOpen(false)

        /** Fades in because the system may apply the new size and the new position of a window one frame apart. */
        private fun setCardOpen(open: Boolean) {
            if (cardOpen.value == open) return
            if (open) pillCentre = Offset(params.x + root.width / 2f, params.y + root.height / 2f)
            cardOpen.value = open
            blankFrameDue = true
            if (open) {
                // The card must not fade out: typed text has to leave the screen at once. The system has to know this
                // before the card is drawn, because it ignores changes to a window that is being removed.
                params.windowAnimations = 0
                windowManager.updateViewLayout(root, params)
            }
            root.alpha = 0f
            root
                .animate()
                .alpha(1f)
                .setStartDelay(FADE_DELAY_MS)
                .setDuration(FADE_MS)
        }

        override fun onApply(
            matchId: String,
            replacement: String,
        ) {
            applying = true
            controller.onApplyReplacement(matchId, replacement)
        }

        override fun onCopy(text: String) {
            val clip = ClipData.newPlainText(service.getString(R.string.overlay_window_title), text)
            // The system previews copied text on screen, where a screenshot would catch what this window protects.
            clip.description.extras =
                PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            service.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }

        /** Offered by the pill as well as by the card. */
        override fun onUndo() = controller.onUndo()

        override fun onIgnoreOnce(matchId: String) = controller.onIgnoreOnce(matchId)

        override fun onAddToDictionary(matchId: String) = controller.onAddToDictionary(matchId)

        override fun onDisableRule(matchId: String) = controller.onDisableRule(matchId, onlyThisApp = false)

        override fun onSelectLanguage(tag: String) {
            controller.onSelectLanguage(tag)
            // A quick check can end before its state is ever seen here, which would leave the card open.
            closeCard()
        }

        override fun onForceReadOnlyChange(enabled: Boolean) = controller.onForceReadOnlyToggled(enabled)

        override fun onClose() = closeCard()
    }
}

private class OverlayRoot(
    context: Context,
    private val dragDetector: PillDragDetector,
    private val limits: () -> Size,
    private val isInPlace: () -> Boolean,
    private val isCardOpen: () -> Boolean,
    private val onOutsideTouch: () -> Unit,
    private val onUse: () -> Unit,
) : FrameLayout(context) {
    init {
        // Keys never reach this window, so nothing in it may look as if it had the focus of a hardware keyboard.
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }

    val contentSize: Size get() = getChildAt(0).let { Size(it.measuredWidth, it.measuredHeight) }

    /**
     * Replaces the limits of the system, which allow no window of this kind to be wider than a dialog.
     *
     * The position depends on the size. The system has to learn of both at once, or it would show the new content at the
     * old position for a moment, so the size waits until the position is set.
     */
    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val limits = limits()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(limits.width, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(limits.height, MeasureSpec.AT_MOST),
        )
        if (width > 0 && !isInPlace()) setMeasuredDimension(width, height)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch()
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onUse()
        return super.dispatchTouchEvent(event)
    }

    /** Screen readers move through the content without touching it. */
    override fun onRequestSendAccessibilityEvent(
        child: View,
        event: AccessibilityEvent,
    ): Boolean {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) onUse()
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = !isCardOpen() && dragDetector.onTouchEvent(event)

    /** Receives a gesture once it is intercepted, or from the start if the pill has nothing to tap. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isCardOpen()) dragDetector.onTouchEvent(event)
        return true
    }
}
