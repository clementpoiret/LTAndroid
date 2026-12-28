package io.github.clementpoiret.ltandroid.session

import io.github.clementpoiret.ltandroid.policy.AppPolicyEntry
import io.github.clementpoiret.ltandroid.policy.FieldKind
import io.github.clementpoiret.ltandroid.policy.GateVerdict
import io.github.clementpoiret.ltandroid.policy.InputContext
import io.github.clementpoiret.ltandroid.policy.InputPolicyEngine
import io.github.clementpoiret.ltandroid.policy.PolicyConfig
import io.github.clementpoiret.ltandroid.policy.SecurityPackages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
class SessionControllerTest {
    // Policy gate

    @ParameterizedTest(name = "{0}")
    @MethodSource("deniedInputs")
    fun `a denied field is never read and its app is never named`(
        verdict: GateVerdict,
        sentinel: String,
        context: InputContext,
        deny: Fixture.() -> Unit,
    ) = controllerTest {
        deny()
        bridge.show("I saw teh cat")
        controller.onStartInput(context, restarting = false, ::allowReading) { nodeSensitive }
        controller.onSelectionUpdated()
        controller.onManualCheck()
        advance(120_000)

        assertEquals(0, allowedFields)
        assertEquals(0, bridge.reads)
        assertEquals(emptyList<CheckRequest>(), gateway.requests)
        assertEquals(SessionUiState.Hidden, ui)
        assertEquals(SessionDiagnostics(null, FsmState.EXCLUDED, verdict, null, null), controller.diagnostics.value)
        assertTrue(controller.isVolatileMemoryEmpty())
        assertEquals(listOf(verdict.name to sentinel), traces.snapshot().map { it.reasonCode to it.packageOrSentinel })
    }

    @Test
    fun `the focused field is inspected outside the caller's thread and before any text is read`() =
        controllerTest {
            var readsAtInspection: Int? = null
            controller.onStartInput(CHAT, restarting = false, ::allowReading) {
                readsAtInspection = bridge.reads
                assertEquals(0, allowedFields)
                false
            }
            assertNull(readsAtInspection)

            advance(0)
            assertEquals(0, readsAtInspection)
            assertEquals(1, allowedFields)
            assertEquals(1, bridge.reads)
        }

    @Test
    fun `a field that cannot be inspected counts as sensitive`() =
        controllerTest {
            controller.onStartInput(CHAT, restarting = false, ::allowReading) { throw IllegalStateException("Gone") }
            advance(0)

            assertEquals(0, allowedFields)
            assertEquals(0, bridge.reads)
            assertEquals(GateVerdict.DENIED_NODE_SENSITIVE, controller.diagnostics.value.lastGateVerdict)
            assertEquals(
                listOf("NODE_CHECK_FAILED" to "<sensitive-field>", "DENIED_NODE_SENSITIVE" to "<sensitive-field>"),
                traces.snapshot().map { it.reasonCode to it.packageOrSentinel },
            )
        }

    // Automatic checking

    @Test
    fun `an allowed field is checked and its matches are shown`() =
        controllerTest {
            startInput("I saw teh cat")
            assertEquals(FsmState.DEBOUNCING, state)
            assertEquals(SessionUiState.Hidden, ui)
            assertEquals(CHAT.packageName, controller.diagnostics.value.activePackage)

            gateway.delayMs = 100
            advance(COMPOSING_MS)
            assertEquals(FsmState.CHECKING, state)
            assertEquals(SessionUiState.Checking, ui)

            advance(100)
            assertEquals(FsmState.READY, state)
            assertEquals(
                SessionUiState.Ready(
                    matches = listOf(typo("teh", start = 6, left = "I saw ", right = " cat")),
                    activeLanguage = "auto",
                    languageOptions = listOf("auto", "en-US"),
                    undoAvailable = false,
                ),
                ui,
            )
            assertEquals(
                listOf(
                    Triple(FsmState.IDLE, FsmState.DEBOUNCING, "ALLOWED"),
                    Triple(FsmState.DEBOUNCING, FsmState.CHECKING, "CHECK_STARTED"),
                    Triple(FsmState.CHECKING, FsmState.READY, "CHECK_FINISHED"),
                ),
                traces.snapshot().map { Triple(it.fromState, it.toState, it.reasonCode) },
            )
            assertEquals(
                TraceEvent(
                    timestampMs = COMPOSING_MS + 100,
                    sessionId =
                        controller.diagnostics.value.sessionId
                            .orEmpty(),
                    checkId = 1,
                    documentRevision = 1,
                    fromState = FsmState.CHECKING,
                    toState = FsmState.READY,
                    reasonCode = "CHECK_FINISHED",
                    packageOrSentinel = "com.chat",
                    utf16Length = 13,
                    httpStatus = 200,
                    editOutcome = null,
                ),
                traces.snapshot().last(),
            )
        }

    @ParameterizedTest(name = "\"{0}\", composing: {2}")
    @CsvSource(
        "'I saw teh', 9, false, $COMPOSING_MS",
        "'I saw teh ', 10, false, $DELIMITER_MS",
        "'I saw teh.', 10, false, $DELIMITER_MS",
        "'I saw teh?', 10, false, $DELIMITER_MS",
        "'I saw teh!', 10, false, $DELIMITER_MS",
        "'I saw teh,', 10, false, $DELIMITER_MS",
        "'I saw teh\n', 10, false, $DELIMITER_MS",
        "'I saw teh cat', 6, false, $DELIMITER_MS",
        "'I saw teh cat.', 8, false, $COMPOSING_MS",
        "'I saw teh cat', 0, false, $COMPOSING_MS",
        "'I saw teh ', 10, true, $COMPOSING_MS",
    )
    fun `a finished word is checked sooner than one that may still grow`(
        text: String,
        caret: Int,
        composing: Boolean,
        expectedDelayMs: Long,
    ) = controllerTest {
        bridge.composing = composing
        startInput(text, caret)

        advance(expectedDelayMs - 1)
        assertEquals(emptyList<CheckRequest>(), gateway.requests)
        advance(1)
        assertEquals(listOf(text), gateway.requests.map { it.rawText })
    }

    @ParameterizedTest(name = "\"{0}\"")
    @CsvSource("'', false", "'  \n   ', false", "abcd, false", "'a b c  d', false", "abcde, true", "'a b c d e', true")
    fun `text is only checked from the minimum length on and shows nothing without matches`(
        text: String,
        checked: Boolean,
    ) = controllerTest {
        startInput(text)
        advance(COMPOSING_MS)

        assertEquals(if (checked) 1 else 0, gateway.requests.size)
        assertEquals(if (checked) FsmState.READY else FsmState.DEBOUNCING, state)
        assertEquals(SessionUiState.Hidden, ui)
    }

    @Test
    fun `blank text is never sent even without a minimum length`() =
        controllerTest {
            preferences.settings.update { it.copy(minAutoCheckChars = 0) }
            startInput("  \n ")
            advance(COMPOSING_MS)
            controller.onManualCheck()
            advance(0)

            assertEquals(emptyList<CheckRequest>(), gateway.requests)
        }

    @Test
    fun `moving the caret keeps the running debounce and the matches`() =
        controllerTest {
            startInput("I saw teh cat")
            advance(COMPOSING_MS - 1)
            moveCaret(3)
            advance(1)
            assertEquals(listOf("teh"), readyMatches.map { it.originalText })

            val before = ui
            moveCaret(5)
            advance(COMPOSING_MS)

            assertEquals(before, ui)
            assertEquals(1, gateway.requests.size)
        }

    @Test
    fun `matches follow the window when text is inserted before it`() =
        controllerTest {
            startChecked("I saw teh cat")
            bridge.codeUnitsBeforeDocument = 50
            controller.onSelectionUpdated()
            advance(0)

            assertEquals(
                listOf(typo("teh", start = 6, left = "I saw ", right = " cat", documentOffset = 50)),
                readyMatches,
            )
        }

    @Test
    fun `an edit cancels the running check and hides the overlay until the new text is checked`() =
        controllerTest {
            gateway.delayMs = 5_000
            startInput("I saw teh cat")
            advance(COMPOSING_MS + 1_000)
            assertEquals(SessionUiState.Checking, ui)

            gateway.delayMs = 0
            type("I saw the cta")
            assertEquals(listOf("check"), gateway.cancelled)
            assertEquals(FsmState.DEBOUNCING, state)
            assertEquals(SessionUiState.Hidden, ui)

            advance(COMPOSING_MS)
            assertEquals(listOf("cta"), readyMatches.map { it.originalText })
        }

    @Test
    fun `each edit restarts the debounce and hides outdated matches`() =
        controllerTest {
            startChecked("I saw teh cat")
            type("I saw teh cat t")
            assertEquals(SessionUiState.Hidden, ui)
            advance(COMPOSING_MS - 1)
            type("I saw teh cat to")
            advance(COMPOSING_MS - 1)
            assertEquals(1, gateway.requests.size)

            advance(1)
            assertEquals("I saw teh cat to", gateway.requests.last().rawText)
        }

    @Test
    fun `selection updates during a read are answered by one more read`() =
        controllerTest {
            bridge.readDelayMs = 100
            startInput("I saw teh")
            repeat(5) { controller.onSelectionUpdated() }
            bridge.show("I saw teh cat")
            advance(100)
            assertEquals(2, bridge.reads)

            advance(100 + COMPOSING_MS)
            assertEquals(2, bridge.reads)
            assertEquals(listOf("I saw teh cat"), gateway.requests.map { it.rawText })
        }

    @Test
    fun `an editor that does not answer changes nothing until it does`() =
        controllerTest {
            startChecked("I saw teh cat")
            val before = ui
            bridge.readable = false
            type("I saw teh cat and cta")
            assertEquals(before, ui)

            controller.onManualCheck()
            advance(0)
            assertEquals(listOf("teh"), readyMatches.map { it.originalText })

            bridge.readable = true
            controller.onSelectionUpdated()
            advance(COMPOSING_MS)
            assertEquals(listOf("teh", "cta"), readyMatches.map { it.originalText })
        }

    // Reusing the last check

    @Test
    fun `text that was edited and reverted is not sent again`() =
        controllerTest {
            startChecked("I saw teh cat")
            val before = ui
            type("I saw teh cats")
            type("I saw teh cat")
            advance(COMPOSING_MS)

            assertEquals(before, ui)
            assertEquals(1, gateway.requests.size)
            assertNull(traces.snapshot().last().httpStatus)
        }

    @Test
    fun `reused matches are placed in the window that was read last`() =
        controllerTest {
            // Only the last paragraph is sent, whatever part of the first one the read window covers.
            val document = "x".repeat(3_000) + "\nI saw teh cat"
            startChecked(document)
            val before = readyMatches.single()
            moveCaret(document.length - 4)
            advance(COMPOSING_MS)

            assertEquals(listOf("I saw teh cat"), gateway.requests.map { it.rawText })
            val after = readyMatches.single()
            assertEquals(3_007 to 3_010, before.absStart to before.absEnd)
            assertEquals(3_007 to 3_010, after.absStart to after.absEnd)
            assertEquals(before.windowStart + 4, after.windowStart)
            assertEquals(before.windowEnd + 4, after.windowEnd)
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("checkInputChanges")
    fun `unchanged text is only sent again when the server could answer differently`(
        case: String,
        expectedRequests: Int,
        change: Fixture.() -> Unit,
    ) = controllerTest {
        startChecked("I saw teh cat")
        change()
        advance(0)
        controller.onManualCheck()
        advance(0)

        assertEquals(expectedRequests, gateway.requests.size)
    }

    // Manual checking

    @Test
    fun `a manual check starts at once and confirms briefly that nothing was found`() =
        controllerTest {
            startInput("Hey")
            controller.onManualCheck()
            advance(0)
            assertEquals(listOf("Hey"), gateway.requests.map { it.rawText })
            assertEquals(SessionUiState.AllClear(undoAvailable = false), ui)

            advance(1_499)
            assertEquals(SessionUiState.AllClear(undoAvailable = false), ui)
            advance(1)
            assertEquals(SessionUiState.Hidden, ui)
            assertEquals(FsmState.READY, state)
        }

    @Test
    fun `a manual check requested during a read survives later selection updates`() =
        controllerTest {
            bridge.readDelayMs = 100
            startInput("Hey")
            controller.onManualCheck()
            controller.onSelectionUpdated()
            advance(200)

            assertEquals(listOf("Hey"), gateway.requests.map { it.rawText })
            assertEquals(SessionUiState.AllClear(undoAvailable = false), ui)
        }

    @Test
    fun `an edit ends the confirmation of a manual check`() =
        controllerTest {
            startInput("I saw the cat")
            controller.onManualCheck()
            advance(0)
            type("I saw the cats")
            assertEquals(SessionUiState.Hidden, ui)

            advance(COMPOSING_MS)
            assertEquals(FsmState.READY, state)
            assertEquals(SessionUiState.Hidden, ui)
        }

    @Test
    fun `manual mode waits for a tap and gives up when idle`() =
        controllerTest {
            preferences.settings.update { it.copy(checkMode = CheckMode.MANUAL) }
            startInput("I saw teh cat")
            advance(30_000)
            assertEquals(SessionUiState.ManualPrompt, ui)
            assertEquals(emptyList<CheckRequest>(), gateway.requests)

            controller.onManualCheck()
            advance(0)
            assertEquals(listOf("teh"), readyMatches.map { it.originalText })

            type("I saw teh cats")
            assertEquals(SessionUiState.ManualPrompt, ui)
            advance(IDLE_MS)
            assertEquals(SessionUiState.Hidden, ui)
            assertEquals(1, gateway.requests.size)
        }

    @ParameterizedTest
    @ValueSource(strings = ["", " \n", "abcd"])
    fun `manual mode does not prompt for text below the minimum length`(text: String) =
        controllerTest {
            preferences.settings.update { it.copy(checkMode = CheckMode.MANUAL) }
            startInput(text)

            assertEquals(SessionUiState.Hidden, ui)
        }

    // Session lifecycle

    @ParameterizedTest(name = "{0} while {1}")
    @MethodSource("exits")
    fun `leaving a session releases the text and stops all work`(
        exit: Exit,
        stage: Stage,
    ) = controllerTest {
        stage.reach(this)
        assertFalse(controller.isVolatileMemoryEmpty())

        exit.leave(this)
        advance(0)
        val requests = gateway.requests.size

        assertEquals(listOfNotNull(stage.runningCall), bridge.cancelled + gateway.cancelled)
        assertTrue(controller.isVolatileMemoryEmpty())
        assertEquals(SessionUiState.Hidden, ui)
        assertEquals(exit.expected, state)
        assertNull(controller.diagnostics.value.sessionId)
        assertNull(controller.diagnostics.value.activePackage)

        advance(300_000)
        assertTrue(controller.isVolatileMemoryEmpty())
        assertEquals(exit.expected, state)
        assertEquals(requests, gateway.requests.size)
    }

    @ParameterizedTest
    @EnumSource(Exit::class)
    fun `only an idle field starts again when the user types on`(exit: Exit) =
        controllerTest {
            startChecked("I saw teh cat")
            val firstSession = controller.diagnostics.value.sessionId
            exit.leave(this)
            advance(0)
            type("I saw teh cat now")
            advance(COMPOSING_MS)

            if (exit == Exit.IDLE) {
                assertEquals(listOf("teh"), readyMatches.map { it.originalText })
                assertNotEquals(firstSession, controller.diagnostics.value.sessionId)
            } else {
                assertEquals(1, gateway.requests.size)
                assertTrue(controller.isVolatileMemoryEmpty())
            }
        }

    @Test
    fun `an idle field is inspected again before it is read again`() =
        controllerTest {
            startChecked("I saw teh cat")
            advance(IDLE_MS)
            val reads = bridge.reads
            nodeSensitive = true
            type("hunter2")

            assertEquals(FsmState.EXCLUDED, state)
            assertEquals(GateVerdict.DENIED_NODE_SENSITIVE, controller.diagnostics.value.lastGateVerdict)
            assertEquals(1, allowedFields)
            assertEquals(reads, bridge.reads)
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("activities")
    fun `any activity postpones the idle limit`(
        case: String,
        act: Fixture.() -> Unit,
    ) = controllerTest {
        startChecked("I saw teh cat, a cta")
        advance(IDLE_MS - COMPOSING_MS - 1)
        act()
        advance(IDLE_MS - 1)
        assertEquals("cta", readyMatches.last().originalText)

        advance(1)
        assertEquals(FsmState.IDLE, state)
        assertTrue(controller.isVolatileMemoryEmpty())
    }

    @Test
    fun `a result that was already queued when the session ended is dropped`() =
        controllerTest {
            gateway.delayMs = 100
            startInput("I saw teh cat")
            advance(COMPOSING_MS)
            scope.advanceTimeBy(100)
            controller.onFinishInput()
            advance(0)

            assertEquals(emptyList<String>(), gateway.cancelled)
            assertTrue(controller.isVolatileMemoryEmpty())
            assertEquals(FsmState.IDLE, state)
        }

    @Test
    fun `a debounce that was already over when the session ended starts no check`() =
        controllerTest {
            startInput("I saw teh cat")
            scope.advanceTimeBy(COMPOSING_MS)
            controller.onFinishInput()
            advance(0)

            assertEquals(emptyList<CheckRequest>(), gateway.requests)
            assertEquals(FsmState.IDLE, state)
        }

    @Test
    fun `a result that arrives together with an edit is dropped`() =
        controllerTest {
            gateway.delayMs = 100
            startInput("I saw teh cat")
            startReadThatEndsWithTheCheck("I saw the cat") { onSelectionUpdated() }

            assertEquals(1, gateway.requests.size)
            assertEquals(emptyList<String>(), gateway.cancelled)
            assertEquals(FsmState.DEBOUNCING, state)
            assertEquals(SessionUiState.Hidden, ui)
        }

    @Test
    fun `a result that arrives together with a newer check is dropped`() =
        controllerTest {
            gateway.delayMs = 100
            startInput("I saw teh cat")
            startReadThatEndsWithTheCheck("I saw teh cat") { onManualCheck() }

            assertEquals(2, gateway.requests.size)
            assertEquals(emptyList<String>(), gateway.cancelled)
            assertEquals(SessionUiState.Checking, ui)
        }

    @Test
    fun `a result that arrives together with a moved read window is dropped`() =
        controllerTest {
            val text = "A cta here.\n" + "x".repeat(2_500) + "\nI saw teh cat"
            gateway.delayMs = 100
            startInput(text)
            startReadThatEndsWithTheCheck(text, caret = 1_500) { onSelectionUpdated() }
            assertEquals(FsmState.DEBOUNCING, state)

            advance(COMPOSING_MS + gateway.delayMs)
            assertEquals(listOf("cta" to 2, "teh" to 2_519), readyMatches.map { it.originalText to it.absStart })
        }

    /** The read starts before the check does, so its result is queued first when both end at the same time. */
    private fun Fixture.startReadThatEndsWithTheCheck(
        text: String,
        caret: Int = text.length,
        read: SessionController.() -> Unit,
    ) {
        advance(COMPOSING_MS - 50)
        bridge.show(text, caret)
        bridge.readDelayMs = 50 + gateway.delayMs
        controller.read()
        advance(50 + gateway.delayMs)
    }

    @Test
    fun `a dismissed field stays dismissed until another input starts`() =
        controllerTest {
            startChecked("I saw teh cat")
            controller.onSwipeDismiss()
            restartInput()
            controller.onSelectionUpdated()
            controller.onManualCheck()
            advance(COMPOSING_MS)
            assertEquals(FsmState.EXCLUDED, state)
            assertEquals(1, gateway.requests.size)

            startChecked("I saw teh cat")
            assertEquals(listOf("teh"), readyMatches.map { it.originalText })
        }

    @Test
    fun `a dismissal does not extend to another field`() =
        controllerTest {
            preferences.allow("com.mail")
            startChecked("I saw teh cat")
            controller.onSwipeDismiss()
            controller.onStartInput(CHAT.copy(packageName = "com.mail"), restarting = true, ::allowReading) { false }
            advance(COMPOSING_MS)

            assertEquals(listOf("teh"), readyMatches.map { it.originalText })
        }

    @Test
    fun `a restart of the same field keeps the session with its cards and undo`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            apply("teh", "the")
            val session = controller.diagnostics.value.sessionId
            val before = ui
            restartInput()
            assertEquals(before, ui)
            assertEquals(session, controller.diagnostics.value.sessionId)
            assertEquals(2, allowedFields)

            bridge.show("I saw the cat, a cta and teh dog")
            restartInput()
            advance(COMPOSING_MS)
            assertEquals(listOf("cta", "teh"), readyMatches.map { it.originalText })
            assertEquals(session, controller.diagnostics.value.sessionId)
        }

    @Test
    fun `a restart onto a sensitive field ends the session`() =
        controllerTest {
            startChecked("I saw teh cat")
            val reads = bridge.reads
            nodeSensitive = true
            restartInput()

            assertEquals(1, allowedFields)
            assertEquals(FsmState.EXCLUDED, state)
            assertTrue(controller.isVolatileMemoryEmpty())
            assertEquals(reads, bridge.reads)
        }

    @ParameterizedTest(name = "restarting: {0}, same field: {1}")
    @CsvSource("false, true", "true, false")
    fun `a new input starts a new session`(
        restarting: Boolean,
        sameField: Boolean,
    ) = controllerTest {
        startChecked("I saw teh cat, a cta")
        controller.onIgnoreOnce(readyMatches.first().id)
        controller.onSelectLanguage("fr")
        advance(0)
        assertEquals(listOf("cta"), readyMatches.map { it.originalText })
        val firstSession = controller.diagnostics.value.sessionId

        val context = if (sameField) CHAT else CHAT.copy(packageName = "com.mail")
        preferences.allow("com.mail")
        controller.onStartInput(context, restarting, ::allowReading) { false }
        advance(0)
        assertEquals(SessionUiState.Hidden, ui)
        assertNotEquals(firstSession, controller.diagnostics.value.sessionId)

        advance(COMPOSING_MS)
        assertEquals(listOf("teh", "cta"), readyMatches.map { it.originalText })
        assertEquals("auto", (ui as SessionUiState.Ready).activeLanguage)
    }

    @Test
    fun `commands without a session are ignored`() =
        controllerTest {
            controller.onSelectionUpdated()
            controller.onManualCheck()
            controller.onApplyReplacement("TEH:6:9", "the")
            controller.onUndo()
            controller.onSelectLanguage("fr")
            controller.onIgnoreOnce("TEH:6:9")
            controller.onAddToDictionary("TEH:6:9")
            controller.onDisableRule("TEH:6:9", onlyThisApp = false)
            controller.onSwipeDismiss()
            controller.onRetry()
            controller.onForceReadOnlyToggled(true)
            controller.onFinishInput()
            advance(IDLE_MS)

            assertEquals(FsmState.IDLE, state)
            assertEquals(0, bridge.reads)
            assertEquals(emptyList<TraceEvent>(), traces.snapshot())
            assertEquals(emptyList<String>(), preferences.writes)
        }

    // Replacing text

    @Test
    fun `an applied correction moves the other cards and can be undone`() =
        controllerTest {
            startChecked("A cta saw teh dog, a cta")
            moveCaret(11)
            apply("teh", "their")

            assertEquals("A cta saw their dog, a cta", bridge.document)
            assertEquals(listOf(Edit("teh", 10, "their", originalCaretAbs = 11)), bridge.edits)
            assertEquals(
                SessionUiState.Ready(
                    matches =
                        listOf(
                            typo("cta", start = 2, left = "A ", right = " saw their dog, a cta"),
                            typo("cta", start = 23, left = "A cta saw their dog, a ", right = ""),
                        ),
                    activeLanguage = "auto",
                    languageOptions = listOf("auto", "en-US"),
                    undoAvailable = true,
                ),
                ui,
            )
            advance(COMPOSING_MS)
            assertEquals(1, gateway.requests.size)
            assertEquals(EditOutcome.APPLIED_VERIFIED, controller.diagnostics.value.lastEditOutcome)
            assertEquals(EditOutcome.APPLIED_VERIFIED, traces.snapshot().single { it.editOutcome != null }.editOutcome)
        }

    @Test
    fun `after the last correction the undo stays until the text changes`() =
        controllerTest {
            startChecked("I saw teh cat")
            apply("teh", "the")
            advance(30_000)
            assertEquals(SessionUiState.AllClear(undoAvailable = true), ui)
            assertEquals(FsmState.READY, state)

            type("I saw the cats")
            assertEquals(SessionUiState.Hidden, ui)
            advance(COMPOSING_MS)
            assertEquals(SessionUiState.Hidden, ui)
        }

    @Test
    fun `emptying the field drops the cards and the undo at once`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            apply("teh", "the")
            type("")
            assertEquals(SessionUiState.Hidden, ui)

            advance(30_000)
            assertEquals(SessionUiState.Hidden, ui)
            assertEquals(1, gateway.requests.size)
        }

    @Test
    fun `emptying the field forgets what the last check found`() =
        controllerTest {
            startChecked("I saw teh cat")
            type("")
            type("I saw teh cat")
            advance(COMPOSING_MS)

            assertEquals(listOf("teh"), readyMatches.map { it.originalText })
            assertEquals(2, gateway.requests.size)
        }

    @ParameterizedTest(name = "teh -> \"{0}\", caret at {1}, {2} code units behind the text")
    @CsvSource(
        // The caret is at the end of the document.
        "their, 3022, 0, 3020",
        "a, 3022, 0, 3016",
        // The window is cut on both sides, and the correction is before or behind the caret.
        "their, 3500, 3000, 3020",
        "a, 3500, 3000, 3016",
        "their, 3002, 3000, 3020",
        "a, 3002, 3000, 3016",
    )
    fun `a correction in a long document keeps the cards and the undo without another check`(
        replacement: String,
        caret: Int,
        codeUnitsBehind: Int,
        expectedStart: Int,
    ) = controllerTest {
        val document = "x".repeat(3_000) + "\nI saw teh cat, a cta " + "y".repeat(codeUnitsBehind)
        startChecked(document, caret)
        val before = ui
        apply("teh", replacement)
        advance(COMPOSING_MS)

        val ready = ui as SessionUiState.Ready
        assertEquals(listOf("cta" to expectedStart), ready.matches.map { it.originalText to it.absStart })
        assertTrue(ready.undoAvailable)

        controller.onUndo()
        advance(0)
        assertEquals(document, bridge.document)
        assertEquals(before, ui)
        assertEquals(1, gateway.requests.size)
    }

    @Test
    fun `a correction keeps the cards and the undo although the editor does not answer after it`() =
        controllerTest {
            startChecked("x".repeat(3_000) + "\nI saw teh cat, a cta")
            bridge.readable = false
            apply("teh", "their")
            bridge.readable = true
            controller.onSelectionUpdated()
            advance(COMPOSING_MS)

            assertEquals(
                listOf("cta" to "xxxx\nI saw their cat, a "),
                readyMatches.map { it.originalText to it.leftContext },
            )
            assertTrue((ui as SessionUiState.Ready).undoAvailable)
            assertEquals(1, gateway.requests.size)
        }

    @Test
    fun `a garbled correction keeps the cards although the editor does not answer after it`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            bridge.outcome = EditOutcome.PARTIAL_OR_OFFSET_MISMATCH
            bridge.afterEdit = { bridge.show("I saw the teh cat, a cta") }
            bridge.readable = false
            apply("teh", "the")
            bridge.readable = true
            controller.onSelectionUpdated()
            advance(0)

            val card = ui as SessionUiState.ReadOnlyFallback
            assertEquals(listOf("teh", "cta"), card.matches.map { it.originalText })
            assertEquals("I saw teh cat, a cta", card.preEditRecoveryText)
        }

    @Test
    fun `moving the caret in a long document keeps the cards and the undo usable`() =
        controllerTest {
            val document = "x".repeat(3_000) + "\nI saw teh cat, a cta"
            startChecked(document)
            apply("teh", "the")
            val before = ui as SessionUiState.Ready
            moveCaret(document.length - 4)

            val after = ui as SessionUiState.Ready
            assertEquals(before.matches.map { it.absStart }, after.matches.map { it.absStart })
            assertEquals(before.matches.single().windowStart + 4, after.matches.single().windowStart)
            assertTrue(after.undoAvailable)
            apply("cta", "cat")
            assertEquals(SessionUiState.AllClear(undoAvailable = true), ui)

            advance(COMPOSING_MS)
            assertEquals(SessionUiState.AllClear(undoAvailable = true), ui)
            controller.onUndo()
            advance(0)
            assertEquals("I saw the cat, a cta", bridge.document.takeLast(20))
        }

    @Test
    fun `text that a moved caret brings into the window is checked`() =
        controllerTest {
            startChecked("A cta here.\n" + "x".repeat(2_500) + "\nI saw teh cat")
            assertEquals(listOf("teh"), readyMatches.map { it.originalText })
            moveCaret(1_500)
            assertEquals(listOf("teh"), readyMatches.map { it.originalText })

            advance(COMPOSING_MS)
            assertEquals(listOf("cta" to 2, "teh" to 2_519), readyMatches.map { it.originalText to it.absStart })
        }

    @Test
    fun `an undo is only offered while its text is within reach`() =
        controllerTest {
            val document = "x".repeat(5_000) + "\nI saw teh cat"
            startChecked(document)
            apply("teh", "the")
            moveCaret(document.length - 2_500)
            assertEquals(SessionUiState.Hidden, ui)

            moveCaret(document.length)
            assertEquals(SessionUiState.AllClear(undoAvailable = true), ui)
        }

    @Test
    fun `moving the caret within the checked paragraphs does not disturb the running check`() =
        controllerTest {
            val document = "x".repeat(3_000) + "\nI saw teh cat"
            gateway.delayMs = 5_000
            startChecked(document)
            moveCaret(document.length - 4)
            advance(5_000)

            assertEquals(1, gateway.requests.size)
            assertEquals(emptyList<String>(), gateway.cancelled)
            assertEquals(
                listOf(typo("teh", 1_997, "x".repeat(17) + "\nI saw ", " cat", documentOffset = 1_010)),
                readyMatches,
            )
        }

    @Test
    fun `a check of paragraphs that the moved caret has left is replaced`() =
        controllerTest {
            gateway.delayMs = 5_000
            startChecked("A cta here.\n" + "x".repeat(2_500) + "\nI saw teh cat")
            moveCaret(1_500)
            assertEquals(listOf("check"), gateway.cancelled)

            advance(COMPOSING_MS + 5_000)
            assertEquals(listOf("cta" to 2, "teh" to 2_519), readyMatches.map { it.originalText to it.absStart })
        }

    @Test
    fun `a check that falls due during a correction waits for the corrected text`() =
        controllerTest {
            startChecked("A cta here.\n" + "x".repeat(2_500) + "\nI saw teh cat")
            moveCaret(1_500)
            bridge.editDelayMs = 2 * COMPOSING_MS
            apply("teh", "the")
            advance(COMPOSING_MS)
            assertEquals(1, gateway.requests.size)

            advance(COMPOSING_MS)
            assertEquals(bridge.document, gateway.requests.last().rawText)
            assertEquals(listOf("cta"), readyMatches.map { it.originalText })
            assertTrue((ui as SessionUiState.Ready).undoAvailable)
        }

    @Test
    fun `manual mode offers to check the text that a moved caret brings into the window`() =
        controllerTest {
            preferences.settings.update { it.copy(checkMode = CheckMode.MANUAL) }
            startInput("A cta here.\n" + "x".repeat(2_500) + "\nI saw the cat")
            controller.onManualCheck()
            advance(0)
            assertEquals(SessionUiState.AllClear(undoAvailable = false), ui)
            moveCaret(1_500)

            assertEquals(SessionUiState.ManualPrompt, ui)
        }

    @Test
    fun `cards that leave a sliding read window are dropped`() =
        controllerTest {
            // The first typo is at the very start of the window, which the longer correction moves along.
            startChecked("cta I saw teh cat " + "y".repeat(3_000), caret = 2_000)
            assertEquals(listOf("cta", "teh"), readyMatches.map { it.originalText })
            apply("teh", "their")

            assertEquals(SessionUiState.AllClear(undoAvailable = true), ui)
        }

    @ParameterizedTest(name = "after {0} code units: \"{1}\"")
    @CsvSource(
        "0, I saw the cat and a cta",
        "3000, I saw the cat and a cta",
        "3000, I saw the cta",
        "3000, I saw the cta cat",
        "3000, I saw the",
    )
    fun `text the user changed right after a correction is checked again`(
        codeUnitsBefore: Int,
        text: String,
    ) = controllerTest {
        val before = "x".repeat(codeUnitsBefore) + "\n"
        startChecked(before + "I saw teh cat")
        bridge.afterEdit = { bridge.show(before + text) }
        apply("teh", "the")
        assertEquals(SessionUiState.Hidden, ui)

        advance(COMPOSING_MS)
        assertEquals(2, gateway.requests.size)
        assertEquals(
            text,
            gateway.requests
                .last()
                .rawText
                .trimStart(),
        )
        assertEquals(if ("cta" in text) SessionUiState.Ready::class else SessionUiState.Hidden::class, ui::class)
    }

    @Test
    fun `selection updates during an edit wait until it is finished`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            val reads = bridge.reads
            bridge.editDelayMs = 200
            apply("teh", "the")
            repeat(3) { controller.onSelectionUpdated() }
            advance(199)
            assertEquals(reads, bridge.reads)

            advance(1)
            assertEquals(listOf("cta"), readyMatches.map { it.originalText })
            assertTrue((ui as SessionUiState.Ready).undoAvailable)
        }

    @Test
    fun `text read before an edit is not mistaken for an edit by the user`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            bridge.readDelayMs = 100
            bridge.editDelayMs = 50
            controller.onSelectionUpdated()
            advance(0)
            apply("teh", "the")
            advance(300)

            assertEquals(listOf("cta"), readyMatches.map { it.originalText })
            assertTrue((ui as SessionUiState.Ready).undoAvailable)
        }

    @Test
    fun `text read halfway through an edit is not mistaken for an edit by the user`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            bridge.readDelayMs = 50
            bridge.editDelayMs = 100
            type("I saw  cat, a cta")
            bridge.show("I saw teh cat, a cta")
            apply("teh", "the")
            advance(300)

            assertEquals(listOf("cta"), readyMatches.map { it.originalText })
        }

    @Test
    fun `a second correction is ignored while one is running`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            bridge.editDelayMs = 200
            val (first, second) = readyMatches
            controller.onApplyReplacement(first.id, "the")
            controller.onApplyReplacement(second.id, "cat")
            controller.onUndo()
            advance(200)

            assertEquals(listOf("teh"), bridge.edits.map { it.original })
        }

    @ParameterizedTest
    @EnumSource(
        names = ["NO_OP_IGNORED", "PARTIAL_OR_OFFSET_MISMATCH"],
    )
    fun `an editor that cannot be written to is only read from then on`(outcome: EditOutcome) =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            apply("teh", "the")
            bridge.outcome = outcome
            apply("cta", "cat")

            val recovery = "I saw the cat, a cta".takeIf { outcome == EditOutcome.PARTIAL_OR_OFFSET_MISMATCH }
            val card = ui as SessionUiState.ReadOnlyFallback
            assertEquals(listOf("cta"), card.matches.map { it.originalText })
            assertEquals(recovery, card.preEditRecoveryText)

            bridge.outcome = EditOutcome.APPLIED_VERIFIED
            controller.onApplyReplacement(card.matches.single().id, "cat")
            controller.onUndo()
            type("I saw the cat, a cta and teh dog")
            advance(COMPOSING_MS)
            assertEquals(2, bridge.edits.size)
            assertEquals(
                listOf("cta", "teh"),
                (ui as SessionUiState.ReadOnlyFallback).matches.map { it.originalText },
            )
        }

    @Test
    fun `the text before a garbled correction can be copied until the field holds it again`() =
        controllerTest {
            startChecked("I saw teh cat")
            bridge.outcome = EditOutcome.PARTIAL_OR_OFFSET_MISMATCH
            bridge.afterEdit = { bridge.show("the") }
            apply("teh", "the")
            assertEquals("I saw teh cat", recoveryText)

            type("th")
            assertEquals("I saw teh cat", recoveryText)
            advance(COMPOSING_MS)
            assertEquals("I saw teh cat", recoveryText)

            type("I saw teh cat")
            advance(COMPOSING_MS)
            assertNull(recoveryText)
            assertEquals(1, (ui as SessionUiState.ReadOnlyFallback).matches.size)
        }

    @Test
    fun `the text before a garbled correction survives an emptied field until the message is gone`() =
        controllerTest {
            startChecked("I saw teh cat")
            bridge.outcome = EditOutcome.PARTIAL_OR_OFFSET_MISMATCH
            bridge.afterEdit = { bridge.show("") }
            apply("teh", "the")
            assertEquals("I saw teh cat", recoveryText)
            controller.onSelectLanguage("fr")
            advance(0)
            assertEquals("I saw teh cat", recoveryText)

            type("New")
            type("")
            assertEquals(SessionUiState.Hidden, ui)
        }

    @ParameterizedTest
    @EnumSource(
        names =
            [
                "COMPOSING_LOCKED",
                "SELECTION_NOT_CONFIRMED",
                "UNSAFE_BOUNDARY_ABORTED",
                "OFFSET_UNKNOWN_MINUS_ONE",
            ],
    )
    fun `a correction that cannot be written is offered for copying`(outcome: EditOutcome) =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            bridge.outcome = outcome
            apply("teh", "the")
            val (teh, cta) = readyMatches
            assertEquals(null to null, teh.absStart to teh.absEnd)
            assertEquals(17 to 20, cta.absStart to cta.absEnd)

            bridge.outcome = EditOutcome.APPLIED_VERIFIED
            controller.onApplyReplacement(teh.id, "the")
            advance(0)
            assertEquals(1, bridge.edits.size)

            bridge.codeUnitsBeforeDocument = 10
            controller.onSelectionUpdated()
            advance(0)
            assertEquals(listOf(null, 27), readyMatches.map { it.absStart })
        }

    @Test
    fun `a correction for outdated text leads to a new check at once`() =
        controllerTest {
            startChecked("I saw teh cat")
            bridge.show("So I saw teh cta")
            bridge.outcome = EditOutcome.STALE_ABORTED
            apply("teh", "the")

            assertEquals(listOf("teh", "cta"), readyMatches.map { it.originalText })
            assertEquals(2, gateway.requests.size)

            bridge.show("So I saw the cat")
            apply("teh", "the")
            assertEquals(SessionUiState.AllClear(undoAvailable = false), ui)
        }

    @ParameterizedTest
    @EnumSource(names = ["CONNECTION_LOST", "SURROUNDING_TEXT_NULL"])
    fun `a correction that did not reach the editor changes nothing`(outcome: EditOutcome) =
        controllerTest {
            startChecked("I saw teh cat")
            val before = ui
            bridge.outcome = outcome
            apply("teh", "the")

            assertEquals(before, ui)
            assertEquals(FsmState.READY, state)
            assertEquals(outcome, controller.diagnostics.value.lastEditOutcome)
            assertEquals(outcome, traces.snapshot().last().editOutcome)
        }

    @Test
    fun `a correction whose connection broke is not applied again before the text was read`() =
        controllerTest {
            startChecked("I saw teh cat")
            bridge.outcome = EditOutcome.CONNECTION_LOST
            bridge.readDelayMs = 100
            apply("teh", "teh,")
            apply("teh", "teh,")
            assertEquals(1, bridge.edits.size)

            advance(100)
            apply("teh", "the")

            assertEquals(2, bridge.edits.size)
        }

    @Test
    fun `a read that began before the connection broke does not allow another correction`() =
        controllerTest {
            startChecked("I saw teh cat")
            bridge.outcome = EditOutcome.CONNECTION_LOST
            bridge.readDelayMs = 100
            controller.onSelectionUpdated()
            apply("teh", "teh,")
            advance(100)
            apply("teh", "teh,")
            assertEquals(1, bridge.edits.size)

            advance(100)
            apply("teh", "the")

            assertEquals(2, bridge.edits.size)
        }

    // Undo

    @Test
    fun `undo restores the text and its cards at once, also of a text too short for automatic checks`() =
        controllerTest {
            startInput("teh")
            controller.onManualCheck()
            advance(0)
            val before = ui
            apply("teh", "their")
            controller.onUndo()
            advance(0)

            assertEquals("teh", bridge.document)
            assertEquals(before, ui)
            assertEquals(1, gateway.requests.size)
        }

    @Test
    fun `undo checks the text at once when the last result no longer applies`() =
        controllerTest {
            startChecked("I saw teh cat")
            apply("teh", "the")
            preferences.settings.update { it.copy(languageConfig = LanguageConfig(motherTongue = "fr")) }
            gateway.delayMs = 100
            controller.onUndo()
            advance(0)
            assertEquals(SessionUiState.Checking, ui)
            assertEquals("I saw teh cat", gateway.requests.last().rawText)

            advance(100)
            assertEquals(false, (ui as SessionUiState.Ready).undoAvailable)
        }

    @Test
    fun `an undo that no longer fits the text is withdrawn`() =
        controllerTest {
            startChecked("I saw teh cat")
            apply("teh", "the")
            bridge.outcome = EditOutcome.STALE_ABORTED
            controller.onUndo()
            advance(0)
            assertEquals(SessionUiState.AllClear(undoAvailable = false), ui)

            controller.onUndo()
            advance(0)
            assertEquals(2, bridge.edits.size)
        }

    @Test
    fun `an undo that could not be written can be tried again`() =
        controllerTest {
            startChecked("I saw teh cat")
            apply("teh", "the")
            bridge.outcome = EditOutcome.SELECTION_NOT_CONFIRMED
            controller.onUndo()
            advance(0)
            assertEquals(SessionUiState.AllClear(undoAvailable = true), ui)

            bridge.outcome = EditOutcome.APPLIED_VERIFIED
            controller.onUndo()
            advance(0)
            assertEquals("I saw teh cat", bridge.document)
        }

    // Read-only editors

    @Test
    fun `an editor without document offsets gets cards for copying only`() =
        controllerTest {
            bridge.reportsOffsets = false
            startChecked("I saw teh cat")

            val card = ui as SessionUiState.ReadOnlyFallback
            assertEquals(
                listOf(typo("teh", start = 6, left = "I saw ", right = " cat").copy(absStart = null, absEnd = null)),
                card.matches,
            )
            assertNull(card.preEditRecoveryText)
            assertEquals(EditOutcome.OFFSET_UNKNOWN_MINUS_ONE, traces.snapshot().last().editOutcome)
            controller.onApplyReplacement(card.matches.single().id, "the")
            advance(0)
            assertEquals(emptyList<Edit>(), bridge.edits)

            bridge.reportsOffsets = true
            controller.onSelectionUpdated()
            advance(0)
            assertEquals(listOf(6), readyMatches.map { it.absStart })
        }

    @Test
    fun `an app can be switched to read-only and back`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            apply("teh", "the")
            controller.onForceReadOnlyToggled(true)
            advance(0)
            val card = ui as SessionUiState.ReadOnlyFallback
            controller.onApplyReplacement(card.matches.single().id, "cat")
            controller.onUndo()
            advance(0)
            assertEquals(1, bridge.edits.size)

            controller.onForceReadOnlyToggled(false)
            advance(0)
            assertTrue((ui as SessionUiState.Ready).undoAvailable)
            assertEquals(listOf("read-only com.chat true", "read-only com.chat false"), preferences.writes)
        }

    @Test
    fun `a read-only app offers no undo after its last card`() =
        controllerTest {
            startChecked("I saw teh cat")
            apply("teh", "the")
            controller.onForceReadOnlyToggled(true)
            advance(0)

            assertEquals(SessionUiState.Hidden, ui)
        }

    // Preferences

    @Test
    fun `a word added to the dictionary disappears without a request and returns with its removal`() =
        controllerTest {
            startChecked("I saw teh cat, a cta")
            controller.onAddToDictionary(readyMatches.first().id)
            advance(0)
            assertEquals(listOf("cta"), readyMatches.map { it.originalText })
            assertEquals(listOf("add teh, case sensitive: false, language: null"), preferences.writes)

            preferences.dictionary.value = emptyList()
            advance(0)
            assertEquals(listOf("teh", "cta"), readyMatches.map { it.originalText })
            assertEquals(1, gateway.requests.size)
        }

    @ParameterizedTest(name = "{0}")
    @CsvSource("de-DE, false", "en-US, false", "fr, true")
    fun `a dictionary word counts in the active and in the detected language only`(
        languageTag: String,
        shown: Boolean,
    ) = controllerTest {
        preferences.policies.value =
            mapOf("com.chat" to AppPolicyEntry("com.chat", true, false, "de-DE", casualChatPreset = false))
        startChecked("I saw teh cat, a cta")
        preferences.dictionary.value = listOf(DictionaryEntry(1, "teh", "teh", languageTag, false, 0))
        advance(0)

        assertEquals(if (shown) listOf("teh", "cta") else listOf("cta"), readyMatches.map { it.originalText })
        assertEquals(1, gateway.requests.size)
    }

    @ParameterizedTest
    @CsvSource("true, com.chat", "false, null")
    fun `a disabled rule disappears without a request`(
        onlyThisApp: Boolean,
        scope: String,
    ) = controllerTest {
        startChecked("I saw teh cat, a cta")
        controller.onDisableRule(readyMatches.first().id, onlyThisApp)
        advance(0)

        assertEquals(listOf("cta"), readyMatches.map { it.originalText })
        assertEquals(listOf("disable TEH in $scope"), preferences.writes)
        assertEquals(1, gateway.requests.size)
    }

    @Test
    fun `an ignored match stays away for the rest of the session`() =
        controllerTest {
            startChecked("I saw teh cat")
            controller.onIgnoreOnce(readyMatches.single().id)
            advance(0)
            assertEquals(SessionUiState.Hidden, ui)

            type("I saw teh cat and teh cta")
            advance(COMPOSING_MS)
            assertEquals(listOf("cta"), readyMatches.map { it.originalText })
        }

    @Test
    fun `choosing a language checks the text again at once`() =
        controllerTest {
            startChecked("I saw teh cat")
            controller.onSelectLanguage("fr")
            advance(0)

            assertEquals(listOf("auto", "fr"), gateway.requests.map { it.language })
            val ready = ui as SessionUiState.Ready
            assertEquals("fr", ready.activeLanguage)
            assertEquals(listOf("auto", "fr", "en-US"), ready.languageOptions)
        }

    @Test
    fun `the app's own language and preset are used`() =
        controllerTest {
            preferences.policies.value =
                mapOf("com.chat" to AppPolicyEntry("com.chat", true, false, "de-DE", casualChatPreset = true))
            startChecked("I saw teh cat")

            assertEquals("de-DE", gateway.requests.single().language)
            assertEquals(listOf("CASING"), gateway.requests.single().disabledCategories)
            assertEquals("de-DE", (ui as SessionUiState.Ready).activeLanguage)
        }

    // Failures

    @ParameterizedTest(name = "{0}")
    @MethodSource("gatewayErrors")
    fun `a failed check is explained`(
        error: GatewayError,
        expected: SessionUiState,
        reasonCode: String,
        httpStatus: Int?,
    ) = controllerTest {
        gateway.error = error
        startChecked("I saw teh cat")

        assertEquals(FsmState.ERROR, state)
        assertEquals(expected, ui)
        val trace = traces.snapshot().last()
        assertEquals(reasonCode to httpStatus, trace.reasonCode to trace.httpStatus)

        moveCaret(3)
        assertEquals(expected, ui)

        gateway.error = null
        type("I saw teh cta")
        assertEquals(FsmState.DEBOUNCING, state)
        advance(COMPOSING_MS)
        assertEquals(listOf("teh", "cta"), readyMatches.map { it.originalText })
    }

    @Test
    fun `retry resets the backend protection and checks at once`() =
        controllerTest {
            gateway.error = GatewayError.CircuitOpen
            startChecked("I saw teh cat")
            manualRetry = { gateway.error = null }
            controller.onRetry()
            advance(0)

            assertEquals(listOf("teh"), readyMatches.map { it.originalText })
        }

    @ParameterizedTest(name = "Retry-After: {0}")
    @CsvSource(", 60", "30, 30")
    fun `a throttled check is repeated when the cooldown is over`(
        retryAfterSeconds: Long?,
        expectedSeconds: Long,
    ) = controllerTest {
        gateway.error = GatewayError.RateLimited(retryAfterSeconds)
        startChecked("I saw teh cat")
        gateway.error = null
        // Someone still in the field, or the idle limit would end the session before the default cooldown is over.
        advance(10_000)
        moveCaret(3)
        advance(expectedSeconds * 1_000 - 10_000 - 1)
        assertEquals(SessionUiState.Throttled(expectedSeconds), ui)
        assertEquals(1, gateway.requests.size)

        advance(1)
        assertEquals(listOf("teh"), readyMatches.map { it.originalText })
    }

    @Test
    fun `an edit cancels the cooldown`() =
        controllerTest {
            gateway.error = GatewayError.RateLimited(30)
            startChecked("I saw teh cat")
            gateway.error = null
            advance(29_000)
            type("I saw teh cats")
            advance(1_000)
            assertEquals(1, gateway.requests.size)

            advance(COMPOSING_MS)
            assertEquals(listOf("I saw teh cat", "I saw teh cats"), gateway.requests.map { it.rawText })
        }

    @Test
    fun `moving the caret in a long document does not cut the cooldown short`() =
        controllerTest {
            val document = "x".repeat(3_000) + " I saw teh cat"
            gateway.error = GatewayError.RateLimited(30)
            startChecked(document)
            moveCaret(2_000)
            advance(29_999)
            assertEquals(SessionUiState.Throttled(30), ui)
            assertEquals(1, gateway.requests.size)

            gateway.error = null
            advance(1)
            assertEquals(listOf("teh"), readyMatches.map { it.originalText })
        }

    @Test
    fun `a throttled manual check is repeated as a manual check`() =
        controllerTest {
            gateway.error = GatewayError.RateLimited(5)
            startInput("Hey")
            controller.onManualCheck()
            advance(0)
            gateway.error = null
            advance(5_000)

            assertEquals(SessionUiState.AllClear(undoAvailable = false), ui)
        }

    @ParameterizedTest(name = "Retry-After: {0}")
    @CsvSource("1", "30", "60", "300", "none", nullValues = ["none"])
    fun `waiting for a server that throttles does not postpone the idle limit`(retryAfterSeconds: Long?) =
        controllerTest {
            gateway.error = GatewayError.RateLimited(retryAfterSeconds)
            startChecked("I saw teh cat")
            advance(IDLE_MS - COMPOSING_MS - 1)
            assertFalse(controller.isVolatileMemoryEmpty())

            advance(1)
            assertEquals(FsmState.IDLE, state)
            assertTrue(controller.isVolatileMemoryEmpty())
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("crashes")
    fun `an unexpected exception is shown as a failed check and checking goes on`(
        reasonCode: String,
        crash: Fixture.(Exception) -> Unit,
        recover: Fixture.() -> Unit,
    ) = controllerTest {
        startChecked("I saw teh cat")
        crash(IllegalStateException("I saw teh cat"))
        advance(COMPOSING_MS)

        assertEquals(SessionUiState.OfflineError(retryable = true), ui)
        assertEquals(FsmState.ERROR, state)
        assertEquals(reasonCode, traces.snapshot().last().reasonCode)

        recover()
        controller.onRetry()
        advance(0)
        assertEquals(listOf("teh"), readyMatches.map { it.originalText })
    }

    @Test
    fun `a timeout that leaks out of the backend is a failed check`() =
        controllerTest {
            gateway.failure = { withTimeout(50) { delay(100) } }
            startChecked("I saw teh cat")
            advance(50)

            assertEquals(SessionUiState.OfflineError(retryable = true), ui)
        }

    @Test
    fun `a preference that cannot be saved is reported and leaves the cards alone`() =
        controllerTest {
            startChecked("I saw teh cat")
            val before = ui
            preferences.failure = IllegalStateException("disk full")
            controller.onAddToDictionary(readyMatches.single().id)
            advance(0)

            assertEquals(before, ui)
            assertEquals(1, saveFailures)
            assertEquals("SAVE_FAILED", traces.snapshot().last().reasonCode)
        }

    @Test
    fun `a preference that cannot be saved after the session ended is still reported`() =
        controllerTest {
            startChecked("I saw teh cat")
            preferences.failure = IllegalStateException("disk full")
            controller.onAddToDictionary(readyMatches.single().id)
            controller.onFinishInput()
            advance(0)

            assertEquals(FsmState.IDLE, state)
            assertEquals(1, saveFailures)
            assertEquals("SAVE_FAILED", traces.snapshot().last().reasonCode)
            assertTrue(controller.isVolatileMemoryEmpty())
        }

    enum class Exit(
        val expected: FsmState,
        val leave: Fixture.() -> Unit,
    ) {
        FINISH_INPUT(FsmState.IDLE, { controller.onFinishInput() }),
        SCREEN_OFF(FsmState.IDLE, { controller.onScreenOff() }),
        SERVICE_UNBOUND(FsmState.IDLE, { controller.onServiceUnbound() }),
        IDLE(FsmState.IDLE, { advance(IDLE_MS) }),
        SWIPE_DISMISS(FsmState.EXCLUDED, { controller.onSwipeDismiss() }),
        PAUSED(FsmState.EXCLUDED, { preferences.settings.update { it.copy(globallyPaused = true) } }),
        APP_DISABLED(FsmState.EXCLUDED, { preferences.policies.value = emptyMap() }),
        BACKEND_REMOVED(FsmState.EXCLUDED, { backend.ready.value = false }),
    }

    enum class Stage(
        val reach: Fixture.() -> Unit,
        val runningCall: String? = null,
    ) {
        READING({
            bridge.readDelayMs = 200_000
            startInput("I saw teh cat")
        }, runningCall = "read"),
        DEBOUNCING({ startInput("I saw teh cat") }),
        CHECKING({
            gateway.delayMs = 200_000
            startChecked("I saw teh cat")
        }, runningCall = "check"),
        READY({ startChecked("I saw teh cat") }),
        UNDO_AVAILABLE({
            startChecked("I saw teh cat, a cta")
            apply("teh", "the")
        }),
        EDITING({
            startChecked("I saw teh cat")
            bridge.editDelayMs = 200_000
            apply("teh", "the")
        }, runningCall = "edit"),
        ERROR({
            gateway.error = GatewayError.DnsFailure
            startChecked("I saw teh cat")
        }),
        RECOVERY({
            startChecked("I saw teh cat")
            bridge.outcome = EditOutcome.PARTIAL_OR_OFFSET_MISMATCH
            apply("teh", "the")
        }),
    }

    data class Edit(
        val original: String,
        val absStart: Int,
        val replacement: String,
        val originalCaretAbs: Int?,
    )

    /** An editor of any length that, like the platform, hands out at most 2,000 code units around the caret. */
    class FakeEditor : EditorBridgePort {
        var document = ""
        var caret = 0
        var composing = false
        var reportsOffsets = true
        var codeUnitsBeforeDocument = 0

        var reads = 0
        var readDelayMs = 0L
        var readable = true
        var readFailure: Exception? = null

        val edits = mutableListOf<Edit>()
        val cancelled = mutableListOf<String>()
        var outcome = EditOutcome.APPLIED_VERIFIED
        var editDelayMs = 0L
        var editFailure: Exception? = null
        var afterEdit = {}

        fun show(
            text: String,
            caret: Int = text.length,
        ) {
            document = text
            this.caret = caret
        }

        override suspend fun readSnapshot(
            sessionId: String,
            revision: Long,
        ): TextSnapshot? {
            reads++
            val start = maxOf(0, caret - 2_000)
            val snapshot =
                TextSnapshot(
                    sessionId = sessionId,
                    documentRevision = revision,
                    text = document.substring(start, minOf(document.length, caret + 2_000)),
                    windowAbsoluteOffset = if (reportsOffsets) codeUnitsBeforeDocument + start else -1,
                    selectionStart = caret - start,
                    selectionEnd = caret - start,
                    composingStart = if (composing) 0 else -1,
                    composingEnd = if (composing) caret - start else -1,
                )
            cancelled.recordIfCancelled("read") { delay(readDelayMs) }
            readFailure?.let { throw it }
            return snapshot.takeIf { readable }
        }

        override suspend fun applyReplacement(
            proposal: MatchProposal,
            replacement: String,
            originalCaretAbs: Int,
        ) = edit(Edit(proposal.originalText, checkNotNull(proposal.absStart), replacement, originalCaretAbs))

        override suspend fun applyUndo(undo: UndoSnapshot) =
            edit(Edit(undo.replacementText, undo.absStart, undo.originalText, originalCaretAbs = null))

        private suspend fun edit(edit: Edit): EditOutcome {
            edits += edit
            cancelled.recordIfCancelled("edit") { delay(editDelayMs) }
            editFailure?.let { throw it }
            if (outcome == EditOutcome.APPLIED_VERIFIED) {
                val end = edit.absStart + edit.original.length
                document = document.replaceRange(edit.absStart, end, edit.replacement)
                if (caret >= end) caret += edit.replacement.length - edit.original.length
            }
            afterEdit()
            return outcome
        }
    }

    /** Knows two misspellings. */
    class FakeGateway : LanguageToolGateway {
        val requests = mutableListOf<CheckRequest>()
        val cancelled = mutableListOf<String>()
        var delayMs = 0L
        var error: GatewayError? = null
        var failure: suspend () -> Unit = {}

        override suspend fun check(request: CheckRequest): GatewayResult {
            requests += request
            cancelled.recordIfCancelled("check") { delay(delayMs) }
            failure()
            error?.let { return GatewayResult.Failure(it) }
            val matches =
                Regex("teh|cta").findAll(request.rawText).map {
                    RawCheckMatch(
                        offset = it.range.first,
                        length = it.value.length,
                        message = "Possible typo",
                        shortMessage = null,
                        ruleId = it.value.uppercase(),
                        issueType = "misspelling",
                        categoryId = "TYPOS",
                        replacements = listOf("fixed"),
                    )
                }
            return GatewayResult.Success(CheckResponse("en-US", matches.toList(), serverVersion = null))
        }

        override suspend fun testConnection(
            profile: BackendProfile,
            credentials: BackendCredentials,
        ): ConnectionProbeResult = error("A session never probes a connection")
    }

    class FakePreferences :
        DictionaryRulePort,
        AppPolicyPort,
        SettingsPort {
        val writes = mutableListOf<String>()
        var failure: Exception? = null
        val dictionary = MutableStateFlow(emptyList<DictionaryEntry>())
        val disabledRules = MutableStateFlow(emptyList<DisabledRuleEntry>())
        val policies = MutableStateFlow(emptyMap<String, AppPolicyEntry>())
        val settings =
            MutableStateFlow(
                RuntimeSettings(
                    checkMode = CheckMode.AUTO,
                    languageConfig = LanguageConfig(),
                    delimiterDebounceMs = DELIMITER_MS,
                    composingDebounceMs = COMPOSING_MS,
                    minAutoCheckChars = 5,
                    globallyPaused = false,
                    crashCircuitAcknowledgedAt = 0,
                    pillAnchorByOrientation = emptyMap(),
                ),
            )

        init {
            allow("com.chat")
        }

        fun allow(packageName: String) =
            policies.update { it + (packageName to AppPolicyEntry(packageName, true, false, null, false)) }

        private fun write(description: String) {
            failure?.let { throw it }
            writes += description
        }

        override fun observeDictionary() = dictionary

        override fun observeDisabledRules() = disabledRules

        override fun observePolicies() = policies

        override fun observeRuntimeSettings() = settings

        override suspend fun addWord(
            word: String,
            caseSensitive: Boolean,
            languageTag: String?,
        ) {
            write("add $word, case sensitive: $caseSensitive, language: $languageTag")
            dictionary.update { it + DictionaryEntry(1, word, word, languageTag, caseSensitive, 0) }
        }

        override suspend fun disableRule(
            ruleId: String,
            scopePackage: String?,
        ) {
            write("disable $ruleId in $scopePackage")
            disabledRules.update { it + DisabledRuleEntry(ruleId, scopePackage, 0) }
        }

        override suspend fun setForceReadOnly(
            packageName: String,
            forceReadOnly: Boolean,
        ) {
            write("read-only $packageName $forceReadOnly")
            policies.update { it + (packageName to it.getValue(packageName).copy(forceReadOnly = forceReadOnly)) }
        }

        override suspend fun removeWord(id: Long) = unused()

        override suspend fun enableRule(
            ruleId: String,
            scopePackage: String?,
        ) = unused()

        override suspend fun setEnabled(
            packageName: String,
            enabled: Boolean,
        ) = unused()

        override suspend fun setDefaultLanguage(
            packageName: String,
            language: String?,
        ) = unused()

        override suspend fun setCasualChatPreset(
            packageName: String,
            enabled: Boolean,
        ) = unused()

        override suspend fun updateCheckingSettings(
            checkMode: CheckMode,
            languageConfig: LanguageConfig,
            delimiterDebounceMs: Long,
            composingDebounceMs: Long,
            minAutoCheckChars: Int,
        ) = unused()

        override suspend fun setGloballyPaused(paused: Boolean) = unused()

        override suspend fun setCrashCircuitAcknowledgedAt(timestampMs: Long) = unused()

        override suspend fun setPillAnchor(
            orientation: Int,
            anchor: PillAnchor,
        ) = unused()

        private fun unused(): Nothing = error("A session never changes this")
    }

    class FakeBackend : BackendConfigPort {
        val ready = MutableStateFlow(true)
        var profile: BackendProfile = BackendProfile.PremiumCloud

        override suspend fun activeProfile() = profile

        override fun isBackendReady() = ready.value

        override fun observeBackendReady() = ready

        override fun observeCredentialState() = MutableStateFlow(CredentialState.LOADED)

        override suspend fun activeCredentials(): BackendCredentials = error("Credentials belong to the transport")

        override suspend fun updateBackend(
            profile: BackendProfile,
            credentials: BackendCredentials,
        ) = error("A session never changes the backend")

        override suspend fun clearCredentials() = error("A session never changes the backend")
    }

    class Fixture(
        val scope: TestScope,
    ) {
        val bridge = FakeEditor()
        val gateway = FakeGateway()
        val preferences = FakePreferences()
        val backend = FakeBackend()
        val traces = VolatileTraceRingBuffer()
        var crashCircuitOpen = false
        var nodeSensitive = false
        var allowedFields = 0
        var manualRetry = {}
        var saveFailures = 0

        val controller =
            SessionController(
                scope = scope.backgroundScope,
                dispatcher = StandardTestDispatcher(scope.testScheduler),
                clock = { scope.testScheduler.currentTime },
                policyEngine = InputPolicyEngine(),
                policyConfig = {
                    PolicyConfig(
                        backendReady = backend.ready.value,
                        globallyPaused = preferences.settings.value.globallyPaused,
                        crashCircuitOpen = crashCircuitOpen,
                        securityPackages = SecurityPackages(alwaysSkipped = setOf("com.vault")),
                        allowlistedPackages = preferences.policies.value.keys,
                    )
                },
                checkPipeline = CheckPipeline(gateway),
                backendConfig = backend,
                editorBridge = bridge,
                dictionaryRules = preferences,
                appPolicies = preferences,
                settings = preferences,
                traces = traces,
                onManualRetry = { manualRetry() },
                onSaveFailed = { saveFailures++ },
            )

        init {
            // Lets the controller subscribe to the preferences.
            advance(0)
        }

        val ui get() = controller.uiState.value
        val state get() = controller.diagnostics.value.fsmState
        val readyMatches get() = (ui as SessionUiState.Ready).matches
        val recoveryText get() = (ui as SessionUiState.ReadOnlyFallback).preEditRecoveryText

        fun allowReading() {
            allowedFields++
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        fun startInput(
            text: String,
            caret: Int = text.length,
        ) {
            bridge.show(text, caret)
            controller.onStartInput(CHAT, restarting = false, ::allowReading) { nodeSensitive }
            advance(0)
        }

        fun startChecked(
            text: String,
            caret: Int = text.length,
        ) {
            startInput(text, caret)
            advance(COMPOSING_MS)
        }

        fun restartInput() {
            controller.onStartInput(CHAT, restarting = true, ::allowReading) { nodeSensitive }
            advance(0)
        }

        fun type(text: String) {
            bridge.show(text)
            controller.onSelectionUpdated()
            advance(0)
        }

        fun moveCaret(caret: Int) {
            bridge.caret = caret
            controller.onSelectionUpdated()
            advance(0)
        }

        fun apply(
            original: String,
            replacement: String,
        ) {
            controller.onApplyReplacement(readyMatches.first { it.originalText == original }.id, replacement)
            advance(0)
        }
    }

    companion object {
        private const val DELIMITER_MS = 600L
        private const val COMPOSING_MS = 1_200L
        private const val IDLE_MS = 60_000L

        private val CHAT =
            InputContext(
                packageName = "com.chat",
                editorInfoValid = true,
                fieldKind = FieldKind.PROSE,
                isWebPage = false,
                noPersonalizedLearning = false,
                isEditable = true,
            )

        private suspend fun MutableList<String>.recordIfCancelled(
            call: String,
            work: suspend () -> Unit,
        ) = try {
            work()
        } catch (e: CancellationException) {
            this += call
            throw e
        }

        private fun controllerTest(test: Fixture.() -> Unit) = runTest { Fixture(this).test() }

        private fun typo(
            word: String,
            start: Int,
            left: String,
            right: String,
            documentOffset: Int = 0,
        ) = MatchProposal(
            id = "${word.uppercase()}:$start:${start + word.length}",
            windowStart = start,
            windowEnd = start + word.length,
            absStart = documentOffset + start,
            absEnd = documentOffset + start + word.length,
            originalText = word,
            leftContext = left,
            rightContext = right,
            message = "Possible typo",
            shortMessage = null,
            ruleId = word.uppercase(),
            issueType = "misspelling",
            categoryId = "TYPOS",
            replacements = listOf("fixed"),
        )

        @JvmStatic
        fun deniedInputs(): List<Arguments> {
            fun case(
                verdict: GateVerdict,
                sentinel: String,
                context: InputContext = CHAT,
                deny: Fixture.() -> Unit = {},
            ) = arguments(verdict, sentinel, context, deny)
            return listOf(
                case(GateVerdict.DENIED_UNCONFIGURED, "<denied-state>") { backend.ready.value = false },
                case(GateVerdict.DENIED_CRASH_CIRCUIT_OPEN, "<denied-state>") { crashCircuitOpen = true },
                case(GateVerdict.DENIED_PAUSED, "<denied-state>") {
                    preferences.settings.update { it.copy(globallyPaused = true) }
                },
                case(GateVerdict.DENIED_SECURITY_PACKAGE, "<security-pkg>", CHAT.copy(packageName = "com.vault")),
                case(GateVerdict.DENIED_NOT_ALLOWLISTED, "<non-allowlisted>", CHAT.copy(packageName = "com.bank")),
                case(GateVerdict.DENIED_NOT_EDITABLE, "<denied-state>", CHAT.copy(isEditable = false)),
                case(
                    GateVerdict.DENIED_SENSITIVE_INPUT_TYPE,
                    "<sensitive-field>",
                    CHAT.copy(fieldKind = FieldKind.PASSWORD),
                ),
                case(GateVerdict.DENIED_INCOGNITO_IME_FLAG, "<incognito>", CHAT.copy(noPersonalizedLearning = true)),
                case(GateVerdict.DENIED_NODE_SENSITIVE, "<sensitive-field>") { nodeSensitive = true },
            )
        }

        @JvmStatic
        fun exits(): List<Arguments> =
            Exit.entries.flatMap { exit -> Stage.entries.map { stage -> arguments(exit, stage) } }

        @JvmStatic
        fun activities(): List<Arguments> {
            fun case(
                name: String,
                act: Fixture.() -> Unit,
            ) = arguments(name, act)
            return listOf(
                case("moving the caret") { moveCaret(2) },
                case("scrolling the suggestions") { controller.onSuggestionsUsed() },
                case("tapping the pill") { controller.onManualCheck() },
                case("ignoring a card") { controller.onIgnoreOnce(readyMatches.first().id) },
                case("applying a correction") { apply("teh", "the") },
            )
        }

        @JvmStatic
        fun checkInputChanges(): List<Arguments> {
            fun case(
                name: String,
                expectedRequests: Int,
                change: Fixture.() -> Unit,
            ) = arguments(name, expectedRequests, change)

            fun Fixture.changeLanguages(config: LanguageConfig) =
                preferences.settings.update { it.copy(languageConfig = config) }

            fun Fixture.changePolicy(change: (AppPolicyEntry) -> AppPolicyEntry) =
                preferences.policies.update { it + ("com.chat" to change(it.getValue("com.chat"))) }
            return listOf(
                case("nothing", 1) {},
                case("a dictionary word", 1) {
                    preferences.dictionary.value = listOf(DictionaryEntry(1, "teh", "teh", null, false, 0))
                },
                case("a rule disabled in another app", 1) {
                    preferences.disabledRules.value = listOf(DisabledRuleEntry("CTA", "com.mail", 0))
                },
                case("a rule disabled here", 2) {
                    preferences.disabledRules.value = listOf(DisabledRuleEntry("CTA", "com.chat", 0))
                },
                case("a rule disabled everywhere", 2) {
                    preferences.disabledRules.value = listOf(DisabledRuleEntry("CTA", null, 0))
                },
                case("the language", 2) { changeLanguages(LanguageConfig(language = "fr")) },
                case(
                    "the preferred variants",
                    2,
                ) { changeLanguages(LanguageConfig(preferredVariants = listOf("en-GB"))) },
                case("the mother tongue", 2) { changeLanguages(LanguageConfig(motherTongue = "fr")) },
                case("the app's language", 2) { changePolicy { it.copy(defaultLanguage = "fr") } },
                case("the casual preset", 2) { changePolicy { it.copy(casualChatPreset = true) } },
                case("the read-only flag", 1) { changePolicy { it.copy(forceReadOnly = true) } },
                case("the backend", 2) { backend.profile = BackendProfile.SelfHosted("https://lt.lan", AuthType.NONE) },
            )
        }

        @JvmStatic
        fun gatewayErrors(): List<Arguments> {
            val retryable = SessionUiState.OfflineError(retryable = true)
            val final = SessionUiState.OfflineError(retryable = false)
            return listOf(
                arguments(GatewayError.DnsFailure, retryable, "DNS_FAILURE", null),
                arguments(GatewayError.ConnectTimeout, retryable, "CONNECT_TIMEOUT", null),
                arguments(GatewayError.CircuitOpen, retryable, "CIRCUIT_OPEN", null),
                arguments(GatewayError.ServerError(503), retryable, "SERVER_ERROR", 503),
                arguments(GatewayError.TlsError, final, "TLS_ERROR", null),
                arguments(GatewayError.RedirectBlocked, final, "REDIRECT_BLOCKED", null),
                arguments(GatewayError.MalformedBody, final, "MALFORMED_BODY", null),
                arguments(GatewayError.PayloadTooLarge, final, "PAYLOAD_TOO_LARGE", null),
                arguments(GatewayError.AuthFailed, SessionUiState.AuthError, "AUTH_FAILED", null),
                arguments(GatewayError.RateLimited(7), SessionUiState.Throttled(7), "RATE_LIMITED", 429),
            )
        }

        @JvmStatic
        fun crashes(): List<Arguments> {
            fun case(
                reasonCode: String,
                crash: Fixture.(Exception) -> Unit,
                recover: Fixture.() -> Unit,
            ) = arguments(reasonCode, crash, recover)
            return listOf(
                case(
                    "CHECK_FAILED",
                    { failure ->
                        gateway.failure = { throw failure }
                        type("I saw teh cats")
                    },
                    { gateway.failure = {} },
                ),
                case(
                    "READ_FAILED",
                    { failure ->
                        bridge.readFailure = failure
                        controller.onSelectionUpdated()
                    },
                    { bridge.readFailure = null },
                ),
                case(
                    "EDIT_FAILED",
                    { failure ->
                        bridge.editFailure = failure
                        apply("teh", "the")
                    },
                    {},
                ),
                case(
                    "COMMAND_FAILED",
                    { failure ->
                        manualRetry = { throw failure }
                        controller.onRetry()
                    },
                    { manualRetry = {} },
                ),
            )
        }
    }
}
