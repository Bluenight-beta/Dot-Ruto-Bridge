package com.rosan.ruto.dot

import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/** Local notification identity. Even a pending request and its grant have different buttons. */
internal class DotNoticeTurn(val control: DotControl) {
    private val key = UUID.randomUUID().toString()
    val endMainAction = "end-main.$key"
    val takeOverAction = "take-over.$key"

    fun matches(action: String?, current: DotControl, previewId: String): Boolean =
        control === current && !control.owner && control.main == null &&
            action == "$takeOverAction.$previewId"

    fun revocable(action: String?, current: DotControl): DotMainAccess? =
        control.main?.takeIf { current === control && action == endMainAction }
}

/** Only the status card carries controls. The optional conversation just opens a preview. */
internal class DotNoticePlan(
    turn: DotControl, hasPreview: Boolean, remainingSeconds: Long, elapsedMillis: Long
) {
    enum class Action { VIEW, TAKE_OVER, REVIEW_RETURN, REVIEW_MAIN, END_MAIN, STOP }
    val actions = buildList {
        when {
            turn.main != null -> {
                if (turn.main.pending) add(Action.REVIEW_MAIN)
                add(Action.END_MAIN)
            }
            hasPreview -> {
                add(Action.VIEW)
                add(if (turn.owner) Action.REVIEW_RETURN else Action.TAKE_OVER)
            }
        }
        add(Action.STOP)
    }

    // Android renders the countdown. Neither timer is restarted by a notification update.
    private val remaining = remainingSeconds.takeIf { it >= 0 }?.times(1000L)
    private val pending = turn.main?.pendingUntil?.let { (it - elapsedMillis).coerceAtLeast(0L) }
    val countdownMillis = listOfNotNull(remaining, pending).minOrNull()
    val requestCountdown = pending != null && countdownMillis == pending
}

/** Scoped to one preview. A successful notify() is not a window visibility event. */
internal class DotBubbleWindows {
    // Anonymous tokens keep activities out of the session. A late pause from a replaced
    // window cannot withdraw the new window's signal.
    private val visible = MutableStateFlow<Any?>(null)

    fun focused(token: Any) { visible.value = token }
    fun hidden(token: Any) { visible.compareAndSet(token, null) }

    suspend fun canDismissFallback(turn: DotControl, control: StateFlow<DotControl>): Boolean {
        combine(visible, control) { window, current -> window != null || current !== turn }.first { it }
        return visible.value != null && control.value === turn
    }
}
