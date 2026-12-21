package com.rosan.ruto.dot

import android.content.Context
import android.graphics.Bitmap
import android.view.Display
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.service.IDisplayManager
import com.rosan.ruto.ui.activity.MainActivity
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Explicit primary-display calls. No caller-selectable display ID, node export or fallback.
 * Use the share's one command queue but never borrow a secondary observation or owner turn.
 */
internal class DotMainBridge(
    private val device: DeviceManager,
    private val app: Context,
    private val state: DotShareState,
    private val unlocked: () -> Boolean
) {
    private val id = Display.DEFAULT_DISPLAY

    fun request(control: Boolean, allowed: () -> Boolean): String = runBlocking {
        state.submit(allowed) {
            if (!unlocked()) fail(DotReason.LOCKED)
            state.requestMain(control).id
        }
    }

    fun status(): JSONObject {
        val grant = state.control.value.main
        val mode = when {
            grant == null || !state.open() || grant.timedOut(android.os.SystemClock.elapsedRealtime()) -> "inactive"
            grant.pending -> "pending"
            grant.control -> "control"
            else -> "view"
        }
        return JSONObject().put("mode", mode).also {
            if (mode != "inactive" && grant != null) it.put("access_id", grant.id)
        }
    }

    // The local button follows the same serialized switch. An intervening request,
    // handoff or disconnect cancels it instead of approving somebody else's turn.
    suspend fun startLocal(input: Boolean, allowed: () -> Boolean): Boolean {
        val current = state.deliveryCheck()
        return state.submit(allowed) {
            unlocked() && state.startLocalMain(input, current)
        }
    }

    // Called from the phone's sharing screen only. Never installed as an MCP callback.
    fun approve(expected: DotMainAccess, input: Boolean): Boolean =
        unlocked() && state.approveMain(expected, input)

    fun onSharingUiOpened() = state.mainUiOpened()

    fun revoke(expected: DotMainAccess) = state.endMain(expected)

    fun end(accessId: String) {
        val turn = state.control.value.main
        if (turn == null || turn.id != accessId || !revoke(turn)) fail(DotReason.MAIN_INACTIVE)
    }

    private fun usable(grant: DotMainAccess) = state.mainCurrent(grant) && unlocked() && !MainActivity.visible

    private fun check(grant: DotMainAccess, input: Boolean) {
        state.checkMain(grant, input)
        if (!unlocked()) {
            revoke(grant)
            fail(DotReason.LOCKED)
        }
        if (MainActivity.visible) fail(DotReason.MAIN_PRIVATE)
    }

    private fun <T> command(
        allowed: () -> Boolean, accessId: String? = null, input: Boolean = false,
        block: suspend (DotMainAccess) -> T
    ): T {
        val grant = state.control.value.main ?: fail(DotReason.MAIN_INACTIVE)
        if (accessId != null && grant.id != accessId) fail(DotReason.MAIN_INACTIVE)
        return runBlocking {
            state.submitLocal(allowed) {
                state.checkMain(grant, input)
                block(grant)
            }
        }
    }

    private fun protectedPackage(pkg: String) = pkg == app.packageName || pkg == "android" ||
        pkg == "com.android.systemui" || pkg == "com.android.settings" ||
        pkg == "com.android.permissioncontroller" || pkg == "com.google.android.permissioncontroller"

    private fun foreground(): DotWindow {
        val win = DotAccessibilityService.active?.mainForeground() ?: fail(DotReason.MAIN_UNVERIFIED)
        if (protectedPackage(win.packageName ?: fail(DotReason.MAIN_UNVERIFIED))) fail(DotReason.MAIN_PRIVATE)
        return win
    }

    private fun output(dm: IDisplayManager, grant: DotMainAccess, withWindow: Boolean): DotObservation {
        check(grant, withWindow)
        val info = dm.getDisplayInfo(id)
        if (info == null || info.displayId != id || info.uniqueId.isNullOrBlank() || dm.isMyDisplay(id) ||
            info.logicalWidth <= 0 || info.logicalHeight <= 0) fail(DotReason.DISPLAY_CHANGED)
        val window = if (withWindow) foreground() else null
        check(grant, withWindow)
        return DotObservation(DotScreen(id, info.uniqueId, ""), info.logicalWidth, info.logicalHeight,
            info.logicalWidth, info.logicalHeight, window, info.rotation)
    }

    private fun verify(dm: IDisplayManager, grant: DotMainAccess, seen: DotObservation): Boolean {
        val now = output(dm, grant, seen.window != null)
        if (now.screen != seen.screen || now.sourceWidth != seen.sourceWidth ||
            now.sourceHeight != seen.sourceHeight || now.rotation != seen.rotation) fail(DotReason.DISPLAY_CHANGED)
        if (now.window != seen.window) fail(DotReason.FOREGROUND_CHANGED)
        return true
    }

    fun capture(accessId: String, observe: Boolean, preview: Boolean, allowed: () -> Boolean): DotPacket =
        command(allowed, accessId) { grant ->
            state.beginMainRead(grant)
            check(grant, false)
            val current = state.mainDeliveryCheck(grant)
            val dm = device.getDisplayManager()
            val control = grant.control && observe && !preview
            val before = output(dm, grant, control)
            val bitmap = dm.capture(id)?.bitmap ?: fail(DotReason.MAIN_NOT_READY)
            val seen: DotObservation
            val jpeg = try {
                check(grant, control)
                if (bitmap.width != before.width || bitmap.height != before.height) fail(DotReason.DISPLAY_CHANGED)
                val scale = minOf(1.0, (if (preview) 640.0 else 1280.0) / maxOf(bitmap.width, bitmap.height))
                seen = before.copy(width = (bitmap.width * scale).toInt().coerceAtLeast(1),
                    height = (bitmap.height * scale).toInt().coerceAtLeast(1))
                val image = if (scale == 1.0) bitmap else Bitmap.createScaledBitmap(bitmap, seen.width, seen.height, true)
                try {
                    // Leave protected or blank surfaces alone. Do not retry with a different capture path.
                    if ((0 until 16).none { y -> (0 until 16).any { x ->
                            image.getPixel(x * seen.width / 16, y * seen.height / 16) and 0xffffff != 0
                        } }) fail(DotReason.MAIN_NOT_READY)
                    val out = ByteArrayOutputStream()
                    if (!image.compress(Bitmap.CompressFormat.JPEG, 72, out)) fail(DotReason.MAIN_NOT_READY)
                    out.toByteArray()
                } finally { if (image !== bitmap) image.recycle() }
            } finally { bitmap.recycle() }
            verify(dm, grant, seen)
            val meta = JSONObject().put("display", "main")
                .put("image_width", seen.width).put("image_height", seen.height)
                .put("mode", if (grant.control) "control" else "view")
            if (control) meta.put("frame_id", state.recordMain(grant, seen, current))
                .put("frame_expires_in_seconds", 30)
            DotPacket(jpeg, meta, { current() && usable(grant) })
        }

    private fun input(
        token: String, allowed: () -> Boolean,
        send: suspend (DotObservation, () -> Boolean, () -> Boolean) -> Boolean
    ): Boolean = command(allowed, input = true) { grant ->
        val current = state.mainDeliveryCheck(grant)
        val seen = state.consumeMain(grant, token)
        val dm = device.getDisplayManager()
        fun valid(): Boolean {
            verify(dm, grant, seen)
            if (!current()) fail(DotReason.FRAME_INVALID)
            return true
        }
        valid()
        if (!send(seen, ::valid) { state.active() && current() && usable(grant) }) fail(DotReason.ANDROID_REJECTED)
        true
    }

    fun gesture(token: String, kind: String, x: Int, y: Int, ex: Int, ey: Int, allowed: () -> Boolean) =
        input(token, allowed) { seen, valid, _ ->
            seen.checkBounds(x, y, ex, ey)
            fun px(v: Int) = (v.toLong() * seen.sourceWidth / seen.width).toInt()
            fun py(v: Int) = (v.toLong() * seen.sourceHeight / seen.height).toInt()
            device.getInputManager().mainGesture(kind, px(x), py(y), px(ex), py(ey), valid)
        }

    fun navigate(token: String, kind: String, allowed: () -> Boolean) =
        input(token, allowed) { _, valid, _ -> device.getInputManager().mainNavigate(kind, valid) }

    fun text(token: String, kind: String, text: String, allowed: () -> Boolean) =
        input(token, allowed) { seen, valid, live ->
            val pkg = seen.window?.packageName ?: fail(DotReason.MAIN_UNVERIFIED)
            device.getInputMethodManager().textOnMain(pkg, kind, text, valid, live)
        }

    fun launch(token: String, pkg: String, allowed: () -> Boolean) =
        input(token, allowed) { seen, valid, _ ->
            if (protectedPackage(pkg)) fail(DotReason.MAIN_PRIVATE)
            val manager = device.getActivityManager()
            valid() && manager.startDotMainApp(pkg, seen.screen.uniqueId)
        }
}
