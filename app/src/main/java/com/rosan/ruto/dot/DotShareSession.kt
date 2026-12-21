package com.rosan.ruto.dot

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Binder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.DisplayInfo
import com.rosan.ruto.R
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.service.IDisplayManager
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

internal class DotNodes(val json: String, val current: () -> Boolean)
internal class DotPacket(
    val jpeg: ByteArray, val metadata: JSONObject, val current: () -> Boolean, val sameJpeg: Boolean = false,
    val stillRetained: (() -> Boolean)? = null
)

internal class DotShareSession(
    private val device: DeviceManager,
    private val app: Context,
    selected: DotScreen?,
    private val canCreate: Boolean,
    initialPreset: DotDisplayPreset = DotDisplayPreset.PORTRAIT_NATIVE,
    val compatibilityMode: Boolean = false,
    private val onReleased: () -> Unit = {},
    shareActive: () -> Boolean
) {
    private val state = DotShareState(selected, canCreate, shareActive, SystemClock::elapsedRealtime)
    val main = DotMainBridge(device, app, state, ::canView)
    private val mutablePreset = MutableStateFlow(initialPreset)
    private val mutableAction = MutableStateFlow<String?>(null)
    val preset = mutablePreset.asStateFlow()
    val lastAction = mutableAction.asStateFlow()
    val control = state.control
    val screen = state.screen
    val lastRead = state.lastRead.asStateFlow()
    val target get() = state.target
    private val appWindow = DotForeground()

    // Synchronous adapters for the socket and tunnel workers. The UI never joins the queue.
    private fun <T> command(allowed: () -> Boolean = { true }, block: suspend () -> T): T =
        try {
            runBlocking { state.submit(allowed, block) }
        } catch (_: SecurityException) {
            fail(DotReason.ANDROID_REJECTED)
        }

    fun socketGuard(): Runnable {
        val turn = control.value
        return Runnable { state.checkClient(turn) }
    }

    private fun current() = target ?: fail(DotReason.NOT_READY)

    private fun output(dm: IDisplayManager, display: DotScreen, seen: DotObservation? = null): DisplayInfo {
        state.checkActive()
        val info = if (display.id > 0 && dm.isDotShareDisplay(display.id)) dm.getDisplayInfo(display.id) else null
        if (info == null || info.displayId != display.id || info.uniqueId != display.uniqueId) {
            state.forget()
            fail(DotReason.DISPLAY_CHANGED)
        }
        if (seen != null && (info.logicalWidth != seen.sourceWidth || info.logicalHeight != seen.sourceHeight)) {
            state.invalidate()
            fail(DotReason.DISPLAY_CHANGED)
        }
        state.checkActive()
        return info
    }

    fun debugPreset(next: DotDisplayPreset): Boolean = command {
        state.requireImage(mcp = false)
        applyPreset(next)
    }

    suspend fun changePreset(next: DotDisplayPreset): Boolean {
        val caller = currentCoroutineContext()
        return try {
            state.submit({ caller.isActive }) { applyPreset(next) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    fun presetForMcp(token: String, next: DotDisplayPreset, allowed: () -> Boolean) = command(allowed) {
        if (!canCreate || state.allocated !== current()) fail(DotReason.NOT_READY)
        val seen = state.consume(token)
        val dm = device.getDisplayManager()
        output(dm, seen.screen, seen)
        verifyForeground(seen.screen, seen.window)
        if (!canInput(seen.screen)) fail(DotReason.LOCKED)
        applyPreset(next)
    }

    private suspend fun applyPreset(next: DotDisplayPreset): Boolean {
        if (!canCreate || next.pixels(app) == null) return false
        if (next == preset.value) return true
        state.invalidate()
        state.allocated?.let { display ->
            val dm = device.getDisplayManager()
            val fmt = next.resolve(app, dm.getDisplayInfo(Display.DEFAULT_DISPLAY)) ?: return false
            output(dm, display)
            if (!dm.resizeDotDisplay(display.id, display.uniqueId, fmt.width, fmt.height, fmt.density)) return false
            state.checkActive()
        }
        mutablePreset.value = next
        return true
    }

    private suspend fun prepare(packageName: String?, mcp: Boolean) {
        state.requireImage(mcp)
        val dm = device.getDisplayManager()
        state.prepare(lease = {
            appWindow.expect(null)
            val profile = preset.value.resolve(app, dm.getDisplayInfo(Display.DEFAULT_DISPLAY))
                ?: fail(DotReason.NOT_READY)
            object : DotLease {
                private val owner = Binder()
                override fun allocate(): DotScreen? {
                    val info = dm.createDotDisplay(owner, app.getString(R.string.dot_display_temporary),
                        profile.width, profile.height, profile.density, compatibilityMode) ?: return null
                    return DotScreen(info.displayId, info.uniqueId.orEmpty(), info.name ?: "Dot")
                }
                override fun release(): Boolean {
                    if (!dm.releaseDotDisplay(owner)) return false
                    onReleased()
                    return true
                }
            }
        }, present = { display ->
            dm.isDotShareDisplay(display.id) && dm.getDisplayInfo(display.id).uniqueId == display.uniqueId
        }, probe = { display ->
            val info = output(dm, display)
            dm.captureDotFrame(display.id, display.uniqueId, info.logicalWidth, info.logicalHeight, 1280)
                ?.bitmap?.let { bitmap ->
                    try {
                        val after = output(dm, display)
                        bitmap.width > 0 && bitmap.height > 0 && info.logicalWidth == after.logicalWidth &&
                            info.logicalHeight == after.logicalHeight
                    } finally { bitmap.recycle() }
                } == true
        }, launch = packageName?.let { pkg -> { display -> launch(display, pkg) } })
    }

    fun create(allowed: (() -> Boolean)? = null) = command(allowed ?: { true }) {
        prepare(null, mcp = allowed != null)
        true
    }

    fun release(allowed: (() -> Boolean)? = null) = command(allowed ?: { true }) {
        state.requireImage(mcp = allowed != null)
        state.release()
        appWindow.expect(null)
        true
    }

    fun releaseFromScreenManager(id: Int, uniqueId: String?): Boolean? {
        if (!canCreate) return null
        return runCatching {
            runBlocking {
                state.submitLocal {
                    if (!state.releaseIfOwned(id, uniqueId)) return@submitLocal null
                    appWindow.expect(null)
                    true
                }
            }
        }.getOrDefault(false)
    }

    fun close() = state.close()
    fun clearMcpFrame() = state.disconnected()

    private suspend fun launch(display: DotScreen, packageName: String) {
        state.invalidate()
        val manager = device.getActivityManager()
        output(device.getDisplayManager(), display)
        if (!manager.startDotApp(packageName, display.id, display.uniqueId)) fail(DotReason.ANDROID_REJECTED)
        // Android accepted a launch request. Only a later secondary window can verify the package.
        appWindow.expect(packageName)
    }

    fun launchForMcp(packageName: String, allowed: () -> Boolean) = command(allowed) {
        state.requireImage()
        launch(current(), packageName)
        true
    }

    fun prepareAppForMcp(packageName: String, allowed: () -> Boolean) = command(allowed) {
        prepare(packageName, mcp = true)
        true
    }

    private fun foreground(display: DotScreen) =
        runCatching { DotAccessibilityService.active?.foreground(display.id) }.getOrNull()

    private fun verifyForeground(display: DotScreen, expected: DotWindow?) {
        try {
            appWindow.verify(expected, foreground(display))
        } catch (e: DotFailure) {
            state.invalidate()
            throw e
        }
    }

    private fun canInput(display: DotScreen) = state.active() && target == display && canView()

    private suspend fun input(
        seen: DotObservation, mcpKind: DotInputKind?, action: suspend (() -> Boolean) -> Boolean
    ) {
        val display = seen.screen
        val dm = device.getDisplayManager()
        fun valid(): Boolean {
            output(dm, display, seen)
            if (control.value.owner) {
                if (foreground(display) != seen.window) fail(DotReason.FOREGROUND_CHANGED)
            } else verifyForeground(display, seen.window)
            state.checkActive()
            if (!canInput(display)) fail(DotReason.LOCKED)
            return true
        }
        valid()
        val accepted = if (mcpKind == null) action(::valid)
            else state.dispatchMcpInput(mcpKind) { action(::valid) }
        if (!accepted) {
            state.checkActive()
            fail(DotReason.ANDROID_REJECTED)
        }
    }

    fun textForMcp(token: String, kind: String, text: String, allowed: () -> Boolean) = command(allowed) {
        val seen = state.consume(token)
        input(seen, DotInputKind.TEXT) { valid ->
            device.getInputMethodManager().textOnDisplay(seen.screen.id, kind, text, valid) { canInput(seen.screen) }
        }
        true
    }

    fun navigateForMcp(token: String, kind: String, allowed: () -> Boolean) = command(allowed) {
        val seen = state.consume(token)
        input(seen, DotInputKind.NAVIGATION) { valid -> device.getInputManager().dotNavigate(seen.screen.id, kind, valid) }
        appWindow.expect(null)
        true
    }

    fun gestureForMcp(token: String, verb: String, x: Int, y: Int, ex: Int, ey: Int, allowed: () -> Boolean) =
        command(allowed) {
            val seen = state.consume(token)
            val kind = when (verb) {
                "tap" -> DotInputKind.TAP
                "double_tap" -> DotInputKind.DOUBLE_TAP
                "long_press" -> DotInputKind.LONG_PRESS
                "swipe" -> DotInputKind.SWIPE
                else -> fail(DotReason.ANDROID_REJECTED)
            }
            gesture(seen, verb, x, y, ex, ey, kind)
        }

    fun dispatchTapOrSwipe(verb: String, x: Int, y: Int, ex: Int, ey: Int) =
        command { gesture(state.consume(null), verb, x, y, ex, ey) }

    private suspend fun gesture(
        seen: DotObservation, verb: String, x: Int, y: Int, endX: Int, endY: Int, mcpKind: DotInputKind? = null
    ): Boolean {
        seen.checkBounds(x, y, endX, endY)
        val sx = seen.sourceWidth.toDouble() / seen.width
        val sy = seen.sourceHeight.toDouble() / seen.height
        var ok = false
        try {
            input(seen, mcpKind) { valid ->
                device.getInputManager().dotGesture(seen.screen.id, verb, (x * sx).toInt(), (y * sy).toInt(),
                    (endX * sx).toInt(), (endY * sy).toInt(), valid)
            }
            ok = true
            return true
        } finally {
            if (!control.value.owner) {
                val label = if (verb == "swipe") app.getString(R.string.ruto_swipe_coords, x, y, endX, endY)
                    else app.getString(R.string.ruto_tap_coords, x, y)
                mutableAction.value = app.getString(R.string.ruto_input_result, seen.screen.name, label,
                    app.getString(if (ok) R.string.ruto_input_accepted else R.string.ruto_input_failed))
            }
        }
    }

    fun nodes(): ByteArray? = command { readNodes(remote = false)?.json?.toByteArray(Charsets.UTF_8) }

    fun nodesForMcp(allowed: () -> Boolean): DotNodes = command(allowed) {
        readNodes(remote = true) ?: fail(DotReason.NO_NODES)
    }

    private suspend fun readNodes(remote: Boolean): DotNodes? {
        val readCurrent = state.deliveryCheck()
        if (remote) state.beginRemoteRead()
        val display = current()
        val dm = device.getDisplayManager()
        val info = output(dm, display)
        val window = foreground(display)
        val data = window?.let {
            DotAccessibilityService.active?.read(display.id, info.logicalWidth, info.logicalHeight, it)
        }
        val seen = DotObservation(display, info.logicalWidth, info.logicalHeight, info.logicalWidth, info.logicalHeight, window)
        output(dm, display, seen)
        verifyForeground(display, window)
        if (data == null) return null
        state.record(seen, remoteRead = remote, control = false, readCurrent = readCurrent)
        return DotNodes(data.toString(), readCurrent)
    }

    private suspend fun capture(
        full: Boolean, combined: Boolean, remote: Boolean, control: Boolean,
        query: DotImageQuery? = null, allowRecheck: Boolean = false
    ): DotPacket {
        val readCurrent = state.deliveryCheck()
        val previous = if (remote) state.beginRemoteRead(query) else null
        // Only a fresh image can recover a temporarily unreadable, still-owned display.
        val display = target ?: state.allocated ?: fail(DotReason.NOT_READY)
        val dm = device.getDisplayManager()
        val info = output(dm, display)
        val window = foreground(display)
        val service = DotAccessibilityService.active
        state.checkActive()
        // PixelCopy scales at the source. Never resize an observation used for input.
        val edge = when {
            full -> 0
            query?.preview == true -> 640
            else -> 1280
        }
        val bitmap = dm.captureDotFrame(display.id, display.uniqueId, info.logicalWidth, info.logicalHeight,
            edge)?.bitmap ?: run {
            state.invalidate()
            val after = output(dm, display)
            if (after.logicalWidth != info.logicalWidth || after.logicalHeight != info.logicalHeight)
                fail(DotReason.DISPLAY_CHANGED)
            fail(DotReason.NOT_READY)
        }
        val seen = DotObservation(display, bitmap.width, bitmap.height, info.logicalWidth, info.logicalHeight, window)
        val pixels: ByteArray?
        val jpeg = try {
            state.checkActive()
            val verify = remote && ((control && allowRecheck) || state.canRecheck(previous))
            pixels = if (verify && !window?.packageName.isNullOrBlank() && canView()) {
                DotPixelDigest.compute(seen.width, seen.height) { stripe, y, rows ->
                    bitmap.getPixels(stripe, 0, seen.width, 0, y, seen.width, rows)
                }
            } else null
            val buffer = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, if (full) 87 else 72, buffer)) fail(DotReason.NOT_READY)
            buffer.toByteArray()
        } finally { bitmap.recycle() }
        state.checkActive()
        // One bounded tree walk, bracketed by window identity checks. No claim of pixel atomicity.
        val raw = if (combined && window != null) runCatching {
            service?.read(display.id, info.logicalWidth, info.logicalHeight, window)?.getJSONArray("nodes")
        }.getOrNull() else null
        output(dm, display, seen)
        verifyForeground(display, window)
        val metadata = JSONObject()
        if (combined) {
            val nodes = JSONArray()
            if (raw != null) for (i in 0 until raw.length()) {
                val node = raw.getJSONObject(i)
                val b = node.getJSONArray("box")
                val px = DotBoxProjection.toImage(b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3),
                    seen.sourceWidth, seen.sourceHeight, seen.width, seen.height) ?: continue
                nodes.put(node.put("image_box", JSONArray(px.toList())))
            }
            metadata.put("display", display.id)
                .put("image_width", seen.width).put("image_height", seen.height)
                .put("source_width", seen.sourceWidth).put("source_height", seen.sourceHeight)
                .put("nodes_status", when {
                    raw != null -> "single_sample"
                    service == null -> "service_unavailable"
                    else -> "no_nodes"
                }).put("nodes", nodes)
        }
        val image = query?.let {
            DotImageReference.compare(previous, it, seen, jpeg, SystemClock.elapsedRealtime())
        }
        val sameJpeg = image != null && image === previous
        if (image != null) {
            metadata.put("image_id", image.id)
            if (!combined) metadata.put("image_width", seen.width).put("image_height", seen.height)
                .put("image_status", if (sameJpeg) "same_jpeg" else "image_included")
        }
        state.record(seen, remote, control, captured = true, image = image, pixels = pixels,
            readCurrent = readCurrent)?.let {
            if (allowRecheck) metadata.put("recheck_available", state.canRecheck())
            metadata.put("frame_id", it).put("frame_expires_in_seconds", 30)
            // Only a control-authorized MCP observation receives this hint. Never replay it.
            state.lastMcpInput()?.let { receipt ->
                metadata.put("last_mcp_input", JSONObject()
                    .put("sequence", receipt.sequence)
                    .put("kind", receipt.kind.name)
                    .put("status", receipt.status.name))
            }
        }
        val retained = sameJpeg && state.canRecheck()
        if (retained) metadata.put("frame_retained", true)
        return DotPacket(jpeg, metadata, readCurrent, sameJpeg,
            stillRetained = if (retained) ({ state.canRecheck(image) }) else null)
    }

    fun observeForMcp(allowControl: Boolean, allowRecheck: Boolean = false, allowed: () -> Boolean): DotPacket =
        command(allowed) {
            capture(full = false, combined = true, remote = true, control = allowControl,
                query = DotImageQuery(), allowRecheck = allowRecheck)
        }

    fun snapshotForMcp(full: Boolean, query: DotImageQuery?, allowed: () -> Boolean): DotPacket =
        command(allowed) { capture(full, combined = false, remote = true, control = false, query = query) }

    fun observe(): ByteArray = command {
        val packet = capture(full = false, combined = true, remote = false, control = false)
        packet.metadata.put("jpeg_base64", Base64.encodeToString(packet.jpeg, Base64.NO_WRAP))
            .toString().toByteArray(Charsets.UTF_8)
    }

    fun snapshot(full: Boolean = false): ByteArray = command {
        capture(full, combined = false, remote = false, control = false).jpeg
    }

    fun requestHelpForMcp(reason: DotHelpReason, allowed: () -> Boolean): DotHelpRequest {
        val expected = current()
        return command(allowed) {
            if (target !== expected) fail(DotReason.DISPLAY_CHANGED)
            output(device.getDisplayManager(), expected)
            state.requestHelp(expected, reason).also { mutableAction.value = null }
        }
    }

    suspend fun transfer(expected: DotScreen, from: DotControl, visible: () -> Boolean) {
        val viewer = currentCoroutineContext()
        state.transfer(expected, from) { viewer.isActive && visible() && canView() }
        mutableAction.value = null
    }

    private fun canView() =
        app.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    // A local frame never becomes a tool credential or overwrites a remote observation.
    class PreviewFrame(val bitmap: Bitmap, val seen: DotObservation, val turn: DotControl,
                       val usable: Boolean)

    suspend fun preview(expected: DotScreen, turn: DotControl): PreviewFrame? = try {
        val viewer = currentCoroutineContext()
        state.submitLocal({ viewer.isActive && control.value === turn }) {
            state.recordPreview(null, 0)
            if (turn.main != null || target !== expected || !canView()) return@submitLocal null
            val dm = device.getDisplayManager()
            val info = output(dm, expected)
            val window = if (turn.owner) foreground(expected) else null
            val started = SystemClock.elapsedRealtime()
            val bitmap = dm.captureDotFrame(expected.id, expected.uniqueId, info.logicalWidth,
                info.logicalHeight, if (turn.owner) 1280 else 640)?.bitmap ?: return@submitLocal null
            val seen = DotObservation(expected, bitmap.width, bitmap.height, info.logicalWidth,
                info.logicalHeight, window)
            if (!canView() || (turn.owner && foreground(expected) != window)) {
                bitmap.recycle()
                return@submitLocal null
            }
            // A blank preview offers no safe touch target. Never try a different capture path.
            val usable = turn.owner && (0 until 16).any { y ->
                (0 until 16).any { x ->
                    bitmap.getPixel(x * bitmap.width / 16, y * bitmap.height / 16) and 0xffffff != 0
                }
            }
            if (usable) state.recordPreview(seen, started)
            PreviewFrame(bitmap, seen, turn, usable)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    suspend fun ownerGesture(frame: PreviewFrame, kind: String, x: Int, y: Int, ex: Int, ey: Int,
                             visible: () -> Boolean) {
        val viewer = currentCoroutineContext()
        state.submitLocal({ viewer.isActive && visible() }) {
            state.consumePreview(frame.turn, frame.seen)
            gesture(frame.seen, kind, x, y, ex, ey)
        }
    }

    fun snapshotMain(): ByteArray? = command {
        fun canRead() = state.active() && canView()
        if (!canRead()) return@command null
        val dm = device.getDisplayManager()
        val mainId = Display.DEFAULT_DISPLAY
        if (dm.getDisplayInfo(mainId).displayId != mainId || dm.isMyDisplay(mainId)) return@command null
        val bitmap = dm.capture(mainId)?.bitmap ?: return@command null
        try {
            ByteArrayOutputStream().use { buffer ->
                if (canRead() && bitmap.compress(Bitmap.CompressFormat.JPEG, 78, buffer) && canRead())
                    buffer.toByteArray()
                else null
            }
        } finally {
            bitmap.recycle()
        }
    }
}
