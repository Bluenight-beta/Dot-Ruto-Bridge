package com.rosan.ruto.dot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.SystemClock
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.service.display.DotDisplayPolicy
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal object DotShareController {
    class Active(
        val context: Context,
        val session: DotShareSession,
        val server: DotSnapshotServer,
        val canCreate: Boolean,
        val stayOn: Boolean,
        val canInteract: Boolean
    ) {
        val stopAction = "stop." + UUID.randomUUID()
        var noticeTurn = DotNoticeTurn(session.control.value)
        var notice: Job? = null
        val mcp = DotMcpTunnel()
        var expiry: Job? = null
        var requestTimeout: Job? = null
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) session.control.value.main?.let(session.main::revoke)
            }
        }
    }

    class Preview(val session: DotShareSession, val target: DotScreen) {
        // A local UI reference only. Never pass a display ID or the socket credential in an intent.
        val id = UUID.randomUUID().toString()
        val bubbles = DotBubbleWindows()
        var announced = false
        fun current() = active.value?.let { it.session === session && it.server.isActive && session.target === target } == true
    }

    private val mutablePreview = MutableStateFlow<Preview?>(null)
    val preview = mutablePreview.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableActive = MutableStateFlow<Active?>(null)
    val active = mutableActive.asStateFlow()
    // Stopping revokes access immediately. Display removal completes later on the session queue.
    private val completedReleases = MutableStateFlow(0L)
    val releases = completedReleases.asStateFlow()

    // UI calls start/stop on the main thread. The socket stays on its own worker.
    fun start(context: Context, device: DeviceManager, target: DotScreen?, canCreate: Boolean,
              stayOn: Boolean, canInteract: Boolean, preset: DotDisplayPreset = DotDisplayPreset.PORTRAIT_NATIVE,
              compatibilityMode: Boolean = DotDisplayPolicy.useCompatibility(canCreate, Build.VERSION.SDK_INT)) {
        require(target != null || canCreate)
        require(!compatibilityMode || canCreate)
        if (mutableActive.value != null) return
        val app = context.applicationContext
        lateinit var server: DotSnapshotServer
        val next = DotShareSession(device, app, target, canCreate, preset, compatibilityMode,
            onReleased = { completedReleases.update { it + 1 } }) { server.isActive }
        val create = if (canCreate) DotSnapshotServer.Creator { next.create() } else null
        val release = if (canCreate) DotSnapshotServer.Creator { next.release() } else null
        val gesture = if (canInteract) DotSnapshotServer.Gesture { kind, x, y, ex, ey ->
            next.dispatchTapOrSwipe(kind, x, y, ex, ey)
        } else null
        server = DotSnapshotServer({ next.snapshot() }, create, release, null, if (stayOn) 0 else 10, { next.snapshotMain() }, {
            scope.launch {
                val now = mutableActive.value
                if (now?.session === next && now.server.isActive) DotConnectNotice.mainConnected(now)
            }
        }, { next.snapshot(full = true) }, gesture, { next.nodes() },
            if (canCreate) DotSnapshotServer.Preset { key ->
                DotDisplayPreset.entries.firstOrNull { it.key == key }?.let(next::debugPreset) == true
            } else null, { next.observe() }, null, SystemClock::elapsedRealtimeNanos, next::socketGuard)
        val entry = Active(app, next, server, canCreate, stayOn, canInteract)
        try {
            ContextCompat.registerReceiver(app, entry.screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: RuntimeException) {
            next.close()
            server.close()
            throw e
        }
        mutableActive.value = entry
        entry.notice = scope.launch {
            var announced: Preview? = null
            var lastStatus: DotMcpTunnel.Status? = null
            combine(next.screen, next.lastRead, next.control, entry.mcp.status) { _, _, _, _ -> Unit }
                .collect {
                    if (mutableActive.value !== entry || !server.isActive) return@collect
                    val screen = next.target
                    val turn = next.control.value
                    val status = entry.mcp.status.value
                    val changedTurn = entry.noticeTurn.control !== turn
                    val previous = mutablePreview.value
                    val link = screen?.let {
                        previous?.takeIf { it.target === screen } ?: Preview(next, screen)
                    }
                    // A main request can precede the first read. It never enables a bubble.
                    val notice = link?.takeIf { turn.main == null &&
                        (it.announced || next.lastRead.value === screen || turn.owner || turn.request != null) }
                    if (previous === link && notice === announced && !changedTurn && status == lastStatus)
                        return@collect
                    if (previous != null && (previous !== link || (announced != null && turn.main != null))) {
                        DotPreviewNotice.clear(app)
                    }
                    mutablePreview.value = link
                    if (changedTurn) {
                        entry.noticeTurn = DotNoticeTurn(turn)
                        entry.requestTimeout?.cancel()
                        turn.main?.takeIf { it.pending }?.let { grant ->
                            entry.requestTimeout = launch {
                                delay((requireNotNull(grant.pendingUntil) - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                                next.main.revoke(grant)
                            }
                        }
                    }
                    notice?.announced = true
                    announced = notice
                    lastStatus = status
                    DotConnectNotice.listening(entry, notice, changedTurn)
                }
        }
        server.onClosed {
            scope.launch { if (mutableActive.value === entry) stop() }
        }
        if (!stayOn) entry.expiry = scope.launch {
            delay(server.remainingSeconds() * 1000L)
            if (mutableActive.value === entry) stop()
        }
    }

    // Only the owner UI can start a remote session. The tool cannot reopen its own channel.
    fun startMcp(id: String, key: String): Boolean {
        val entry = mutableActive.value ?: return false
        if (entry.mcp.status.value.running || !entry.server.isActive) return false
        entry.session.clearMcpFrame()
        return entry.mcp.start(
            id, key, { mutableActive.value === entry && entry.server.isActive },
            entry.session::snapshotForMcp,
            { recheck, allowed -> entry.session.observeForMcp(entry.canInteract, recheck, allowed) },
            entry.session::clearMcpFrame, entry.session::nodesForMcp,
            selectPreset = if (entry.canCreate && entry.canInteract) entry.session::presetForMcp else null,
            createDisplay = if (entry.canCreate) entry.session::create else null,
            releaseDisplay = if (entry.canCreate) entry.session::release else null,
            launchApp = if (entry.canInteract) entry.session::launchForMcp else null,
            prepareApp = if (entry.canInteract && entry.canCreate) entry.session::prepareAppForMcp else null,
            sendGesture = if (entry.canInteract) entry.session::gestureForMcp else null,
            sendText = if (entry.canInteract) entry.session::textForMcp else null,
            navigate = if (entry.canInteract) entry.session::navigateForMcp else null,
            requestHelp = if (entry.canInteract) entry.session::requestHelpForMcp else null,
            main = entry.session.main
        )
    }

    fun stopMcp() { mutableActive.value?.mcp?.stop() }

    fun stop() {
        val old = mutableActive.value ?: return
        mutableActive.value = null
        old.notice?.cancel()
        mutablePreview.value = null
        old.expiry?.cancel()
        old.requestTimeout?.cancel()
        old.session.close()
        old.mcp.stop()
        old.server.close()
        runCatching { old.context.unregisterReceiver(old.screenOff) }
        DotConnectNotice.clear(old.context)
    }
}
