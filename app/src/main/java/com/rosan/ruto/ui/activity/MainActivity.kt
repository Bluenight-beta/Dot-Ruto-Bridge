package com.rosan.ruto.ui.activity

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.service.KeepAliveService
import com.rosan.ruto.ui.NavGraph
import com.rosan.ruto.ui.compose.theme.RutoTheme

class MainActivity : ComponentActivity() {
    private val openDot = mutableStateOf(false)
    private val preview = mutableStateOf<String?>(null)

    companion object {
        // Do not send the sharing UI, credentials or its approval buttons over MCP.
        @Volatile private var started = 0
        internal val visible get() = started > 0
        private const val OPEN_DOT = "com.rosan.ruto.dotbridge.OPEN_DOT"
        private const val PREVIEW = "com.rosan.ruto.dotbridge.PREVIEW."
        fun previewIntent(context: Context, id: String) = dotIntent(context).setAction(PREVIEW + id)
        fun dotIntent(context: Context) = Intent(context, MainActivity::class.java)
            .setAction(OPEN_DOT)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcut(intent)
    }

    private fun handleShortcut(intent: Intent) {
        openDot.value = intent.action == OPEN_DOT
        preview.value = DotShareController.preview.value?.takeIf {
            intent.action == PREVIEW + it.id && it.current()
        }?.id
    }

    override fun onStart() {
        super.onStart()
        started++
        DotShareController.active.value?.session?.main?.onSharingUiOpened()
    }

    override fun onStop() {
        started--
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // A status broadcast can cold-start the process in the background; never start
        // Ruto's foreground service from that entry point.
        if (!KeepAliveService.isRunning()) {
            try { KeepAliveService.start(this) } catch (_: IllegalStateException) { }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleShortcut(intent)
        setContent {
            RutoTheme {
                NavGraph(openDot.value, preview.value) {
                    openDot.value = false
                    preview.value = null
                }
            }
        }
    }
}