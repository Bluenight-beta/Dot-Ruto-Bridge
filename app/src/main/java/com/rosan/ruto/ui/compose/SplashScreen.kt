package com.rosan.ruto.ui.compose

import com.rosan.ruto.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.service.KeepAliveService
import com.rosan.ruto.ui.Destinations
import com.rosan.ruto.util.PermissionProvider
import com.rosan.ruto.util.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope

@Composable
fun SplashScreen(navController: NavController, insets: PaddingValues = PaddingValues(0.dp)) {
    val context = LocalContext.current
    val koin = currentKoinScope()
    var startAnimation by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(
        targetValue = if (startAnimation) 1f else 0.5f,
        animationSpec = tween(durationMillis = 350),
        label = "splash_animation"
    )

    LaunchedEffect(Unit) {
        startAnimation = true
        val provider = SettingsManager.getPermissionProvider(context)
        val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val alreadyAuthorized = provider != null && notificationsGranted && withContext(Dispatchers.IO) {
            val service = koin.get<DeviceManager>().serviceManager
            // The Shizuku provider can deliver its binder shortly after process start.
            val attempts = if (provider == PermissionProvider.SHIZUKU) 9 else 1
            repeat(attempts) { index ->
                if (runCatching { service.peekConnected() }.getOrDefault(false)) return@withContext true
                if (index + 1 < attempts) delay(75)
            }
            false
        }
        val next = if (alreadyAuthorized && runCatching {
                if (!KeepAliveService.isRunning()) KeepAliveService.start(context)
            }.isSuccess) Destinations.HOME else Destinations.GUIDE
        navController.navigate(next) {
            popUpTo(Destinations.SPLASH) { inclusive = true }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().padding(insets),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.TwoTone.AutoAwesome,
            contentDescription = stringResource(R.string.ruto_splash_logo),
            modifier = Modifier.scale(scale.value)
        )
    }
}