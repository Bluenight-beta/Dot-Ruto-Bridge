package com.rosan.ruto.dot

import android.content.Context
import com.rosan.ruto.device.DeviceManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
        val connected = MutableStateFlow(false)
        val mcp = DotMcpTunnel()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableActive = MutableStateFlow<Active?>(null)
    val active = mutableActive.asStateFlow()

    // UI calls start/stop on the main thread. The socket stays on its own worker.
    fun start(context: Context, device: DeviceManager, target: DotScreen?, canCreate: Boolean, stayOn: Boolean, canInteract: Boolean, preset: DotDisplayPreset = DotDisplayPreset.PORTRAIT_NATIVE) {
        require(target != null || canCreate)
        if (mutableActive.value != null) return
        val app = context.applicationContext
        val next = DotShareSession(device, app, target, canCreate, preset)
        val noticePosted = AtomicBoolean(false)
        val create = if (canCreate) DotSnapshotServer.Creator { next.create() } else null
        val release = if (canCreate) DotSnapshotServer.Creator { next.release() } else null
        val gesture = if (canInteract) DotSnapshotServer.Gesture { kind, x, y, ex, ey ->
            next.dispatchTapOrSwipe(kind, x, y, ex, ey)
        } else null
        val server = DotSnapshotServer({ next.snapshot() }, create, release, {
            scope.launch {
                val now = mutableActive.value
                if (now?.session === next && now.server.isActive && noticePosted.compareAndSet(false, true)) {
                    now.connected.value = true
                    DotConnectNotice.connected(app)
                }
            }
        }, if (stayOn) 0 else 10, { next.snapshotMain() }, {
            scope.launch {
                val now = mutableActive.value
                if (now?.session === next && now.server.isActive) DotConnectNotice.mainConnected(app)
            }
        }, { next.snapshot(full = true) }, gesture, { next.nodes() },
            if (canCreate) DotSnapshotServer.Preset { key ->
                DotDisplayPreset.entries.firstOrNull { it.key == key }?.let(next::changePreset) == true
            } else null, { next.observe() })
        val entry = Active(app, next, server, canCreate, stayOn, canInteract)
        DotShareRegistry.active = next
        mutableActive.value = entry
        DotConnectNotice.listening(app)
        scope.launch {
            while (mutableActive.value === entry && server.isActive) {
                delay(350)
            }
            if (mutableActive.value === entry) stop()
        }
    }

    // Only the owner UI can start a remote session. The tool cannot reopen its own channel.
    fun startMcp(id: String, key: String): Boolean {
        val entry = mutableActive.value ?: return false
        if (entry.mcp.status.value in setOf(DotMcpTunnel.Status.READY, DotMcpTunnel.Status.CONNECTING)) return false
        entry.session.clearMcpFrame()
        return entry.mcp.start(
            id, key, { mutableActive.value === entry && entry.server.isActive },
            { entry.session.snapshotForMcp() }, { entry.session.observeForMcp(entry.canInteract) },
            createDisplay = if (entry.canCreate) entry.session::create else null,
            releaseDisplay = if (entry.canCreate) entry.session::release else null,
            launchApp = if (entry.canInteract) entry.session::launchForMcp else null,
            prepareApp = if (entry.canInteract && entry.canCreate) entry.session::prepareAppForMcp else null,
            sendGesture = if (entry.canInteract) entry.session::gestureForMcp else null,
            sendText = if (entry.canInteract) entry.session::textForMcp else null,
            navigate = if (entry.canInteract) entry.session::navigateForMcp else null
        ) {
            scope.launch {
                if (mutableActive.value === entry && entry.server.isActive && !entry.connected.value) {
                    entry.connected.value = true
                    DotConnectNotice.connected(entry.context)
                }
            }
        }
    }

    fun stopMcp() { mutableActive.value?.mcp?.stop() }

    fun stop() {
        val old = mutableActive.value ?: return
        mutableActive.value = null
        DotShareRegistry.active = null
        old.mcp.stop()
        old.server.close()
        old.session.close()
        DotConnectNotice.clear(old.context)
    }
}
