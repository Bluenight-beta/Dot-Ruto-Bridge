package com.rosan.ruto.ui.compose

import com.rosan.ruto.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.twotone.Screenshot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.rosan.ruto.ui.Destinations
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.util.PermissionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import rikka.shizuku.Shizuku
import com.rosan.ruto.util.SettingsManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(navController: NavController, insets: WindowInsets) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val device = koinInject<DeviceManager>()
    val provider = SettingsManager.getPermissionProvider(context)
    val providerName = when (provider) {
        PermissionProvider.ROOT -> "Root"
        PermissionProvider.SHIZUKU -> "Sui／Shizuku"
        PermissionProvider.SHIZUKU_TERMINAL -> stringResource(R.string.ruto_provider_shizuku_terminal)
        PermissionProvider.TERMINAL -> stringResource(R.string.ruto_provider_terminal)
        null -> stringResource(R.string.ruto_provider_none)
    }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val lifecycle by owner.lifecycle.currentStateAsState()
    var connected by remember(provider) { mutableStateOf<Boolean?>(if (provider == null) false else null) }
    var version by remember(provider) { mutableStateOf<Int?>(null) }
    var reconfigure by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle, provider, device) {
        if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED) || provider == null) return@LaunchedEffect
        while (true) {
            val result = withContext(Dispatchers.IO) {
                val live = runCatching { device.serviceManager.peekConnected() }.getOrDefault(false)
                val api = if (live && (provider == PermissionProvider.SHIZUKU ||
                    provider == PermissionProvider.SHIZUKU_TERMINAL))
                    runCatching { Shizuku.getVersion() }.getOrNull()?.takeIf { it > 0 }
                else null
                live to api
            }
            connected = result.first
            version = result.second
            delay(1500)
        }
    }

    if (reconfigure) AlertDialog(
        onDismissRequest = { reconfigure = false },
        title = { Text(stringResource(R.string.ruto_reset_title)) },
        text = { Text(stringResource(R.string.ruto_reset_body)) },
        confirmButton = {
            TextButton(onClick = {
                reconfigure = false
                DotShareController.stop()
                SettingsManager.reset(context)
                navController.navigate(Destinations.GUIDE) {
                    popUpTo(Destinations.HOME) { inclusive = true }
                }
            }) { Text(stringResource(R.string.ruto_reset)) }
        },
        dismissButton = { TextButton(onClick = { reconfigure = false }) { Text(stringResource(R.string.ruto_cancel)) } }
    )

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = {
                    Column {
                        Text(
                            stringResource(R.string.ruto_home),
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            stringResource(R.string.ruto_home_sub),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Normal
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        contentWindowInsets = insets
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            val healthy = connected == true
            val status = when (connected) {
                true -> stringResource(R.string.ruto_permission_connected)
                false -> if (provider == null) stringResource(R.string.ruto_permission_unset) else stringResource(R.string.ruto_permission_disconnected)
                null -> stringResource(R.string.ruto_permission_check)
            }
            val colors = MaterialTheme.colorScheme
            val contents = if (healthy) colors.onPrimary else colors.onSurfaceVariant
            Card(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                    .clickable { reconfigure = true },
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (healthy) colors.primary else colors.surfaceVariant,
                    contentColor = contents
                )
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Icon(if (healthy) Icons.Default.CheckCircle else Icons.Default.Refresh,
                        contentDescription = null, modifier = Modifier.size(28.dp), tint = contents)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(status, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(if (version != null) "$providerName · API $version" else providerName,
                            style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.ruto_permission_reset_hint), style = MaterialTheme.typography.labelMedium,
                            color = contents.copy(alpha = 0.8f))
                    }
                }
            }

            MenuCard(
                stringResource(R.string.ruto_llm_models),
                stringResource(R.string.ruto_manage_models),
                Icons.Default.AutoAwesome
            ) {
                navController.navigate(Destinations.LLM_MODEL_LIST)
            }

            MenuCard(
                stringResource(R.string.ruto_screens),
                stringResource(R.string.ruto_screens_sub),
                Icons.TwoTone.Screenshot
            ) {
                navController.navigate(Destinations.SCREEN_LIST)
            }

            MenuCard(
                stringResource(R.string.ruto_conversations),
                stringResource(R.string.ruto_conversation_history),
                Icons.Default.Chat
            ) {
                navController.navigate(Destinations.CONVERSATION_LIST)
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun MenuCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth()
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Column(modifier = Modifier.padding(start = 20.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
