package com.rosan.ruto.dot

import java.net.Socket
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

    @Test fun handoffPausesClientsWithoutGivingTouchOrClosingTheShare() = runBlocking {
        val state = state(display)
        val before = state.control.value
        val token = state.submit {
            state.record(seen, false, false, captured = true)
            state.record(seen, true, true, captured = true)!!
        }
        val pendingImage = state.deliveryCheck()
        val request = state.submit { state.requestHelp(display, DotHelpReason.BLOCKED) }
        val waiting = state.control.value
        assertSame(request, waiting.request)
        assertTrue(waiting.paused)
        assertFalse(waiting.owner)
        assertTrue(state.open())
        assertFalse(pendingImage())
        assertNull(state.lastRead.value)
        rejects(DotReason.HANDOFF_PENDING) { state.checkClient(before) }
        rejects(DotReason.HANDOFF_PENDING) { state.submit { state.consume(token) } }
        rejects(DotReason.HANDOFF_PENDING) { state.submit { state.consume(null) } }
        rejects(DotReason.HANDOFF_PENDING) { state.submit { state.requestHelp(display, DotHelpReason.DECISION) } }
        state.submitLocal {
            state.recordPreview(seen, now)
            rejects(DotReason.FRAME_INVALID) { state.consumePreview(waiting, seen) }
        }
        request.submitted.complete(false)
        state.disconnected()
        assertSame(waiting, state.control.value)
        rejects(DotReason.SESSION_CHANGED) { state.transfer(display, before) }
        state.transfer(display, waiting)
        assertTrue(state.control.value.owner)
        assertNull(state.control.value.request)
        rejects(DotReason.OWNER_CONTROL) { state.submit { state.release() } }
        state.transfer(display, state.control.value)
        assertFalse(state.control.value.paused)
        assertTrue(state.open())
        state.submit {
            rejects(DotReason.OBSERVE_REQUIRED) { state.consume(token) }
            rejects(DotReason.OBSERVE_REQUIRED) { state.requestHelp(display, DotHelpReason.BLOCKED) }
            val fresh = state.record(seen, true, true, captured = true)!!
            rejects(DotReason.FRAME_INVALID) { state.consume(token) }
            assertSame(seen, state.consume(fresh))
        }
        state.close()
        assertEquals(0, released)
    }

    @Test fun handoffDoesNotSurviveAStoppedShareOrTargetAnotherDisplay() = runBlocking {
        val state = state()
        state.create()
        rejects(DotReason.DISPLAY_CHANGED) { state.submit { state.requestHelp(display.copy(), DotHelpReason.BLOCKED) } }
        rejects(DotReason.SESSION_CHANGED) {
            state.submit({ false }) { state.requestHelp(display, DotHelpReason.DECISION) }
        }
        assertFalse(state.control.value.paused)
        state.submit { state.requestHelp(display, DotHelpReason.UNCERTAIN_RESULT) }
        val pending = state.control.value
        state.close()
        rejects(DotReason.SESSION_CHANGED) { state.transfer(display, pending) }
        withTimeout(2000) { closed.await() }
        assertNull(state.target)
        assertEquals(1, allocated)
        assertEquals(1, released)
    }

    @Test fun ownerPausesBothClientsAndRequiresFreshPixelsOnHandback() = runBlocking {
        val state = state()
        state.create()
        val original = state.control.value
        val token = state.submit {
            state.record(seen, false, false, captured = true)
            state.record(seen, true, true, captured = true)!!
        }
        val inFlight = state.deliveryCheck()
        state.transfer(display, original)
        assertFalse(inFlight())
        assertNull(state.lastRead.value)
        val owner = state.control.value
        assertTrue(owner.owner)
        state.disconnected()
        assertSame(owner, state.control.value)
        assertSame(display, state.target)
        rejects(DotReason.OWNER_CONTROL) { state.submit { error("must not read nodes or pixels") } }
        rejects(DotReason.OWNER_CONTROL) { state.submit { state.release() } }
        rejects(DotReason.OWNER_CONTROL) { state.create() }
        rejects(DotReason.OWNER_CONTROL) { state.submit { state.consume(null) } }
        assertFalse(state.deliveryCheck()())
        rejects(DotReason.SESSION_CHANGED) { state.transfer(display, original) }
        rejects(DotReason.SESSION_CHANGED) { state.transfer(display.copy(), owner) }
        rejects(DotReason.SESSION_CHANGED) { state.transfer(display, owner) { false } }
        assertSame(owner, state.control.value)
        state.transfer(display, owner)
        assertFalse(state.control.value.owner)
        rejects(DotReason.SESSION_CHANGED) { state.checkClient(original) }
        assertFalse(inFlight())
        state.submit {
            state.record(seen, true, false)
            rejects(DotReason.OBSERVE_REQUIRED) { state.requireImage() }
            rejects(DotReason.OBSERVE_REQUIRED) { state.consume(token) }
            val fresh = state.record(seen, true, true, captured = true)!!
            state.requireImage()
            rejects(DotReason.OBSERVE_REQUIRED) { state.consume(null) }
            rejects(DotReason.FRAME_INVALID) { state.consume(token) }
            assertSame(seen, state.consume(fresh))
            state.record(seen, false, false, captured = true)
            assertSame(seen, state.consume(null))
        }
        assertEquals(1, allocated)
        assertEquals(0, released)
        state.close()
        withTimeout(2000) { closed.await() }
        assertEquals(1, released)
    }

    @Test fun localTouchRequiresLatestVisibleFrameInThisTurn() = runBlocking {
        val state = state(display)
        val readOnly = state.control.value
        state.transfer(display, readOnly)
        val owner = state.control.value
        state.submitLocal {
            state.recordPreview(seen, now)
            rejects(DotReason.FRAME_INVALID) { state.consumePreview(readOnly, seen) }
            rejects(DotReason.FRAME_INVALID) { state.consumePreview(owner, seen.copy()) }
            state.consumePreview(owner, seen)
            rejects(DotReason.FRAME_INVALID) { state.consumePreview(owner, seen) }
            state.recordPreview(seen, now)
            now += 3000
            rejects(DotReason.FRAME_EXPIRED) { state.consumePreview(owner, seen) }
            state.recordPreview(seen, now)
            state.recordPreview(null, now)
            rejects(DotReason.FRAME_INVALID) { state.consumePreview(owner, seen) }
            state.recordPreview(seen, now)
        }
        state.transfer(display, owner)
        state.transfer(display, state.control.value)
        rejects(DotReason.FRAME_INVALID) { state.submitLocal { state.consumePreview(owner, seen) } }
        alive = false
        rejects(DotReason.SESSION_CHANGED) { state.transfer(display, state.control.value) }
        rejects(DotReason.SESSION_CHANGED) { state.submitLocal { error("expired") } }
        state.close()
        assertEquals(0, released)
    }

    @Test fun transferDrainsIpcAndRejectsQueuedWorkFromAnotherTurn() = runBlocking {
        val state = state(display)
        val original = state.control.value
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        withTimeout(3000) {
            val capture = async {
                state.submit {
                    entered.complete(Unit)
                    resume.await()
                    state.deliveryCheck()
                }
            }
            entered.await()
            val change = async(start = CoroutineStart.UNDISPATCHED) { state.transfer(display, original) }
            val queued = async(start = CoroutineStart.UNDISPATCHED) {
                rejects(DotReason.OWNER_CONTROL) { state.submit { error("late client action") } }
            }
            assertFalse(change.isCompleted)
            resume.complete(Unit)
            change.await()
            queued.await()
            assertFalse(capture.await()())
        }
        state.close()
    }

    @Test fun stopDuringTakeoverReleasesOnlyTheTemporaryDisplay() = runBlocking {
        val state = state()
        state.create()
        state.transfer(display, state.control.value)
        state.close()
        withTimeout(2000) { closed.await() }
        assertEquals(1, released)
        assertNull(state.target)
        rejects(DotReason.SESSION_CHANGED) { state.submitLocal { error("late touch") } }
    }

    @Test fun ownerBlocksDebugRequestsAndWithholdsPendingResponses() = runBlocking {
        val state = state(display)
        var captures = 0
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val snapshot = DotSnapshotServer.Snapshot {
            captures++
            started.countDown()
            check(finish.await(3, TimeUnit.SECONDS))
            "test image".toByteArray()
        }
        DotSnapshotServer(snapshot, null, null, null, 10, snapshot, null, null, null, snapshot,
            null, null, null, System::nanoTime) {
            val turn = state.control.value
            Runnable { state.checkClient(turn) }
        }.use { server ->
            fun read(path: String) = Socket("127.0.0.1", server.port()).use { socket ->
                socket.soTimeout = 4000
                socket.getOutputStream().write(("GET /$path HTTP/1.1\r\n" +
                    "Authorization: Bearer ${server.token()}\r\n\r\n").toByteArray())
                socket.getInputStream().bufferedReader().readText()
            }
            val pending = async(kotlinx.coroutines.Dispatchers.IO) { read("snapshot.jpg") }
            assertTrue(started.await(3, TimeUnit.SECONDS))
            state.transfer(display, state.control.value)
            finish.countDown()
            val response = pending.await()
            assertTrue(response.contains("OWNER_CONTROL"))
            assertFalse(response.contains("test image"))
            for (path in listOf("nodes.json", "snapshot.jpg", "main/snapshot.jpg")) {
                assertTrue(read(path).contains("OWNER_CONTROL"))
            }
            assertEquals(1, captures)
            state.transfer(display, state.control.value)
            assertTrue(read("snapshot.jpg").endsWith("test image"))
        }
        state.close()
    }
}
