package io.github.clementpoiret.ltandroid.bridge

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val READ_TIMEOUT_MS = 200L

/**
 * Runs at most one editor read at a time, so that a hung target app can never hold more than one thread.
 *
 * Every caller is answered by a read that began after it asked: callers arriving during a read share a single further
 * read, because the running one may already have captured text that has changed since.
 */
internal class SingleFlightReader(
    private val ioScope: CoroutineScope,
) {
    private class ReadRequest(
        val field: EditorField,
    ) {
        val result = CompletableDeferred<RawSurroundingText?>()
    }

    private val lock = Any()
    private var readInFlight = false
    private val pendingRereads = ArrayDeque<ReadRequest>()

    /** Returns null when the field is not allowed, the editor has no text to offer or it did not answer in time. */
    suspend fun read(
        field: EditorField,
        timeoutMs: Long = READ_TIMEOUT_MS,
    ): RawSurroundingText? {
        val request = enqueue(field)
        return withTimeoutOrNull(timeoutMs) { request.result.await() }
    }

    private fun enqueue(field: EditorField): ReadRequest =
        synchronized(lock) {
            if (readInFlight) {
                pendingRereads.find { it.field === field } ?: ReadRequest(field).also(pendingRereads::add)
            } else {
                readInFlight = true
                ReadRequest(field).also(::launchReads)
            }
        }

    // The blocking call cannot be interrupted, so it runs apart from its callers and outlives their timeout.
    private fun launchReads(first: ReadRequest) {
        ioScope.launch {
            var request: ReadRequest? = first
            while (request != null) {
                val field = request.field
                request.result.complete(if (field.mayBeRead && !field.closed) readLocated(field) else null)
                request = nextRequest()
            }
        }
    }

    private suspend fun readLocated(field: EditorField): RawSurroundingText? {
        val selection = field.selection.value
        val surrounding = field.connection.getSurroundingText(WINDOW_RADIUS, WINDOW_RADIUS)
        // A selection that changed meanwhile may belong to another text than the one just read.
        return if (field.selection.value == selection) surrounding?.locatedBy(selection.start) else surrounding
    }

    private fun nextRequest(): ReadRequest? =
        synchronized(lock) {
            pendingRereads.removeFirstOrNull().also { if (it == null) readInFlight = false }
        }
}
