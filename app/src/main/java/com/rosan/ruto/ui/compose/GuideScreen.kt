package com.rosan.ruto.ui.compose

import com.rosan.ruto.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.CheckCircle
import androidx.compose.material.icons.twotone.ErrorOutline
import androidx.compose.material.icons.twotone.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavController
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.service.KeepAliveService
import com.rosan.ruto.ui.Destinations
import com.rosan.ruto.util.PermissionProvider
import com.rosan.ruto.util.SettingsManager
import org.koin.compose.currentKoinScope

private sealed interface GuideUiState {
    object Loading : GuideUiState
    object PermissionSelection : GuideUiState
    data class PermissionNeeded(val provider: PermissionProvider, val message: String) : GuideUiState
    data class PermissionGranted(val provider: PermissionProvider) : GuideUiState
    object NotificationPermissionNeeded : GuideUiState
    object NotificationPermissionGranted : GuideUiState
    object AllSet : GuideUiState
}

@Composable
fun GuideScreen(navController: NavController, insets: PaddingValues) {
    val context = LocalContext.current
    val terminalLabel = stringResource(R.string.ruto_provider_terminal)
    val shizukuTerminalLabel = stringResource(R.string.ruto_provider_shizuku_terminal)
    val koinScope = currentKoinScope()
    val scope = rememberCoroutineScope()
    var uiState by remember { mutableStateOf<GuideUiState>(GuideUiState.Loading) }

    val notificationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            uiState = if (it) {
                GuideUiState.NotificationPermissionGranted
            } else {
                GuideUiState.NotificationPermissionNeeded
            }
        }

    LaunchedEffect(uiState) {
        when (uiState) {
            is GuideUiState.Loading -> {
                val provider = SettingsManager.getPermissionProvider(context)
                if (provider != null) {
                    runCatching {
                        koinScope.get<DeviceManager>().serviceManager.ensureConnected()
                    }.onSuccess {
                        uiState = GuideUiState.PermissionGranted(provider)
                    }.onFailure { throwable ->
                        uiState = GuideUiState.PermissionNeeded(
                            provider,
                            throwable.message ?: context.getString(R.string.ruto_provider_failure)
                        )
                    }
                } else {
                    uiState = GuideUiState.PermissionSelection
                }
            }

            is GuideUiState.PermissionGranted -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    uiState = GuideUiState.NotificationPermissionNeeded
                } else {
                    uiState = GuideUiState.NotificationPermissionGranted
                }
            }

            is GuideUiState.NotificationPermissionGranted -> {
                KeepAliveService.start(context)
                uiState = GuideUiState.AllSet
            }

            is GuideUiState.AllSet -> {
                navController.navigate(Destinations.HOME) {
                    popUpTo(Destinations.GUIDE) { inclusive = true }
                }
            }

            else -> {}
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedContent(
                targetState = uiState,
                label = "GuideContent",
                transitionSpec = {
                    (fadeIn(animationSpec = tween(500)) + expandVertically()) togetherWith
                            (fadeOut(animationSpec = tween(500)) + shrinkVertically())
                }
            ) { state ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    when (state) {
                        is GuideUiState.Loading -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(48.dp),
                                strokeWidth = 4.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Text(
                                stringResource(R.string.ruto_permission_check),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        is GuideUiState.PermissionSelection -> {
                            var selectedProvider by remember { mutableStateOf<PermissionProvider?>(null) }
                            var shell by remember {
                                mutableStateOf(SettingsManager.getTerminalShell(context))
                            }
                            var isShellError by remember { mutableStateOf(false) }

                            Text(
                                stringResource(R.string.ruto_welcome),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                stringResource(R.string.ruto_grant_choice),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp, bottom = 32.dp),
                                textAlign = TextAlign.Center
                            )

                            Column(
                                modifier = Modifier
                                    .selectableGroup()
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                PermissionProvider.entries.forEach { provider ->
                                    val isSelected = selectedProvider == provider
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .clickable { selectedProvider = provider },
                                        shape = RoundedCornerShape(16.dp),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isSelected)
                                                MaterialTheme.colorScheme.primaryContainer
                                            else
                                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                        )
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .padding(20.dp)
                                                .fillMaxWidth()
                                        ) {
                                            RadioButton(
                                                selected = isSelected,
                                                onClick = null
                                            )
                                            Column(modifier = Modifier.padding(start = 16.dp)) {
                                                Text(
                                                    text = when (provider) {
                                                        PermissionProvider.SHIZUKU -> "Shizuku"
                                                        PermissionProvider.SHIZUKU_TERMINAL -> shizukuTerminalLabel
                                                        PermissionProvider.ROOT -> "Root"
                                                        PermissionProvider.TERMINAL -> terminalLabel
                                                    },
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    text = when (provider) {
                                                        PermissionProvider.SHIZUKU -> stringResource(R.string.ruto_requires_shizuku)
                                                        PermissionProvider.SHIZUKU_TERMINAL -> stringResource(R.string.ruto_shizuku_fallback)
                                                        PermissionProvider.ROOT -> stringResource(R.string.ruto_root_hint)
                                                        PermissionProvider.TERMINAL -> stringResource(R.string.ruto_terminal_hint)
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            AnimatedVisibility(
                                visible = selectedProvider == PermissionProvider.TERMINAL,
                                enter = fadeIn() + expandVertically(),
                                exit = fadeOut() + shrinkVertically()
                            ) {
                                Column {
                                    Spacer(modifier = Modifier.height(16.dp))
                                    OutlinedTextField(
                                        value = shell,
                                        onValueChange = { shell = it; isShellError = false },
                                        label = { Text(stringResource(R.string.ruto_shell_path)) },
                                        isError = isShellError,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        singleLine = true
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(40.dp))
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                                shape = RoundedCornerShape(16.dp),
                                onClick = {
                                    if (selectedProvider != null) {
                                        SettingsManager.savePermissionProvider(
                                            context,
                                            selectedProvider!!,
                                            if (selectedProvider == PermissionProvider.TERMINAL) shell else null
                                        )
                                        uiState = GuideUiState.Loading
                                    }
                                },
                                enabled = selectedProvider != null
                            ) {
                                Text(stringResource(R.string.ruto_continue), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        is GuideUiState.PermissionNeeded -> {
                            Icon(
                                imageVector = Icons.TwoTone.ErrorOutline,
                                contentDescription = stringResource(R.string.ruto_error),
                                modifier = Modifier.size(100.dp),
                                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Text(
                                text = when (state.provider) {
                                    PermissionProvider.SHIZUKU -> stringResource(R.string.ruto_shizuku_needed)
                                    PermissionProvider.SHIZUKU_TERMINAL -> stringResource(R.string.ruto_shizuku_terminal_needed)
                                    PermissionProvider.ROOT -> stringResource(R.string.ruto_root_needed)
                                    PermissionProvider.TERMINAL -> stringResource(R.string.ruto_terminal_needed)
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = state.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(40.dp))
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                                shape = RoundedCornerShape(16.dp),
                                onClick = {
                                    uiState = GuideUiState.Loading
                                }
                            ) {
                                Text(
                                    text = when (state.provider) {
                                        PermissionProvider.SHIZUKU -> stringResource(R.string.ruto_grant_shizuku)
                                        PermissionProvider.SHIZUKU_TERMINAL -> stringResource(R.string.ruto_grant_shizuku)
                                        PermissionProvider.ROOT -> stringResource(R.string.ruto_grant_root)
                                        PermissionProvider.TERMINAL -> stringResource(R.string.ruto_retry_terminal)
                                    },
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                                shape = RoundedCornerShape(16.dp),
                                onClick = {
                                    uiState = GuideUiState.PermissionSelection
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            ) {
                                Text(stringResource(R.string.ruto_switch_provider), fontWeight = FontWeight.Bold)
                            }
                        }

                        is GuideUiState.PermissionGranted, is GuideUiState.NotificationPermissionGranted, is GuideUiState.AllSet -> {
                            Icon(
                                imageVector = Icons.TwoTone.CheckCircle,
                                contentDescription = stringResource(R.string.ruto_success),
                                modifier = Modifier.size(100.dp),
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Text(
                                text = when (state) {
                                    is GuideUiState.PermissionGranted -> stringResource(R.string.ruto_permission_ready, when (state.provider) { PermissionProvider.SHIZUKU -> "Shizuku"; PermissionProvider.SHIZUKU_TERMINAL -> shizukuTerminalLabel; PermissionProvider.ROOT -> "Root"; PermissionProvider.TERMINAL -> terminalLabel })
                                    is GuideUiState.NotificationPermissionGranted -> stringResource(R.string.ruto_notifications_enabled)
                                    else -> stringResource(R.string.ruto_all_set)
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.ruto_granted),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }

                        is GuideUiState.NotificationPermissionNeeded -> {
                            Icon(
                                imageVector = Icons.TwoTone.Notifications,
                                contentDescription = stringResource(R.string.ruto_notifications),
                                modifier = Modifier.size(100.dp),
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Text(
                                text = stringResource(R.string.ruto_notifications),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.ruto_notifications_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(40.dp))
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                                shape = RoundedCornerShape(16.dp),
                                onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                            ) {
                                Text(stringResource(R.string.ruto_enable_notifications), fontWeight = FontWeight.Bold)
                            }
                        }

                        else -> {}
                    }
                }
            }
        }
    }
}
