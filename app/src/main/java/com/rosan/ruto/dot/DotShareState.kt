package com.rosan.ruto.dot

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class DotScreen(val id: Int, val uniqueId: String, val name: String)
// Only these reasons cross the tunnel. No screen text or agent-supplied notification content.
internal enum class DotHelpReason(val key: String) {
    DECISION("decision"), VERIFICATION("verification"), BLOCKED("blocked"), UNCERTAIN_RESULT("uncertain_result")
}

internal class DotHelpRequest(val reason: DotHelpReason) {
    // Acknowledges submitting the notification to Android, never display or human acceptance.
    val submitted = CompletableDeferred<Boolean>()
}

// Identity changes on every transfer. A callback from an older turn cannot act on a later one.
internal class DotControl(
    val owner: Boolean, val request: DotHelpRequest? = null, val main: DotMainAccess? = null
) {
    val paused get() = owner || request != null || main != null
}
// A request ID only correlates calls. Only the local owner can replace a pending turn
// with an approved one. Never persist a grant or let it survive a tunnel reset.
internal class DotMainAccess(
    val id: String, val requestedControl: Boolean, val mode: Mode, val pendingUntil: Long? = null
) {
    enum class Mode { PENDING, VIEW, CONTROL }
    val pending get() = mode == Mode.PENDING
    val control get() = mode == Mode.CONTROL
    fun timedOut(now: Long) = pendingUntil != null && now >= pendingUntil
}

internal data class DotWindow(val id: Int, val packageName: String?)
internal data class DotObservation(
    val screen: DotScreen, val width: Int, val height: Int, val sourceWidth: Int, val sourceHeight: Int,
    val window: DotWindow?, val rotation: Int = 0
) {
    fun checkBounds(x: Int, y: Int, endX: Int, endY: Int) {
        if (x !in 0 until width || y !in 0 until height ||
            endX !in 0 until width || endY !in 0 until height) fail(DotReason.OUT_OF_BOUNDS)
    }
}

internal class DotForeground {
    private var requested: String? = null
    private var confirmed = false

    fun expect(packageName: String?) {
        requested = packageName
        confirmed = false
    }

    fun verify(before: DotWindow?, after: DotWindow?) {
        if (before != after) fail(DotReason.FOREGROUND_CHANGED)
        val pkg = requested ?: return
        // No accessibility data is different from a known foreground disappearing.
        if (after?.packageName == pkg) confirmed = true
        else if (confirmed || after?.packageName != null) fail(DotReason.FOREGROUND_CHANGED)
    }
}

internal enum class DotReason(val description: String) {
    MAIN_NOT_READY("No usable main-screen image. Do not act on a blank or protected screen."),
    MAIN_PENDING("Waiting for the phone owner. Do not poll or repeat the request."),
    MAIN_INACTIVE("No matching main-screen approval. Do not retry without the owner."),
    MAIN_VIEW_ONLY("Only viewing was approved. No main-screen input is allowed."),
    MAIN_ACTIVE("Secondary access is paused. End main-screen access first."),
    MAIN_UNVERIFIED("Cannot verify the main foreground. Ask the owner to check the active app and accessibility service."),
    MAIN_PRIVATE("Ruto or a protected system window is in front. Ask the owner to switch to the intended app."),
    HANDOFF_PENDING("Remote access is paused while awaiting the phone owner. Do not retry or poll."),
    OWNER_CONTROL("The phone owner has taken over. Wait for an explicit handback, then observe again."),
    OBSERVE_REQUIRED("Read a fresh image of the same secondary display before changing it."),
    SESSION_CHANGED("Sharing ended or the connection changed."),
    DISPLAY_CHANGED("The selected display or its dimensions changed."),
    NOT_READY("No readable frame from the shared secondary display yet."),
    NO_NODES("No accessible nodes on the shared secondary display."),
    FOREGROUND_CHANGED("The foreground changed or the requested app could not be verified on this display."),
    FRAME_INVALID("Frame unknown, superseded or already used. Observe again."),
    FRAME_EXPIRED("The 30-second frame expired. Observe again."),
    OUT_OF_BOUNDS("Coordinates are outside this frame."),
    LOCKED("The device is locked or inactive."),
    INPUT_UNAVAILABLE("No matching focused editor on the shared display. Check the field before continuing."),
    ANDROID_REJECTED("Android did not accept the request on this display."),
    RELEASE_PENDING("Temporary display release could not be confirmed."),
    UNAVAILABLE("The display operation could not be verified.");

    val message get() = "$name: $description"
}

// Only this fixed vocabulary reaches a client. Never forward a Binder message, package or input.
internal class DotFailure(val reason: DotReason) : DotSnapshotServer.Rejection(reason.message)
internal fun fail(reason: DotReason): Nothing = throw DotFailure(reason)

internal interface DotLease {
    fun allocate(): DotScreen?
    fun release(): Boolean
}

/** One consumer per share. No monitor or UI thread waits for capture, input or cleanup. */
internal class DotShareState(
    selected: DotScreen?,
    private val canCreate: Boolean,
    private val shareActive: () -> Boolean,
    private val now: () -> Long,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) {
    private val mutableControl = MutableStateFlow(DotControl(owner = false))
    val control = mutableControl.asStateFlow()
    private var needsMcpImage = false
    private var needsDebugImage = false
    private val mutableScreen = MutableStateFlow(selected)
    val screen = mutableScreen.asStateFlow()
    val target get() = screen.value
    val lastRead = MutableStateFlow<DotScreen?>(null)
    private var owned: DotLease? = null
    // An existing display can be temporarily unreadable. Keep its identity off the public target.
    var allocated: DotScreen? = null
        private set
    private var releasing: DotScreen? = null
    private var local: DotObservation? = null
    private var ownerFrame: DotObservation? = null
    private var ownerDeadline = 0L
    private class Frame(
        val token: String, val expires: Long, val seen: DotObservation,
        val image: DotImageReference?, val pixels: ByteArray?
    )
    private val remote = AtomicReference<Frame?>(null)
    private var mainFrame: Frame? = null
    @Volatile private var lastImage: DotImageReference? = null
    private val inputs = DotInputHistory()
    @Volatile private var disconnectedToken: String? = null
    private val commands = Channel<suspend () -> Unit>(Channel.BUFFERED)
    @Volatile private var ended = false
    @Volatile private var revision = Any()
    private var permitted: () -> Boolean = { true }

    init {
        require(selected == null || !canCreate && selected.id > 0 && selected.uniqueId.isNotBlank())
        CoroutineScope(Dispatchers.IO).launch {
            try {
                for (command in commands) command()
            } finally {
                // A late allocation is still ours. Never race release against its Binder call.
                if (!releaseOwned()) {
                    delay(150)
                    releaseOwned()
                }
            }
        }
    }

    fun open() = !ended && shareActive()
    fun active() = open() && permitted()
    fun checkActive() { if (!active()) fail(DotReason.SESSION_CHANGED) }

    suspend fun <T> submit(allowed: () -> Boolean = { true }, task: suspend () -> T): T {
        val turn = control.value
        checkClient(turn)
        return submitLocal(allowed) {
            checkClient(turn)
            task()
        }
    }

    fun checkClient(turn: DotControl) {
        if (!open()) fail(DotReason.SESSION_CHANGED)
        if (control.value.request != null) fail(DotReason.HANDOFF_PENDING)
        if (control.value.owner) fail(DotReason.OWNER_CONTROL)
        control.value.main?.let { fail(if (it.pending) DotReason.MAIN_PENDING else DotReason.MAIN_ACTIVE) }
        if (control.value !== turn) fail(DotReason.SESSION_CHANGED)
    }

    // Called on the same queue as inputs. A request suspends both clients but grants no touch.
    fun requestHelp(expected: DotScreen, reason: DotHelpReason): DotHelpRequest {
        checkActive()
        checkClient(control.value)
        if (target !== expected) fail(DotReason.DISPLAY_CHANGED)
        requireImage()
        val request = DotHelpRequest(reason)
        changeControl(DotControl(owner = false, request = request))
        return request
    }

    @Synchronized private fun changeControl(next: DotControl) {
        invalidate()
        inputs.newTurn()
        needsMcpImage = true
        needsDebugImage = true
        mutableControl.value = next
    }

    @Synchronized fun requestMain(controlRequested: Boolean): DotMainAccess {
        checkActive()
        checkClient(control.value)
        return DotMainAccess(UUID.randomUUID().toString(), controlRequested,
            DotMainAccess.Mode.PENDING, now() + 180_000).also { changeControl(DotControl(false, main = it)) }
    }

    @Synchronized fun startLocalMain(input: Boolean, current: () -> Boolean): Boolean {
        checkActive()
        if (!current() || control.value.paused) return false
        val mode = if (input) DotMainAccess.Mode.CONTROL else DotMainAccess.Mode.VIEW
        changeControl(DotControl(false, main = DotMainAccess(UUID.randomUUID().toString(), input, mode)))
        return true
    }

    // Local UI only. An old button, a view request or a disconnect cannot grant control.
    @Synchronized fun approveMain(expected: DotMainAccess, input: Boolean): Boolean {
        if (!open() || control.value.main !== expected || !expected.pending ||
            expected.timedOut(now()) || input && !expected.requestedControl) return false
        val mode = if (input) DotMainAccess.Mode.CONTROL else DotMainAccess.Mode.VIEW
        changeControl(DotControl(false, main = DotMainAccess(expected.id, expected.requestedControl,
            mode)))
        return true
    }

    @Synchronized fun endMain(expected: DotMainAccess): Boolean {
        if (control.value.main !== expected) return false
        changeControl(DotControl(false))
        if (target == null) {
            // A request can precede the first secondary allocation.
            needsMcpImage = false
            needsDebugImage = false
        }
        return true
    }

    fun mainCurrent(grant: DotMainAccess): Boolean =
        open() && !grant.pending && control.value.main === grant

    fun checkMain(grant: DotMainAccess, input: Boolean = false) {
        checkActive()
        if (control.value.main !== grant || grant.timedOut(now())) fail(DotReason.MAIN_INACTIVE)
        if (grant.pending) fail(DotReason.MAIN_PENDING)
        if (input && !grant.control) fail(DotReason.MAIN_VIEW_ONLY)
    }

    @Synchronized fun mainUiOpened() {
        if (control.value.main != null) {
            mainFrame = null
            revision = Any()
        }
    }

    fun mainDeliveryCheck(grant: DotMainAccess): () -> Boolean {
        val start = revision
        return { mainCurrent(grant) && revision === start }
    }

    @Synchronized fun beginMainRead(grant: DotMainAccess) {
        checkMain(grant)
        mainFrame = null
    }

    @Synchronized fun recordMain(
        grant: DotMainAccess, seen: DotObservation, current: () -> Boolean = mainDeliveryCheck(grant)
    ): String {
        checkMain(grant, input = true)
        if (!current()) fail(DotReason.FRAME_INVALID)
        if (seen.screen.id != 0 || seen.screen.uniqueId.isBlank()) fail(DotReason.DISPLAY_CHANGED)
        if (seen.window?.packageName.isNullOrBlank()) fail(DotReason.MAIN_UNVERIFIED)
        val token = UUID.randomUUID().toString()
        mainFrame = Frame(token, now() + 30_000, seen, null, null)
        return token
    }

    @Synchronized fun consumeMain(grant: DotMainAccess, token: String): DotObservation {
        checkMain(grant, input = true)
        val frame = mainFrame?.takeIf { it.token == token } ?: fail(DotReason.FRAME_INVALID)
        mainFrame = null
        if (now() >= frame.expires) fail(DotReason.FRAME_EXPIRED)
        return frame.seen
    }

    // Serialize with IPC already in progress. Never show "you control" before it has drained.
    suspend fun transfer(expected: DotScreen, from: DotControl, allowed: () -> Boolean = { true }) =
        submitLocal(allowed) {
            if (from.main != null || target !== expected || control.value !== from) fail(DotReason.SESSION_CHANGED)
            changeControl(DotControl(!from.owner))
        }

    fun recordPreview(seen: DotObservation?, started: Long) {
        ownerFrame = seen?.takeIf { control.value.owner && it.screen === target }
        ownerDeadline = started + 3_000
    }

    fun consumePreview(turn: DotControl, seen: DotObservation) {
        checkActive()
        if (!turn.owner || control.value !== turn || seen.screen !== target || ownerFrame !== seen)
            fail(DotReason.FRAME_INVALID)
        ownerFrame = null
        if (now() >= ownerDeadline) fail(DotReason.FRAME_EXPIRED)
    }

    fun requireImage(mcp: Boolean = true) {
        if (if (mcp) needsMcpImage else needsDebugImage) fail(DotReason.OBSERVE_REQUIRED)
    }

    suspend fun <T> submitLocal(allowed: () -> Boolean = { true }, task: suspend () -> T): T {
        val result = CompletableDeferred<T>()
        if (ended) fail(DotReason.SESSION_CHANGED)
        val queued = commands.trySend {
            permitted = allowed
            try {
                checkActive()
                val value = task()
                checkActive()
                result.complete(value)
            } catch (_: LinkageError) {
                // A platform field can disappear or be blocked in this process. Keep the queue alive.
                forget()
                result.completeExceptionally(DotFailure(DotReason.UNAVAILABLE))
            } catch (_: UnsupportedOperationException) {
                forget()
                result.completeExceptionally(DotFailure(DotReason.UNAVAILABLE))
            } catch (e: Exception) {
                result.completeExceptionally(e)
            } finally {
                permitted = { true }
            }
        }
        if (queued.isClosed) fail(DotReason.SESSION_CHANGED)
        if (queued.isFailure) fail(DotReason.UNAVAILABLE)
        return result.await()
    }

    // Reads and inputs run on the same queue. A conditional check suspends the original
    // frame by detaching its reference. Only record() can confirm it, never extend or mint it.
    @Synchronized fun beginRemoteRead(query: DotImageQuery? = null): DotImageReference? {
        val previous = lastImage
        lastImage = null
        if (previous == null || query == null || query.preview || query.ifImageId != previous.id ||
            remote.get()?.image !== previous) remote.set(null)
        return previous
    }

    fun canRecheck(image: DotImageReference? = lastImage) = remote.get()?.let {
        it.pixels != null && it.image === image && now() < it.expires
    } == true

    // Serialized by submit(). The current dispatch stays on the coroutine stack, outside
    // the bounded history. Never hold the state monitor across a device call.
    suspend fun dispatchMcpInput(kind: DotInputKind, dispatch: suspend () -> Boolean): Boolean {
        checkActive()
        checkClient(control.value)
        val screen = target ?: fail(DotReason.NOT_READY)
        var status = DotInputStatus.UNKNOWN
        try {
            val accepted = dispatch()
            if (accepted) status = DotInputStatus.SUBMITTED_UNVERIFIED
            return accepted
        } finally {
            // A rejected or interrupted multi-event input may have partially taken effect.
            synchronized(this) {
                if (!ended && target === screen) inputs.append(kind, status)
            }
        }
    }

    @Synchronized fun lastMcpInput() = inputs.recent()

    @Synchronized fun disconnected() {
        control.value.main?.let { endMain(it) }
        lastImage = null
        revision = Any()
        // Keep only the revoked identifier to distinguish a reconnect from a timeout.
        remote.getAndSet(null)?.let { disconnectedToken = it.token }
    }

    // Check again just before handing bytes to the transport. A local input, resize,
    // release or stop can have overtaken network encoding or an open connection.
    fun deliveryCheck(): () -> Boolean {
        val captured = revision
        return { open() && !control.value.paused && revision === captured }
    }

    fun invalidate(keepComparison: Boolean = false) {
        if (!keepComparison) lastImage = null
        revision = Any()
        local = null
        mainFrame = null
        ownerFrame = null
        remote.set(null)
        lastRead.value = null
    }

    @Synchronized fun forget() {
        invalidate()
        inputs.clear()
        needsMcpImage = false
        needsDebugImage = false
        mutableScreen.value = null
    }

    @Synchronized private fun publish(screen: DotScreen) {
        if (ended) fail(DotReason.SESSION_CHANGED)
        mutableScreen.value = screen
    }

    // Only called from the queue. A failed cleanup keeps the exact handle for the next attempt.
    private fun releaseOwned(): Boolean {
        val lease = owned ?: return true
        if (!runCatching { lease.release() }.getOrDefault(false)) return false
        owned = null
        allocated = null
        releasing = null
        return true
    }

    // Match the lease even when a failed probe has withdrawn the readable screen.
    fun releaseIfOwned(id: Int, uniqueId: String?): Boolean {
        val display = allocated ?: releasing ?: return false
        if (display.id != id || display.uniqueId != uniqueId) return false
        release()
        return true
    }

    fun release() {
        if (!canCreate) fail(DotReason.SESSION_CHANGED)
        forget()
        releasing = allocated ?: releasing
        allocated = null
        if (!releaseOwned()) fail(DotReason.RELEASE_PENDING)
    }

    suspend fun prepare(
        lease: suspend () -> DotLease,
        present: suspend (DotScreen) -> Boolean,
        probe: suspend (DotScreen) -> Boolean,
        launch: (suspend (DotScreen) -> Unit)? = null
    ) {
        if (!canCreate) fail(DotReason.SESSION_CHANGED)
        checkActive()
        invalidate()
        val existing = try {
            allocated?.takeIf { present(it) }
        } catch (e: Exception) {
            forget()
            throw e
        }
        checkActive()
        if (existing == null) release()
        var readable = false
        var prepared = false
        try {
            val candidate = existing ?: run {
                val next = lease()
                checkActive()
                owned = next
                next.allocate() ?: fail(DotReason.NOT_READY)
            }
            if (candidate.id <= 0 || candidate.uniqueId.isBlank()) fail(DotReason.DISPLAY_CHANGED)
            // Bounded, request-only retries. Never reuse the probe as a client frame.
            val deadline = now() + 2_500
            for (wait in listOf(0L, 75L, 150L, 300L, 600L, 900L)) {
                checkActive()
                if (wait > 0) pause(wait.coerceAtMost((deadline - now()).coerceAtLeast(0L)))
                checkActive()
                if (now() >= deadline) break
                val ready = probe(candidate)
                checkActive()
                if (ready && now() <= deadline) {
                    allocated = candidate
                    publish(candidate)
                    readable = true
                    launch?.invoke(candidate)
                    checkActive()
                    prepared = true
                    return
                }
            }
            fail(DotReason.NOT_READY)
        } finally {
            // Also roll back if Android cannot link a display API during allocation or the probe.
            // A failed launch on a reused screen must not close somebody's ongoing task.
            if (!prepared) {
                if (existing == null) release() else if (!readable) forget()
            }
        }
    }

    @Synchronized fun record(
        seen: DotObservation, remoteRead: Boolean, control: Boolean, captured: Boolean = false,
        image: DotImageReference? = null, pixels: ByteArray? = null, readCurrent: (() -> Boolean)? = null
    ): String? {
        checkActive()
        // disconnected() can revoke a read while the device is still capturing it.
        // Check under the same monitor before publishing a reference or issuing a token.
        if (remoteRead && readCurrent?.invoke() == false) fail(DotReason.SESSION_CHANGED)
        // A failed reconnect probe may have hidden our existing display. Restore it only
        // after a new capture has rechecked the exact lease, dimensions and foreground.
        if (target == null && captured && owned != null && allocated === seen.screen) publish(seen.screen)
        if (target != seen.screen) fail(DotReason.SESSION_CHANGED)
        if (captured) {
            if (remoteRead) needsMcpImage = false else needsDebugImage = false
        }
        lastRead.value = seen.screen
        if (!remoteRead) {
            local = seen
            return null
        }
        val comparable = captured && image != null && pixels != null && !seen.window?.packageName.isNullOrBlank()
        lastImage = image
        if (!control) {
            val pending = remote.get()
            if (pending != null && (!comparable || pending.image !== image || pending.seen != seen ||
                    pending.seen.screen !== seen.screen || !pending.pixels.contentEquals(pixels))) {
                remote.set(null)
            }
            return null
        }
        val token = UUID.randomUUID().toString()
        remote.set(Frame(token, now() + 30_000, seen, if (comparable) image else null,
            if (comparable) pixels else null))
        return token
    }

    fun consume(token: String?): DotObservation {
        checkActive()
        requireImage(mcp = token != null)
        val seen = if (token == null) local ?: fail(DotReason.FRAME_INVALID) else {
            if (token == disconnectedToken) fail(DotReason.SESSION_CHANGED)
            val frame = remote.get() ?: fail(DotReason.FRAME_INVALID)
            if (token != frame.token || !remote.compareAndSet(frame, null)) fail(DotReason.FRAME_INVALID)
            if (now() >= frame.expires) fail(DotReason.FRAME_EXPIRED)
            if (frame.image != null && frame.image !== lastImage) fail(DotReason.FRAME_INVALID)
            frame.seen
        }
        // Input through either transport invalidates both coordinate sets before any IPC.
        // A read-only comparison after an MCP action may refer to its pre-action JPEG.
        invalidate(keepComparison = token != null)
        if (seen.screen != target) fail(DotReason.DISPLAY_CHANGED)
        return seen
    }

    @Synchronized fun close() {
        ended = true
        control.value.main?.let { endMain(it) }
        disconnectedToken = null
        forget()
        commands.close()
    }
}
