package com.rosan.ruto.dot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DotMainAccessTest {
    private val secondary = DotScreen(6, "secondary", "test")
    private val main = DotObservation(DotScreen(0, "primary", ""), 540, 1200, 1080, 2400, DotWindow(5, "app.test"))
    private var now = 0L

    private fun runSession(
        selected: DotScreen? = secondary, block: suspend DotShareState.() -> Unit
    ) = runBlocking {
        val state = DotShareState(selected, selected == null, { true }, { now })
        try { state.block() } finally { state.close() }
    }

    private inline fun rejects(reason: DotReason, block: () -> Unit) {
        try {
            block()
            error("Unexpected permission")
        } catch (e: DotFailure) { assertEquals(reason, e.reason) }
    }

    private fun DotShareState.grant(): DotMainAccess {
        val request = requestMain(true)
        assertTrue(approveMain(request, true))
        return checkNotNull(control.value.main)
    }

    @Test fun noSecondaryAllocationRequiredAndDecliningRestoresStandby() = runSession(null) {
        val request = submit { requestMain(false) }
        assertNull(target)
        assertNull(allocated)
        rejects(DotReason.MAIN_PENDING) { beginMainRead(request) }
        rejects(DotReason.MAIN_PENDING) { submit { error("Secondary access while pending") } }
        assertFalse(approveMain(request, true))
        assertTrue(endMain(request))
        assertFalse(approveMain(request, false))
        submit { requireImage() }
        val granted = submit { grant() }
        assertTrue(mainCurrent(granted))
        endMain(granted)
        submit { requireImage() }
        assertNull(allocated)
    }

    @Test fun downgradeAndNoUpgrade() = runSession {
        val request = requestMain(true)
        assertTrue(approveMain(request, false))
        val view = control.value.main!!
        assertFalse(view.control)
        assertFalse(approveMain(request, true))
        assertFalse(approveMain(view, true))
        assertFalse(endMain(request))
        beginMainRead(view)
        rejects(DotReason.MAIN_VIEW_ONLY) { recordMain(view, main) }
        rejects(DotReason.MAIN_VIEW_ONLY) { consumeMain(view, "bad") }
        rejects(DotReason.MAIN_ACTIVE) { submit { error("Primary cannot act on secondary") } }
        assertTrue(endMain(view))
    }

    @Test fun independentOneShotFramesAndFreshReadAfterReturn() = runSession {
        val sub = main.copy(screen = secondary)
        val oldToken = submit {
            dispatchMcpInput(DotInputKind.TAP) { true }
            record(sub, true, true, true)!!
        }
        val oldDelivery = deliveryCheck()
        val active = submit { grant() }
        assertFalse(oldDelivery())
        assertNull(lastMcpInput())
        rejects(DotReason.DISPLAY_CHANGED) { recordMain(active, sub) }
        rejects(DotReason.MAIN_UNVERIFIED) { recordMain(active, main.copy(window = null)) }
        val token = recordMain(active, main)
        rejects(DotReason.FRAME_INVALID) { consumeMain(active, oldToken) }
        assertSame(main, consumeMain(active, token))
        rejects(DotReason.FRAME_INVALID) { consumeMain(active, token) }
        val another = recordMain(active, main)
        beginMainRead(active)
        rejects(DotReason.FRAME_INVALID) { consumeMain(active, another) }
        val last = recordMain(active, main)
        assertTrue(endMain(active))
        assertSame(secondary, target)
        submit {
            rejects(DotReason.OBSERVE_REQUIRED) { consume(oldToken) }
            record(sub, true, true, true)
            rejects(DotReason.FRAME_INVALID) { consume(last) }
        }
        val next = grant()
        rejects(DotReason.MAIN_INACTIVE) { beginMainRead(active) }
        rejects(DotReason.FRAME_INVALID) { consumeMain(next, last) }
    }

    @Test fun threeMinutesToApproveThenOnlyShareAndFrameDeadlines() = runSession {
        val request = requestMain(true)
        now = 179_999
        assertFalse(request.timedOut(now))
        now++
        assertFalse(approveMain(request, true))
        endMain(request)
        val active = grant()
        val token = recordMain(active, main)
        now += 30_000
        rejects(DotReason.FRAME_EXPIRED) { consumeMain(active, token) }
        now += 3_600_000
        assertTrue(mainCurrent(active))
        assertNull(active.pendingUntil)
        assertSame(main, consumeMain(active, recordMain(active, main)))
    }

    @Test fun openingPhoneSettingsRetiresStoredAndInFlightMainImages() = runSession {
        val active = grant()
        val current = mainDeliveryCheck(active)
        val token = recordMain(active, main, current)
        mainUiOpened()
        assertFalse(current())
        rejects(DotReason.FRAME_INVALID) { consumeMain(active, token) }
        rejects(DotReason.FRAME_INVALID) { recordMain(active, main, current) }
        assertTrue(mainCurrent(active))
        val fresh = recordMain(active, main, mainDeliveryCheck(active))
        assertSame(main, consumeMain(active, fresh))
    }

    @Test fun disconnectAndStopRevokePendingActiveAndLateReads() = runSession {
        val pending = requestMain(true)
        disconnected()
        assertFalse(approveMain(pending, true))
        val active = grant()
        beginMainRead(active)
        disconnected()
        assertFalse(mainCurrent(active))
        rejects(DotReason.MAIN_INACTIVE) { recordMain(active, main) }
        val next = grant()
        close()
        assertFalse(mainCurrent(next))
        assertNull(control.value.main)
        rejects(DotReason.SESSION_CHANGED) { recordMain(next, main) }
    }

    @Test fun localChoiceSurvivesNoLongerThanItsShare() = runBlocking {
        var live = true
        val state = DotShareState(null, true, { live }, { now })
        try {
            val current = state.deliveryCheck()
            state.disconnected()
            assertFalse(state.startLocalMain(true, current))
            assertTrue(state.startLocalMain(false, state.deliveryCheck()))
            val view = state.control.value.main!!
            assertFalse(view.control)
            assertFalse(view.pending)
            assertFalse(state.startLocalMain(true, state.deliveryCheck()))
            assertTrue(state.endMain(view))
            now = 599_000
            assertTrue(state.startLocalMain(true, state.deliveryCheck()))
            val active = state.control.value.main!!
            val token = state.recordMain(active, main)
            now = 600_000
            live = false
            assertFalse(state.mainCurrent(active))
            rejects(DotReason.SESSION_CHANGED) { state.consumeMain(active, token) }
        } finally { state.close() }
    }

    @Test fun noMainRequestWhileAwaitingOwnerOrDuringTakeover() = runSession {
        requestHelp(secondary, DotHelpReason.VERIFICATION)
        rejects(DotReason.HANDOFF_PENDING) { requestMain(true) }
        transfer(secondary, control.value)
        rejects(DotReason.OWNER_CONTROL) { requestMain(false) }
        transfer(secondary, control.value)
        val active = grant()
        rejects(DotReason.SESSION_CHANGED) { transfer(secondary, control.value) }
        assertTrue(mainCurrent(active))
    }
}
