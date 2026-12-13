package com.rosan.ruto.ui.activity

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.rosan.ruto.service.KeepAliveService
import com.rosan.ruto.ui.NavGraph
import com.rosan.ruto.ui.compose.theme.RutoTheme

class MainActivity : ComponentActivity() {
    private val openDot = mutableStateOf(false)

    companion object {
        private const val OPEN_DOT = "com.rosan.ruto.dotbridge.OPEN_DOT"
        fun dotIntent(context: Context) = Intent(context, MainActivity::class.java)
            .setAction(OPEN_DOT)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == OPEN_DOT) openDot.value = true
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
        if (savedInstanceState == null && intent.action == OPEN_DOT) openDot.value = true
        setContent {
            RutoTheme {
                NavGraph(openDot.value) { openDot.value = false }
            }
        }
    }
}