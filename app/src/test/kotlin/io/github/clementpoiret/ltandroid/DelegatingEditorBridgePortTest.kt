package io.github.clementpoiret.ltandroid

import io.github.clementpoiret.ltandroid.session.EditOutcome
import io.github.clementpoiret.ltandroid.session.EditorBridgePort
import io.github.clementpoiret.ltandroid.session.MatchProposal
import io.github.clementpoiret.ltandroid.session.TextSnapshot
import io.github.clementpoiret.ltandroid.session.UndoSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DelegatingEditorBridgePortTest {
    private val port = DelegatingEditorBridgePort()

    @Test
    fun `returns the text at once when the app answers`() =
        runTest {
            port.delegate = editorBusyFor(0)

            assertEquals(TEXT, port.readSnapshot("session", revision = 1))
            assertEquals(0, currentTime)
        }

    @Test
    fun `waits for the text of an app that is busy for a moment`() =
        runTest {
            port.delegate = editorBusyFor(2_000)

            assertEquals(TEXT, port.readSnapshot("session", revision = 1))
        }

    @Test
    fun `gives up on an app that never answers`() =
        runTest {
            port.delegate = editorBusyFor(Long.MAX_VALUE)

            assertNull(port.readSnapshot("session", revision = 1))
            assertTrue("Gave up after $currentTime ms", currentTime in 2_000L..10_000L)
        }

    private fun TestScope.editorBusyFor(busyMs: Long) =
        object : EditorBridgePort {
            override suspend fun readSnapshot(
                sessionId: String,
                revision: Long,
            ): TextSnapshot? {
                if (currentTime >= busyMs) return TEXT
                delay(READ_TIMEOUT_MS)
                return null
            }

            override suspend fun applyReplacement(
                proposal: MatchProposal,
                replacement: String,
                originalCaretAbs: Int,
            ): EditOutcome = error("Not part of these tests")

            override suspend fun applyUndo(undo: UndoSnapshot): EditOutcome = error("Not part of these tests")
        }

    private companion object {
        const val READ_TIMEOUT_MS = 200L
        val TEXT =
            TextSnapshot(
                sessionId = "session",
                documentRevision = 1,
                text = "I will send teh",
                windowAbsoluteOffset = 0,
                selectionStart = 15,
                selectionEnd = 15,
                composingStart = 12,
                composingEnd = 15,
            )
    }
}
