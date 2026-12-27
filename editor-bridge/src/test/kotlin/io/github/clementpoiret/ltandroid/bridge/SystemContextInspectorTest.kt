package io.github.clementpoiret.ltandroid.bridge

import android.accessibilityservice.AccessibilityService
import android.app.ApplicationExitInfo
import android.content.ContextWrapper
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import io.github.clementpoiret.ltandroid.policy.FieldKind
import io.github.clementpoiret.ltandroid.policy.InputContext
import io.github.clementpoiret.ltandroid.policy.SecurityPackages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemContextInspectorTest {
    private val inspector = SystemContextInspector(ContextWrapper(null))

    @Test
    fun `decodes the class before the variation and ignores the flags`() {
        val text = InputType.TYPE_CLASS_TEXT
        val flags = InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val number = InputType.TYPE_CLASS_NUMBER
        val expectedKinds =
            mapOf(
                text to FieldKind.PROSE,
                text or flags to FieldKind.PROSE,
                text or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE to FieldKind.PROSE,
                text or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE to FieldKind.PROSE,
                text or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT to FieldKind.PROSE,
                text or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT to FieldKind.PROSE,
                text or InputType.TYPE_TEXT_VARIATION_PASSWORD to FieldKind.PASSWORD,
                text or InputType.TYPE_TEXT_VARIATION_PASSWORD or flags to FieldKind.PASSWORD,
                text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD to FieldKind.PASSWORD,
                text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD to FieldKind.PASSWORD,
                text or InputType.TYPE_TEXT_VARIATION_URI to FieldKind.URI,
                text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS to FieldKind.EMAIL,
                text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS to FieldKind.EMAIL,
                number to FieldKind.NUMBER,
                number or InputType.TYPE_NUMBER_VARIATION_PASSWORD to FieldKind.PASSWORD,
                InputType.TYPE_CLASS_PHONE to FieldKind.PHONE,
                InputType.TYPE_CLASS_DATETIME to FieldKind.DATETIME,
                InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE to FieldKind.DATETIME,
            )

        assertEquals(expectedKinds, expectedKinds.mapValues { (inputType, _) -> decodeFieldKind(inputType) })
    }

    @Test
    fun `reports unknown for classes the platform does not define`() {
        val undefinedClasses = listOf(InputType.TYPE_NULL) + (5..InputType.TYPE_MASK_CLASS)
        val proseLookalike = 0x5 or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE

        assertEquals(setOf(FieldKind.UNKNOWN), (undefinedClasses + proseLookalike).map(::decodeFieldKind).toSet())
    }

    @Test
    fun `skips apps that handle passwords or keystrokes but keeps web pages in ordinary browsers`() {
        val selected =
            selectSecurityPackages(
                neverAllowed = setOf("keyboard", "keyboard with browser"),
                passwordFillers =
                    setOf(
                        "password manager",
                        "browser",
                        "password manager with browser",
                        "keyboard with browser",
                    ),
                browsers =
                    setOf(
                        "browser",
                        "plain browser",
                        "password manager with browser",
                        "keyboard with browser",
                    ),
                screenReaders = setOf("password manager with browser", "screen reader"),
            )

        assertEquals(
            SecurityPackages(
                alwaysSkipped =
                    setOf("keyboard", "keyboard with browser", "password manager", "password manager with browser"),
                webPagesOnly = setOf("browser"),
            ),
            selected,
        )
    }

    @Test
    fun `decodes an ordinary text editor`() {
        val context =
            decodeEditorInfo("com.example.chat", InputType.TYPE_CLASS_TEXT, imeOptions = EditorInfo.IME_ACTION_SEND)

        assertEquals(
            InputContext(
                packageName = "com.example.chat",
                editorInfoValid = true,
                fieldKind = FieldKind.PROSE,
                isWebPage = false,
                noPersonalizedLearning = false,
                isEditable = true,
            ),
            context,
        )
    }

    @Test
    fun `tells text on web pages from the text fields of apps`() {
        val text = InputType.TYPE_CLASS_TEXT
        val onWebPage = text or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        // The variation bits of web text on a class for which they have no such meaning.
        val number = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT

        assertEquals(
            listOf(true, false, false),
            listOf(onWebPage, text or InputType.TYPE_TEXT_FLAG_MULTI_LINE, number)
                .map { decodeEditorInfo("org.example", it, imeOptions = 0).isWebPage },
        )
    }

    @Test
    fun `detects the no personalized learning flag among other options`() {
        val options =
            EditorInfo.IME_ACTION_SEND or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

        assertTrue(decodeEditorInfo("com.example", InputType.TYPE_CLASS_TEXT, options).noPersonalizedLearning)
    }

    @Test
    fun `a null input type is not editable`() {
        assertFalse(decodeEditorInfo("com.example", InputType.TYPE_NULL, imeOptions = 0).isEditable)
    }

    @Test
    fun `editor info without a package name is invalid`() {
        assertFalse(decodeEditorInfo(null, InputType.TYPE_CLASS_TEXT, imeOptions = 0).editorInfoValid)
        assertFalse(decodeEditorInfo("", InputType.TYPE_CLASS_TEXT, imeOptions = 0).editorInfoValid)
    }

    @Test
    fun `judges the field that has the focus now and not one that was judged before`() {
        val prose = FakeNode(password = false, type = InputType.TYPE_CLASS_TEXT)
        val maskedProse = FakeNode(password = true, type = InputType.TYPE_CLASS_TEXT)
        val passwordType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val unmaskedPassword = FakeNode(password = false, type = passwordType)
        val service = FakeService()

        val verdicts =
            listOf(prose, maskedProse, prose, unmaskedPassword).map {
                service.focusedNode = it
                inspector.isFocusedNodeSensitive(service)
            }

        assertEquals(listOf(false, true, false, true), verdicts)
    }

    @Test
    fun `treats a focused field that Android keeps hidden as sensitive`() {
        assertTrue(inspector.isFocusedNodeSensitive(FakeService()))
    }

    @Test
    fun `waits for the focus to settle before judging the field`() {
        val service = FakeService()
        service.focusedNode = FakeNode(password = false, type = InputType.TYPE_CLASS_TEXT)
        service.lookupsBeforeFocusSettles = 2

        assertFalse(inspector.isFocusedNodeSensitive(service))
    }

    @Test
    fun `looks only once at an app that does not respond`() {
        val service = FakeService()
        service.lookupDurationMs = 600

        assertTrue(inspector.isFocusedNodeSensitive(service))
        assertEquals(1, service.lookups)
    }

    @Test
    fun `opens the crash circuit for three crashes within a minute listed most recent first`() {
        val records =
            listOf(
                ProcessExitRecord(ApplicationExitInfo.REASON_ANR, 160_000),
                ProcessExitRecord(ApplicationExitInfo.REASON_CRASH_NATIVE, 130_000),
                ProcessExitRecord(ApplicationExitInfo.REASON_CRASH, 100_000),
            )

        assertTrue(evaluateCrashCircuit(records, acknowledgedAtMs = 0))
        assertTrue(evaluateCrashCircuit(records.reversed(), acknowledgedAtMs = 0))
    }

    @Test
    fun `keeps the crash circuit closed when three crashes spread over more than a minute`() {
        assertFalse(evaluateCrashCircuit(crashesAt(160_001, 130_000, 100_000), acknowledgedAtMs = 0))
    }

    @Test
    fun `finds an old crash burst behind later isolated crashes`() {
        val records = crashesAt(90_000_000, 50_000_000, 3_000, 2_000, 1_000)

        assertTrue(evaluateCrashCircuit(records, acknowledgedAtMs = 0))
    }

    @Test
    fun `counts only crashes after the acknowledgement`() {
        val records = crashesAt(3_000, 2_000, 1_000)

        assertTrue(evaluateCrashCircuit(records, acknowledgedAtMs = 999))
        assertFalse(evaluateCrashCircuit(records, acknowledgedAtMs = 1_000))
    }

    @Test
    fun `ignores exits that are not crashes`() {
        val records =
            crashesAt(3_000, 1_000) +
                ProcessExitRecord(ApplicationExitInfo.REASON_USER_REQUESTED, 2_000) +
                ProcessExitRecord(ApplicationExitInfo.REASON_LOW_MEMORY, 2_500)

        assertFalse(evaluateCrashCircuit(records, acknowledgedAtMs = 0))
    }

    @Test
    fun `keeps the crash circuit closed for fewer than three crashes`() {
        assertFalse(evaluateCrashCircuit(emptyList(), acknowledgedAtMs = 0))
        assertFalse(evaluateCrashCircuit(crashesAt(2_000, 1_000), acknowledgedAtMs = 0))
    }

    @Test
    fun `names exit reasons after their platform constants`() {
        assertEquals("CRASH", exitReasonName(ApplicationExitInfo.REASON_CRASH))
        assertEquals("ANR", exitReasonName(ApplicationExitInfo.REASON_ANR))
        assertEquals("USER_REQUESTED", exitReasonName(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertEquals("UNKNOWN", exitReasonName(ApplicationExitInfo.REASON_UNKNOWN))
        assertEquals("UNKNOWN", exitReasonName(999))
    }

    private fun crashesAt(vararg timestamps: Long): List<ProcessExitRecord> =
        timestamps.map { ProcessExitRecord(ApplicationExitInfo.REASON_CRASH, it) }
}

private class FakeNode(
    private val password: Boolean,
    private val type: Int,
) : AccessibilityNodeInfo() {
    override fun isPassword() = password

    override fun getInputType() = type
}

/** Follows the framework in answering from its node cache, which only events that this app does not request would update. */
private class FakeService : AccessibilityService() {
    var focusedNode: AccessibilityNodeInfo? = null
    var lookupsBeforeFocusSettles = 0
    var lookupDurationMs = 0L
    var lookups = 0
    private var cachedNode: AccessibilityNodeInfo? = null

    override fun findFocus(focus: Int): AccessibilityNodeInfo? {
        lookups++
        Thread.sleep(lookupDurationMs)
        if (lookupsBeforeFocusSettles > 0) {
            lookupsBeforeFocusSettles--
            return null
        }
        return cachedNode ?: focusedNode.also { cachedNode = it }
    }

    override fun clearCache(): Boolean {
        cachedNode = null
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    override fun onInterrupt() = Unit
}
