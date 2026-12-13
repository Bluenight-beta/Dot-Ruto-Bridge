package com.rosan.ruto.ui.activity

import com.rosan.ruto.R
import androidx.compose.ui.res.stringResource
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rosan.ruto.dot.DotShareRegistry
import com.rosan.ruto.ui.compose.theme.RutoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Notification entry point. Never rebinds the virtual display's rendering Surface. */
class DotPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val session = DotShareRegistry.active
        val target = session?.target
        if (session == null || target == null) {
            finish()
            return
        }

        setContent {
            RutoTheme {
                var image by remember(session, target) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(session, target) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        try {
                            while (DotShareRegistry.active === session && session.isCurrent(target)) {
                                // Read only: no new input frame, no main-screen fallback, no surface swap.
                                val frame = withContext(Dispatchers.IO) {
                                    session.capture(observe = false, full = false)?.let { bytes ->
                                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                                            BitmapFactory.Options().apply { inSampleSize = 2 })
                                    }?.asImageBitmap()
                                }
                                if (DotShareRegistry.active !== session || session.target != target) break
                                image = frame
                                delay(650)
                            }
                            finish()
                        } finally {
                            image = null
                        }
                    }
                }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.ruto_dot_preview), style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = { finish() }) { Text(stringResource(R.string.ruto_close)) }
                        }
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            image?.let {
                                Image(it, contentDescription = stringResource(R.string.ruto_dot_live_preview),
                                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                            } ?: Text(stringResource(R.string.ruto_dot_wait_frame))
                        }
                    }
                }
            }
        }
    }
}
