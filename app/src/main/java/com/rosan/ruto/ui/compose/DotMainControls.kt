package com.rosan.ruto.ui.compose

import android.view.Display
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.rosan.ruto.R
import com.rosan.ruto.dot.DotMainAccess
import com.rosan.ruto.dot.DotMcpTunnel
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.dot.titleRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DotMainControls(
    entry: DotShareController.Active, main: DotMainAccess?, ready: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reviewing by remember(entry, main, ready) { mutableStateOf(false) }
    var submitting by remember(entry) { mutableStateOf(false) }
    if (main == null) {
        OutlinedButton(onClick = { reviewing = true }, enabled = ready && !submitting) {
            Text(stringResource(R.string.dot_main_share))
        }
    } else {
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.tertiaryContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(main.titleRes), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (main.pending) R.string.dot_main_review_notice else R.string.dot_main_active_notice))
                if (main.pending) Button(onClick = { reviewing = true }, enabled = ready) {
                    Text(stringResource(R.string.dot_main_review))
                }
                OutlinedButton(onClick = { entry.session.main.revoke(main) }) {
                    Text(stringResource(if (main.pending) R.string.dot_main_deny else R.string.dot_main_end))
                }
            }
        }
    }
    if (!reviewing || !ready || main?.pending == false) return
    Dialog(onDismissRequest = { reviewing = false },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        val view = LocalView.current
        DisposableEffect(view) {
            val previous = view.filterTouchesWhenObscured
            view.filterTouchesWhenObscured = true
            onDispose { view.filterTouchesWhenObscured = previous }
        }
        fun live() = DotShareController.active.value === entry && entry.server.isActive &&
            entry.mcp.status.value == DotMcpTunnel.Status.READY
        fun grant(input: Boolean) {
            if (submitting) return
            val ok = view.display?.displayId == Display.DEFAULT_DISPLAY && view.hasWindowFocus() &&
                view.isShown && live() && (!input || entry.canInteract)
            if (!ok) {
                Toast.makeText(context, R.string.dot_main_unavailable, Toast.LENGTH_LONG).show()
                return
            }
            reviewing = false
            submitting = true
            scope.launch {
                try {
                    val accepted = if (main == null) entry.session.main.startLocal(input, ::live)
                        else entry.session.main.approve(main, input)
                    if (!accepted) Toast.makeText(context, R.string.dot_main_unavailable, Toast.LENGTH_LONG).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.dot_main_unavailable, Toast.LENGTH_LONG).show()
                } finally { submitting = false }
            }
        }
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(main?.titleRes ?: R.string.dot_main_share), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.dot_main_consent))
                val control = entry.canInteract && main?.requestedControl != false
                if (control) Text(stringResource(R.string.dot_main_input_warning), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { grant(false) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.dot_main_view))
                }
                if (control) OutlinedButton(onClick = { grant(true) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.dot_main_control))
                }
                TextButton(onClick = {
                    reviewing = false
                    main?.let(entry.session.main::revoke)
                }) { Text(stringResource(R.string.dot_main_deny)) }
            }
        }
    }
}
