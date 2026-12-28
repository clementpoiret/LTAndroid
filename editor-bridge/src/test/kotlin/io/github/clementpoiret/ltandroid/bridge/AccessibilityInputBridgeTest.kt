package io.github.clementpoiret.ltandroid.bridge

import io.github.clementpoiret.ltandroid.policy.FieldKind
import io.github.clementpoiret.ltandroid.policy.InputContext
import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.MatchProposal
import io.github.clementpoiret.ltandroid.session.UndoSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AccessibilityInputBridgeTest {
    // Reading

    @Test
    fun `reads the window around the caret with window relative indices`() =
        runTest {
            val text = "a".repeat(3_000) + "teh" + "b".repeat(3_000)
            val session = attach(FakeEditor(this, text, caret = 3_003, composing = 3_000 to 3_003))

            val snapshot = session.bridge.readSnapshot("session", revision = 7)!!

            assertEquals("session", snapshot.sessionId)
            assertEquals(7, snapshot.documentRevision)
            assertEquals(1_003, snapshot.windowAbsoluteOffset)
            assertEquals(text.substring(1_003, 5_003), snapshot.text)
            assertEquals(2_000 to 2_000, snapshot.selectionStart to snapshot.selectionEnd)
            assertEquals(1_997 to 2_000, snapshot.composingStart to snapshot.composingEnd)
        }

    @Test
    fun `reports composing indices outside the window as absent`() =
        runTest {
            val session = attach(FakeEditor(this, "a".repeat(5_000), caret = 5_000))
            session.bridge.updateSelection(session.field, 5_000, 5_000, 10, 20)

            val snapshot = session.bridge.readSnapshot("session", 1)!!

            assertEquals(-1 to -1, snapshot.composingStart to snapshot.composingEnd)
        }

    @Test
    fun `keeps window relative data when the document offset is unknown`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh", caret = 9, composing = 6 to 9)
            editor.reportsOffset = false
            editor.reportsUpdates = false
            val session = attach(editor)

            val snapshot = session.bridge.readSnapshot("session", 1)!!

            assertEquals(-1, snapshot.windowAbsoluteOffset)
            assertEquals("I saw teh", snapshot.text)
            assertEquals(9 to 9, snapshot.selectionStart to snapshot.selectionEnd)
            assertEquals(-1 to -1, snapshot.composingStart to snapshot.composingEnd)
        }

    @Test
    fun `locates text without an offset by the reported selection`() =
        runTest {
            val document = "a".repeat(3_000) + "teh" + "b".repeat(3_000)
            for (selection in listOf(3_003..3_003, 3_000..3_003, 0..0, 6_003..6_003)) {
                val editor = FakeEditor(this, document, caret = 0, composing = 3_000 to 3_003)
                editor.selection = selection
                val expected = attach(editor).bridge.readSnapshot("session", 1)

                editor.reportsOffset = false

                assertEquals("$selection", expected, attach(editor).bridge.readSnapshot("session", 1))
            }
        }

    @Test
    fun `locates text without an offset by the selection that the input started with`() =
        runTest {
            val editor = FakeEditor(this, "a".repeat(3_000), caret = 2_500)
            editor.reportsOffset = false
            val bridge = newBridge(RecordingListener())

            bridge.startInput(inputContext, editor, restarting = false, EditorSelection.of(2_500, 2_500))
            assertEquals(500, bridge.readSnapshot("session", 1)?.windowAbsoluteOffset)

            bridge.startInput(inputContext, editor, restarting = false, EditorSelection.of(-1, -1))
            assertEquals(-1, bridge.readSnapshot("session", 1)?.windowAbsoluteOffset)
        }

    @Test
    fun `locates text at the start of the document although the last reported selection is outdated`() =
        runTest {
            for (outdated in listOf(0, 40)) {
                val editor = FakeEditor(this, "I saw teh cat", caret = 13)
                editor.reportsOffset = false
                editor.reportsUpdates = false
                val bridge = newBridge(RecordingListener())
                bridge.startInput(inputContext, editor, restarting = false, EditorSelection.of(outdated, outdated))

                assertEquals("$outdated", 0, bridge.readSnapshot("session", 1)?.windowAbsoluteOffset)
                val outcome = bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)

                assertEquals("$outdated", EditOutcome.APPLIED_VERIFIED, outcome)
                assertEquals("I saw the cat", editor.text)
            }
        }

    @Test
    fun `does not locate text by a selection that changed while it was read`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            editor.reportsOffset = false
            editor.readDurationMs = 20
            val session = attach(editor)
            val snapshot = async { session.bridge.readSnapshot("session", 1) }
            advanceTimeBy(10)

            session.bridge.updateSelection(session.field, 14, 14, -1, -1)

            assertEquals(-1, snapshot.await()?.windowAbsoluteOffset)
        }

    @Test
    fun `orders a reversed selection and drops indices beyond the text`() =
        runTest {
            val editor = FakeEditor(this, "", caret = 0)
            val session = attach(editor)

            editor.surroundingOverride = { RawSurroundingText("hello world", 9, 2, 0) }
            val reversed = session.bridge.readSnapshot("session", 1)!!
            assertEquals(2 to 9, reversed.selectionStart to reversed.selectionEnd)

            editor.surroundingOverride = { RawSurroundingText("hello", 2, 9, 0) }
            val beyond = session.bridge.readSnapshot("session", 1)!!
            assertEquals(2 to -1, beyond.selectionStart to beyond.selectionEnd)
        }

    @Test
    fun `reads the window around the caret however much text is selected before it`() =
        runTest {
            val document = (1..6_000).joinToString(" ") { "word$it" }
            val caret = 30_000
            val editor = FakeEditor(this, document, caret)
            val session = attach(editor)
            val unselected = session.bridge.readSnapshot("session", 1)!!
            assertEquals(4_000, unselected.text.length)

            for (selectionStart in listOf(caret - 1, caret - 1_995, caret - 2_000, caret - 2_001, 0)) {
                editor.selection = selectionStart..caret

                assertEquals("from $selectionStart", unselected, session.bridge.readSnapshot("session", 1))
            }
        }

    @Test
    fun `caps the window of an editor that ignores the requested length`() =
        runTest {
            val document = "x".repeat(10_000)
            for (caret in listOf(0, 1_500, 9_000)) {
                val editor = FakeEditor(this, document, caret)
                editor.surroundingOverride = { RawSurroundingText(document, caret, caret, offset = 0) }

                val snapshot = attach(editor).bridge.readSnapshot("session", 1)!!
                val start = maxOf(0, caret - 2_000)
                assertEquals("at $caret", minOf(document.length, caret + 2_000) - start, snapshot.text.length)
                assertEquals("at $caret", start, snapshot.windowAbsoluteOffset)
                assertEquals("at $caret", caret - start, snapshot.selectionStart)
            }
        }

    @Test
    fun `caps the window when the whole document is selected`() =
        runTest {
            val document = (1..6_000).joinToString(" ") { "word$it" }
            val editor = FakeEditor(this, document, caret = 0)
            editor.selection = 0..document.length
            val session = attach(editor)

            val snapshot = session.bridge.readSnapshot("session", 1)!!
            assertEquals(document.takeLast(2_000), snapshot.text)
            assertEquals(document.length - 2_000, snapshot.windowAbsoluteOffset)
            assertEquals(2_000 to 2_000, snapshot.selectionStart to snapshot.selectionEnd)

            editor.reportsOffset = false
            assertEquals(snapshot, session.bridge.readSnapshot("session", 1))
            editor.reportsUpdates = false
            val unlocated = attach(editor).bridge.readSnapshot("session", 1)!!
            assertEquals(document.takeLast(2_000), unlocated.text)
            assertEquals(-1, unlocated.windowAbsoluteOffset)
        }

    @Test
    fun `reads an empty field as empty text`() =
        runTest {
            val session = attach(FakeEditor(this, "", caret = 0))

            assertEquals("", session.bridge.readSnapshot("session", 1)?.text)
        }

    @Test
    fun `has no snapshot without an editor or without text`() =
        runTest {
            val listener = RecordingListener()
            val bridge = newBridge(listener)
            assertNull(bridge.readSnapshot("session", 1))

            val editor = FakeEditor(this, "text", caret = 4)
            val field = bridge.startInput(inputContext, editor, restarting = false)
            editor.surroundingOverride = { null }
            assertNull(bridge.readSnapshot("session", 1))

            editor.surroundingOverride = null
            assertNotNull(bridge.readSnapshot("session", 1))
            bridge.finishInput(field)
            assertNull(bridge.readSnapshot("session", 1))
        }

    @Test
    fun `gives up on a hung editor and later answers all waiting requests by one further read`() =
        runTest {
            val editor = FakeEditor(this, "text", caret = 4)
            editor.readDurationMs = 5_000
            val session = attach(editor)

            assertNull(session.bridge.readSnapshot("session", 1))
            assertEquals(200, currentTime)
            repeat(3) { assertNull(session.bridge.readSnapshot("session", 1)) }

            assertEquals(800, currentTime)
            assertEquals(listOf("read"), editor.calls)
            advanceUntilIdle()
            assertEquals(listOf("read", "read"), editor.calls)
            assertEquals(1, editor.maxConcurrentReads)
        }

    @Test
    fun `answers a request made during a read with text read afterwards`() =
        runTest {
            val editor = FakeEditor(this, "first", caret = 5)
            editor.readDurationMs = 100
            val session = attach(editor)
            val first = async { session.bridge.readSnapshot("session", 1) }
            advanceTimeBy(50)
            editor.replaceDocument("second")
            val second = async { session.bridge.readSnapshot("session", 2) }
            val third = async { session.bridge.readSnapshot("session", 2) }

            assertEquals("first", first.await()?.text)
            assertEquals("second", second.await()?.text)
            assertEquals("second", third.await()?.text)
            assertEquals(2, second.await()?.documentRevision?.toInt())
            assertEquals(listOf("read", "read"), editor.calls)
        }

    @Test
    fun `never answers with text read for a previous field`() =
        runTest {
            val old = FakeEditor(this, "old field", caret = 0)
            old.readDurationMs = 100
            val session = attach(old)
            val oldSnapshot = async { session.bridge.readSnapshot("old", 1) }
            advanceTimeBy(50)

            session.bridge.startInput(inputContext, FakeEditor(this, "new field", caret = 0), restarting = false)
            val newSnapshot = async { session.bridge.readSnapshot("new", 1) }

            assertNull(oldSnapshot.await())
            assertEquals("new field", newSnapshot.await()?.text)
        }

    @Test
    fun `does not read a field that closed while the request was waiting`() =
        runTest {
            val editor = FakeEditor(this, "text", caret = 4)
            editor.readDurationMs = 100
            val session = attach(editor)
            val snapshots = List(2) { async { session.bridge.readSnapshot("session", 1) } }
            advanceTimeBy(50)

            session.bridge.finishInput(session.field)

            assertEquals(listOf(null, null), snapshots.awaitAll())
            assertEquals(listOf("read"), editor.calls)
        }

    @Test
    fun `gives up on a thread that is really blocked`() =
        runTest {
            val release = CountDownLatch(1)
            val started = CountDownLatch(1)
            val reads = AtomicInteger()
            val editor =
                object : RawInputConnection {
                    override suspend fun getSurroundingText(
                        beforeLength: Int,
                        afterLength: Int,
                    ): RawSurroundingText? {
                        reads.incrementAndGet()
                        started.countDown()
                        release.await()
                        return null
                    }

                    override fun setSelection(
                        start: Int,
                        end: Int,
                    ) = Unit

                    override fun commitText(text: String) = Unit
                }
            val main = StandardTestDispatcher(testScheduler)
            val bridge = AccessibilityInputBridge(RecordingListener(), main, Dispatchers.IO) { currentTime }
            bridge.startInput(inputContext, editor, restarting = false)

            try {
                assertNull(bridge.readSnapshot("session", 1))
                started.await()
                assertNull(bridge.readSnapshot("session", 1))
                assertEquals(1, reads.get())
            } finally {
                release.countDown()
            }
        }

    // Callbacks

    @Test
    fun `forwards the input lifecycle`() =
        runTest {
            val listener = RecordingListener()
            val bridge = newBridge(listener)
            val editor = FakeEditor(this, "text", caret = 4)

            bridge.startInput(inputContext, editor, restarting = false)
            val field = bridge.startInput(inputContext, editor, restarting = true)
            bridge.updateSelection(field, 4, 4, -1, -1)
            bridge.finishInput(field)

            assertEquals(
                listOf("start com.example.chat false", "start com.example.chat true", "selection", "finish"),
                listener.events,
            )
        }

    @Test
    fun `forwards a change of the composing span alone`() =
        runTest {
            val session = attach(FakeEditor(this, "teh", caret = 3))

            session.bridge.updateSelection(session.field, 3, 3, 0, 3)
            session.bridge.updateSelection(session.field, 3, 3, -1, -1)

            assertEquals(listOf("selection", "selection"), session.listener.events)
        }

    @Test
    fun `ignores callbacks for a field that is no longer current`() =
        runTest {
            val session = attach(FakeEditor(this, "old", caret = 3))
            session.bridge.startInput(inputContext, FakeEditor(this, "new", caret = 3), restarting = false)
            session.listener.events.clear()

            session.bridge.updateSelection(session.field, 0, 0, -1, -1)
            session.bridge.finishInput(session.field)

            assertEquals(emptyList<String>(), session.listener.events)
            assertEquals("new", session.bridge.readSnapshot("session", 1)?.text)
        }

    @Test
    fun `reads a field only once it is allowed`() =
        runTest {
            val session = attach(FakeEditor(this, "allowed before", caret = 0))
            session.listener.allowsAtOnce = false
            for (restarting in listOf(false, true)) {
                val next = FakeEditor(this, "next", caret = 4)
                session.bridge.startInput(inputContext, next, restarting)
                val allowReading = session.listener.allowReading

                assertNull(session.bridge.readSnapshot("session", 1))
                val outcome = session.bridge.applyReplacement(proposal(0, "next"), "text", originalCaretAbs = 4)
                assertEquals(EditOutcome.SURROUNDING_TEXT_NULL, outcome)
                assertEquals(emptyList<String>(), next.calls)

                allowReading()
                assertEquals("next", session.bridge.readSnapshot("session", 1)?.text)
            }
        }

    @Test
    fun `allowing a field does not allow the one that follows it`() =
        runTest {
            val session = attach(FakeEditor(this, "first", caret = 0))
            session.listener.allowsAtOnce = false
            session.bridge.startInput(inputContext, FakeEditor(this, "second", caret = 0), restarting = false)
            val allowSecond = session.listener.allowReading
            val third = FakeEditor(this, "third", caret = 0)
            session.bridge.startInput(inputContext, third, restarting = true)

            allowSecond()

            assertNull(session.bridge.readSnapshot("session", 1))
            assertEquals(emptyList<String>(), third.calls)
        }

    @Test
    fun `stops serving the editor once detached and serves the next one`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh", caret = 9))

            session.bridge.detach()
            session.bridge.updateSelection(session.field, 0, 0, -1, -1)
            session.bridge.finishInput(session.field)

            assertEquals(emptyList<String>(), session.listener.events)
            assertNull(session.bridge.readSnapshot("session", 1))
            assertEquals(EditOutcome.CONNECTION_LOST, session.bridge.applyReplacement(proposal(6, "teh"), "the", 9))

            session.bridge.startInput(inputContext, FakeEditor(this, "next", caret = 4), restarting = false)
            assertEquals("next", session.bridge.readSnapshot("session", 1)?.text)
        }

    // Writing

    @Test
    fun `selects the match, waits for the selection and commits`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)

            assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
            assertEquals(session.editor.selectionLatencyMs + 50, currentTime)
            advanceUntilIdle()
            assertEquals("I saw the cat", session.editor.text)
            assertEquals(
                listOf("read", "select 6..9", "read", "commit the", "read", "select 13..13"),
                session.editor.calls,
            )
        }

    @Test
    fun `restores the caret relative to the replaced span`() =
        runTest {
            val expectedCarets = mapOf(2 to 2, 4 to 4, 6 to 7, 8 to 7, 14 to 13)

            for ((caret, expectedCaret) in expectedCarets) {
                val session = attach(FakeEditor(this, "one twoo three", caret))

                val outcome = session.bridge.applyReplacement(proposal(4, "twoo"), "two", caret)
                advanceUntilIdle()

                assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
                assertEquals("one two three", session.editor.text)
                assertEquals("caret at $caret", expectedCaret..expectedCaret, session.editor.selection)
            }
        }

    @Test
    fun `prefers the current caret to the one the caller remembers`() =
        runTest {
            val session = attach(FakeEditor(this, "one twoo three", caret = 2))

            session.bridge.applyReplacement(proposal(4, "twoo"), "two", originalCaretAbs = 14)
            advanceUntilIdle()

            assertEquals(2..2, session.editor.selection)
        }

    @Test
    fun `does not write when the editor hides its selection`() =
        runTest {
            val editor = FakeEditor(this, "one twoo three", caret = 0)
            editor.reportsSelection = false
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(4, "twoo"), "two", originalCaretAbs = 14)
            advanceUntilIdle()

            assertEquals(EditOutcome.SELECTION_NOT_CONFIRMED, outcome)
            assertEquals("one twoo three", editor.text)
            assertEquals("the caret the caller remembers", 14..14, editor.selection)
        }

    @Test
    fun `writes into editors that only report their selection`() =
        runTest {
            val filler = "word ".repeat(1_000)
            for ((document, caret) in listOf(
                "I saw teh cat" to 13,
                "I saw teh cat" to 0,
                filler + "I saw teh cat" to 5_013,
                filler + "I saw teh cat " + filler to 5_020,
            )) {
                val editor = FakeEditor(this, document, caret)
                editor.reportsOffset = false
                val session = attach(editor)
                val start = document.indexOf("teh")

                val outcome = session.bridge.applyReplacement(proposal(start, "teh"), "there", caret)
                advanceUntilIdle()

                assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
                assertEquals(document.replace("teh", "there"), editor.text)
                val expectedCaret = if (caret > start) caret + 2 else caret
                assertEquals(expectedCaret..expectedCaret, editor.selection)
            }
        }

    @Test
    fun `writes nothing when the text was located by an outdated selection`() =
        runTest {
            val editor = FakeEditor(this, "word ".repeat(1_000) + "I saw teh cat", caret = 5_013)
            editor.reportsOffset = false
            val session = attach(editor)
            // A keystroke that is already in the text while its callback is still on the way.
            val typed = editor.text + "s"
            editor.replaceDocument(typed)

            val outcome = session.bridge.applyReplacement(proposal(5_005, "teh"), "the", originalCaretAbs = 5_013)
            advanceUntilIdle()

            assertEquals(EditOutcome.SELECTION_NOT_CONFIRMED, outcome)
            assertEquals(typed, editor.text)
        }

    @Test
    fun `writes nothing when the text changes before the match is selected`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            val session = attach(editor)
            val outcome = async { session.bridge.applyReplacement(proposal(6, "teh"), "the", 13) }
            runCurrent()
            editor.text = "So I saw teh cat"

            assertEquals(EditOutcome.SELECTION_NOT_CONFIRMED, outcome.await())
            assertEquals("So I saw teh cat", editor.text)
        }

    @Test
    fun `replaces the composing word instead of inserting next to it`() =
        runTest {
            val session = attach(FakeEditor(this, "I will send teh", caret = 15, composing = 12 to 15))

            val outcome = session.bridge.applyReplacement(proposal(12, "teh"), "the", originalCaretAbs = 15)
            advanceUntilIdle()

            assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
            assertEquals("I will send the", session.editor.text)
            assertEquals(15..15, session.editor.selection)
            assertEquals(1, session.editor.calls.count { it.startsWith("commit") })
        }

    @Test
    fun `does not write into part of a composing span`() =
        runTest {
            for (composing in listOf(3 to 5, 4 to 7, 6 to 8, 1 to 4, 7 to 10, 0 to 11, 3 to 9, 2 to 8)) {
                val session = attach(FakeEditor(this, "aa bb cc dd", caret = 11, composing = composing))

                val outcome = session.bridge.applyReplacement(proposal(3, "bb cc"), "x", originalCaretAbs = 11)

                assertEquals("composing $composing", EditOutcome.COMPOSING_LOCKED, outcome)
                assertEquals(listOf("read"), session.editor.calls)
            }
        }

    @Test
    fun `does not insert into a composing span`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh", caret = 9, composing = 6 to 9))

            assertEquals(EditOutcome.COMPOSING_LOCKED, session.bridge.applyReplacement(proposal(7, ""), ",", 9))
            assertEquals(EditOutcome.APPLIED_VERIFIED, session.bridge.applyReplacement(proposal(5, ""), ",", 9))
            assertEquals("I saw, teh", session.editor.text)
        }

    @Test
    fun `writes next to a composing span that only touches the match`() =
        runTest {
            for (composing in listOf(0 to 3, 8 to 11)) {
                val session = attach(FakeEditor(this, "aa bb cc dd", caret = 11, composing = composing))

                val outcome = session.bridge.applyReplacement(proposal(3, "bb cc"), "x", originalCaretAbs = 11)

                assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
                assertEquals("aa x dd", session.editor.text)
            }
        }

    @Test
    fun `judges the composing overlap by the state after the read`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh", caret = 9)
            editor.readDurationMs = 20
            val session = attach(editor)
            val outcome = async { session.bridge.applyReplacement(proposal(6, "teh"), "the", 9) }
            advanceTimeBy(10)

            session.bridge.updateSelection(session.field, 9, 9, 2, 9)

            assertEquals(EditOutcome.COMPOSING_LOCKED, outcome.await())
        }

    @Test
    fun `inserts and deletes text anywhere in the document`() =
        runTest {
            data class Case(
                val document: String,
                val start: Int,
                val original: String,
                val replacement: String,
                val expected: String,
            )
            val cases =
                listOf(
                    Case("teh cat", 0, "teh", "the", "the cat"),
                    Case("the caat", 4, "caat", "cat", "the cat"),
                    Case("the the cat", 3, " the", "", "the cat"),
                    Case("  the cat", 0, "  ", "", "the cat"),
                    Case("the cat ", 7, " ", "", "the cat"),
                    Case("the cat", 7, "", ".", "the cat."),
                    Case("he cat", 0, "", "T", "The cat"),
                    Case("an cat", 0, "an", "a very fluffy", "a very fluffy cat"),
                    Case("teh", 0, "teh", "", ""),
                )

            for (case in cases) {
                val session = attach(FakeEditor(this, case.document, caret = case.document.length))
                val match = proposal(case.start, case.original)

                val outcome = session.bridge.applyReplacement(match, case.replacement, case.document.length)
                advanceUntilIdle()

                assertEquals(case.toString(), EditOutcome.APPLIED_VERIFIED, outcome)
                assertEquals(case.expected, session.editor.text)
                case.expected.length.let { assertEquals(case.toString(), it..it, session.editor.selection) }
            }
        }

    @Test
    fun `does not write unless the match is still there verbatim`() =
        runTest {
            suspend fun outcomeFor(
                document: String,
                match: MatchProposal,
                configure: FakeEditor.() -> Unit = {},
            ): EditOutcome {
                val session = attach(FakeEditor(this, document, caret = 0).apply(configure))
                val outcome = session.bridge.applyReplacement(match, "x", originalCaretAbs = 0)
                assertTrue(session.editor.calls.all { it == "read" })
                return outcome
            }

            assertEquals(EditOutcome.STALE_ABORTED, outcomeFor("I  saw teh", proposal(6, "teh")))
            assertEquals(EditOutcome.STALE_ABORTED, outcomeFor("I saw", proposal(6, "teh")))
            assertEquals(EditOutcome.UNSAFE_BOUNDARY_ABORTED, outcomeFor("a \uD83D\uDE00 b", proposal(3, "\uDE00")))
            assertEquals(EditOutcome.UNSAFE_BOUNDARY_ABORTED, outcomeFor("hi \uFFFC", proposal(3, "\uFFFC")))
            assertEquals(
                EditOutcome.OFFSET_UNKNOWN_MINUS_ONE,
                outcomeFor("teh", proposal(0, "teh")) {
                    reportsOffset = false
                    reportsUpdates = false
                },
            )
            assertEquals(
                EditOutcome.OFFSET_UNKNOWN_MINUS_ONE,
                outcomeFor("teh", proposal(0, "teh").copy(absStart = null, absEnd = null)),
            )
            assertEquals(
                EditOutcome.SURROUNDING_TEXT_NULL,
                outcomeFor("teh", proposal(0, "teh")) { surroundingOverride = { null } },
            )
        }

    @Test
    fun `does not write when the editor hangs`() =
        runTest {
            val editor = FakeEditor(this, "teh", caret = 3)
            editor.readDurationMs = 5_000
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(0, "teh"), "the", originalCaretAbs = 3)

            assertEquals(EditOutcome.SURROUNDING_TEXT_NULL, outcome)
            assertEquals(1_000, currentTime)
            assertEquals("teh", editor.text)
        }

    @Test
    fun `restores the caret and does not commit when the selection is not confirmed`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            // Editors with atomic mentions widen a selection to the whole mention.
            editor.adjustSelection = { if (it.first == it.last) it else 0..13 }
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)

            assertEquals(EditOutcome.SELECTION_NOT_CONFIRMED, outcome)
            assertTrue(currentTime <= 150)
            advanceUntilIdle()
            assertEquals("I saw teh cat", editor.text)
            assertEquals(13..13, editor.selection)
        }

    @Test
    fun `does not commit when an editor without offsets selects the same word elsewhere`() =
        runTest {
            val document = (0..1_999).joinToString(" ") { if (it == 900 || it == 1_100) "teh" else "word$it" }
            val start = document.indexOf("teh")
            val elsewhere = document.lastIndexOf("teh")
            val editor = FakeEditor(this, document, caret = start + 3)
            editor.reportsOffset = false
            editor.adjustSelection = { if (it.first == it.last) it else elsewhere..elsewhere + 3 }
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(start, "teh"), "the", originalCaretAbs = start + 3)
            advanceUntilIdle()

            assertEquals(EditOutcome.SELECTION_NOT_CONFIRMED, outcome)
            assertEquals(document, editor.text)
        }

    @Test
    fun `stops waiting for an editor that ignores the selection or hangs meanwhile`() =
        runTest {
            for (readDurationMs in listOf(0L, 5_000L)) {
                val editor = FakeEditor(this, "I saw teh cat", caret = 13)
                val session = attach(editor)
                val startedAt = currentTime
                val outcome = async { session.bridge.applyReplacement(proposal(6, "teh"), "the", 13) }
                runCurrent()
                editor.readDurationMs = readDurationMs
                editor.ignoresMutations = true

                assertEquals(EditOutcome.SELECTION_NOT_CONFIRMED, outcome.await())
                assertEquals(startedAt + 1_100, currentTime)
                assertTrue(editor.calls.none { it.startsWith("commit") })
            }
        }

    @Test
    fun `confirms the selection by reading when the editor does not report it`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            editor.reportsUpdates = false
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)

            assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
            assertEquals("I saw the cat", editor.text)
        }

    @Test
    fun `reports an ignored commit once the editor had time to apply it`() =
        runTest {
            val longDocument = "a".repeat(3_000) + " teh " + "b".repeat(6_000)
            for ((document, caret) in listOf("I saw teh cat" to 13, longDocument to 4_000)) {
                val editor = FakeEditor(this, document, caret)
                editor.commitResult = { text, _, _ -> text }
                val session = attach(editor)
                val startedAt = currentTime

                val outcome = session.bridge.applyReplacement(proposal(document.indexOf("teh"), "teh"), "the", caret)

                assertEquals(EditOutcome.NO_OP_IGNORED, outcome)
                assertEquals(startedAt + editor.selectionLatencyMs + 1_000, currentTime)
                advanceUntilIdle()
                assertEquals(caret..caret, editor.selection)
            }
        }

    @Test
    fun `soon reports a commit that the editor garbled`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            editor.commitResult = { text, selection, _ -> text.replaceRange(selection.first, selection.last, "t") }
            val session = attach(editor)
            val startedAt = currentTime

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", 13)

            assertEquals(EditOutcome.PARTIAL_OR_OFFSET_MISMATCH, outcome)
            assertEquals(startedAt + editor.selectionLatencyMs + 250, currentTime)
        }

    @Test
    fun `keeps reading while a busy editor still shows its old state`() =
        runTest {
            val filler = "word ".repeat(1_000)
            for (document in listOf("I saw teh cat", filler + "I saw teh cat " + filler)) {
                for (reportsOffset in listOf(true, false)) {
                    val start = document.indexOf("teh")
                    val editor = FakeEditor(this, document, caret = start + 7)
                    editor.reportsOffset = reportsOffset
                    val session = attach(editor)
                    editor.selectionLatencyMs = 700
                    editor.commitLatencyMs = 700
                    editor.reportLatencyMs = 1_500

                    val outcome = session.bridge.applyReplacement(proposal(start, "teh"), "the", start + 7)
                    advanceUntilIdle()

                    assertEquals("$start, offset: $reportsOffset", EditOutcome.APPLIED_VERIFIED, outcome)
                    assertEquals(document.replace("teh", "the"), editor.text)
                    assertEquals(start + 7..start + 7, editor.selection)
                }
            }
        }

    @Test
    fun `waits for an editor that is too busy to answer`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            editor.readDurationMs = 700
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)
            advanceUntilIdle()

            assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
            assertEquals("I saw the cat", editor.text)
            assertEquals(13..13, editor.selection)
        }

    @Test
    fun `waits longer for an answer once the text was changed`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            editor.commitResult = { document, selection, text ->
                editor.readDurationMs = 4_000
                replaceSelection(document, selection, text)
            }
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)

            assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
        }

    @Test
    fun `verifies a write before the editor reports where that left the caret`() =
        runTest {
            val filler = "word ".repeat(1_000)
            for (document in listOf("teh cat", "I saw teh cat", filler + "I saw teh cat " + filler)) {
                for (replacement in listOf("the", "there", "")) {
                    val start = document.indexOf("teh")
                    val editor = FakeEditor(this, document, caret = start + 7)
                    editor.reportsOffset = false
                    val session = attach(editor)
                    editor.reportLatencyMs = 400

                    val outcome = session.bridge.applyReplacement(proposal(start, "teh"), replacement, start + 7)
                    advanceUntilIdle()

                    assertEquals("$start $replacement", EditOutcome.APPLIED_VERIFIED, outcome)
                    assertEquals(document.replace("teh", replacement), editor.text)
                    val caret = start + 4 + replacement.length
                    assertEquals(caret..caret, editor.selection)
                }
            }
        }

    @Test
    fun `reports any other resulting text as a mismatch`() =
        runTest {
            val results =
                mapOf<String, (String, IntRange, String) -> String>(
                    "keeps the original after the replacement" to { document, selection, text ->
                        document.replaceRange(selection.first, selection.first, text)
                    },
                    "inserts at the caret" to { document, _, text -> document + text },
                    "drops the rest of the document" to { document, selection, text ->
                        document.take(selection.first) + text
                    },
                    "replaces the whole document" to { _, _, text -> text },
                    "capitalises the replacement" to { document, selection, text ->
                        document.replaceRange(selection.first, selection.last, text.uppercase())
                    },
                )

            for (document in listOf("teh", "teh cat", "I saw teh", "I saw teh cat")) {
                for ((description, result) in results) {
                    val start = document.indexOf("teh")
                    val expected = document.replace("teh", "the")
                    if (result(document, start..start + 3, "the") == expected) continue
                    for (reportsOffset in listOf(true, false)) {
                        val editor = FakeEditor(this, document, caret = document.length)
                        editor.commitResult = result
                        editor.reportsOffset = reportsOffset
                        val session = attach(editor)

                        val outcome = session.bridge.applyReplacement(proposal(start, "teh"), "the", document.length)

                        val case = "$document: $description, offset: $reportsOffset"
                        assertEquals(case, EditOutcome.PARTIAL_OR_OFFSET_MISMATCH, outcome)
                    }
                }
            }
        }

    @Test
    fun `reports an unreadable result as a mismatch`() =
        runTest {
            val editor = FakeEditor(this, "teh", caret = 3)
            editor.commitResult = { _, _, text ->
                editor.surroundingOverride = { null }
                text
            }
            val session = attach(editor)

            val outcome = session.bridge.applyReplacement(proposal(0, "teh"), "the", originalCaretAbs = 3)

            assertEquals(EditOutcome.PARTIAL_OR_OFFSET_MISMATCH, outcome)
        }

    @Test
    fun `verifies a write in a long document whose window moves with the caret`() =
        runTest {
            val words = (1..2_000).joinToString(" ") { "word$it" }
            val expectedCarets = mapOf("word800 " to 7_999, "word1040 " to 8_000)

            for ((word, expectedCaret) in expectedCarets) {
                val start = words.indexOf(word)
                val document = words.replaceRange(start, start + 4, "worrd")
                val session = attach(FakeEditor(this, document, caret = 8_000))

                val outcome = session.bridge.applyReplacement(proposal(start, "worrd"), "word", 8_000)
                advanceUntilIdle()

                assertEquals(EditOutcome.APPLIED_VERIFIED, outcome)
                assertEquals(words, session.editor.text)
                assertEquals(expectedCaret..expectedCaret, session.editor.selection)
            }
        }

    @Test
    fun `does not verify a write that the new window no longer shows`() {
        val document = "teh" + "a".repeat(9_000)
        val before = RawSurroundingText(document.substring(0, 4_000), 2_000, 2_000, offset = 0)
        val after = RawSurroundingText(document.substring(3_000, 7_000), 2_000, 2_000, offset = 3_000)

        assertEquals(EditOutcome.PARTIAL_OR_OFFSET_MISMATCH, SpanEdit(0, "teh", "the").classify(before, after))
    }

    @Test
    fun `applies a double tap only once`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))

            val outcomes =
                List(2) { async { session.bridge.applyReplacement(proposal(6, "teh"), "the", 13) } }.awaitAll()

            assertEquals(listOf(EditOutcome.APPLIED_VERIFIED, EditOutcome.STALE_ABORTED), outcomes)
            assertEquals("I saw the cat", session.editor.text)
        }

    @Test
    fun `reports a connection lost when the field closes during the write`() =
        runTest {
            val editor = FakeEditor(this, "teh", caret = 3)
            editor.commitLatencyMs = 1_000
            val session = attach(editor)
            val outcome = async { session.bridge.applyReplacement(proposal(0, "teh"), "the", 3) }
            advanceTimeBy(100)

            session.bridge.finishInput(session.field)

            assertEquals(EditOutcome.CONNECTION_LOST, outcome.await())
        }

    @Test
    fun `does not commit into a field that closes as the selection is confirmed`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))
            val notify = session.editor.onUpdateSelection
            session.editor.onUpdateSelection = { start, end, composingStart, composingEnd ->
                notify(start, end, composingStart, composingEnd)
                session.bridge.finishInput(session.field)
            }

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)

            assertEquals(EditOutcome.CONNECTION_LOST, outcome)
            assertTrue(session.editor.calls.none { it.startsWith("commit") })
        }

    @Test
    fun `verifies a write and restores the caret when the editor restarts its input in response`() =
        runTest {
            val outcomes =
                mapOf<EditOutcome, (String, IntRange, String) -> String>(
                    EditOutcome.APPLIED_VERIFIED to ::replaceSelection,
                    EditOutcome.NO_OP_IGNORED to { document, _, _ -> document },
                )

            for ((expected, commitResult) in outcomes) {
                val session = attach(FakeEditor(this, "I saw teh big catt", caret = 18))
                val restarted = restartOnCommit(session, commitResult = commitResult)

                val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 18)
                advanceUntilIdle()

                assertEquals(expected, outcome)
                assertEquals(18..18, restarted().selection)
            }
        }

    @Test
    fun `waits to verify a write until the restarted field is allowed`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))
            val restarted = restartOnCommit(session)
            session.listener.allowsAtOnce = false

            val outcome = async { session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13) }
            advanceTimeBy(1_500)
            assertEquals(emptyList<String>(), restarted().calls)
            session.listener.allowReading()

            assertEquals(EditOutcome.APPLIED_VERIFIED, outcome.await())
        }

    @Test
    fun `leaves another field alone that the restarted input shows`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))
            val restarted = restartOnCommit(session) { _, _, _ -> "another field" }

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)
            advanceUntilIdle()

            assertEquals(EditOutcome.CONNECTION_LOST, outcome)
            assertTrue(restarted().calls.all { it == "read" })
        }

    @Test
    fun `does not follow a write into an input session of another editor`() =
        runTest {
            val otherKind = inputContext.copy(fieldKind = FieldKind.PASSWORD)
            for ((context, restarting) in listOf(inputContext to false, otherKind to true)) {
                val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))
                val next = restartOnCommit(session, context, restarting)

                val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)
                advanceUntilIdle()

                assertEquals(EditOutcome.CONNECTION_LOST, outcome)
                assertEquals(emptyList<String>(), next().calls)
            }
        }

    @Test
    fun `does not leave the match selected when the input restarts before the commit`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))
            val restarted = FakeEditor(this, "I saw teh cat", caret = 13)
            session.editor.adjustSelection = { selection ->
                if (selection == 6..9) {
                    restarted.selection = selection
                    session.bridge.startInput(inputContext, restarted, restarting = true)
                }
                selection
            }

            val outcome = session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)
            advanceUntilIdle()

            assertEquals(EditOutcome.CONNECTION_LOST, outcome)
            assertEquals("I saw teh cat", restarted.text)
            assertEquals(13..13, restarted.selection)
        }

    @Test
    fun `finishes a write whose caller is cancelled`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))
            val caller = launch { session.bridge.applyReplacement(proposal(6, "teh"), "the", 13) }
            runCurrent()
            assertEquals(listOf("read", "select 6..9"), session.editor.calls)

            caller.cancel()
            advanceUntilIdle()

            assertEquals("I saw the cat", session.editor.text)
            assertEquals(13..13, session.editor.selection)
        }

    // Suppression

    @Test
    fun `holds back its own selection callbacks and forwards one afterwards`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))

            assertEquals(
                EditOutcome.APPLIED_VERIFIED,
                session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13),
            )
            val appliedAt = currentTime
            advanceTimeBy(300)
            assertEquals(emptyList<String>(), session.listener.events)

            advanceUntilIdle()
            assertEquals(listOf("selection"), session.listener.events)
            assertEquals(appliedAt + 300, currentTime)
        }

    @Test
    fun `reports typing that happens while callbacks are held back`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            editor.reportsUpdates = false
            val session = attach(editor)
            session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)
            advanceTimeBy(100)

            session.bridge.updateSelection(session.field, 14, 14, 13, 14)
            session.bridge.updateSelection(session.field, 15, 15, 13, 15)
            assertEquals(emptyList<String>(), session.listener.events)
            advanceUntilIdle()

            assertEquals(listOf("selection"), session.listener.events)
            session.bridge.updateSelection(session.field, 16, 16, 13, 16)
            assertEquals(listOf("selection", "selection"), session.listener.events)
        }

    @Test
    fun `forwards nothing after the write when nothing was held back`() =
        runTest {
            val editor = FakeEditor(this, "I saw teh cat", caret = 13)
            editor.reportsUpdates = false
            val session = attach(editor)

            session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)
            advanceUntilIdle()

            assertEquals(emptyList<String>(), session.listener.events)
        }

    @Test
    fun `does not forward a held back callback after the field closed`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw teh cat", caret = 13))
            session.bridge.applyReplacement(proposal(6, "teh"), "the", originalCaretAbs = 13)
            runCurrent()

            session.bridge.finishInput(session.field)
            advanceUntilIdle()

            assertEquals(listOf("finish"), session.listener.events)
        }

    // Undo

    @Test
    fun `undo puts the original text and caret back`() =
        runTest {
            val session = attach(FakeEditor(this, "I saw two cat", caret = 13))
            val undo = UndoSnapshot(absStart = 6, originalText = "twoo", replacementText = "two")

            assertEquals(EditOutcome.APPLIED_VERIFIED, session.bridge.applyUndo(undo))
            advanceUntilIdle()

            assertEquals("I saw twoo cat", session.editor.text)
            assertEquals(14..14, session.editor.selection)
        }

    @Test
    fun `undo restores deleted text`() =
        runTest {
            val session = attach(FakeEditor(this, "the cat", caret = 3))
            val undo = UndoSnapshot(absStart = 3, originalText = " the", replacementText = "")

            assertEquals(EditOutcome.APPLIED_VERIFIED, session.bridge.applyUndo(undo))
            advanceUntilIdle()

            assertEquals("the the cat", session.editor.text)
            assertEquals(7..7, session.editor.selection)
        }

    @Test
    fun `undo does not write once the replacement was edited or cannot be located`() =
        runTest {
            val undo = UndoSnapshot(absStart = 0, originalText = "teh", replacementText = "the")

            val edited = attach(FakeEditor(this, "then", caret = 4))
            edited.editor.replaceDocument("thn")
            assertEquals(EditOutcome.STALE_ABORTED, edited.bridge.applyUndo(undo))

            val unlocatedEditor = FakeEditor(this, "x the", caret = 4)
            unlocatedEditor.reportsOffset = false
            unlocatedEditor.reportsUpdates = false
            val unlocated = attach(unlocatedEditor)
            assertEquals(EditOutcome.OFFSET_UNKNOWN_MINUS_ONE, unlocated.bridge.applyUndo(undo))

            assertEquals(listOf("read"), edited.editor.calls)
            assertEquals(listOf("read"), unlocated.editor.calls)
        }

    private class Session(
        val bridge: AccessibilityInputBridge,
        val editor: FakeEditor,
        val field: EditorField,
        val listener: RecordingListener,
    )

    private fun TestScope.newBridge(listener: EditorSessionListener): AccessibilityInputBridge {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return AccessibilityInputBridge(listener, dispatcher, dispatcher) { currentTime }
    }

    private fun TestScope.attach(editor: FakeEditor): Session {
        val listener = RecordingListener()
        val bridge = newBridge(listener)
        val field = bridge.startInput(inputContext, editor, restarting = false)
        editor.onUpdateSelection = { start, end, composingStart, composingEnd ->
            bridge.updateSelection(field, start, end, composingStart, composingEnd)
        }
        if (editor.reportsUpdates) editor.notifySelection()
        listener.events.clear()
        return Session(bridge, editor, field, listener)
    }

    /**
     * Answers the next commit with a new input session on the text that [commitResult] gives. The framework ignores
     * commands sent through the old one, so the new one has an editor of its own.
     */
    private fun TestScope.restartOnCommit(
        session: Session,
        context: InputContext = inputContext,
        restarting: Boolean = true,
        commitResult: (String, IntRange, String) -> String = ::replaceSelection,
    ): () -> FakeEditor {
        lateinit var restarted: FakeEditor
        session.editor.commitResult = { document, selection, text ->
            commitResult(document, selection, text).also {
                restarted = FakeEditor(this, it, caret = 0)
                session.bridge.startInput(context, restarted, restarting)
            }
        }
        return { restarted }
    }

    private fun proposal(
        start: Int,
        original: String,
    ) = MatchProposal(
        id = "RULE:$start",
        windowStart = start,
        windowEnd = start + original.length,
        absStart = start,
        absEnd = start + original.length,
        originalText = original,
        leftContext = "",
        rightContext = "",
        message = "",
        shortMessage = null,
        ruleId = "RULE",
        issueType = null,
        categoryId = null,
        replacements = emptyList(),
    )

    private companion object {
        val inputContext =
            InputContext(
                packageName = "com.example.chat",
                editorInfoValid = true,
                fieldKind = FieldKind.PROSE,
                isWebPage = false,
                noPersonalizedLearning = false,
                isEditable = true,
            )
    }
}

private class RecordingListener : EditorSessionListener {
    val events = mutableListOf<String>()
    var allowsAtOnce = true
    var allowReading: () -> Unit = {}

    override fun onStartInput(
        context: InputContext,
        restarting: Boolean,
        allowReading: () -> Unit,
    ) {
        events += "start ${context.packageName} $restarting"
        this.allowReading = allowReading
        if (allowsAtOnce) allowReading()
    }

    override fun onSelectionUpdated() {
        events += "selection"
    }

    override fun onFinishInput() {
        events += "finish"
    }
}

private fun replaceSelection(
    document: String,
    selection: IntRange,
    text: String,
) = document.replaceRange(selection.first, selection.last, text)

/** Follows the framework's behaviour for accessibility services: commits finish the composition, then replace the selection. */
private class FakeEditor(
    private val scope: CoroutineScope,
    var text: String,
    caret: Int,
    var composing: Pair<Int, Int>? = null,
) : RawInputConnection {
    var selection = caret..caret
    val calls = mutableListOf<String>()
    var maxConcurrentReads = 0
    private var activeReads = 0

    var readDurationMs = 0L
    var selectionLatencyMs = 5L
    var commitLatencyMs = 5L
    var reportLatencyMs = 0L
    var reportsOffset = true
    var reportsSelection = true
    var reportsUpdates = true
    var ignoresMutations = false
    var surroundingOverride: (() -> RawSurroundingText?)? = null
    var adjustSelection: (IntRange) -> IntRange = { it }
    var commitResult: (String, IntRange, String) -> String = ::replaceSelection
    var onUpdateSelection: (Int, Int, Int, Int) -> Unit = { _, _, _, _ -> }

    override suspend fun getSurroundingText(
        beforeLength: Int,
        afterLength: Int,
    ): RawSurroundingText? {
        calls += "read"
        activeReads++
        maxConcurrentReads = maxOf(maxConcurrentReads, activeReads)
        val override = surroundingOverride
        val result = if (override != null) override() else surroundingText(beforeLength, afterLength)
        withContext(NonCancellable) { delay(readDurationMs) }
        activeReads--
        return result
    }

    private fun surroundingText(
        beforeLength: Int,
        afterLength: Int,
    ): RawSurroundingText {
        val start = maxOf(0, selection.first - beforeLength)
        val end = minOf(text.length, selection.last + afterLength)
        return RawSurroundingText(
            text = text.substring(start, end),
            selectionStart = if (reportsSelection) selection.first - start else -1,
            selectionEnd = if (reportsSelection) selection.last - start else -1,
            offset = if (reportsOffset) start else -1,
        )
    }

    override fun setSelection(
        start: Int,
        end: Int,
    ) {
        calls += "select $start..$end"
        mutateAfter(selectionLatencyMs) {
            if (start >= 0 && end <= text.length) selection = adjustSelection(start..end)
        }
    }

    override fun commitText(text: String) {
        calls += "commit $text"
        mutateAfter(commitLatencyMs) {
            val before = this.text
            this.text = commitResult(before, selection, text)
            composing = null
            if (this.text != before) minOf(selection.first + text.length, this.text.length).let { selection = it..it }
        }
    }

    private fun mutateAfter(
        latencyMs: Long,
        mutation: () -> Unit,
    ) {
        scope.launch {
            delay(latencyMs)
            if (ignoresMutations) return@launch
            mutation()
            delay(reportLatencyMs)
            if (reportsUpdates) notifySelection()
        }
    }

    fun replaceDocument(newText: String) {
        text = newText
        selection = newText.length..newText.length
    }

    fun notifySelection() {
        onUpdateSelection(selection.first, selection.last, composing?.first ?: -1, composing?.second ?: -1)
    }
}
