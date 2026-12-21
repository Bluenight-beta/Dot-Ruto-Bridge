package com.rosan.ruto.dot

import com.rosan.ruto.dot.DotNoticePlan.Action.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

class DotNoticePlanTest {
    private val remote = DotControl(false)
    private val help = DotControl(false, DotHelpRequest(DotHelpReason.VERIFICATION))
    private val owner = DotControl(true)
    private val pending = DotControl(false, main = DotMainAccess("request", true, DotMainAccess.Mode.PENDING, 181_000))
    private val approved = DotControl(false, main = DotMainAccess("request", true, DotMainAccess.Mode.CONTROL))

    private fun plan(turn: DotControl, preview: Boolean = true, seconds: Long = -1, now: Long = 1000) =
        DotNoticePlan(turn, preview, seconds, now)

    @Test fun waitingAndHandoffNeverExposeTheWrongControls() {
        assertEquals(listOf(STOP), plan(remote, false).actions)
        assertEquals(listOf(VIEW, TAKE_OVER, STOP), plan(remote).actions)
        assertEquals(listOf(VIEW, TAKE_OVER, STOP), plan(help).actions)
        assertEquals(listOf(VIEW, REVIEW_RETURN, STOP), plan(owner).actions)
        assertEquals(listOf(STOP), plan(owner, false).actions)
    }

    @Test fun mainReviewDoesNotDependOnTheBubbleAndNeverApproves() {
        for (preview in listOf(false, true)) {
            assertEquals(listOf(REVIEW_MAIN, END_MAIN, STOP), plan(pending, preview).actions)
            assertEquals(listOf(END_MAIN, STOP), plan(approved, preview).actions)
        }
    }

    @Test fun countdownUsesTheExistingEarlierDeadlineWithoutExtendingEither() {
        assertEquals(180_000L, plan(pending, seconds = 600).countdownMillis)
        assertEquals(120_000L, plan(pending, seconds = 540, now = 61_000).countdownMillis)
        assertTrue(plan(pending, seconds = 540, now = 61_000).requestCountdown)
        assertEquals(15_000L, plan(pending, seconds = 15).countdownMillis)
        assertFalse(plan(pending, seconds = 15).requestCountdown)
        assertEquals(0L, plan(pending, now = 181_001).countdownMillis)
        assertEquals(9_000L, plan(approved, seconds = 9).countdownMillis)
    }

    @Test fun manualSharingOnlyCountsDownAnActualMainRequest() {
        for (turn in listOf(remote, help, owner, approved)) assertNull(plan(turn).countdownMillis)
        assertEquals(180_000L, plan(pending).countdownMillis)
    }

    @Test fun staleTakeoverCannotChangeAnotherPreviewOrOwnerTurn() {
        val old = DotNoticeTurn(remote)
        val action = old.takeOverAction + ".screen"
        assertTrue(old.matches(action, remote, "screen"))
        assertFalse(old.matches(action, remote, "other"))
        assertFalse(old.matches(action, help, "screen"))
        assertFalse(old.matches(action, DotControl(false), "screen"))
        assertFalse(DotNoticeTurn(remote).matches(action, remote, "screen"))
        for (turn in listOf(owner, pending, approved)) {
            val current = DotNoticeTurn(turn)
            assertFalse(current.matches(current.takeOverAction + ".screen", turn, "screen"))
        }
    }

    @Test fun queuedDenyCannotRevokeAnApprovedTurnWithTheSameRequestId() {
        val before = DotNoticeTurn(pending)
        val after = DotNoticeTurn(approved)
        assertSame(pending.main, before.revocable(before.endMainAction, pending))
        assertNull(before.revocable(before.endMainAction, approved))
        assertNull(after.revocable(before.endMainAction, approved))
        assertSame(approved.main, after.revocable(after.endMainAction, approved))
        assertNull(after.revocable(null, approved))
    }

    @Test fun notificationAloneDoesNotDismissPreview() = runBlocking {
        val screen = DotBubbleWindows()
        val control = MutableStateFlow(remote)
        val result = async(start = CoroutineStart.UNDISPATCHED) { screen.canDismissFallback(remote, control) }
        DotBubbleWindows().focused(Any()) // A different screen expanded.
        yield()
        assertFalse(result.isCompleted)
        screen.focused(Any())
        assertTrue(withTimeout(2000) { result.await() })
    }

    @Test fun takeoverInvalidatesPendingDismissalEvenAfterHandback() = runBlocking {
        val screen = DotBubbleWindows()
        val control = MutableStateFlow(help)
        val result = async(start = CoroutineStart.UNDISPATCHED) { screen.canDismissFallback(help, control) }
        control.value = owner
        assertFalse(withTimeout(2000) { result.await() })
        control.value = DotControl(false)
        screen.focused(Any())
        assertFalse(screen.canDismissFallback(help, control))
    }

    @Test fun oldWindowCannotWithdrawReplacementOrLeaveStickyVisibility() = runBlocking {
        val screen = DotBubbleWindows()
        val control = MutableStateFlow(remote)
        val old = Any()
        val active = Any()
        screen.focused(old)
        screen.focused(active)
        screen.hidden(old)
        assertTrue(withTimeout(2000) { screen.canDismissFallback(remote, control) })
        screen.hidden(active)
        val result = async(start = CoroutineStart.UNDISPATCHED) { screen.canDismissFallback(remote, control) }
        yield()
        assertFalse(result.isCompleted)
        control.value = pending
        assertFalse(withTimeout(2000) { result.await() })
    }
}
