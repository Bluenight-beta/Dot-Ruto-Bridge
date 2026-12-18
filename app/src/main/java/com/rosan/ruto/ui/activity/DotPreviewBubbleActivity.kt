package com.rosan.ruto.ui.activity

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.rosan.ruto.ui.compose.MultiTaskPreviewScreen
import com.rosan.ruto.ui.compose.theme.RutoTheme

/** System UI can embed the same read-only preview without embedding the launcher. */
class DotPreviewBubbleActivity : ComponentActivity() {
    companion object {
        private const val PREVIEW = "preview"
        fun intent(context: Context, id: String) = Intent(context, DotPreviewBubbleActivity::class.java)
            .setAction(Intent.ACTION_VIEW).putExtra(PREVIEW, id)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val id = intent.getStringExtra(PREVIEW) ?: return finish()
        setContent {
            RutoTheme {
                MultiTaskPreviewScreen(emptyList(), previewId = id, onExit = ::finish)
            }
        }
    }
}
