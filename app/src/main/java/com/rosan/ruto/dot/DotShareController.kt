package com.rosan.ruto.dot

import android.content.Context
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
        var notice: Job? = null
        val mcp = DotMcpTunnel()
        var expiry: Job? = null
    }

    class Preview(val session: DotShareSession, val target: DotScreen) {
        // A local UI reference only. Never pass a display ID or the socket credential in an intent.
        val id = UUID.randomUUID().toString()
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
                if (now?.session === next && now.server.isActive) DotConnectNotice.mainConnected(app)
            }
        }, { next.snapshot(full = true) }, gesture, { next.nodes() },
            if (canCreate) DotSnapshotServer.Preset { key ->
                DotDisplayPreset.entries.firstOrNull { it.key == key }?.let(next::debugPreset) == true
            } else null, { next.observe() }, null, SystemClock::elapsedRealtimeNanos, next::socketGuard)
        val entry = Active(app, next, server, canCreate, stayOn, canInteract)
        mutableActive.value = entry
        DotConnectNotice.listening(app)
        entry.notice = scope.launch {
            var announced: Preview? = null
            var announcedTurn: DotControl? = null
            combine(next.screen, next.lastRead, next.control) { screen, read, turn -> Triple(screen, read, turn) }
                .collect { (screen, read, turn) ->
                    if (mutableActive.value !== entry || !server.isActive ||
                        screen !== next.target || turn !== next.control.value) return@collect
                    // Keep the local entry usable even before the first remote read or after a
                    // disconnect. Only announce a conversation after an actual read, a local takeover or a request for help.
                    val link = screen?.let {
                        mutablePreview.value?.takeIf { it.target === screen } ?: Preview(next, screen)
                    }
                    mutablePreview.value = link
                    val notice = link?.takeIf { read === screen || turn.paused || announced === it }
                    if (notice === announced && (notice == null || announcedTurn === turn)) return@collect
                    notice?.announced = true
                    announced = notice
                    announcedTurn = turn
                    DotConnectNotice.listening(app, notice)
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
            entry.session::snapshotForMcp, { entry.session.observeForMcp(entry.canInteract, it) },
            entry.session::clearMcpFrame, entry.session::nodesForMcp,
            selectPreset = if (entry.canCreate && entry.canInteract) entry.session::presetForMcp else null,
            createDisplay = if (entry.canCreate) entry.session::create else null,
            releaseDisplay = if (entry.canCreate) entry.session::release else null,
            launchApp = if (entry.canInteract) entry.session::launchForMcp else null,
            prepareApp = if (entry.canInteract && entry.canCreate) entry.session::prepareAppForMcp else null,
            sendGesture = if (entry.canInteract) entry.session::gestureForMcp else null,
            sendText = if (entry.canInteract) entry.session::textForMcp else null,
            navigate = if (entry.canInteract) entry.session::navigateForMcp else null,
            requestHelp = if (entry.canInteract) entry.session::requestHelpForMcp else null
        )
    }

    fun stopMcp() { mutableActive.value?.mcp?.stop() }

    fun stop() {
        val old = mutableActive.value ?: return
        mutableActive.value = null
        old.notice?.cancel()
        mutablePreview.value = null
        old.expiry?.cancel()
        old.session.close()
        old.mcp.stop()
        old.server.close()
        DotConnectNotice.clear(old.context)
    }
}
