package io.github.clementpoiret.ltandroid.bridge

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import io.github.clementpoiret.ltandroid.policy.FieldKind
import io.github.clementpoiret.ltandroid.policy.InputContext
import io.github.clementpoiret.ltandroid.policy.SecurityPackages

private const val FOCUS_RETRY_DELAY_MS = 50L

/** Compose leaves out a field for the 700 ms in which the previous screen fades away on top of it. */
private const val FOCUS_TIMEOUT_NS = 1_000_000_000L
private const val SEARCH_TIMEOUT_NS = 500_000_000L
private const val WEB_VIEW = "android.webkit.WebView"
private const val CRASH_CIRCUIT_EXITS = 3
private const val CRASH_CIRCUIT_WINDOW_MS = 60_000L

internal data class ProcessExitRecord(
    val reason: Int,
    val timestampMs: Long,
)

/** Every method queries another process and may block. */
class SystemContextInspector(
    private val context: Context,
) {
    /**
     * Android hides fields that an app marks as sensitive from this service, so a focused field that stays invisible
     * counts as sensitive. Focus may still be settling when input starts, hence the repeated look.
     */
    fun isFocusedNodeSensitive(
        service: AccessibilityService,
        isWebPage: Boolean,
    ): Boolean {
        val start = System.nanoTime()
        // Limited by time: each look waits for seconds when the app does not respond, and every other command waits along.
        while (System.nanoTime() - start < FOCUS_TIMEOUT_NS) {
            // The framework answers from a node cache that nothing this app listens to updates on a focus change.
            service.clearCache()
            val node = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            // A web view that is not hidden may answer for its page without ever naming the field.
            if (node != null && (node.isFocused || isWebPage)) return isSensitive(node)
            val field = node?.let(::findFocusNear)
            if (field != null) {
                service.clearCache()
                return isSensitive(field)
            }
            Thread.sleep(FOCUS_RETRY_DELAY_MS)
        }
        // As after a successful search: the elements that came along hold text of the app.
        service.clearCache()
        return true
    }

    /**
     * An app that draws its own elements answers with an element that does not have the focus if the focused one is
     * hidden, but also if it has not noticed the focus yet. Compose only notices it in some cases before it is asked for
     * the focused element. The search widens step by step, because that element is usually close.
     */
    private fun findFocusNear(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val start = System.nanoTime()

        fun search(parent: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            for (index in 0 until parent.childCount) {
                if (System.nanoTime() - start >= SEARCH_TIMEOUT_NS) return null
                val child = parent.getChild(index) ?: continue
                // A web page has a focused element of its own even while the focus is elsewhere.
                if (child.className?.toString() == WEB_VIEW) continue
                val focused = if (child.isFocused) child else search(child)
                if (focused != null) return focused
            }
            return null
        }
        return generateSequence(node) { it.parent }.firstNotNullOfOrNull(::search)
    }

    private fun isSensitive(node: AccessibilityNodeInfo): Boolean =
        node.isPassword ||
            decodeFieldKind(node.inputType) == FieldKind.PASSWORD ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && node.isAccessibilityDataSensitive)

    /**
     * Complete only because the app manifest declares the actions of keyboards and password managers under `<queries>`,
     * which makes every other part of such an app visible as well.
     */
    fun querySecurityPackages(): SecurityPackages =
        selectSecurityPackages(
            neverAllowed = packagesWithService("android.view.InputMethod") + context.packageName,
            passwordFillers =
                packagesWithService("android.service.autofill.AutofillService") +
                    packagesWithService("android.service.credentials.CredentialProviderService"),
            browsers = packagesOpeningAnyWebAddress(),
            screenReaders = packagesWithService(AccessibilityService.SERVICE_INTERFACE),
        )

    @SuppressLint("QueryPermissionsNeeded")
    private fun packagesWithService(action: String): Set<String> =
        context.packageManager
            .queryIntentServices(Intent(action), PackageManager.ResolveInfoFlags.of(0L))
            .mapTo(mutableSetOf()) { it.serviceInfo.packageName }

    /** Asks the way Android finds browsers. Without `MATCH_ALL` it would only name the default one. */
    @SuppressLint("QueryPermissionsNeeded")
    private fun packagesOpeningAnyWebAddress(): Set<String> {
        val anyWebAddress =
            Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
        val flags = PackageManager.MATCH_ALL or PackageManager.MATCH_DEFAULT_ONLY
        return context.packageManager
            .queryIntentActivities(anyWebAddress, PackageManager.ResolveInfoFlags.of(flags.toLong()))
            .filter { it.activityInfo.exported }
            .mapTo(mutableSetOf()) { it.activityInfo.packageName }
    }

    /** Null when no keyboard is showing. */
    fun inputMethodBounds(service: AccessibilityService): Rect? =
        service.windows
            .firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { window -> Rect().also(window::getBoundsInScreen) }

    /** Stays open until a crash burst is acknowledged, however long ago it happened. */
    fun isCrashCircuitOpen(acknowledgedAtMs: Long): Boolean =
        evaluateCrashCircuit(
            processExits(maxCount = 0).map { ProcessExitRecord(it.reason, it.timestamp) },
            acknowledgedAtMs,
        )

    /** The name only, because the system's free-text description may contain user data. */
    fun lastProcessExitReason(): String? = processExits(maxCount = 1).firstOrNull()?.let { exitReasonName(it.reason) }

    /** Most recent first; a [maxCount] of zero returns all of them. */
    private fun processExits(maxCount: Int): List<ApplicationExitInfo> =
        context
            .getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, maxCount)
}

/**
 * Many browsers also fill in passwords for other apps, which alone does not make them password managers. Some password
 * managers in turn contain a full browser, but they also have an accessibility service, to find the fields of other apps.
 */
internal fun selectSecurityPackages(
    neverAllowed: Set<String>,
    passwordFillers: Set<String>,
    browsers: Set<String>,
    screenReaders: Set<String>,
): SecurityPackages {
    val ordinaryBrowsers = browsers - screenReaders - neverAllowed
    return SecurityPackages(
        alwaysSkipped = neverAllowed + (passwordFillers - ordinaryBrowsers),
        webPagesOnly = passwordFillers intersect ordinaryBrowsers,
    )
}

internal fun decodeEditorInfo(
    packageName: String?,
    inputType: Int,
    imeOptions: Int,
): InputContext =
    InputContext(
        packageName = packageName,
        editorInfoValid = !packageName.isNullOrBlank(),
        fieldKind = decodeFieldKind(inputType),
        isWebPage =
            inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION) ==
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
        noPersonalizedLearning = imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0,
        isEditable = inputType != InputType.TYPE_NULL,
    )

/** Variation bits only have a meaning within their class: the same bits mark a text URI and a numeric password. */
internal fun decodeFieldKind(inputType: Int): FieldKind {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> decodeTextVariation(variation)
        InputType.TYPE_CLASS_NUMBER ->
            if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) FieldKind.PASSWORD else FieldKind.NUMBER
        InputType.TYPE_CLASS_PHONE -> FieldKind.PHONE
        InputType.TYPE_CLASS_DATETIME -> FieldKind.DATETIME
        else -> FieldKind.UNKNOWN
    }
}

private fun decodeTextVariation(variation: Int): FieldKind =
    when (variation) {
        InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        -> FieldKind.PASSWORD
        InputType.TYPE_TEXT_VARIATION_URI -> FieldKind.URI
        InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        -> FieldKind.EMAIL
        else -> FieldKind.PROSE
    }

/** The system lists exits most recent first, so [records] are put in chronological order here. */
internal fun evaluateCrashCircuit(
    records: List<ProcessExitRecord>,
    acknowledgedAtMs: Long,
): Boolean =
    records
        .filter { it.reason.isCrash() && it.timestampMs > acknowledgedAtMs }
        .map { it.timestampMs }
        .sorted()
        .windowed(CRASH_CIRCUIT_EXITS)
        .any { it.last() - it.first() <= CRASH_CIRCUIT_WINDOW_MS }

private fun Int.isCrash(): Boolean =
    this == ApplicationExitInfo.REASON_CRASH ||
        this == ApplicationExitInfo.REASON_CRASH_NATIVE ||
        this == ApplicationExitInfo.REASON_ANR

internal fun exitReasonName(reason: Int): String =
    when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "UNKNOWN"
    }
