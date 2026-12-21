package com.rosan.ruto.ui.activity

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.rosan.ruto.R
import com.rosan.ruto.dot.DotPreviewNotice
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.ui.compose.MultiTaskPreviewScreen
import com.rosan.ruto.ui.compose.theme.RutoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** System UI can embed the same owner-controlled preview without embedding the launcher. */
class DotPreviewBubbleActivity : ComponentActivity() {
    companion object {
        private const val SHOW_BUBBLE = "com.rosan.ruto.dotbridge.SHOW_BUBBLE"
        private const val VIEW_DISPLAY = "com.rosan.ruto.dotbridge.VIEW_DISPLAY"
        private const val PREVIEW = "preview"

        @RequiresApi(30)
        fun intent(context: Context, id: String) = Intent(context, DotPreviewBubbleActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setIdentifier(id).putExtra(PREVIEW, id)

        @RequiresApi(30)
        fun viewIntent(context: Context, id: String) = intent(context, id).setAction(VIEW_DISPLAY)

        fun takeIntent(context: Context, id: String, action: String) =
            Intent(context, DotPreviewBubbleActivity::class.java)
                .setAction("$action.$id").putExtra(PREVIEW, id)
    }

    private val windowToken = Any()
    private var embedded: DotShareController.Preview? = null
    private var onForeground: (suspend () -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val current = DotShareController.preview.value
        if (intent.action == SHOW_BUBBLE) {
            if (savedInstanceState != null || Build.VERSION.SDK_INT < 30) return finish()
            onForeground = {
                DotPreviewNotice.requestBubble(this@DotPreviewBubbleActivity, current)
                finish()
            }
            return
        }
        val id = intent.getStringExtra(PREVIEW) ?: return finish()
        val link = current?.takeIf { it.id == id && it.current() } ?: return finish()
        when (intent.action) {
            Intent.ACTION_VIEW, VIEW_DISPLAY -> {
                if (Build.VERSION.SDK_INT < 30 || intent.identifier != id) return finish()
                if (intent.action == VIEW_DISPLAY) {
                    val turn = link.session.control.value
                    if (!link.announced || turn.main != null) return finish()
                    // Render the protected preview now, even if SystemUI accepts the
                    // conversation but never expands it. Rotation must not repost it.
                    onForeground = view@{
                        if (link.session.control.value !== turn || !link.current()) return@view
                        if (savedInstanceState == null && !DotPreviewNotice.show(applicationContext, link))
                            return@view
                        if (link.bubbles.canDismissFallback(turn, link.session.control) &&
                            link.current() && DotShareController.preview.value === link) finish()
                    }
                } else if (isLaunchedFromBubble) {
                    embedded = link
                }
            }
            else -> if (savedInstanceState == null) {
                val ticket = DotShareController.active.value?.noticeTurn ?: return finish()
                if (!ticket.matches(intent.action, link.session.control.value, id)) return finish()
                // Notification takeover can only pause remote access. Returning it always
                // needs a separate, explicit tap in the unlocked preview.
                onForeground = {
                    try {
                        link.session.transfer(link.target, ticket.control) {
                            link.current() && !isFinishing && lifecycle.currentState == Lifecycle.State.RESUMED &&
                                window.decorView.display?.displayId == Display.DEFAULT_DISPLAY
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        Toast.makeText(applicationContext, R.string.dot_action_rejected, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        preview(id)
    }

    private fun preview(id: String) {
        setContent {
            RutoTheme {
                MultiTaskPreviewScreen(emptyList(), previewId = id, onExit = ::finish)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val link = embedded ?: return
        if (hasFocus && lifecycle.currentState == Lifecycle.State.RESUMED && !isFinishing && link.current())
            link.bubbles.focused(windowToken)
        else link.bubbles.hidden(windowToken)
    }

    override fun onPause() {
        embedded?.bubbles?.hidden(windowToken)
        super.onPause()
    }

    override fun onPostResume() {
        super.onPostResume()
        if (hasWindowFocus() && !isFinishing) embedded?.bubbles?.focused(windowToken)
        val action = onForeground ?: return
        onForeground = null
        if (!isFinishing) lifecycleScope.launch { action() }
    }
}
