package com.rosan.ruto.ui.compose

import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rosan.ruto.R
import com.rosan.ruto.dot.DotShareController

/** Exports the local debugging endpoint and help text, never the Token or MCP key. */
@Composable
internal fun DotShareDebugButton(link: DotShareController.Active?, phase: String) {
    val context = LocalContext.current
    TextButton(enabled = link != null, onClick = {
        val online = link ?: return@TextButton
        if (DotShareController.active.value !== online || !online.server.isActive) return@TextButton
        fun line(id: Int) = context.getString(id)
        val text = buildString {
            appendLine(line(R.string.app_name))
            appendLine(context.getString(R.string.dot_bridge_011, phase))
            appendLine(context.getString(R.string.dot_bridge_012, online.server.port()))
            appendLine(line(R.string.dot_bridge_013))
            appendLine(line(R.string.dot_bridge_014))
            appendLine(line(R.string.dot_bridge_015))
            appendLine(line(R.string.dot_bridge_016))
            if (online.canInteract) {
                appendLine(line(R.string.dot_bridge_017))
                appendLine(line(R.string.dot_bridge_018))
                appendLine(line(R.string.dot_bridge_019))
            }
            appendLine(line(R.string.dot_bridge_020))
            if (online.canCreate) {
                appendLine(line(R.string.dot_bridge_021))
                appendLine(line(R.string.dot_bridge_022))
            }
            append(line(R.string.dot_bridge_023))
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TITLE, line(R.string.dot_bridge_024))
            .putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, line(R.string.dot_bridge_025)))
    }) {
        Text(stringResource(R.string.dot_bridge_116))
    }
}
