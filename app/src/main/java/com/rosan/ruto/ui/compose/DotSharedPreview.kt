package com.rosan.ruto.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rosan.ruto.R
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.dot.messageRes
import com.rosan.ruto.dot.titleRes
import com.rosan.ruto.ui.activity.MainActivity
import com.rosan.ruto.dot.DotShareSession.PreviewFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

/** One view for the notification, bubble and in-app entry. Closing never returns control. */
@Composable
internal fun DotSharedPreview(link: DotShareController.Preview, onExit: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val turn = link.session.control.collectAsState().value
    turn.main?.let { main ->
        // A bubble can be embedded on another display. Approval is exclusive to the phone.
        val context = androidx.compose.ui.platform.LocalContext.current
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
            Text(stringResource(main.titleRes), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.dot_main_paused))
            if (main.pending) Button(onClick = {
                context.startActivity(MainActivity.dotIntent(context))
            }) { Text(stringResource(R.string.dot_main_review)) }
            OutlinedButton(onClick = { link.session.main.revoke(main) }) {
                Text(stringResource(if (main.pending) R.string.dot_main_deny else R.string.dot_main_end))
            }
            TextButton(onClick = onExit) { Text(stringResource(R.string.ruto_close)) }
        }
        return
    }
    var frame by remember(link, turn) { mutableStateOf<PreviewFrame?>(null) }
    var unavailable by remember(link, turn) { mutableStateOf(false) }
    var move by remember(link, turn) { mutableStateOf(!turn.owner) }
    var touching by remember(link, turn) { mutableStateOf(false) }
    var busy by remember(link) { mutableStateOf(false) }
    var rejected by remember(link, turn) { mutableStateOf(false) }
    fun visible() = link.current() && lifecycle.currentState == Lifecycle.State.RESUMED

    fun perform(action: suspend () -> Unit) {
        if (busy || !visible()) return
        busy = true
        rejected = false
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                rejected = true
            } finally {
                frame = null
                busy = false
            }
        }
    }

    LaunchedEffect(link, turn, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (link.current()) {
                    snapshotFlow { !busy && !touching }.first { it }
                    val next = link.session.preview(link.target, turn)
                    if (!visible()) break
                    if (!busy) {
                        unavailable = next == null || (turn.owner && !next.usable)
                        frame = next
                    }
                    // The same foreground-only cadence, with an immediate refresh after input.
                    kotlinx.coroutines.withTimeoutOrNull(650) { snapshotFlow { busy }.first { it } }
                }
            } finally {
                frame = null
                unavailable = false
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF1A1C1E)).safeDrawingPadding()) {
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(when {
                    turn.request != null -> R.string.dot_help_title
                    turn.owner -> R.string.dot_owner_active
                    else -> R.string.dot_view_only
                }),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (turn.owner) IconButton(onClick = { move = !move }, enabled = !busy) {
                    Icon(if (move) Icons.Default.TouchApp else Icons.Default.PanTool,
                        stringResource(if (move) R.string.dot_touch else R.string.dot_move))
                }
                FilledTonalButton(onClick = {
                    perform { link.session.transfer(link.target, turn, ::visible) }
                }, enabled = !busy) {
                    Text(stringResource(if (turn.owner) R.string.dot_hand_back else R.string.dot_take_over))
                }
                IconButton(onClick = onExit) { Icon(Icons.Default.Close, stringResource(R.string.ruto_close)) }
            }
        }
        turn.request?.let {
            Text(stringResource(it.reason.messageRes), Modifier.padding(8.dp), color = Color.White,
                style = MaterialTheme.typography.bodySmall)
        }
        if (rejected) Text(stringResource(R.string.dot_action_rejected),
            Modifier.padding(8.dp), color = Color.White, style = MaterialTheme.typography.bodySmall)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
            val shown = frame
            if (shown == null || unavailable) {
                val label = if (unavailable) R.string.dot_preview_not_available else R.string.ruto_dot_wait_frame
                Text(stringResource(label), Modifier.align(Alignment.Center), color = Color.White)
                return@BoxWithConstraints
            }
            val image = shown.bitmap.asImageBitmap()
            val ratio = image.width.toFloat() / image.height
            val width = minOf(maxWidth, maxHeight * ratio)
            val height = width / ratio
            val offset = with(LocalDensity.current) {
                Offset((maxWidth - width).toPx() / 2, (maxHeight - height).toPx() / 2)
            }
            val touch = if (!turn.owner || move || busy) Modifier else
                Modifier.pointerInput(link, turn, image.width, image.height) {
                    // Compose already maps the transformed TaskWindow into image-local coordinates.
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (down.position.x < 0 || down.position.y < 0 ||
                            down.position.x >= size.width || down.position.y >= size.height) return@awaitEachGesture
                        val source = frame ?: return@awaitEachGesture
                        down.consume()
                        touching = true
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                                if (change.id != down.id || change.isConsumed) break
                                val end = change.position
                                if (end.x < 0 || end.y < 0 || end.x >= size.width || end.y >= size.height) break
                                change.consume()
                                if (change.pressed) continue
                                if (frame !== source) break
                                val kind = when {
                                    (end - down.position).getDistance() > viewConfiguration.touchSlop -> "swipe"
                                    change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis -> "long_press"
                                    else -> "tap"
                                }
                                fun x(p: Offset) = (p.x * image.width / size.width).toInt()
                                fun y(p: Offset) = (p.y * image.height / size.height).toInt()
                                perform {
                                    link.session.ownerGesture(source, kind, x(down.position), y(down.position),
                                        x(end), y(end), ::visible)
                                }
                                break
                            }
                        } finally {
                            touching = false
                        }
                    }
                }
            TaskWindow(link.target.id, 0f, true, move, offset, width, height,
                Size(image.width.toFloat(), image.height.toFloat()), viewModel = null,
                preview = image, previewModifier = touch, onInteract = {})
        }
    }
}
