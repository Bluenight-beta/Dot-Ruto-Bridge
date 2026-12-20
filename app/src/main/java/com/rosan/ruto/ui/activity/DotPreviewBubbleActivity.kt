package com.rosan.ruto.ui.activity

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.rosan.ruto.dot.DotConnectNotice
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.ui.compose.MultiTaskPreviewScreen
import com.rosan.ruto.ui.compose.theme.RutoTheme
import kotlinx.coroutines.launch

/** System UI can embed the same owner-controlled preview without embedding the launcher. */
class DotPreviewBubbleActivity : ComponentActivity() {
    companion object {
        private const val SHOW_BUBBLE = "com.rosan.ruto.dotbridge.SHOW_BUBBLE"
        private const val PREVIEW = "preview"
        @androidx.annotation.RequiresApi(30)
        fun intent(context: Context, id: String) = Intent(context, DotPreviewBubbleActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setIdentifier(id).putExtra(PREVIEW, id)
    }

    private var pendingRequest: DotShareController.Preview? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (intent.action == SHOW_BUBBLE) {
            if (savedInstanceState != null || Build.VERSION.SDK_INT < 30) return finish()
            pendingRequest = DotShareController.preview.value
            return
        }
        val id = intent.getStringExtra(PREVIEW) ?: return finish()
        if (Build.VERSION.SDK_INT < 30 || intent.identifier != id) return finish()
        setContent {
            RutoTheme {
                MultiTaskPreviewScreen(emptyList(), previewId = id, onExit = ::finish)
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (intent.action != SHOW_BUBBLE || isFinishing || Build.VERSION.SDK_INT < 30) return
        // Android only honors an expansion request from a foreground app. Consume it once.
        intent.action = null
        lifecycleScope.launch {
            DotConnectNotice.requestBubble(this@DotPreviewBubbleActivity, pendingRequest)
            finish()
        }
    }
}
