package com.rosan.ruto.dot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DotInputHistoryTest {
    private val display = DotScreen(8, "test", "secondary")
    private val seen = DotObservation(display, 100, 100, 100, 100, null)
    private fun state() = DotShareState(display, false, { true }, { 0L })

    @Test fun onlyLast32Of100RemainInOrder() {
        val history = DotInputHistory()
        assertNull(history.recent())
        val kinds = DotInputKind.entries
        val results = DotInputStatus.entries
        repeat(100) { i ->
            history.append(kinds[i % kinds.size], results[(i / kinds.size) % results.size])
        }
        repeat(32) { offset ->
            val i = 99 - offset
            assertEquals(DotInputReceipt(i + 1L, kinds[i % kinds.size], results[(i / kinds.size) % results.size]),
                history.recent(offset))
        }
        assertNull(history.recent(-1))
        assertNull(history.recent(32))
        history.clear()
        assertNull(history.recent())
        history.append(DotInputKind.TEXT, DotInputStatus.UNKNOWN)
        assertEquals(1L, history.recent()!!.sequence)
        assertNull(history.recent(1))
    }

    @Test fun maskedStorageIsOverwrittenOnClear() {
        val history = DotInputHistory()
        fun bytes(name: String) = DotInputHistory::class.java.getDeclaredField(name).run {
            isAccessible = true
            get(history) as ByteArray
        }
        val slots = bytes("slots")
        val masks = bytes("masks")
        // The first enum pair packs to zero, so every masked byte must be non-zero.
        repeat(32) { history.append(DotInputKind.TAP, DotInputStatus.SUBMITTED_UNVERIFIED) }
        assertTrue(slots.all { it.toInt() != 0 })
        assertEquals(DotInputKind.TAP, history.recent()!!.kind)
        history.newTurn()
        assertArrayEquals(ByteArray(32), slots)
        assertArrayEquals(ByteArray(32), masks)
        history.append(DotInputKind.TEXT, DotInputStatus.UNKNOWN)
        assertEquals(33L, history.recent()!!.sequence)
        assertNull(history.recent(1))
        history.clear()
        assertArrayEquals(ByteArray(32), slots)
        assertArrayEquals(ByteArray(32), masks)
    }

    @Test fun askingForHelpRemovesTheHintAndBlocksNewDispatch() = runBlocking {
        val state = state()
        try {
            state.submit {
                state.dispatchMcpInput(DotInputKind.TEXT) { true }
                state.requestHelp(display, DotHelpReason.UNCERTAIN_RESULT)
            }
            assertNull(state.lastMcpInput())
            try {
                state.submit {
                    state.dispatchMcpInput(DotInputKind.TAP) { error("Unexpected input") }
                }
                error("Expected pause")
            } catch (e: DotFailure) {
                assertEquals(DotReason.HANDOFF_PENDING, e.reason)
            }
            assertNull(state.lastMcpInput())
        } finally { state.close() }
    }

    @Test fun freshFramesAndReconnectPreserveFactsButNeverAuthorizeReplay() = runBlocking {
        val state = state()
        try {
            state.submit {
                val token = state.record(seen, true, true, true)!!
                state.consume(token)
                state.dispatchMcpInput(DotInputKind.SWIPE) { true }
                state.disconnected()
                state.record(seen, true, true, true)
                try {
                    state.consume(token)
                    error("Replayed input")
                } catch (e: DotFailure) {
                    assertEquals(DotReason.FRAME_INVALID, e.reason)
                }
            }
            assertEquals(DotInputReceipt(1, DotInputKind.SWIPE, DotInputStatus.SUBMITTED_UNVERIFIED),
                state.lastMcpInput())
            state.transfer(display, state.control.value)
            assertNull(state.lastMcpInput())
            state.transfer(display, state.control.value)
            assertNull(state.lastMcpInput())
            state.submit {
                state.record(seen, true, true, true)
                state.dispatchMcpInput(DotInputKind.NAVIGATION) { true }
            }
            assertEquals(2L, state.lastMcpInput()!!.sequence)
            state.submit { state.forget() }
            assertNull(state.lastMcpInput())
        } finally { state.close() }
    }

    @Test fun failedOrInterruptedSubmissionIsUncertainAndNeverRetried() = runBlocking {
        val state = state()
        var calls = 0
        try {
            assertFalse(state.submit { state.dispatchMcpInput(DotInputKind.TEXT) { calls++; false } })
            assertEquals(DotInputStatus.UNKNOWN, state.lastMcpInput()!!.status)
            try {
                state.submit { state.dispatchMcpInput(DotInputKind.DOUBLE_TAP) { calls++; fail(DotReason.LOCKED) } }
                error("Lost original rejection")
            } catch (e: DotFailure) {
                assertEquals(DotReason.LOCKED, e.reason)
            }
            assertEquals(2, calls)
            assertEquals(DotInputReceipt(2, DotInputKind.DOUBLE_TAP, DotInputStatus.UNKNOWN), state.lastMcpInput())
        } finally { state.close() }
    }

    @Test fun stopCannotBeUndoneByLateDispatch() = runBlocking {
        val state = state()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        state.submit { state.dispatchMcpInput(DotInputKind.TAP) { true } }
        val late = async {
            try {
                state.submit {
                    state.dispatchMcpInput(DotInputKind.LONG_PRESS) {
                        started.complete(Unit)
                        finish.await()
                        true
                    }
                }
                error("Closed share accepted a late result")
            } catch (e: DotFailure) { e.reason }
        }
        try {
            withTimeout(3000) { started.await() }
            assertEquals(1L, state.lastMcpInput()!!.sequence)
        } finally {
            state.close()
            finish.complete(Unit)
        }
        assertEquals(DotReason.SESSION_CHANGED, late.await())
        assertNull(state.lastMcpInput())
    }
}
