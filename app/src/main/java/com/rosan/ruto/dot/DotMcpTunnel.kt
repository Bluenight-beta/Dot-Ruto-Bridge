package com.rosan.ruto.dot

import android.os.SystemClock
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.OffsetDateTime
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Experimental, one-share transport. No inbound port, persistent key, or generic command tool.
 *
 * Wire reference: zephyr7030/DroidBridge 0.5.9 (e070a70), runtime/src/tunnel.rs.
 * This Kotlin client intentionally implements only the stateless, scoped secondary-display subset.
 * It is not the official OpenAI client; platform interoperability must be tested.
 */
internal class DotMcpTunnel(
    private val connect: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
) {
    enum class Status(val running: Boolean) {
        OFF(false), CONNECTING(true), READY(true), RECONNECTING(true), TIMED_OUT(true),
        ACCESS_DENIED(false), ERROR(false)
    }
    private class TunnelAccessDenied : Exception()
    val status = MutableStateFlow(Status.OFF)
    @Volatile private var active: Worker? = null

    companion object {
        fun validCredentials(id: String, secret: String) =
            id.matches(Regex("tunnel_[a-z0-9]{32}")) &&
                secret.matches(Regex("[A-Za-z0-9_-]{16,512}"))
    }

    @Synchronized fun start(
        id: String, secret: String, shareActive: () -> Boolean, captureSecondary: (Boolean, DotImageQuery?, () -> Boolean) -> DotPacket,
        observeSecondary: (Boolean, () -> Boolean) -> DotPacket, invalidate: () -> Unit,
        readNodes: (() -> Boolean) -> DotNodes,
        selectPreset: ((String, DotDisplayPreset, () -> Boolean) -> Boolean)?,
        createDisplay: ((() -> Boolean) -> Boolean)?, releaseDisplay: ((() -> Boolean) -> Boolean)?,
        launchApp: ((String, () -> Boolean) -> Boolean)?, prepareApp: ((String, () -> Boolean) -> Boolean)?, sendGesture: ((String, String, Int, Int, Int, Int, () -> Boolean) -> Boolean)?,
        sendText: ((String, String, String, () -> Boolean) -> Boolean)?,
        navigate: ((String, String, () -> Boolean) -> Boolean)?,
        requestHelp: ((DotHelpReason, () -> Boolean) -> DotHelpRequest)? = null,
        main: DotMainBridge? = null,
    ): Boolean {
        if (active != null || !shareActive() || !validCredentials(id, secret)) return false
        val worker = Worker(id, secret, shareActive, captureSecondary, observeSecondary, invalidate, readNodes,
            selectPreset, createDisplay, releaseDisplay, launchApp, prepareApp, sendGesture, sendText, navigate, requestHelp, main)
        active = worker
        status.value = Status.CONNECTING
        Thread({ worker.run() }, "DotMcpTunnel").apply { isDaemon = true; start() }
        return true
    }

    @Synchronized fun stop() {
        val old = active
        active = null  // Invalidate first; an in-flight capture cannot submit after this.
        status.value = Status.OFF
        if (old != null) {
            old.invalidate()
            CoroutineScope(Dispatchers.IO).launch { old.disconnect() }
        }
    }

    @Synchronized private fun update(worker: Worker, state: Status, finished: Boolean = false) {
        if (active !== worker) return
        if (state != Status.READY) worker.invalidate()
        status.value = state
        if (finished) active = null
    }

    private inner class Worker(
        private val id: String, private val secret: String, private val shareActive: () -> Boolean,
        private val capture: (Boolean, DotImageQuery?, () -> Boolean) -> DotPacket, private val observe: (Boolean, () -> Boolean) -> DotPacket,
        val invalidate: () -> Unit,
        private val readNodes: (() -> Boolean) -> DotNodes,
        private val selectPreset: ((String, DotDisplayPreset, () -> Boolean) -> Boolean)?,
        private val createDisplay: ((() -> Boolean) -> Boolean)?, private val releaseDisplay: ((() -> Boolean) -> Boolean)?,
        private val launchApp: ((String, () -> Boolean) -> Boolean)?,
        private val prepareApp: ((String, () -> Boolean) -> Boolean)?,
        private val sendGesture: ((String, String, Int, Int, Int, Int, () -> Boolean) -> Boolean)?,
        private val sendText: ((String, String, String, () -> Boolean) -> Boolean)?,
        private val navigate: ((String, String, () -> Boolean) -> Boolean)?,
        private val requestHelp: ((DotHelpReason, () -> Boolean) -> DotHelpRequest)?,
        private val main: DotMainBridge?,
    ) {
        private val instance = UUID.randomUUID().toString()
        private val attemptedActions = linkedMapOf<String, Long>()
        private fun acceptAction(id: String): Boolean {
            val now = SystemClock.elapsedRealtime()
            attemptedActions.entries.removeAll { now - it.value > 90_000L }
            if (id in attemptedActions || attemptedActions.size >= 512) return false
            attemptedActions[id] = now
            return true
        }
        @Volatile private var connection: HttpsURLConnection? = null
        fun disconnect() { connection?.disconnect() }
        // The owner's share is the only timer. A late start or reconnect gets the remaining time.
        private fun allowed() = active === this && shareActive()

        fun run() {
            var terminal = Status.OFF
            var retryMs = 1_000L
            try {
                while (allowed()) {
                    try {
                        val (code, body) = request("/poll?limit=1&timeout_ms=12000")
                        if (!allowed()) break
                        if (code !in listOf(200, 204)) {
                            if (code != 429 && code !in 500..599) { terminal = Status.ERROR; break }
                            throw IOException("Tunnel temporarily unavailable")
                        }
                        update(this, Status.READY)
                        retryMs = 1_000L
                        if (code == 200) {
                            val commands = JSONObject(body).optJSONArray("commands") ?: continue
                            for (i in 0 until commands.length().coerceAtMost(1)) {
                                if (allowed()) commands.optJSONObject(i)?.let(::handle)
                            }
                        }
                    } catch (e: IOException) {
                        if (!allowed()) break
                        update(this, if (e is SocketTimeoutException) Status.TIMED_OUT else Status.RECONNECTING)
                        Thread.sleep(retryMs)
                        retryMs = (retryMs * 2).coerceAtMost(15_000L)
                    }
                }
            } catch (_: TunnelAccessDenied) {
                terminal = Status.ACCESS_DENIED
            } catch (_: Exception) {
                terminal = Status.ERROR
            } finally {
                disconnect()
                update(this, if (allowed()) terminal else Status.OFF, finished = true)
            }
        }

        private fun handle(command: JSONObject) {
            val requestId = command.optString("request_id")
            val shard = command.optString("shard_token")
            if (requestId.isEmpty() || requestId.length > 512 ||
                !shard.matches(Regex("[!-~]{1,4096}")) ||
                command.optString("channel", "main") != "main"
            ) return
            // Fail closed on malformed or stale work and never replay a tool call.
            val created = runCatching { OffsetDateTime.parse(command.optString("created_at")).toInstant().toEpochMilli() }
                .getOrNull() ?: return
            if (System.currentTimeMillis() - created !in -30_000L..45_000L) return
            val envelope = JSONObject().put("request_id", requestId).put("channel", "main")
            if (command.optString("command_type") == "session_termination") {
                if (allowed()) invalidate()
                request("/response", envelope.put("resp_code", 405)
                    .put("resp_type", "session_termination_response"), shard)
                return
            }
            if (command.optString("command_type") != "jsonrpc") return
            val rpc = command.optJSONObject("jsonrpc") ?: return
            if (rpc.optString("jsonrpc") != "2.0") return
            val method = rpc.optString("method")
            if (!rpc.has("id")) {
                request("/response", envelope.put("resp_code", 202).put("resp_type", "notify_ack"), shard)
                return
            }
            val rpcId = rpc.opt("id") ?: return
            if (rpcId !is String && rpcId !is Int && rpcId !is Long) return
            val result = JSONObject().put("jsonrpc", "2.0").put("id", rpcId)
            val args = rpc.optJSONObject("params")
            var frameCurrent: (() -> Boolean)? = null
            var refreshHint: (() -> Unit)? = null
            val payload = respondSafely { when (method) {
                "initialize" -> JSONObject()
                    .put("protocolVersion", args?.optString("protocolVersion")?.takeIf {
                        it in setOf("2026-07-28", "2025-11-25", "2025-06-18", "2025-03-26")
                    } ?: "2025-11-25")
                    .put("capabilities", JSONObject().put("tools", JSONObject()))
                    .put("serverInfo", JSONObject().put("name", "ruto-dot-secondary").put("version", "0.1.0"))
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", JSONArray()
                    .put(tool("read_secondary_screen",
                        "Read the shared secondary display. Use preview for a quick look, standard for text. " +
                            "With size or if_image_id, returns image_id. Supply the last image_id at the same " +
                            "size to omit identical JPEG bytes. same_jpeg cannot verify an action. No input token.",
                        properties = JSONObject()
                            .put("size", JSONObject().put("type", "string")
                                .put("enum", JSONArray(listOf("standard", "preview"))))
                            .put("if_image_id", JSONObject().put("type", "string")
                                .put("description", "Optional image_id from the last read or observation, never frame_id."))))
                    .put(tool("observe_secondary_screen",
                        "Read a fresh standard image and available nodes. Before an expected read-only recheck, " +
                            "opt in with allow_recheck. Only frame_retained=true on a matching standard read " +
                            "preserves the original unused frame_id under its original deadline.",
                        properties = JSONObject().put("allow_recheck", JSONObject().put("type", "boolean"))))
                    .put(tool("read_secondary_nodes", "Read only the shared secondary display's accessible nodes in source pixels, without an image or input token."))
                    .put(tool("read_secondary_detail", "Read one full-size JPEG from the shared secondary display for fine detail. Does not issue an input token."))
                    .put(tool("set_secondary_display_preset", "Change only this share's existing temporary display to a supported preset. Requires management, control and a fresh single-use frame_id. Observe again after resizing.",
                        readOnly = false, properties = JSONObject()
                            .put("frame_id", JSONObject().put("type", "string"))
                            .put("preset", JSONObject().put("type", "string").put("enum", JSONArray(DotDisplayPreset.entries.map { it.key }))),
                        required = listOf("frame_id", "preset")))
                    .put(tool("create_secondary_screen", "Create the single temporary secondary display for this share, only if the phone owner allowed it. Does not launch apps.", false))
                    .put(tool("release_secondary_screen", "Close only the temporary secondary display created for this share, only if the phone owner allowed it.", false, true))
                    .put(tool("launch_secondary_app", "Launch an installed app by exact Android package name on the shared secondary display when control is allowed. Read the screen to verify.", readOnly = false, idempotent = false,
                        properties = JSONObject().put("package_name", JSONObject().put("type", "string")), required = listOf("package_name")))
                    .put(tool("prepare_secondary_app", "Create or reuse this share’s temporary secondary display, then open one installed app specified by its exact Android package name. No tapping, additional apps, or other display.", readOnly = false, idempotent = false,
                        properties = JSONObject().put("package_name", JSONObject().put("type", "string")), required = listOf("package_name")))
                    .put(tool("gesture_secondary_screen", "Tap, double-tap, long-press or swipe on the shared secondary display using a single-use frame_id and pixel coordinates from observe_secondary_screen. Read again to verify.", readOnly = false, idempotent = false,
                        properties = JSONObject().put("frame_id", JSONObject().put("type", "string"))
                            .put("kind", JSONObject().put("type", "string").put("enum", JSONArray(listOf("tap", "double_tap", "long_press", "swipe"))))
                            .also { fields -> listOf("x", "y", "end_x", "end_y").forEach { fields.put(it, JSONObject().put("type", "integer").put("minimum", 0)) } },
                        required = listOf("frame_id", "kind", "x", "y")))
                    .put(tool("navigate_secondary_screen", "Go back or return to Home on the shared secondary display. Requires a fresh frame_id.", readOnly = false, idempotent = false,
                        properties = JSONObject().put("frame_id", JSONObject().put("type", "string"))
                            .put("kind", JSONObject().put("type", "string").put("enum", JSONArray(listOf("back", "home")))),
                        required = listOf("frame_id", "kind")))
                    .put(tool("type_secondary_text", "Insert, type character by character, or clear text in the focused field of the shared secondary display. Supports Unicode. Requires a fresh frame_id. Does not press Enter or tap Send.", readOnly = false, idempotent = false,
                        properties = JSONObject().put("frame_id", JSONObject().put("type", "string"))
                            .put("kind", JSONObject().put("type", "string").put("enum", JSONArray(listOf("insert", "type", "clear"))))
                            .put("text", JSONObject().put("type", "string").put("minLength", 1).put("maxLength", 2000)),
                        required = listOf("frame_id", "kind")))
                    .put(tool("request_secondary_handoff", "Pause remote access and ask the phone owner to take over the current shared secondary display. Use once when blocked or personal review is needed. Requires control permission. Stop and wait for explicit handback. Never poll or retry.",
                        readOnly = false, idempotent = false, properties = JSONObject().put("reason",
                            JSONObject().put("type", "string").put("enum", JSONArray(DotHelpReason.entries.map { it.key }))),
                        required = listOf("reason")))
                    .put(tool("wait_secondary_screen", "Wait briefly for the shared screen to settle without sending input. Accepts 1 to 5 seconds.",
                        properties = JSONObject().put("seconds", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 5)),
                        required = listOf("seconds")))
                    .also { if (main != null) addMainTools(it) })

                "tools/call" -> {
                    val inputs = args?.opt("arguments")
                    val name = args?.optString("name")
                    val options = (inputs as? JSONObject)?.takeIf { it.length() > 0 }
                    val mainRead = name == "read_main_screen" || name == "observe_main_screen"
                    val screenRead = mainRead || name == "read_secondary_screen" || name == "observe_secondary_screen"
                    val primary = name == "navigate_main_screen" || name == "type_main_text" || name == "gesture_main_screen"
                    if (name == "main_screen_status") {
                        if (inputs != null && (inputs !is JSONObject || inputs.length() != 0)) toolError("No parameters accepted.")
                        else if (main == null) shareDenied("Main access is unavailable.")
                        else toolText(main.status().toString())
                    } else if (name == "request_main_screen_access" || name == "end_main_screen_access") {
                        val request = name == "request_main_screen_access"
                        val value = options?.opt(if (request) "mode" else "access_id") as? String
                        if (main == null) shareDenied("Main access is unavailable.")
                        else if (options?.length() != 1 || value == null ||
                            (if (request) value !in setOf("view", "control") else value.length != 36))
                            toolError("Provide exactly the requested mode or access_id.")
                        else if (request && value == "control" && sendGesture == null) shareDenied("This share is view only.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("Duplicate or rate-limited request. Do not retry.")
                        else if (request) {
                            val access = main.request(value == "control", ::allowed)
                            toolText(JSONObject().put("mode", "pending").put("access_id", access)
                                .put("instruction", "Ask the owner to choose in the phone sharing page. Stop and wait. Do not poll.").toString())
                        } else {
                            main.end(value)
                            toolText("Main access ended. Observe the secondary display again before using it.")
                        }
                    } else if (name == "launch_main_app") {
                        val pkg = options?.opt("package_name") as? String
                        val frame = options?.opt("frame_id") as? String
                        if (main == null || launchApp == null) shareDenied("Main control unavailable.")
                        else if (options?.length() != 2 || frame?.length != 36 || pkg == null || pkg.length > 200 ||
                            !pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*([.][A-Za-z][A-Za-z0-9_]*)+")))
                            toolError("Provide a main frame ID and an exact Android package name.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("Duplicate or rate-limited launch. Do not retry.")
                        else if (!main.launch(frame, pkg, ::allowed)) toolError(DotReason.ANDROID_REJECTED.message)
                        else toolText("Main launch submitted. Observe the main screen to verify.")
                    } else if (name == "launch_secondary_app" || name == "prepare_secondary_app") {
                        val prepare = name == "prepare_secondary_app"
                        val pkg = (inputs as? JSONObject)?.takeIf { it.length() == 1 }?.opt("package_name") as? String
                        val available = if (prepare) prepareApp != null else launchApp != null
                        if (!available) shareDenied(if (prepare)
                            "This share does not allow both temporary-display management and app control. No display was changed."
                            else "Secondary-display control is not allowed for this share.")
                        else if (pkg == null || pkg.length > 200 || !pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")))
                            toolError("Provide one exact installed Android package name.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("This launch was already handled or rate-limited; read the screen before retrying.")
                        else if ((if (prepare) prepareApp else launchApp)?.invoke(pkg, ::allowed) != true)
                            toolError("Android did not accept preparation or launch on the shared secondary display. No other display was requested.")
                        else toolText("Launch requested on the shared secondary display. Read it to verify.")
                    } else if (name == "request_secondary_handoff") {
                        val box = inputs as? JSONObject
                        val reason = DotHelpReason.entries.firstOrNull { it.key == box?.opt("reason") }
                        if (requestHelp == null) shareDenied("This share does not allow handoff requests.")
                        else if (box?.length() != 1 || reason == null) toolError("Specify exactly one supported handoff reason.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("Duplicate or rate-limited handoff. Do not retry.")
                        else {
                            val pending = requestHelp.invoke(reason, ::allowed)
                            // Wait only on the tunnel worker, outside the session queue and the UI.
                            val submitted = runBlocking { withTimeoutOrNull(3_000) { pending.submitted.await() } }
                            val detail = when (submitted) {
                                true -> "Notification submitted to Android. Display and acceptance are unconfirmed."
                                false -> "Notification unavailable. Direct the owner to the sharing page."
                                null -> "Notification status unknown. Direct the owner to the sharing page."
                            }
                            toolText("HANDOFF_REQUESTED: Remote access paused. $detail Stop and wait for explicit handback. Do not poll or retry.")
                        }
                    } else if (name == "wait_secondary_screen") {
                        val box = inputs as? JSONObject
                        val seconds = box?.opt("seconds") as? Int
                        if (box?.length() != 1 || seconds == null || seconds !in 1..5) toolError("Specify 1 to 5 seconds.")
                        else {
                            repeat(seconds * 10) {
                                if (!allowed()) return
                                Thread.sleep(100)
                            }
                            toolText("Wait completed. No input sent.")
                        }
                    } else if (name == "navigate_secondary_screen" || name == "type_secondary_text" ||
                        name == "navigate_main_screen" || name == "type_main_text") {
                        val navigation = name == "navigate_secondary_screen" || name == "navigate_main_screen"
                        val box = inputs as? JSONObject
                        val frame = box?.opt("frame_id") as? String
                        val kind = box?.opt("kind") as? String
                        val text = box?.opt("text") as? String
                        val valid = when {
                            navigation -> box?.length() == 2 && kind in setOf("back", "home")
                            kind == "clear" -> box.length() == 2
                            kind == "insert" || kind == "type" -> box.length() == 3 && !text.isNullOrEmpty() &&
                                text.length <= (if (kind == "type") 120 else 2000) && text.none { it.isISOControl() && it != '\n' }
                            else -> false
                        }
                        if ((primary && main == null) || (if (navigation) navigate == null else sendText == null))
                            shareDenied("Control is not allowed for this share.")
                        else if (frame?.length != 36 || kind == null || !valid)
                            toolError("Provide a fresh frame ID and a valid action. Paced typing supports up to 120 characters; insert supports up to 2000.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("This input was already handled or rate-limited; read the screen again.")
                        else if (when {
                                primary && navigation -> main?.navigate(frame, kind, ::allowed)
                                primary -> main?.text(frame, kind, text.orEmpty(), ::allowed)
                                navigation -> navigate?.invoke(frame, kind, ::allowed)
                                else -> sendText?.invoke(frame, kind, text.orEmpty(), ::allowed)
                            } != true)
                            toolError("The action did not complete on the shared display. Read it again before retrying.")
                        else toolText("Action submitted to the shared display. Read it again to verify.")
                    } else if (name == "gesture_secondary_screen" || name == "gesture_main_screen") {
                        val box = inputs as? JSONObject
                        val kind = box?.opt("kind") as? String
                        val frame = box?.opt("frame_id") as? String
                        val x = box?.opt("x") as? Int
                        val y = box?.opt("y") as? Int
                        val ex = if (kind != "swipe") x else box.opt("end_x") as? Int
                        val ey = if (kind != "swipe") y else box.opt("end_y") as? Int
                        val action = if (primary && sendGesture != null) main?.let { it::gesture } else sendGesture
                        if (action == null) shareDenied("Control is not allowed for this share.")
                        else if (box == null || frame == null || frame.length != 36 || x == null || y == null ||
                            ex == null || ey == null || (kind == null || kind !in setOf("tap", "double_tap", "long_press", "swipe")) ||
                            box.length() != (if (kind == "swipe") 6 else 4))
                            toolError("Provide a fresh frame ID, gesture kind and integer pixel coordinates.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("This gesture was already handled or rate-limited; read the screen again.")
                        else if (!action(frame, kind, x, y, ex, ey, ::allowed))
                            toolError("Gesture not accepted. Read a fresh frame and use its bounds.")
                        else toolText("Gesture submitted on the shared display. Read it again to verify.")
                    } else if (name == "set_secondary_display_preset") {
                        val box = inputs as? JSONObject
                        val token = box?.opt("frame_id") as? String
                        val preset = DotDisplayPreset.entries.firstOrNull { it.key == box?.opt("preset") }
                        if (selectPreset == null) shareDenied("This share does not allow temporary-display management and control.")
                        else if (box?.length() != 2 || token?.length != 36 || preset == null)
                            toolError("Specify one supported preset and a fresh frame ID.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("This preset request was already handled or rate-limited.")
                        else if (!selectPreset(token, preset, ::allowed)) toolError("The display preset could not be applied.")
                        else toolText("Preset applied. Observe the display again before sending input.")
                    } else if (inputs != null && (inputs !is JSONObject || (!screenRead && options != null))) {
                        toolError("This tool does not accept parameters.")
                    } else if (name == "create_secondary_screen" || name == "release_secondary_screen") {
                        val creating = name == "create_secondary_screen"
                        val action = if (creating) createDisplay else releaseDisplay
                        if (action == null) shareDenied("The phone owner did not allow management of a temporary secondary display for this share.")
                        else if (!allowed()) return
                        else if (!acceptAction(requestId)) toolError("This display request was already handled or rate-limited.")
                        else if (!action(::allowed)) toolError("The temporary secondary display could not be changed.")
                        else toolText(if (creating) "The temporary secondary display is ready." else "No temporary secondary display remains for this share.")
                    } else if (name == "read_secondary_nodes") {
                        if (!allowed()) return
                        val nodes = readNodes(::allowed)
                        frameCurrent = nodes.current
                        toolText(nodes.json)
                    } else if (!mainRead && name !in setOf("read_secondary_screen", "read_secondary_detail", "observe_secondary_screen")) {
                        toolError("Unknown secondary-display tool.")
                    } else {
                        val combined = name == "observe_secondary_screen"
                        val recheck = if (combined && options != null) {
                            if (options.length() != 1 || options.opt("allow_recheck") !is Boolean)
                                return@respondSafely toolError("Only a boolean allow_recheck is supported.")
                            options.getBoolean("allow_recheck")
                        } else false
                        val query = if (!mainRead && !combined && options != null) {
                            if (options.keys().asSequence().any { it != "size" && it != "if_image_id" })
                                return@respondSafely toolError("Unknown screen read parameter.")
                            DotImageQuery.parse(options.opt("size"), options.opt("if_image_id"))
                                ?: return@respondSafely toolError("Use standard or preview and a valid image_id.")
                        } else null
                        if (!allowed()) return
                        val packet = if (mainRead) {
                            if (main == null) return@respondSafely shareDenied("Main access unavailable.")
                            val access = options?.opt("access_id") as? String
                            val observeMain = name == "observe_main_screen"
                            val size = options?.opt("size")
                            if (access?.length != 36 || options.length() != (if (size == null) 1 else 2) ||
                                size != null && (observeMain || size !in listOf("standard", "preview")))
                                return@respondSafely toolError("Use a valid access_id. Only read_main_screen accepts a size.")
                            main.capture(access, observeMain, size == "preview", ::allowed)
                        } else if (combined) observe(recheck, ::allowed)
                            else capture(name == "read_secondary_detail", query, ::allowed)
                        val bytes = packet.jpeg
                        val metadata = if (mainRead || combined || query != null) packet.metadata.toString() else null
                        if (bytes.isEmpty() || bytes.size > 4_000_000 ||
                            (bytes.size + 2) / 3 * 4 + (metadata?.toByteArray()?.size ?: 0) > 5_500_000) {
                            invalidate()
                            toolError("The frame is empty or too large.")
                        } else {
                            if (!allowed()) return
                            frameCurrent = packet.current
                            val content = JSONArray()
                            if (!packet.sameJpeg || query?.ifImageId == null) {
                                content.put(JSONObject().put("type", "image").put("mimeType", "image/jpeg")
                                    .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
                            }
                            metadata?.let {
                                val part = JSONObject().put("type", "text").put("text", it)
                                content.put(part)
                                packet.stillRetained?.let { valid ->
                                    val fields = packet.metadata
                                    refreshHint = {
                                        if (!valid()) {
                                            fields.remove("frame_retained")
                                            part.put("text", fields.toString())
                                        }
                                    }
                                }
                            }
                            JSONObject().put("content", content)
                        }
                    }
                }
                else -> null
            } }
            if (payload == null) result.put("error", JSONObject().put("code", -32601).put("message", "Method not found"))
            else if (frameCurrent?.invoke() == false) {
                frameCurrent = null
                refreshHint = null
                result.put("result", toolError(DotReason.FRAME_INVALID.message))
            } else result.put("result", payload)
            if (!allowed()) return
            request("/response", envelope.put("resp_code", 200).put("resp_type", "jsonrpc_response")
                .put("resp_headers", JSONObject().put("Content-Type", JSONArray().put("application/json")))
                .put("resp_json", result), shard, frameCurrent, refreshHint)
        }

        private inline fun respondSafely(block: () -> JSONObject?): JSONObject? = try {
            block()
        } catch (e: DotFailure) {
            toolError(e.reason.message)
        } catch (_: SecurityException) {
            toolError(DotReason.ANDROID_REJECTED.message)
        } catch (_: Exception) {
            toolError(DotReason.UNAVAILABLE.message)
        }

        private fun addMainTools(tools: JSONArray) {
            fun textField() = JSONObject().put("type", "string")
            fun choices(vararg names: String) = textField().put("enum", JSONArray(names.toList()))
            fun access() = JSONObject().put("access_id", textField())
            fun frame() = JSONObject().put("frame_id", textField())
            tools.put(tool("main_screen_status",
                "Check once for a phone-initiated grant or after the owner responds. No image. Never poll."))
            tools.put(tool("request_main_screen_access",
                "Only on explicit user intent to use the physical screen. Ask the phone owner once. " +
                    "Prefer view. Stop and wait for phone approval. No automatic fallback from a secondary screen.",
                readOnly = false, idempotent = false, properties = JSONObject().put("mode", choices("view", "control")),
                required = listOf("mode")))
            tools.put(tool("end_main_screen_access", "Cancel this pending request or revoke the main grant. Keep MCP online.",
                readOnly = false, properties = access(), required = listOf("access_id")))
            tools.put(tool("read_main_screen", "Read one approved main-screen image without an input credential.",
                properties = access().put("size", choices("preview", "standard")), required = listOf("access_id")))
            tools.put(tool("observe_main_screen", "Observe the approved main screen. Only verified control grants yield a single-use frame_id. No nodes.",
                properties = access(), required = listOf("access_id")))
            tools.put(tool("launch_main_app", "Launch one installed package on the approved main screen. Use a fresh main frame.",
                readOnly = false, idempotent = false, properties = frame().put("package_name", textField()),
                required = listOf("frame_id", "package_name")))
            tools.put(tool("gesture_main_screen", "Use one fresh observe_main_screen frame. Coordinates are image pixels. Supply both end coordinates only for swipe.",
                readOnly = false, idempotent = false, properties = frame()
                    .put("kind", choices("tap", "double_tap", "long_press", "swipe"))
                    .also { fields -> listOf("x", "y", "end_x", "end_y").forEach {
                        fields.put(it, JSONObject().put("type", "integer").put("minimum", 0))
                    } }, required = listOf("frame_id", "kind", "x", "y")))
            tools.put(tool("navigate_main_screen", "Back or Home on the approved main screen. Use one fresh main frame.",
                readOnly = false, idempotent = false, properties = frame().put("kind", choices("back", "home")),
                required = listOf("frame_id", "kind")))
            tools.put(tool("type_main_text", "Use a fresh main frame and a focused, non-password editor. Never submit secrets.",
                readOnly = false, idempotent = false, properties = frame().put("kind", choices("insert", "type", "clear"))
                    .put("text", textField().put("minLength", 1).put("maxLength", 2000)), required = listOf("frame_id", "kind")))
        }

        private fun tool(
            name: String, description: String, readOnly: Boolean = true, destructive: Boolean = false,
            idempotent: Boolean = true, properties: JSONObject = JSONObject(), required: List<String> = emptyList()
        ) = JSONObject().put("name", name).put("description", description)
                .put("inputSchema", JSONObject().put("type", "object").put("properties", properties)
                    .put("required", JSONArray(required)).put("additionalProperties", false))
                .put("annotations", JSONObject().put("readOnlyHint", readOnly).put("destructiveHint", destructive).put("idempotentHint", idempotent))

        private fun toolText(message: String) = JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
        private fun shareDenied(detail: String) = toolError("SHARE_DENIED: $detail")
        private fun toolError(message: String) = toolText(message).put("isError", true)

        private fun request(path: String, payload: JSONObject? = null, shard: String? = null,
                            frameCurrent: (() -> Boolean)? = null, refreshHint: (() -> Unit)? = null): Pair<Int, String> {
            if (!allowed()) throw IOException("Share ended")
            // The endpoint is constant; never forward to a URL received from a tool call.
            val next = connect(URL("https://api.openai.com/v1/tunnels/$id$path"))
            connection = next
            try {
                if (!allowed()) throw IOException("Share ended")
                next.instanceFollowRedirects = false
                next.connectTimeout = 8_000
                next.readTimeout = 20_000
                next.setRequestProperty("Authorization", "Bearer $secret")
                next.setRequestProperty("Accept", "application/json")
                next.setRequestProperty("x-tunnel-client-name", "ruto-dot-android")
                next.setRequestProperty("x-tunnel-client-version", "0.1.0")
                next.setRequestProperty("x-tunnel-client-wire-protocol-version", "2026-08-25")
                next.setRequestProperty("x-tunnel-client-instance-id", instance)
                next.setRequestProperty("x-tunnel-mcp-server-info",
                    """{"version":2,"channels":[{"name":"main","stateless":true,"proc_affinity":true}]}""")
                if (payload != null) {
                    next.requestMethod = "POST"
                    next.doOutput = true
                    next.setRequestProperty("Content-Type", "application/json")
                    next.setRequestProperty("x-tunnel-shard-token", requireNotNull(shard))
                    // Only a small, text-only same_jpeg reply can lose its retention hint
                    // while opening the connection. Keep fixed-length streaming for images.
                    val bytes = if (refreshHint == null) payload.toString().toByteArray(Charsets.UTF_8) else null
                    if (bytes != null) next.setFixedLengthStreamingMode(bytes.size)
                    next.outputStream.use {
                        if (!allowed() || frameCurrent?.invoke() == false) throw IOException("Request no longer current")
                        refreshHint?.invoke()
                        it.write(bytes ?: payload.toString().toByteArray(Charsets.UTF_8))
                    }
                }
                val code = next.responseCode
                if (code == 401 || code == 403) throw TunnelAccessDenied()
                // A rejected response leaves the result uncertain. Invalidate the frame and
                // resume polling without resubmitting the command or its response.
                if (payload != null && code !in 200..299) throw IOException("Response not accepted")
                if (payload != null || code != 200) return code to ""
                val json = next.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    val sink = ByteArrayOutputStream()
                    while (allowed()) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (sink.size() + count > 128_000) throw IOException("Command too large")
                        sink.write(buffer, 0, count)
                    }
                    sink.toString("UTF-8")
                }
                return code to json
            } finally {
                next.disconnect()
                connection = null
            }
        }
    }
}
