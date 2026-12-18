package com.rosan.ruto.dot

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DotShareStateTest {
    private val display = DotScreen(8, "unique", "test")
    private val seen = DotObservation(display, 576, 1280, 1080, 2400, DotWindow(10, "app.test"))
    private var now = 0L
    private var alive = true
    private var allocated = 0
    private var released = 0
    private var probes = 0
    private var canRelease = true
    private val closed = CompletableDeferred<Unit>()
    private fun state(selected: DotScreen? = null) =
        DotShareState(selected, selected == null, { alive }, { now }) { now += it }

    private fun lease(result: () -> DotScreen? = { display }) = object : DotLease {
        override fun allocate(): DotScreen? {
            allocated++
            return result()
        }
        override fun release(): Boolean {
            released++
            if (canRelease) closed.complete(Unit)
            return canRelease
        }
    }

    private suspend fun DotShareState.create(
        readyOn: Int = 1,
        present: Boolean = true,
        launch: (suspend (DotScreen) -> Unit)? = null
    ) = submit {
        prepare({ lease() }, { present }, {
            probes++
            if (probes < readyOn) assertNull(target)
            probes >= readyOn
        }, launch)
    }

    private suspend fun rejects(reason: DotReason, block: suspend () -> Unit) {
        try {
            block()
            error("Expected $reason")
        } catch (e: DotFailure) {
            assertEquals(reason, e.reason)
        }
    }

    @Test fun delayedPixelsAndConcurrentReconnect() = runBlocking {
        val state = state()
        val first = async { state.create(3) }
        val second = async { state.create(3) }
        first.await()
        second.await()
        assertEquals(1, allocated)
        assertEquals(4, probes)
        assertEquals(display, state.target)
        assertNull(state.lastRead.value)
        assertEquals(225L, now)
        state.close()
        withTimeout(2000) { closed.await() }
        assertEquals(1, released)
    }

    @Test fun noPixelsNeverReportsReadyOrLaunches() = runBlocking {
        val state = state()
        rejects(DotReason.NOT_READY) { state.create(Int.MAX_VALUE) { error("launch without pixels") } }
        assertEquals(6, probes)
        assertEquals(1, released)
        assertNull(state.target)
        assertTrue(now in 1..2500L)
        state.close()
    }

    @Test fun inaccessibleDisplayApiRollsBackAndLeavesQueueUsable() = runBlocking {
        val state = state()
        withTimeout(2000) {
            for (failure in listOf(NoSuchFieldError("displayId"), UnsupportedOperationException())) {
                rejects(DotReason.UNAVAILABLE) {
                    state.submit { state.prepare({ lease() }, { true }, { throw failure }) }
                }
                assertNull(state.target)
                assertEquals(allocated, released)
            }
            state.create()
            assertEquals(display, state.target)
            assertEquals(3, allocated)
            assertEquals(2, released)
            state.close()
        }
    }

    @Test fun unreadableReconnectWithdrawsTargetButReusesItsLease() = runBlocking {
        val state = state()
        state.create()
        val token = state.submit { state.record(seen, true, true)!! }
        rejects(DotReason.NOT_READY) {
            state.submit { state.prepare({ error("duplicate") }, { true }, { false }) }
        }
        assertNull(state.target)
        assertNull(state.lastRead.value)
        rejects(DotReason.FRAME_INVALID) { state.submit { state.consume(token) } }
        state.create()
        assertEquals(display, state.target)
        assertEquals(1, allocated)
        assertEquals(0, released)
        state.close()
        withTimeout(2000) { closed.await() }
    }

    @Test fun freshPixelsCanRecoverOnlyTheSameLiveLease() = runBlocking {
        val state = state()
        state.create()
        val old = state.submit { state.record(seen, true, true)!! }
        rejects(DotReason.NOT_READY) {
            state.submit { state.prepare({ error("duplicate") }, { true }, { false }) }
        }
        state.submit {
            assertNull(state.target)
            assertSame(display, state.allocated)
            rejects(DotReason.SESSION_CHANGED) { state.record(seen, true, false) }
            rejects(DotReason.SESSION_CHANGED) {
                state.record(seen.copy(screen = display.copy()), true, true, captured = true)
            }
            assertNull(state.target)
            val token = state.record(seen, true, true, captured = true)!!
            assertSame(display, state.target)
            rejects(DotReason.FRAME_INVALID) { state.consume(old) }
            assertEquals(seen, state.consume(token))
            state.release()
            rejects(DotReason.SESSION_CHANGED) { state.record(seen, true, true, captured = true) }
            assertNull(state.target)
        }
        assertEquals(1, allocated)
        assertEquals(1, released)
        state.close()
    }

    @Test(timeout = 10_000) fun screenManagerCanCloseAnUnreadableLeaseAndRetryOnlyItsOwnRelease() = runBlocking {
        val state = state()
        state.create()
        rejects(DotReason.NOT_READY) {
            state.submit { state.prepare({ error("duplicate") }, { true }, { false }) }
        }
        assertNull(state.target)
        state.submit {
            assertFalse(state.releaseIfOwned(display.id, "reused-id"))
            assertFalse(state.releaseIfOwned(0, display.uniqueId))
            assertEquals(0, released)
            canRelease = false
            rejects(DotReason.RELEASE_PENDING) { state.releaseIfOwned(display.id, display.uniqueId) }
            assertNull(state.allocated)
            rejects(DotReason.SESSION_CHANGED) { state.record(seen, true, true, captured = true) }
            canRelease = true
            assertFalse(state.releaseIfOwned(display.id, "reused-id"))
            assertTrue(state.releaseIfOwned(display.id, display.uniqueId))
            assertFalse(state.releaseIfOwned(display.id, display.uniqueId))
        }
        assertEquals(2, released)
        assertEquals(1, allocated)
        state.close()
    }

    @Test fun onlyNewAllocationRollsBackOnLaunchFailure() = runBlocking {
        val state = state()
        val refuse: suspend (DotScreen) -> Unit = { fail(DotReason.ANDROID_REJECTED) }
        rejects(DotReason.ANDROID_REJECTED) { state.create(launch = refuse) }
        assertEquals(1, released)
        state.create()
        rejects(DotReason.ANDROID_REJECTED) { state.create(launch = refuse) }
        assertEquals(display, state.target)
        assertEquals(1, released)
        // A stale target is not evidence that the replacement belonged to an earlier task.
        rejects(DotReason.ANDROID_REJECTED) { state.create(present = false, launch = refuse) }
        assertEquals(3, allocated)
        assertEquals(3, released)
        assertNull(state.target)
        state.close()
    }

    @Test fun selectedDisplayIsNeverOwnedAndMainIsRejected() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) { state(display.copy(id = 0)) }
        val state = state(display)
        rejects(DotReason.SESSION_CHANGED) { state.create() }
        rejects(DotReason.SESSION_CHANGED) { state.submit { state.release() } }
        assertEquals(display, state.target)
        state.close()
        assertNull(state.target)
        assertEquals(0, allocated)
        assertEquals(0, released)
    }

    @Test fun stopDuringAllocationDoesNotWaitForIpcOrPublishItsResult() = runBlocking {
        val state = state()
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            rejects(DotReason.SESSION_CHANGED) {
                state.submit {
                    state.prepare({ lease {
                        started.countDown()
                        check(resume.await(2, TimeUnit.SECONDS))
                        display
                    } }, { true }, { error("capture after stop") })
                }
            }
        }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        state.close()
        assertNull(state.target)
        resume.countDown()
        pending.await()
        withTimeout(2000) { closed.await() }
        assertEquals(1, released)
        rejects(DotReason.SESSION_CHANGED) { state.create() }
    }

    @Test fun connectionLossAndExpiryDuringProbeNeverLaunch() = runBlocking {
        for (disconnect in listOf(true, false)) {
            var connected = true
            val state = state()
            rejects(DotReason.SESSION_CHANGED) {
                state.submit({ connected }) {
                    state.prepare({ lease() }, { true }, {
                        if (disconnect) connected = false else alive = false
                        true
                    }) { error("late launch") }
                }
            }
            assertNull(state.target)
            state.close()
        }
        assertEquals(2, released)
    }

    @Test fun ambiguousReleaseBlocksSecondAllocationUntilCleanupSucceeds() = runBlocking {
        val state = state()
        state.create()
        canRelease = false
        rejects(DotReason.RELEASE_PENDING) { state.submit { state.release() } }
        assertNull(state.target)
        rejects(DotReason.RELEASE_PENDING) { state.create() }
        assertEquals(1, allocated)
        canRelease = true
        state.create()
        assertEquals(2, allocated)
        state.submit { state.release(); state.release() }
        assertEquals(4, released)
        state.close()
    }

    @Test fun singleUseCrossTransportExpiryAndReconnect() = runBlocking {
        val state = state(display)
        state.submit {
            fun issue() = checkNotNull(state.record(seen, remoteRead = true, control = true))
            assertNull(state.record(seen, true, false))
            val old = issue()
            val current = issue()
            rejects(DotReason.FRAME_INVALID) { state.consume(old) }
            now = 29_999
            assertEquals(seen, state.consume(current))
            rejects(DotReason.FRAME_INVALID) { state.consume(current) }
            val expired = issue()
            now += 30_000
            rejects(DotReason.FRAME_EXPIRED) { state.consume(expired) }
            val beforeReconnect = issue()
            state.disconnected()
            rejects(DotReason.SESSION_CHANGED) { state.consume(beforeReconnect) }
            state.record(seen, false, false)
            val token = issue()
            state.consume(null)
            rejects(DotReason.FRAME_INVALID) { state.consume(token) }
            state.record(seen, false, false)
            state.consume(issue())
            rejects(DotReason.FRAME_INVALID) { state.consume(null) }
            val lost = issue()
            state.forget()
            assertNull(state.lastRead.value)
            rejects(DotReason.FRAME_INVALID) { state.consume(lost) }
        }
        state.close()
    }

    @Test fun cancelledPreviewCannotConsumeAnotherClientsControlFrame() = runBlocking {
        val state = state(display)
        val token = state.submit { state.record(seen, true, true)!! }
        rejects(DotReason.SESSION_CHANGED) {
            state.submit({ false }) { error("cancelled preview must not capture") }
        }
        state.submit { assertEquals(seen, state.consume(token)) }
        state.close()
    }

    @Test fun inFlightBytesCannotOutliveActionsDisconnectOrStop() = runBlocking {
        val state = state(display)
        state.submit {
            state.record(seen, false, false)
            val beforeTap = state.deliveryCheck()
            assertTrue(beforeTap())
            state.consume(null)
            assertFalse(beforeTap())
            val beforeReconnect = state.deliveryCheck()
            state.disconnected()
            assertFalse(beforeReconnect())
            val beforeResize = state.deliveryCheck()
            state.invalidate()
            assertFalse(beforeResize())
        }
        val beforeStop = state.deliveryCheck()
        state.close()
        assertFalse(beforeStop())
    }

    @Test fun foregroundAndBoundsAreIndependentOfTtl() = runBlocking {
        val foreground = DotForeground()
        foreground.expect("app.test")
        foreground.verify(null, null)
        foreground.verify(seen.window, seen.window)
        rejects(DotReason.FOREGROUND_CHANGED) { foreground.verify(null, null) }
        rejects(DotReason.FOREGROUND_CHANGED) { foreground.verify(seen.window, DotWindow(11, "app.test")) }
        val other = DotWindow(10, "app.other")
        rejects(DotReason.FOREGROUND_CHANGED) { foreground.verify(other, other) }
        seen.checkBounds(0, 0, 575, 1279)
        rejects(DotReason.OUT_OF_BOUNDS) { seen.checkBounds(-1, 0, 0, 0) }
        rejects(DotReason.OUT_OF_BOUNDS) { seen.checkBounds(0, 0, 576, 1) }
        rejects(DotReason.OUT_OF_BOUNDS) { seen.checkBounds(1, 1280, 1, 0) }
    }
}
