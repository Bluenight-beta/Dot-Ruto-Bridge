package com.rosan.ruto.ui.compose

import android.content.Intent
import android.content.pm.ShortcutManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.semantics.Role
import com.rosan.ruto.R
import com.rosan.ruto.device.DeviceManager
import com.rosan.ruto.dot.DotAdbPresence
import com.rosan.ruto.dot.DotDisplayPreset
import com.rosan.ruto.dot.DotScreen
import com.rosan.ruto.dot.DotPreviewNotice
import com.rosan.ruto.service.KeepAliveService
import com.rosan.ruto.dot.messageRes
import com.rosan.ruto.dot.titleRes
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.dot.DotMcpTunnel
import com.rosan.ruto.dot.DotMcpCredentialStore
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import com.rosan.ruto.util.PermissionProvider
import com.rosan.ruto.util.SettingsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private val DotHeadlineFont = FontFamily(Font(R.font.boutique_bitmap_circle_dot))

@Composable
fun DotAvatar() {
    Icon(
        painter = painterResource(R.drawable.ic_dot_face), contentDescription = null,
        modifier = Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurface
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DotBridgeScreen(onClose: () -> Unit, onPreview: (String) -> Unit) {
    val device = koinInject<DeviceManager>()
    val context = LocalContext.current
    fun t(id: Int, vararg args: Any) = context.getString(id, *args)
    val scope = rememberCoroutineScope()
    val active by DotShareController.active.collectAsState()
    val adbChannel by DotAdbPresence.active.collectAsState()
    val debugLabel = when (adbChannel) {
        DotAdbPresence.Channel.USB -> t(R.string.dot_bridge_119)
        DotAdbPresence.Channel.WIFI -> t(R.string.dot_bridge_120)
        else -> t(R.string.dot_bridge_121)
    }
    val link = active
    val mcpOff = remember { kotlinx.coroutines.flow.MutableStateFlow(DotMcpTunnel.Status.OFF) }
    val mcpStatus by (link?.mcp?.status ?: mcpOff).collectAsState()
    val credentials = remember(context) { DotMcpCredentialStore(context.applicationContext) }
    var showMcpSetup by remember { mutableStateOf(false) }
    var configuredMcp by remember { mutableStateOf<Pair<String, String>?>(null) }
    var draftTunnelId by remember { mutableStateOf("") }
    var draftRuntimeKey by remember { mutableStateOf("") }
    var mcpInputError by remember { mutableStateOf(false) }
    var mcpStartError by remember { mutableStateOf(false) }
    var credentialBusy by remember { mutableStateOf(true) }
    var credentialError by remember { mutableStateOf<String?>(null) }
    fun dismissMcpSetup() {
        if (credentialBusy) return
        draftTunnelId = ""
        draftRuntimeKey = ""
        mcpInputError = false
        showMcpSetup = false
    }
    LaunchedEffect(credentials) {
        try {
            configuredMcp = withContext(Dispatchers.IO) { credentials.load() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            credentialError = t(R.string.dot_bridge_001)
        } finally {
            credentialBusy = false
        }
    }
    val blankScreen = remember { kotlinx.coroutines.flow.MutableStateFlow<DotScreen?>(null) }
    val target by (link?.session?.screen ?: blankScreen).collectAsState()
    val lastRead by (link?.session?.lastRead ?: blankScreen).collectAsState()
    var targets by remember { mutableStateOf<List<DotScreen>>(emptyList()) }
    var selected by remember { mutableStateOf<DotScreen?>(null) }
    var dynamic by rememberSaveable { mutableStateOf(true) }
    val preview by DotShareController.preview.collectAsState()
    val turn = link?.session?.control?.collectAsState()?.value
    val owner = turn?.owner == true
    val request = turn?.request
    val main = turn?.main
    var defaultPreset by rememberSaveable { mutableStateOf(DotDisplayPreset.PORTRAIT_NATIVE.name) }
    val preset = DotDisplayPreset.valueOf(defaultPreset)
    val inactivePreset = remember(preset) { kotlinx.coroutines.flow.MutableStateFlow(preset) }
    val livePreset by (link?.session?.preset ?: inactivePreset).collectAsState()
    var allowInput by rememberSaveable { mutableStateOf(true) }
    val blankAction = remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }
    val actionFeedback by (link?.session?.lastAction ?: blankAction).collectAsState()
    var stayOn by rememberSaveable { mutableStateOf(false) }
    var expandedSection by rememberSaveable { mutableStateOf<String?>(null) }
    var revealToken by remember(link) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    val releases by DotShareController.releases.collectAsState()
    LaunchedEffect(refresh, link, releases) {
        if (link != null) return@LaunchedEffect
        busy = true
        try {
            targets = withContext(Dispatchers.IO) {
                val dm = device.getDisplayManager()
                dm.displays.mapNotNull { info ->
                    val uid = info.uniqueId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    if (!dm.isDotShareDisplay(info.displayId)) return@mapNotNull null
                    DotScreen(info.displayId, uid, info.name ?: t(R.string.dot_bridge_002, info.displayId))
                }
            }
            if (selected !in targets) selected = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            targets = emptyList()
            selected = null
            error = t(R.string.dot_bridge_003)
        } finally { busy = false }
    }

    val provider = when (SettingsManager.getPermissionProvider(context)) {
        PermissionProvider.ROOT -> "Root"
        PermissionProvider.SHIZUKU -> "Sui／Shizuku"
        PermissionProvider.SHIZUKU_TERMINAL -> t(R.string.dot_bridge_004)
        PermissionProvider.TERMINAL -> t(R.string.dot_bridge_005)
        null -> t(R.string.dot_bridge_006)
    }
    val phase = when {
        main != null -> t(main.titleRes)
        link == null -> t(R.string.dot_bridge_007)
        request != null -> t(R.string.dot_help_title)
        owner -> t(R.string.dot_owner_active)
        target == null -> t(R.string.dot_no_target)
        lastRead != target -> t(R.string.dot_bridge_008)
        else -> t(R.string.dot_bridge_009)
    }
    Scaffold(
        topBar = { TopAppBar(title = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DotAvatar()
                Text(
                    t(R.string.dot_bridge_010),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = DotHeadlineFont, fontSynthesis = FontSynthesis.None, letterSpacing = 0.sp
                    )
                )
            }
        }) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    DotShareDebugButton(link, phase)
                    TextButton(onClick = onClose) { Text(t(R.string.dot_bridge_027)) }
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val colors = MaterialTheme.colorScheme
            val working = link != null && target != null && lastRead == target
            val stateColors = when {
                working -> CardDefaults.cardColors(colors.primary, colors.onPrimary)
                link != null -> CardDefaults.cardColors(colors.primaryContainer, colors.onPrimaryContainer)
                else -> CardDefaults.cardColors(colors.surfaceVariant, colors.onSurfaceVariant)
            }
            Card(Modifier.fillMaxWidth(), colors = if (adbChannel != null)
                CardDefaults.cardColors(colors.secondaryContainer, colors.onSecondaryContainer)
                else CardDefaults.cardColors(colors.surfaceVariant, colors.onSurfaceVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(t(R.string.dot_bridge_028), style = MaterialTheme.typography.labelLarge)
                    Text(when {
                        main != null -> t(main.titleRes)
                        adbChannel != null -> t(R.string.dot_bridge_029, debugLabel)
                        request != null -> t(R.string.dot_help_title)
                        owner -> t(R.string.dot_owner_active)
                        link != null && target == null -> t(R.string.dot_no_target)
                        working -> t(R.string.dot_bridge_030)
                        link != null -> t(R.string.dot_bridge_031)
                        else -> t(R.string.dot_bridge_032)
                    }, style = MaterialTheme.typography.headlineSmall)
                    if (adbChannel != null) Text(t(R.string.dot_bridge_033),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (link != null && !owner && request == null) {
                DotMainControls(link, main, mcpStatus == DotMcpTunnel.Status.READY)
            }
            Card(Modifier.fillMaxWidth(), colors = stateColors) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(t(R.string.dot_bridge_034), style = MaterialTheme.typography.titleMedium)
                    if (main != null) Text(t(R.string.dot_main_paused), style = MaterialTheme.typography.bodySmall)
                    else if (request != null) Text(t(request.reason.messageRes), style = MaterialTheme.typography.bodySmall)
                    else if (owner) Text(t(R.string.dot_owner_hint), style = MaterialTheme.typography.bodySmall)
                    else if (link?.canCreate ?: dynamic)
                        Text(t(R.string.dot_bridge_035), style = MaterialTheme.typography.bodySmall)
                    else Text(t(R.string.dot_bridge_102), style = MaterialTheme.typography.bodySmall)
                    if (link == null && configuredMcp != null)
                        Text(t(R.string.dot_bridge_074), style = MaterialTheme.typography.bodySmall)
                    if (target != null) Text(t(R.string.dot_bridge_118, target?.name.orEmpty()), style = MaterialTheme.typography.bodySmall)
                    if (link != null) DotShareDurationStatus(link)
                    if (link?.session?.compatibilityMode == true)
                        Text(t(R.string.dot_compat_active), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (link == null) t(R.string.dot_bridge_039) else t(R.string.dot_bridge_040))
                        Text(if (link == null) {
                            if (allowInput) t(R.string.dot_bridge_043) else t(R.string.dot_bridge_044)
                        } else t(R.string.dot_bridge_045),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = link != null, enabled = !busy && (link != null || (!credentialBusy && (dynamic || selected != null))),
                        onCheckedChange = { allow ->
                            error = null
                            mcpStartError = false
                            if (!allow) {
                                DotShareController.stop()
                                revealToken = false
                                refresh++
                            } else if (stayOn && !KeepAliveService.statusAllowed(context)) {
                                error = t(R.string.dot_bridge_046)
                            } else try {
                                DotShareController.start(context, device, if (dynamic) null else selected,
                                    dynamic, stayOn, allowInput, preset)
                                configuredMcp?.let { (id, key) ->
                                    mcpStartError = !DotShareController.startMcp(id, key)
                                }
                            } catch (_: Exception) { error = t(R.string.dot_bridge_047) }
                        })
                }
                    if (link == null) {
                        HorizontalDivider()
                        Text(t(R.string.dot_bridge_095), style = MaterialTheme.typography.titleSmall)
                        DotShareDurationOptions(stayOn, onChange = { stayOn = it })
                        Text(
                            if (stayOn) t(R.string.dot_bridge_098) else t(R.string.dot_bridge_097),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    preview?.takeIf { main == null && it.current() }?.let { entry ->
                        TextButton(onClick = { if (entry.current()) onPreview(entry.id) }) {
                            Text(t(R.string.dot_open_display))
                        }
                    }
                    if (main == null && (working || turn?.paused == true) && Build.VERSION.SDK_INT >= 31) {
                        TextButton(onClick = {
                            val current = DotShareController.preview.value
                            scope.launch { DotPreviewNotice.requestBubble(context, current) }
                        }) { Text(t(R.string.dot_show_bubble)) }
                        TextButton(onClick = {
                            val settings = Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            if (runCatching { context.startActivity(settings) }.isFailure) {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                }.onFailure { error = t(R.string.dot_bubble_settings_unavailable) }
                            }
                        }) { Text(t(R.string.dot_bubble_settings)) }
                    }
                    if (link != null) actionFeedback?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    error?.let {
                        Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall)
                        if (it == t(R.string.dot_bridge_046)) TextButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        }) { Text(t(R.string.dot_bridge_056)) }
                    }
                }
            }
            DotCard(t(R.string.dot_bridge_059)) {
                Text(t(R.string.dot_bridge_063), style = MaterialTheme.typography.titleSmall)
                Text(when (mcpStatus) {
                    DotMcpTunnel.Status.OFF -> t(R.string.dot_bridge_064)
                    DotMcpTunnel.Status.CONNECTING -> t(R.string.dot_bridge_065)
                    DotMcpTunnel.Status.READY -> t(R.string.dot_bridge_066)
                    DotMcpTunnel.Status.RECONNECTING -> t(R.string.dot_mcp_reconnecting)
                    DotMcpTunnel.Status.TIMED_OUT -> t(R.string.dot_mcp_timeout)
                    DotMcpTunnel.Status.ACCESS_DENIED -> t(R.string.dot_mcp_denied)
                    DotMcpTunnel.Status.ERROR -> t(R.string.dot_bridge_067)
                }, style = MaterialTheme.typography.bodySmall)
                val running = mcpStatus.running
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = !running && !credentialBusy, onClick = {
                        draftTunnelId = configuredMcp?.first.orEmpty()
                        draftRuntimeKey = configuredMcp?.second.orEmpty()
                        mcpInputError = false
                        showMcpSetup = true
                    }) { Text(t(R.string.dot_bridge_068)) }
                    if (running) {
                        TextButton(onClick = DotShareController::stopMcp) { Text(t(R.string.dot_bridge_069)) }
                    } else TextButton(enabled = link != null && configuredMcp != null && !credentialBusy, onClick = {
                        configuredMcp?.let { (id, key) ->
                            mcpStartError = !DotShareController.startMcp(id, key)
                        }
                    }) { Text(t(R.string.dot_bridge_070)) }
                }
                if (mcpStatus == DotMcpTunnel.Status.OFF) Text(when {
                    credentialBusy -> t(R.string.dot_bridge_071)
                    credentialError != null -> credentialError!!
                    mcpStartError -> t(R.string.dot_bridge_072)
                    configuredMcp == null -> t(R.string.dot_bridge_073)
                    link == null -> t(R.string.dot_bridge_074)
                    else -> t(R.string.dot_bridge_075)
                }, style = MaterialTheme.typography.bodySmall)
            }
            if (showMcpSetup) BasicAlertDialog(onDismissRequest = ::dismissMcpSetup) {
                Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor,
                    tonalElevation = AlertDialogDefaults.TonalElevation) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(t(R.string.dot_bridge_076), style = MaterialTheme.typography.headlineSmall)
                            Text(t(R.string.dot_bridge_077),
                                style = MaterialTheme.typography.bodyMedium)
                            OutlinedTextField(value = draftTunnelId, onValueChange = {
                                draftTunnelId = it; mcpInputError = false
                            }, modifier = Modifier.fillMaxWidth(), enabled = !credentialBusy, label = { Text("Tunnel ID") },
                                supportingText = { Text(t(R.string.dot_bridge_078)) }, singleLine = true)
                            OutlinedTextField(value = draftRuntimeKey, onValueChange = {
                                draftRuntimeKey = it; mcpInputError = false
                            }, modifier = Modifier.fillMaxWidth(), enabled = !credentialBusy, label = { Text("Runtime API key") },
                                supportingText = { Text(t(R.string.dot_bridge_079)) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                visualTransformation = PasswordVisualTransformation())
                            if (mcpInputError) Text(t(R.string.dot_bridge_080),
                                color = MaterialTheme.colorScheme.error)
                            credentialError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            if (configuredMcp != null || credentialError != null) {
                                TextButton(enabled = !credentialBusy, onClick = {
                                    credentialBusy = true
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { credentials.forget() }
                                            configuredMcp = null
                                            draftTunnelId = ""
                                            draftRuntimeKey = ""
                                            credentialError = null
                                            mcpInputError = false
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            configuredMcp = null
                                            credentialError = t(R.string.dot_bridge_081)
                                        } finally {
                                            credentialBusy = false
                                        }
                                    }
                                }) { Text(t(R.string.dot_bridge_082)) }
                            }
                        }
                        val help: @Composable () -> Unit = {
                            TextButton(contentPadding = PaddingValues(horizontal = 4.dp), onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                                        "https://developers.openai.com/api/docs/guides/secure-mcp-tunnels#before-you-start"
                                    )))
                                }.onFailure {
                                    Toast.makeText(context, t(R.string.dot_bridge_083), Toast.LENGTH_SHORT).show()
                                }
                            }) { Text(t(R.string.dot_bridge_084)) }
                        }
                        val actions: @Composable () -> Unit = {
                            Row {
                                TextButton(enabled = !credentialBusy, contentPadding = PaddingValues(horizontal = 4.dp),
                                    onClick = ::dismissMcpSetup) { Text(t(R.string.dot_bridge_085)) }
                                TextButton(enabled = !credentialBusy, contentPadding = PaddingValues(horizontal = 4.dp), onClick = {
                                    val id = draftTunnelId.trim()
                                    val key = draftRuntimeKey.trim()
                                    if (DotMcpTunnel.validCredentials(id, key)) {
                                        credentialBusy = true
                                        scope.launch {
                                            var saved = false
                                            try {
                                                withContext(Dispatchers.IO) { credentials.save(id, key) }
                                                configuredMcp = id to key
                                                credentialError = null
                                                mcpStartError = false
                                                saved = true
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                credentialError = t(R.string.dot_bridge_086)
                                            } finally {
                                                credentialBusy = false
                                            }
                                            if (saved) dismissMcpSetup()
                                        }
                                    } else mcpInputError = true
                                }) { Text(t(R.string.dot_bridge_087)) }
                            }
                        }
                        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            if (maxWidth < 224.dp * fontScale) {
                                Column(Modifier.fillMaxWidth()) {
                                    help()
                                    Box(Modifier.align(Alignment.End)) { actions() }
                                }
                            } else {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    help()
                                    Spacer(Modifier.weight(1f))
                                    actions()
                                }
                            }
                        }
                    }
                }
            }
            DotCard(t(R.string.dot_bridge_088)) {
                Text(if (link == null) {
                    val displayMode = if (dynamic) t(R.string.dot_bridge_090) else t(R.string.dot_bridge_091)
                    val inputs = if (allowInput) t(R.string.dot_bridge_092) else t(R.string.dot_bridge_093)
                    "$displayMode · $inputs"
                } else {
                    val displayMode = if (link.canCreate) t(R.string.dot_bridge_090) else t(R.string.dot_bridge_091)
                    val inputs = if (link.canInteract) t(R.string.dot_bridge_092) else t(R.string.dot_bridge_093)
                    "$displayMode · $inputs"
                }, style = MaterialTheme.typography.bodySmall)
                Text(t(R.string.dot_bridge_094, provider), style = MaterialTheme.typography.bodySmall)
                DotExpandable(
                    title = t(R.string.dot_bridge_099),
                    expanded = expandedSection == "permissions",
                    onClick = { expandedSection = if (expandedSection == "permissions") null else "permissions" }
                ) {
                    if (link == null) {
                        Column(Modifier.selectableGroup()) {
                            DotOption(dynamic, { dynamic = true; selected = null }, t(R.string.dot_bridge_100),
                                t(R.string.dot_bridge_101))
                            DotOption(!dynamic, { dynamic = false },
                                t(R.string.dot_bridge_102), t(R.string.dot_bridge_103))
                        }
                        if (dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            Text(t(R.string.dot_compat_hint), style = MaterialTheme.typography.bodySmall)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(t(R.string.dot_bridge_104))
                                Text(t(R.string.dot_bridge_105), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = allowInput, onCheckedChange = { allowInput = it })
                        }
                        if (!dynamic) {
                            if (targets.isEmpty()) Text(t(R.string.dot_bridge_106))
                            targets.forEach { screen ->
                                FilterChip(selected = selected == screen, onClick = { selected = screen },
                                    label = { Text(screen.name) })
                            }
                            TextButton(onClick = { refresh++ }, enabled = !busy) { Text(t(R.string.dot_bridge_107)) }
                        }
                    }
                    if ((link == null && dynamic) || link?.canCreate == true) {
                        HorizontalDivider()
                        Text(t(R.string.dot_bridge_109), style = MaterialTheme.typography.titleSmall)
                        val dims = livePreset.pixels(context)
                        Text(if (dims == null) t(R.string.dot_bridge_110)
                            else "${dims.first} × ${dims.second} · ${t(livePreset.labelRes)}")
                        DotDisplayPreset.entries.chunked(2).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { option ->
                                    FilterChip(
                                        selected = livePreset == option,
                                        enabled = !busy && turn?.paused != true && option.pixels(context) != null,
                                        label = { Text(t(option.labelRes)) },
                                        onClick = {
                                            if (link == null) {
                                                defaultPreset = option.name
                                            } else scope.launch {
                                                busy = true
                                                try {
                                                    val ok = link.session.changePreset(option)
                                                    if (ok) defaultPreset = option.name
                                                    else error = t(R.string.dot_bridge_111)
                                                } finally { busy = false }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    Text(t(R.string.dot_bridge_115), style = MaterialTheme.typography.bodySmall)
                }
                DotExpandable(
                    title = t(R.string.dot_extra_tools),
                    expanded = expandedSection == "extras",
                    onClick = { expandedSection = if (expandedSection == "extras") null else "extras" }
                ) {
                    TextButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }) { Text(t(R.string.dot_bridge_108)) }
                    TextButton(onClick = {
                        val manager = context.getSystemService(ShortcutManager::class.java)
                        if (manager?.isRequestPinShortcutSupported != true) {
                            Toast.makeText(context, t(R.string.dot_bridge_112), Toast.LENGTH_SHORT).show()
                        } else {
                            val shortcut = manager.manifestShortcuts.firstOrNull { it.id == "dot-launcher-menu" }
                            val accepted = shortcut != null && runCatching {
                                manager.requestPinShortcut(shortcut, null)
                            }.getOrDefault(false)
                            if (!accepted)
                                Toast.makeText(context, t(R.string.dot_bridge_113), Toast.LENGTH_SHORT).show()
                        }
                    }) { Text(t(R.string.dot_bridge_114)) }
                }
                DotExpandable(
                    title = t(R.string.dot_bridge_117),
                    expanded = expandedSection == "debug",
                    onClick = {
                        revealToken = false
                        expandedSection = if (expandedSection == "debug") null else "debug"
                    }
                ) {
                    Text(t(R.string.dot_debug_scope), style = MaterialTheme.typography.bodySmall)
                            if (link != null) {
                            SelectionContainer { Text("127.0.0.1:${link.server.port()}") }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { revealToken = !revealToken }) {
                                    Text(if (revealToken) t(R.string.dot_bridge_048) else t(R.string.dot_bridge_049))
                                }
                                TextButton(onClick = {
                                    if (DotShareController.active.value !== link || !link.server.isActive) {
                                        revealToken = false
                                        return@TextButton
                                    }
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                    val clip = ClipData.newPlainText(t(R.string.dot_bridge_050), link.server.token())
                                    clip.description.extras = PersistableBundle().apply {
                                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                    }
                                    if (clipboard == null) {
                                        error = t(R.string.dot_bridge_051)
                                    } else {
                                        clipboard.setPrimaryClip(clip)
                                        revealToken = false
                                        Toast.makeText(context, t(R.string.dot_bridge_052), Toast.LENGTH_SHORT).show()
                                    }
                                }) { Text(t(R.string.dot_bridge_053)) }
                            }
                            if (revealToken) Text(link.server.token())
                            Text(t(R.string.dot_bridge_054),
                                style = MaterialTheme.typography.bodySmall)
                        }
                }
            }
        }
    }
}

@Composable
private fun DotCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}


@Composable
private fun DotExpandable(
    title: String,
    expanded: Boolean,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val state = stringResource(if (expanded) R.string.dot_expanded else R.string.dot_collapsed)
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider()
        ListItem(
            headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
            trailingContent = {
                Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
            },
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            modifier = Modifier.clickable(role = Role.Button, onClick = onClick)
                .semantics { stateDescription = state }
        )
        AnimatedVisibility(visible = expanded) {
            Column(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content
            )
        }
    }
}

@Composable
private fun DotOption(selected: Boolean, onClick: () -> Unit, title: String, description: String) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(top = 3.dp))
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
