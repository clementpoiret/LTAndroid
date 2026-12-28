package io.github.clementpoiret.ltandroid

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.InputMethod
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Binder
import android.os.PowerManager
import android.os.Process
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.clementpoiret.ltandroid.bridge.AccessibilityInputBridge
import io.github.clementpoiret.ltandroid.bridge.EditorSessionListener
import io.github.clementpoiret.ltandroid.debug.DebugSpikeHook
import io.github.clementpoiret.ltandroid.diagnostics.ServiceState
import io.github.clementpoiret.ltandroid.overlay.OverlayHost
import io.github.clementpoiret.ltandroid.policy.InputContext
import io.github.clementpoiret.ltandroid.session.FsmState
import io.github.clementpoiret.ltandroid.session.SessionUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.io.PrintWriter

private const val FIELD_CHECK_INTERVAL_MS = 500L
private const val WINDOW_CHECK_INTERVAL_MS = 200L
private const val CHECKING_HINT_DELAY_MS = 500L

/** Android stores the enabled service by class name: renaming or moving this class disables it for every user. */
class LTAndroidAccessibilityService :
    AccessibilityService(),
    EditorSessionListener {
    private val container by lazy { (application as LTAndroidApplication).container }
    private val controller by lazy { container.sessionController }

    // Android asks for the input method before it reports the service as connected.
    private val bridge by lazy { AccessibilityInputBridge(this) }

    /** Non-null exactly while listeners are registered. */
    private var connectionScope: CoroutineScope? = null
    private var overlay: OverlayHost? = null
    private var keyboardIsOpen = false

    /** Known once the field that input started in has been inspected. */
    @Volatile
    private var fieldWindowId: Int? = null
    private var fieldSeemedLeft = false

    private val screenOffReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                // When the screen is turned on again at once this comes late and would end the session that follows.
                if (!getSystemService(PowerManager::class.java).isInteractive) controller.onScreenOff()
            }
        }

    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = container.circuitBreaker.reset()

            override fun onLost(network: Network) = container.circuitBreaker.reset()
        }

    override fun onCreateInputMethod(): InputMethod = bridge.createInputMethod(this)

    override fun onServiceConnected() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        connectionScope = scope
        container.editorBridge.delegate = bridge
        container.serviceState.value = ServiceState(bound = true)
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)

        val host = OverlayHost(this, container, scope)
        overlay = host
        scope.launch {
            controller.uiState.collectLatest { state ->
                // Most checks end sooner, and a spinner that only flashes distracts from typing.
                if (state == SessionUiState.Checking && !host.isShowing) delay(CHECKING_HINT_DELAY_MS)
                host.render(state)
            }
        }

        val sessionAttached =
            controller.diagnostics
                .map { it.fsmState != FsmState.IDLE && it.fsmState != FsmState.EXCLUDED }
                .distinctUntilChanged()
        scope.launch {
            combine(container.readinessChanges, sessionAttached) { readiness, attached ->
                val active = readiness == ServiceReadiness.ACTIVE
                Profile(active = active, trackWindows = active && attached)
            }.distinctUntilChanged().collectLatest(::applyProfile)
        }
        scope.launch { sessionAttached.collectLatest { if (it) endSessionWhenFieldIsLeft() } }
    }

    private data class Profile(
        val active: Boolean,
        val trackWindows: Boolean,
    )

    private suspend fun applyProfile(profile: Profile) {
        if (!profile.active) controller.onFinishInput()
        if (profile.active && !container.serviceState.value.imeFlagActive) awaitAppInFront()
        val imeFlags =
            AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        changeServiceInfo {
            flags = if (profile.active) flags or imeFlags else flags and imeFlags.inv()
            eventTypes = if (profile.trackWindows) AccessibilityEvent.TYPE_WINDOWS_CHANGED else 0
            // TYPE_WINDOWS_CHANGED carries no package, so any package filter would drop it.
            packageNames = if (profile.active) null else arrayOf(packageName)
        }
        container.serviceState.update { it.copy(imeFlagActive = profile.active, dormantProfile = !profile.active) }
        if (profile.trackWindows) onWindowsChanged()
    }

    /**
     * The tile resumes checking while Quick Settings are in front of the app. Input that starts behind them never gets a
     * working connection to its field, and Android does not start it again once they close.
     */
    private suspend fun awaitAppInFront() {
        changeServiceInfo { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        while (!isAppInFront()) delay(WINDOW_CHECK_INTERVAL_MS)
    }

    private fun isAppInFront(): Boolean {
        clearCache()
        return windows.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
    }

    private fun changeServiceInfo(change: AccessibilityServiceInfo.() -> Unit) {
        // Null once the system has disconnected this service, which it only hears about afterwards.
        val info: AccessibilityServiceInfo = serviceInfo ?: return
        serviceInfo = info.apply(change)
    }

    override fun onStartInput(
        context: InputContext,
        restarting: Boolean,
        allowReading: () -> Unit,
    ) {
        fieldSeemedLeft = false
        controller.onStartInput(context, restarting, allowReading) {
            val sensitive = container.inspector.isFocusedNodeSensitive(this, context.isWebPage)
            fieldWindowId = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.windowId
            sensitive
        }
    }

    override fun onSelectionUpdated() = controller.onSelectionUpdated()

    override fun onFinishInput() = controller.onFinishInput()

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) onWindowsChanged()
    }

    private fun onWindowsChanged() {
        val keyboardBounds = container.inspector.inputMethodBounds(this)
        keyboardIsOpen = keyboardBounds != null
        overlay?.updateInputMethodBounds(keyboardBounds)
    }

    /**
     * Android reports no end of input when a field loses the focus and nothing else in its window gains it, as when an
     * app goes back to its previous screen. The keyboard closes then, but the user can also close it in a field that
     * keeps the focus.
     */
    private suspend fun endSessionWhenFieldIsLeft() {
        while (true) {
            delay(FIELD_CHECK_INTERVAL_MS)
            val left = !keyboardIsOpen && withContext(Dispatchers.IO) { isFieldLeft() }
            // Seen twice, because the focus is nowhere for a moment while it moves.
            if (left && fieldSeemedLeft) controller.onFinishInput()
            fieldSeemedLeft = left
        }
    }

    /** While a dialog or the notification shade has the focus, the field is not left: it gets the focus back later. */
    private fun isFieldLeft(): Boolean {
        clearCache()
        return findFocus(AccessibilityNodeInfo.FOCUS_INPUT) == null &&
            windows.any { it.id == fieldWindowId && it.isFocused }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    /**
     * Runs from both callbacks because Android may destroy the service without unbinding it. The guard also keeps a late
     * `onDestroy` of an old instance from ending the session of its successor.
     */
    private fun disconnect() {
        val scope = connectionScope ?: return
        connectionScope = null
        scope.cancel()
        controller.onServiceUnbound()
        overlay?.detach()
        overlay = null
        bridge.detach()
        container.editorBridge.delegate = null
        container.serviceState.value = ServiceState()
        unregisterReceiver(screenOffReceiver)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
    }

    override fun dump(
        fd: FileDescriptor,
        writer: PrintWriter,
        args: Array<out String>,
    ) {
        if (!callerMayDump()) return
        if (args.isNotEmpty()) DebugSpikeHook.handleIfDebug(this, container, args)
        container.diagnosticsDumper.writeTo(writer)
    }

    private fun callerMayDump(): Boolean =
        when (Binder.getCallingUid()) {
            Process.SHELL_UID, Process.ROOT_UID, Process.myUid() -> true
            else -> checkCallingPermission(android.Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED
        }
}
