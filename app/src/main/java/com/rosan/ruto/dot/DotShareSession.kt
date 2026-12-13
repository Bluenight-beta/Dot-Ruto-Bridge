package com.rosan.ruto.dot

import com.rosan.ruto.R
import android.graphics.Bitmap
import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import java.util.UUID
import android.view.Display
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import com.rosan.ruto.device.DeviceManager
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

internal data class DotScreen(val id: Int, val uniqueId: String, val name: String)

internal class DotShareSession(
    private val device: DeviceManager,
    private val app: Context,
    selected: DotScreen?,
    private val canCreate: Boolean,
    initialPreset: DotDisplayPreset = DotDisplayPreset.PORTRAIT_NATIVE
) {
    private val mutablePreset = MutableStateFlow(initialPreset)
    val preset = mutablePreset.asStateFlow()

    @Synchronized fun changePreset(next: DotDisplayPreset): Boolean {
        if (!canCreate || ended || next.pixels(app) == null) return false
        if (next == preset.value) return true
        val owned = created
        observed = null
        remoteFrame = null
        if (owned != null) {
            val resized = runCatching {
                runBlocking(Dispatchers.IO) {
                    val dm = device.getDisplayManager()
                    val fmt = next.resolve(app, dm.getDisplayInfo(Display.DEFAULT_DISPLAY))
                        ?: return@runBlocking false
                    dm.resizeDotDisplay(owned.id, owned.uniqueId, fmt.width, fmt.height, fmt.density)
                }
            }.getOrDefault(false)
            if (!resized || ended) return false
        }
        mutablePreset.value = next
        mutableLastRead.value = null
        return true
    }

    private val mutableTarget = MutableStateFlow(selected)
    val screen = mutableTarget.asStateFlow()
    private val mutableLastRead = MutableStateFlow<DotScreen?>(null)
    val lastRead = mutableLastRead.asStateFlow()
    val target: DotScreen? get() = mutableTarget.value
    @Volatile private var ended = false
    private var created: DotScreen? = null

    companion object {
        private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @Synchronized fun create(): Boolean {
        if (!canCreate || ended) return false
        return runBlocking(Dispatchers.IO) {
            val dm = device.getDisplayManager()
            val existing = target
            if (existing != null && runCatching {
                dm.isDotShareDisplay(existing.id) && dm.getDisplayInfo(existing.id).uniqueId == existing.uniqueId
            }.getOrDefault(false)) return@runBlocking true
            mutableTarget.value = null
            created = null
            val profile = preset.value.resolve(app, dm.getDisplayInfo(Display.DEFAULT_DISPLAY))
                ?: return@runBlocking false
            val id = dm.createDisplay(app.getString(R.string.dot_display_temporary), profile.width, profile.height, profile.density, null)
            if (id <= 0) return@runBlocking false
            try {
                val info = dm.getDisplayInfo(id)
                val uid = info.uniqueId?.takeIf { it.isNotBlank() }
                if (uid == null || !dm.isDotShareDisplay(id)) {
                    dm.release(id)
                    return@runBlocking false
                }
                DotScreen(id, uid, info.name ?: "Dot").also { created = it; mutableTarget.value = it }
                true
            } catch (_: Exception) {
                dm.release(id)
                false
            }
        }
    }

    suspend fun isCurrent(screen: DotScreen): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (ended || target != screen) return@withContext false
        runCatching {
            val dm = device.getDisplayManager()
            dm.isDotShareDisplay(screen.id) && dm.getDisplayInfo(screen.id).uniqueId == screen.uniqueId
        }.getOrDefault(false)
    }

    private data class Observed(val screen: DotScreen, val width: Int, val height: Int,
                                val sourceWidth: Int, val sourceHeight: Int)
    @Volatile private var observed: Observed? = null
    private data class RemoteFrame(val token: String, val validUntil: Long, val observation: Observed)
    private var remoteFrame: RemoteFrame? = null

    @Synchronized fun clearMcpFrame() { remoteFrame = null }

    @Synchronized fun launchForMcp(packageName: String): Boolean = runBlocking(Dispatchers.IO) {
        remoteFrame = null
        val display = target ?: return@runBlocking false
        if (!isCurrent(display)) return@runBlocking false
        val manager = device.getActivityManager()
        if (ended || target != display) return@runBlocking false
        manager.startDotApp(packageName, display.id, display.uniqueId)
    }

    /** One explicit task: prepare this share's temporary display and launch one selected package. */
    @Synchronized fun prepareAppForMcp(packageName: String, stillAllowed: () -> Boolean): Boolean {
        if (!canCreate || ended || !stillAllowed()) return false
        val existing = target
        if (!create()) return false
        val createdForThisTask = existing == null
        if (stillAllowed() && runCatching { launchForMcp(packageName) }.getOrDefault(false)) return true
        if (createdForThisTask) release()
        return false
    }

    @Synchronized fun gestureForMcp(token: String, verb: String, x: Int, y: Int, ex: Int, ey: Int, stillAllowed: () -> Boolean): Boolean {
        val frame = remoteFrame ?: return false
        if (token != frame.token || SystemClock.elapsedRealtime() > frame.validUntil) return false
        remoteFrame = null
        val local = observed
        observed = frame.observation
        // A remote action invalidates previous local observations as well.
        return if (ended) { observed = local; false } else dispatchTapOrSwipe(verb, x, y, ex, ey, stillAllowed)
    }
    @Synchronized private fun consumeMcpTarget(token: String, stillAllowed: () -> Boolean): DotScreen? {
        val frame = remoteFrame ?: return null
        if (token != frame.token || SystemClock.elapsedRealtime() > frame.validUntil || !stillAllowed()) return null
        remoteFrame = null
        observed = null
        return frame.observation.screen
    }

    private fun canInput(screen: DotScreen, stillAllowed: () -> Boolean) =
        !ended && target == screen && stillAllowed() &&
            app.getSystemService(PowerManager::class.java).isInteractive &&
            !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun textForMcp(token: String, kind: String, text: String, stillAllowed: () -> Boolean): Boolean {
        val screen = consumeMcpTarget(token, stillAllowed) ?: return false
        return runBlocking(Dispatchers.IO) {
            if (!isCurrent(screen)) return@runBlocking false
            device.getInputMethodManager().textOnDisplay(screen.id, kind, text) { canInput(screen, stillAllowed) }
        }
    }

    fun navigateForMcp(token: String, kind: String, stillAllowed: () -> Boolean): Boolean {
        val screen = consumeMcpTarget(token, stillAllowed) ?: return false
        return runBlocking(Dispatchers.IO) {
            if (!isCurrent(screen)) return@runBlocking false
            device.getInputManager().dotNavigate(screen.id, kind) { canInput(screen, stillAllowed) }
        }
    }

    private val mutableAction = MutableStateFlow<String?>(null)
    val lastAction = mutableAction.asStateFlow()

    @Synchronized fun dispatchTapOrSwipe(verb: String, x: Int, y: Int, endX: Int, endY: Int, stillAllowed: () -> Boolean = { true }): Boolean =
        runBlocking(Dispatchers.IO) {
            val seen = observed ?: return@runBlocking false
            observed = null
            val screen = seen.screen
            if (screen.id <= 0 || ended || target != screen || !isCurrent(screen)) return@runBlocking false
            if (x !in 0 until seen.width || y !in 0 until seen.height ||
                endX !in 0 until seen.width || endY !in 0 until seen.height) return@runBlocking false
            val dm = device.getDisplayManager()
            fun sameOutput(): Boolean = canInput(screen, stillAllowed) && runCatching {
                val info = dm.getDisplayInfo(screen.id)
                dm.isDotShareDisplay(screen.id) && info.uniqueId == screen.uniqueId &&
                    info.logicalWidth == seen.sourceWidth && info.logicalHeight == seen.sourceHeight
            }.getOrDefault(false)
            val ok = runCatching {
                val sx = seen.sourceWidth.toDouble() / seen.width
                val sy = seen.sourceHeight.toDouble() / seen.height
                device.getInputManager().dotGesture(screen.id, verb, (x * sx).toInt(), (y * sy).toInt(),
                    (endX * sx).toInt(), (endY * sy).toInt(), ::sameOutput)
            }.getOrDefault(false)
            val label = if (verb == "swipe") app.getString(R.string.ruto_swipe_coords, x, y, endX, endY) else app.getString(R.string.ruto_tap_coords, x, y)
            mutableAction.value = app.getString(R.string.ruto_input_result, screen.name, label, app.getString(if (ok) R.string.ruto_input_accepted else R.string.ruto_input_failed))
            ok
        }

    @Synchronized fun nodes(): ByteArray? = runBlocking(Dispatchers.IO) {
        observed = null
        val screen = target ?: return@runBlocking null
        if (!isCurrent(screen)) return@runBlocking null
        val info = device.getDisplayManager().getDisplayInfo(screen.id)
        val bytes = DotAccessibilityService.active
            ?.read(screen.id, info.logicalWidth, info.logicalHeight) ?: return@runBlocking null
        if (!isCurrent(screen)) return@runBlocking null
        observed = Observed(screen, info.logicalWidth, info.logicalHeight, info.logicalWidth, info.logicalHeight)
        mutableLastRead.value = screen
        bytes
    }

    // Sample semantic structure on both sides of the frame. Stable samples are useful,
    // but not a guarantee of atomicity (pixels can still animate inside the same window).
    // A remote read shares the same observation logic without altering the local gesture gate.
    @Synchronized fun observeForMcp(allowControl: Boolean): ByteArray? {
        val localGestureObservation = observed
        remoteFrame = null
        return try {
            val packet = observe() ?: return null
            if (!allowControl) return packet
            val frame = observed ?: return null
            val token = UUID.randomUUID().toString()
            remoteFrame = RemoteFrame(token, SystemClock.elapsedRealtime() + 30_000L, frame)
            JSONObject(String(packet, Charsets.UTF_8))
                .put("frame_id", token).put("frame_expires_in_seconds", 30)
                .toString().toByteArray(Charsets.UTF_8)
        } finally { observed = localGestureObservation }
    }

    @Synchronized fun snapshotForMcp(): ByteArray? {
        val localGestureObservation = observed
        return try { snapshot() } finally { observed = localGestureObservation }
    }

    @Synchronized fun observe(): ByteArray? = runBlocking(Dispatchers.IO) {
        observed = null
        val screen = target ?: return@runBlocking null
        if (!isCurrent(screen)) return@runBlocking null
        val dm = device.getDisplayManager()
        val info = dm.getDisplayInfo(screen.id)
        val service = DotAccessibilityService.active
        fun readNodes() = runCatching {
            service?.takeIf { it === DotAccessibilityService.active }
                ?.read(screen.id, info.logicalWidth, info.logicalHeight)
        }.getOrNull()
        val before = readNodes()
        val jpeg = capture(observe = true) ?: return@runBlocking null
        val image = observed ?: return@runBlocking null
        val after = if (service != null) readNodes() else null
        if (image.screen != screen || !isCurrent(screen) || image.sourceWidth != info.logicalWidth ||
            image.sourceHeight != info.logicalHeight) {
            observed = null
            return@runBlocking null
        }
        val stable = before != null && after != null && before.contentEquals(after)
        val nodes = JSONArray()
        if (stable) {
            val raw = JSONObject(String(after!!, Charsets.UTF_8)).getJSONArray("nodes")
            for (i in 0 until raw.length()) {
                val node = raw.getJSONObject(i)
                val b = node.getJSONArray("box")
                val px = DotBoxProjection.toImage(b.getInt(0), b.getInt(1), b.getInt(2), b.getInt(3),
                    image.sourceWidth, image.sourceHeight, image.width, image.height) ?: continue
                node.put("image_box", JSONArray(px.toList()))
                nodes.put(node)
            }
        }
        mutableLastRead.value = screen
        JSONObject().put("display", screen.id)
            .put("image_width", image.width).put("image_height", image.height)
            .put("source_width", image.sourceWidth).put("source_height", image.sourceHeight)
            .put("nodes_status", when {
                stable -> "stable_samples"
                before == null && after == null && service == null -> "service_unavailable"
                before == null && after == null -> "no_nodes"
                else -> "changed_during_capture"
            })
            .put("nodes", nodes)
            .put("jpeg_base64", Base64.encodeToString(jpeg, Base64.NO_WRAP))
            .toString().toByteArray(Charsets.UTF_8)
    }

    fun snapshotMain(): ByteArray? = runBlocking(Dispatchers.IO) {
        val power = app.getSystemService(PowerManager::class.java) ?: return@runBlocking null
        val keyguard = app.getSystemService(KeyguardManager::class.java) ?: return@runBlocking null
        fun canRead() = !ended && power.isInteractive && !keyguard.isKeyguardLocked
        if (!canRead()) return@runBlocking null
        val dm = device.getDisplayManager()
        val mainId = Display.DEFAULT_DISPLAY
        if (dm.getDisplayInfo(mainId).displayId != mainId || dm.isMyDisplay(mainId)) return@runBlocking null
        val bitmap = dm.capture(mainId)?.bitmap ?: return@runBlocking null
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

    @Synchronized fun snapshot(full: Boolean = false): ByteArray? = runBlocking(Dispatchers.IO) {
        val expected = target ?: return@runBlocking null
        observed = null
        val frame = capture(observe = true, full = full) ?: return@runBlocking null
        if (ended || target != expected) return@runBlocking null
        mutableLastRead.value = expected
        frame
    }

    suspend fun capture(observe: Boolean = false, full: Boolean = false): ByteArray? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val screen = target ?: return@withContext null
        if (ended) return@withContext null
        val bitmap = device.getDisplayManager().captureDotDisplay(screen.id, screen.uniqueId)?.bitmap
            ?: return@withContext null
        var image = bitmap
        try {
            val longEdge = maxOf(bitmap.width, bitmap.height)
            if (!full && longEdge > 1280) {
                val scale = 1280.0 / longEdge
                image = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1), true)
            }
            ByteArrayOutputStream().use { buffer ->
                if (!ended && image.compress(Bitmap.CompressFormat.JPEG, if (full) 87 else 72, buffer) &&
                    target == screen && !ended) {
                    if (observe) observed = Observed(screen, image.width, image.height, bitmap.width, bitmap.height)
                    buffer.toByteArray()
                } else null
            }
        } finally {
            if (image !== bitmap) image.recycle()
            bitmap.recycle()
        }
    }

    @Synchronized fun release(): Boolean {
        if (!canCreate || ended) return false
        remoteFrame = null
        val owned = created ?: return true
        val ok = releaseIfOwned(owned)
        if (ok) {
            created = null
            mutableTarget.value = null
            mutableLastRead.value = null
        }
        return ok
    }

    @Synchronized fun releaseFromScreenManager(id: Int, uniqueId: String?): Boolean? {
        val owned = created ?: return null
        if (owned.id != id || owned.uniqueId != uniqueId) return null
        return release()
    }

    private fun releaseIfOwned(owned: DotScreen): Boolean = runCatching {
        runBlocking(Dispatchers.IO) {
            val dm = device.getDisplayManager()
            if (dm.isDotShareDisplay(owned.id) && dm.getDisplayInfo(owned.id).uniqueId == owned.uniqueId)
                dm.release(owned.id)
        }
        true
    }.getOrDefault(false)

    fun close() {
        ended = true
        cleanup.launch {
            val owned = synchronized(this@DotShareSession) {
                mutableTarget.value = null
                remoteFrame = null
                created.also { created = null }
            }
            if (owned != null) releaseIfOwned(owned)
        }
    }
}
