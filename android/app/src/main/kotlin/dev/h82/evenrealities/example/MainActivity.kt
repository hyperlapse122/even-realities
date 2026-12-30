package dev.h82.evenrealities.example

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.isSystemInDarkTheme
import android.view.WindowInsetsController
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import dev.h82.evenrealities.AndroidBleTransport
import dev.h82.evenrealities.EmulatorGattTransport
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.AppDocument
import dev.h82.evenrealities.bindings.AppStorage
import dev.h82.evenrealities.bindings.ConnectionTarget
import dev.h82.evenrealities.bindings.DeviceRole
import kotlinx.coroutines.launch
import java.util.Locale

private val companionLight = lightColorScheme(
    primary = Color(0xFF006856), onPrimary = Color.White,
    primaryContainer = Color(0xFFC2F3E3), onPrimaryContainer = Color(0xFF033C34),
    secondary = Color(0xFF345B71), secondaryContainer = Color(0xFFBCEDE1),
    onSecondaryContainer = Color(0xFF004D42),
    surface = Color(0xFFF8FAF9), background = Color(0xFFF8FAF9),
    surfaceContainer = Color(0xFFECF2F0), surfaceContainerLow = Color(0xFFEFF5F3),
    onSurface = Color(0xFF162320), onSurfaceVariant = Color(0xFF425451),
)

private val companionDark = darkColorScheme(
    primary = Color(0xFF78DBC4), onPrimary = Color(0xFF00392F),
    primaryContainer = Color(0xFF0E5246), onPrimaryContainer = Color(0xFFA6F5DE),
    secondary = Color(0xFFA4CDE6), secondaryContainer = Color(0xFF175247),
    onSecondaryContainer = Color(0xFFCAFFEF),
    surface = Color(0xFF0F1717), background = Color(0xFF0F1717),
    surfaceContainer = Color(0xFF1B2726), surfaceContainerLow = Color(0xFF162120),
    onSurface = Color(0xFFE1F0EB), onSurfaceVariant = Color(0xFFBACDC6),
)

private data class Tab(val route: String, val label: String, val icon: Int)

private val tabs = listOf(
    Tab("/", "Home", R.drawable.nav_home),
    Tab("/ai", "Talk", R.drawable.nav_talk),
    Tab("/apps", "Library", R.drawable.nav_library),
    Tab("/more", "Gear", R.drawable.nav_gear),
)

private fun DeviceRole.label() = when (this) {
    DeviceRole.G2_RIGHT -> "G2 right lens"
    DeviceRole.G2_LEFT -> "G2 left lens"
    DeviceRole.R1 -> "R1 ring"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                if (Build.VERSION.SDK_INT >= 30) window.insetsController?.setSystemBarsAppearance(
                    if (dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                )
            }
            MaterialTheme(colorScheme = if (dark) companionDark else companionLight) {
                ExampleApp(remember { ConnectionCoordinator(applicationContext) })
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComponentActivity.ExampleApp(connection: ConnectionCoordinator) {
    var session by remember { mutableStateOf<EvenRealities?>(null) }
    var path by rememberSaveable { mutableStateOf("/") }
    var bridgeUrl by remember { mutableStateOf(BuildConfig.DEFAULT_BRIDGE_URL) }
    var bridgeToken by remember { mutableStateOf("") }
    var selectedService by remember { mutableStateOf<String?>(null) }
    val connectionState by connection.state.collectAsState()
    val connectionScope = rememberCoroutineScope()
    DisposableEffect(connection) { onDispose { connection.close() } }
    LaunchedEffect(connection) { connection.initialize() }
    LaunchedEffect(path, connection, connectionState.loaded, connectionState.locked) {
        if (path == "/connection" && connectionState.loaded && !connectionState.locked) {
            connection.startDiscovery()
        } else {
            connection.stopDiscovery()
        }
    }
    val currentService = connectionState.emulators.firstOrNull { it.id == selectedService }
    val displayedAddress = currentService?.url ?: bridgeUrl
    var setupError by remember { mutableStateOf<String?>(null) }
    var emulatorSelected by remember { mutableStateOf(false) }
    var bluetoothState by remember { mutableStateOf<BluetoothAccess?>(null) }
    // The emulator brings its own radio, so the phone's adapter and permissions do not matter.
    fun refreshBluetooth() { bluetoothState = if (emulatorSelected) BluetoothAccess.READY else checkBluetoothAccess(this) }
    val refreshPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshBluetooth() }
    // The user may change the permission or the adapter in system settings, so read both again on return.
    LifecycleResumeEffect(path, emulatorSelected) {
        if (path == "/more/devices" || path == "/more/status") refreshBluetooth()
        onPauseOrDispose { }
    }
    val slot = remember { SessionSlot() }
    var emulatorTransport by remember { mutableStateOf<EmulatorGattTransport?>(null) }
    var startOfflineAfterGrant by remember { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { values ->
        refreshBluetooth()
        // Android reports an interrupted request as an empty result.
        if (values.isNotEmpty() && values.values.all { it }) {
            setupError = null
            if (startOfflineAfterGrant) session?.performAction("action.devices.start-offline-pairing", JSONObject().put("modeled", false).toString()) else session?.startScan()
        } else setupError = "Bluetooth permission is needed to scan. Allow it in Android settings."
        startOfflineAfterGrant = false
    }
    DisposableEffect(Unit) { onDispose { closeQuietly(session) } }
    val current = session
    val ai = rememberAiMonitor(current, emulatorSelected)
    val goMoreKeys = remember(current) { current?.let { GoMoreKeyCoordinator(applicationContext, it) } }
    DisposableEffect(goMoreKeys) { onDispose { goMoreKeys?.close() } }
    val appStorage = remember { runCatching { AppStorage(applicationContext.filesDir.absolutePath) } }
    DisposableEffect(appStorage) { onDispose { appStorage.getOrNull()?.close() } }
    val appsDocument = remember(appStorage) {
        val prefs = getSharedPreferences("evenrealities", Context.MODE_PRIVATE)
        LocalDocumentStore(
            appStorage, AppDocument.G2_APPS_DATA,
            legacyNotes = { prefs.getString("notes", null) },
            legacyItems = { prefs.getString("quicklist", null) },
        )
    }
    val toolsDocument = remember(appStorage) {
        val prefs = getSharedPreferences("mock_tools", Context.MODE_PRIVATE)
        val local = getSharedPreferences("evenrealities", Context.MODE_PRIVATE)
        LocalDocumentStore(
            appStorage, AppDocument.TOOLS_SETTINGS,
            legacyNotes = { prefs.getString("notes", null) },
            legacyItems = { local.getString("quicklist", null) },
            legacyTools = { legacyToolsValues(applicationContext) },
        )
    }
    val healthCapture = remember(appStorage, current, emulatorSelected) { appStorage.getOrNull()?.let { GoMoreController(it, applicationContext.filesDir, current, emulatorSelected) } }
    DisposableEffect(healthCapture) { onDispose { healthCapture?.close() } }
    val localBridge = remember(current) { current?.let { LocalBleBridge(SessionBridgeHost(it) { emulatorSelected || getSystemService(BluetoothManager::class.java)?.adapter != null }).apply { observe(it) } } }
    DisposableEffect(localBridge) {
        LocalBridgeRegistry.active = localBridge
        onDispose { if (LocalBridgeRegistry.active === localBridge) LocalBridgeRegistry.active = null; localBridge?.close() }
    }
    val ownershipPrefs = remember { getSharedPreferences("evenrealities-ownership", Context.MODE_PRIVATE) }
    LaunchedEffect(current, emulatorSelected) {
        val key = if (emulatorSelected) "emulator" else "hardware"
        current?.snapshot?.collect { state ->
            val serialized = OwnershipStore.encode(state.ringOwnership)
            if (ownershipPrefs.getString(key, null) != serialized) ownershipPrefs.edit().putString(key, serialized).apply()
        }
    }
    SyncLibraryCache(current, appsDocument)
    NotificationForwarder(current, toolsDocument)
    val snapshot = current?.snapshot?.collectAsState()?.value
    val sessionError = current?.error?.collectAsState()?.value
    suspend fun applyTarget(target: ConnectionTarget) {
        if (target is ConnectionTarget.Invalid) { setupError = target.message; return }
        val emulator = target is ConnectionTarget.Emulator
        try {
            session?.snapshot?.value?.ringOwnership?.let {
                ownershipPrefs.edit().putString(if (emulatorSelected) "emulator" else "hardware", OwnershipStore.encode(it)).commit()
            }
            val stored = OwnershipStore.decode(ownershipPrefs.getString(if (emulator) "emulator" else "hardware", null))
            slot.replace(release = { session.also { session = null; emulatorTransport = null } }) { when (val result = createSelectedConnection(target,
                hardware = { EvenRealities(AndroidBleTransport(this), stored) },
                emulator = { selected ->
                    if (!connectionState.locked) {
                        bridgeUrl = selected.url
                        bridgeToken = selected.token
                    }
                    val transport = EmulatorGattTransport(selected.url, selected.token)
                    EvenRealities(transport, stored).also { emulatorTransport = transport }
                },
            )) {
                is ConnectionFactoryResult.Ready -> { session = result.value; emulatorSelected = emulator; setupError = null }
                is ConnectionFactoryResult.Failed -> setupError = result.message
            } }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { setupError = "Could not start the selected connection." }
    }
    LaunchedEffect(connectionState.loaded, connectionState.target) {
        if (connectionState.loaded) applyTarget(connectionState.target)
    }
    fun scan() {
        if (emulatorSelected) { current?.startScan(); return }
        startOfflineAfterGrant = false; permissions.launch(bluetoothPermissions())
    }
    val section = when {
        path == "/ai" -> "/ai"
        path.startsWith("/apps") -> "/apps"
        path.startsWith("/more") || path == "/connection" -> "/more"
        else -> "/"
    }
    fun up() {
        path = when {
            path == "/connection" -> "/more/devices"
            path.startsWith("/apps/") -> "/apps"
            path.startsWith("/more/settings/") -> "/more/settings"
            path.startsWith("/more/tools/") -> "/more/tools"
            path.startsWith("/more/") -> "/more"
            else -> "/"
        }
    }
    BackHandler(path != "/") { up() }
    @OptIn(ExperimentalComposeUiApi::class)
    Scaffold(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        topBar = {
            TopAppBar(
                title = {
                    val heading = when (path) {
                        "/" -> "EvenRealities"
                        else -> tabs.firstOrNull { it.route == path }?.label ?: title(path)
                    }
                    Text(heading, fontWeight = FontWeight.SemiBold)
                },
                navigationIcon = {
                    if (tabs.none { it.route == path }) {
                        IconButton(onClick = { up() }, modifier = Modifier.testTag("navigate-up")) {
                            Icon(painterResource(R.drawable.nav_back), contentDescription = "Back")
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column {
            if (path != "/connection") snapshot?.action?.let { ActionStatus(it) }
            NavigationBar {
                tabs.forEach { (route, label, icon) ->
                    NavigationBarItem(
                        modifier = Modifier.testTag("tab-$route"),
                        selected = section == route,
                        onClick = { path = route },
                        icon = { Icon(painterResource(icon), contentDescription = null) },
                        label = { Text(label) },
                    )
                }
            }
            }
        }
    ) { padding ->
        val scroll = rememberSaveable(path, saver = LazyListState.Saver) { LazyListState() }
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("screen-$path"), state = scroll, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (path == "/") {
                item { Text("Independent G2 and R1 companion", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold) }
                item { Text("This unofficial app connects your glasses and ring or a firmware emulator.", style = MaterialTheme.typography.bodyMedium) }
                item { Button(onClick = { path = "/connection" }, modifier = Modifier.fillMaxWidth().testTag("open-/connection")) { Text("Choose a connection") } }
                homeMenu(snapshot) { path = it }
            }
            if (path == "/connection" && !connectionState.loaded) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            } else if (path == "/connection" && connectionState.locked) {
                item {
                    Text("This build uses a fixed connection.", Modifier.testTag("connection-locked"),
                        style = MaterialTheme.typography.titleMedium)
                    Text("Return to Devices to manage your glasses and ring.")
                }
                item { Button(onClick = { up() }, modifier = Modifier.testTag("connection-close")) { Text("Back to devices") } }
            } else if (path == "/connection") {
                item { Button(onClick = { connectionScope.launch { if (connection.chooseHardware()) path = "/more/devices" } }, enabled = !connectionState.probing, modifier = Modifier.fillMaxWidth().testTag("connection-use-hardware")) { Text("Use Bluetooth") } }
                item { HorizontalDivider() }
                item { Text("Firmware emulator", style = MaterialTheme.typography.titleMedium) }
                items(connectionState.emulators, key = { it.id }) { emulator ->
                    OutlinedButton(onClick = { bridgeUrl = emulator.url; selectedService = emulator.id },
                        modifier = Modifier.testTag("connection-discovered-${connectionState.emulators.indexOf(emulator)}"),
                        enabled = !connectionState.probing) { Text("Use ${emulator.id}") }
                }
                item { if (connectionState.discovering) Text("Looking for nearby emulators…", style = MaterialTheme.typography.bodySmall) }
                item { OutlinedTextField(value = displayedAddress, onValueChange = { bridgeUrl = it; selectedService = null }, label = { Text("Bridge address") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("bridge-url")) }
                if (selectedService != null && currentService == null) item {
                    Text("Emulator no longer available. Choose another or enter an address.",
                        color = MaterialTheme.colorScheme.error)
                }
                item { OutlinedTextField(value = bridgeToken, onValueChange = { bridgeToken = it }, label = { Text("Pairing code") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth().testTag("bridge-token")) }
                item {
                    Button(onClick = {
                        connectionScope.launch {
                            if (connection.chooseEmulator(displayedAddress, bridgeToken, selectedService != null)) path = "/more/devices"
                        }
                    }, enabled = !connectionState.probing && bridgeToken.isNotBlank() &&
                        (selectedService == null || currentService != null),
                        modifier = Modifier.fillMaxWidth().testTag("use-emulator")) {
                        Text(if (connectionState.probing) "Checking emulator…" else "Use emulator")
                    }
                }
                connectionState.error?.let { error ->
                    item {
                        Text(error, Modifier.testTag("connection-probe-status")
                            .semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (path == "/more/devices" || path == "/more/status") {
                item {
                    val source = when {
                        current == null -> "No active connection"
                        emulatorSelected -> "Firmware emulator"
                        else -> "Bluetooth"
                    }
                    Text(source, Modifier.testTag("connection-kind"), style = MaterialTheme.typography.titleMedium)
                }
                if (current == null) item { TextButton(onClick = { path = "/connection" }) { Text("Choose a connection first") } }
                else {
                    emulatorTransport?.let { transport -> item { EmulatorStatus(transport.capabilities.collectAsState().value) } }
                    if (path == "/more/status") item { DeviceReadings(current, healthCapture) }
                    item {
                        Text(bluetoothState?.text ?: "Bluetooth not checked yet", Modifier.testTag("bluetooth-state")
                            .semantics { liveRegion = LiveRegionMode.Polite })
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (bluetoothState == BluetoothAccess.PERMISSION_REQUIRED) {
                                Button(onClick = { refreshPermissions.launch(bluetoothPermissions()) },
                                    modifier = Modifier.testTag("action-devices-required-permissions")) { Text("Allow permission") }
                                TextButton(onClick = { openAppSettings(this@ExampleApp) }) { Text("Open app settings") }
                            }
                            TextButton(onClick = { refreshBluetooth() },
                                modifier = Modifier.testTag("action-devices-refresh-system-state")) { Text("Refresh Bluetooth") }
                        }
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { scan() }, enabled = snapshot?.scanning != true, modifier = Modifier.testTag("action-devices-start-scan")) { Text("Scan") }
                            OutlinedButton(onClick = { current.stopScan() }, enabled = snapshot?.scanning == true, modifier = Modifier.testTag("action-devices-stop-scan")) { Text("Stop") }
                        }
                    }
                    item {
                        val pairing = snapshot?.offlinePairing
                        val pairingActive = pairing?.phase?.name in setOf("SCANNING", "CONNECTING", "BINDING")
                        Text("Offline pairing", style = MaterialTheme.typography.titleMedium)
                        snapshot?.pairingText()?.takeIf { it.isNotBlank() }?.let { Text(it, Modifier.testTag("offline-pairing-status")) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(modifier = Modifier.testTag("action-devices-start-offline-pairing"), enabled = !pairingActive, onClick = {
                                if (emulatorSelected) current.performAction("action.devices.start-offline-pairing", JSONObject().put("modeled", true).toString())
                                else { startOfflineAfterGrant = true; permissions.launch(bluetoothPermissions()) }
                            }) { Text("Start offline pairing") }
                            TextButton(modifier = Modifier.testTag("action-devices-cancel-offline-pairing"), enabled = pairingActive, onClick = { current.performAction("action.devices.cancel-offline-pairing") }) { Text("Cancel pairing") }
                        }
                        pairing?.let {
                            val bond = when {
                                emulatorSelected -> "Emulator pairing"
                                it.r1Bonded -> "Ring bonded"
                                else -> "Ring not bonded"
                            }
                            Text(bond, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        snapshot?.ringOwnership?.let { owner ->
                            owner.pairedRingName?.let { Text("Remembered ring: $it", style = MaterialTheme.typography.bodySmall) }
                            if (owner.linkedToGlasses) Text("Ring and glasses linked", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    snapshot?.devices?.let { devices ->
                        items(devices, key = { it.deviceId }) { device ->
                            ElevatedCard(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f)) { Text(device.name, style = MaterialTheme.typography.titleSmall); Text("${device.role.label()}${if (device.rssi == 0) "" else " · signal ${device.rssi} dBm"}", Modifier.testTag("rssi-${device.role.name}"), style = MaterialTheme.typography.bodySmall) }
                                    val state = snapshot?.links?.firstOrNull { it.role == device.role }?.phase?.name
                                    val available = state == null || state == "IDLE" || state == "FAILED"
                                    val connectId = when (device.role) {
                                        DeviceRole.G2_RIGHT -> "action-devices-connect-g2"
                                        DeviceRole.G2_LEFT -> "action-devices-connect-g2-left"
                                        DeviceRole.R1 -> "action-devices-connect-ring"
                                    }
                                    if (available) {
                                        TextButton(onClick = { current.connect(device.role, device.deviceId) },
                                            modifier = Modifier.testTag(connectId)) { Text(connectLabel(snapshot?.links?.firstOrNull { it.role == device.role }, device.deviceId)) }
                                    } else {
                                        val samePeer = snapshot?.links?.any { it.role == device.role && it.deviceId == device.deviceId } == true
                                        val text = when {
                                            !samePeer -> "In use by another device"
                                            state == "READY" -> "Connected"
                                            else -> "Connecting…"
                                        }
                                        Text(text, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary,
                                            style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                    }
                    snapshot?.links?.let { links ->
                        items(links) { link ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) { Text(link.role.label(), fontWeight = FontWeight.Medium); Text(link.phase.name.replace('_', ' '), Modifier.testTag("phase-${link.role.name}"), style = MaterialTheme.typography.bodySmall); link.error?.let { Text(it, Modifier.testTag("link-error-${link.role.name}"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) } }
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                                if (link.role == DeviceRole.G2_RIGHT && link.phase.name == "READY") {
                                    TextButton(
                                        onClick = { current.performAction("action.dashboard.g2-retry-auth") },
                                        modifier = Modifier.testTag("action-dashboard-g2-retry-auth")
                                    ) { Text("Retry authentication") }
                                } else if (link.role == DeviceRole.G2_RIGHT && link.phase.name in setOf("FAILED", "IDLE") && link.deviceId.isNotBlank()) {
                                    TextButton(onClick = { current.retry(link.role) }, modifier = Modifier.testTag("action-dashboard-g2-retry-auth")) { Text("Retry connection") }
                                }
                                if (link.role == DeviceRole.R1 && link.phase.name in setOf("READY", "FAILED")) {
                                    TextButton(onClick = { current.retryR1Pair(link.generation) }) { Text("Retry pairing") }
                                }
                                val disconnectId = when (link.role) {
                                    DeviceRole.G2_RIGHT -> "action-dashboard-disconnect-g2"
                                    DeviceRole.G2_LEFT -> "action-dashboard-disconnect-g2-left"
                                    DeviceRole.R1 -> "action-dashboard-disconnect-ring"
                                }
                                TextButton(onClick = { current.disconnect(link.role) }, modifier = Modifier.testTag(disconnectId),
                                    enabled = link.phase.name != "IDLE") { Text("Disconnect") }
                                }
                            }
                        }
                    }
                }
            }
            // Always one item: a list item without a key loses its state, such as a draft, when another appears above it.
            item { (setupError ?: sessionError)?.let { error -> Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) { Text(error, Modifier.testTag("session-error").padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer) } } }
            when (path) {
                "/ai" -> panel { TalkPanel(current, emulatorSelected, ai) }
                "/apps/note" -> panel { EntriesPanel(appsDocument, false, current) }
                "/more/tools/notes" -> panel { MockNotesPanel(current, toolsDocument) }
                "/apps/quicklist" -> panel { EntriesPanel(appsDocument, true, current, syncOnChange = true) }
                "/more/tools/quicklist" -> panel { EntriesPanel(toolsDocument, true, current) }
                "/apps/teleprompt" -> panel { TelepromptPanel(current, appsDocument) }
                "/apps/health-device" -> {
                    panel { HealthPanel(current, healthCapture, appStorage.isFailure) }
                    panel { GlassAppControls(path, current, goMoreKeys) }
                    panel { WhitelistPanel(current, toolsDocument) }
                }
                "/apps/transcribe", "/apps/conversate", "/apps/terminal", "/apps/dashboard" -> panel { GlassAppControls(path, current, goMoreKeys) }
                "/apps/translate" -> panel { TranslatePanel(current) }
                "/apps/navigation" -> panel { NavigationPanel(current) }
                "/apps/firmware" -> panel { FirmwarePanel(current) }
                "/apps/image-hub" -> panel { ImageHubPanel(current) }
                "/more/tools/notifications", "/more/tools/notification-settings", "/more/tools/recent-notifications" -> panel { NotificationPanel(current, toolsDocument) }
                "/more/tools/briefing" -> panel { MockBriefingPanel(current, toolsDocument) }
                "/more/tools/translate" -> panel { MockTranslationPanel(current, toolsDocument) }
                "/more/tools/send-text" -> panel { SendTextPanel(current) }
                "/more/tools/storage" -> {
                    panel { Text(storageText(toolsDocument.state.collectAsState().value), Modifier.testTag("tools-storage")) }
                    panel { FilePanel(current) }
                }
                "/more/tools/bridge" -> panel { LocalBridgePanel(localBridge) }
                "/more/tools/whitelist" -> panel { WhitelistPanel(current, toolsDocument) }
                "/more/console" -> { panel { ConsolePanel(current) }; panel { GlassAppControls(path, current, goMoreKeys) } }
                "/more/settings/units" -> panel { DeviceFormats(current) }
                "/more/settings/advanced" -> panel { GlassAppControls(path, current, goMoreKeys) }
                "/more/info" -> panel { InfoPanel() }
                "/more/diagnostics" -> panel { DiagnosticsPanel(current) }
            }
            if (path != "/connection") {
                if (path == "/more") item {
                    OutlinedButton(onClick = { path = "/connection" },
                        modifier = Modifier.fillMaxWidth().testTag("open-/connection")) {
                        Text("Choose a connection")
                    }
                }
                if (path.startsWith("/more/settings") && current != null) item {
                    if (path == "/more/settings") SettingsReadings(current) else SettingAcknowledgement(current)
                }
                destinationMenu(path) { path = it }
                // Show a control only once when a panel implements a catalog action.
                val panelActions = when (path) {
                    "/more/tools/notifications" -> setOf("action.tools.send-sample-notification")
                    "/more/tools/notification-settings" -> setOf("action.tools.update-notification-prefs", "action.tools.is-notification-listener-enabled")
                    "/more/tools/recent-notifications" -> setOf("action.tools.dismiss-notification", "action.tools.clear-recent-notifications")
                    "/more/tools/bridge" -> setOf("action.tools.start-ble-bridge", "action.tools.stop-ble-bridge")
                    "/more/tools/whitelist" -> setOf("action.tools.g2-reset-whitelist-apps", "action.tools.g2-whitelist-apps")
                    "/more/tools/notes" -> setOf("action.tools.mock-add-note", "action.tools.mock-show-note", "action.tools.mock-delete-note")
                    "/more/tools/quicklist" -> setOf("action.tools.mock-add-quick-item", "action.tools.mock-toggle-quick-item", "action.tools.mock-show-quicklist")
                    "/more/tools/briefing" -> setOf("action.tools.mock-refresh-briefing", "action.tools.mock-show-briefing")
                    "/more/tools/translate" -> setOf("action.tools.mock-translate")
                    "/more/tools/send-text" -> setOf("action.tools.send-text-to-glasses")
                    "/ai" -> setOf("action.ai.g2-audio-start", "action.ai.g2-audio-stop", "action.ai.g2-reset-mic-pcm")
                    "/more/console" -> setOf("action.console.g2-even-hub-show", "action.console.g2-even-hub-update", "action.console.g2-even-hub-close", "action.console.g2-send-raw", "action.console.ring-send-raw", "action.console.clear-logs", "action.console.ring-read-config", "action.console.ring-bind-to-glasses")
                    "/apps/translate" -> setOf("action.glassapps.g2-translate-control", "action.glassapps.g2-translate-send-result", "action.glassapps.g2-translate-set-language-pair")
                    "/apps/quicklist" -> setOf("action.glassapps.g2-quicklist-sync", "action.glassapps.g2-quicklist-add", "action.glassapps.g2-quicklist-toggle")
                    "/apps/teleprompt" -> setOf("action.glassapps.g2-teleprompt-present", "action.glassapps.g2-teleprompt-request-file-list", "action.glassapps.g2-teleprompt-control")
                    "/apps/note" -> setOf("action.glassapps.g2-note-simulate-list-request", "action.glassapps.g2-note-simulate-detail-request", "action.glassapps.g2-note-simulate-page-request", "action.glassapps.g2-note-simulate-draft-save", "action.glassapps.g2-note-close", "action.glassapps.g2-note-refresh")
                    "/apps/transcribe" -> setOf("action.glassapps.g2-transcribe-start", "action.glassapps.g2-transcribe-control", "action.glassapps.g2-transcribe-stop")
                    "/apps/conversate" -> setOf("action.glassapps.g2-conversate-start", "action.glassapps.g2-conversate-control")
                    "/apps/terminal" -> setOf("action.glassapps.g2-terminal-open-demo", "action.glassapps.g2-terminal-ask", "action.glassapps.g2-terminal-close")
                    "/apps/dashboard" -> setOf("action.glassapps.g2-push-health-snapshot", "action.glassapps.g2-push-menu-info", "action.glassapps.g2-request-sync-info", "action.glassapps.g2-send-onboarding", "action.glassapps.g2-push-dashboard-demo", "action.glassapps.g2-request-dashboard-ext-info", "action.glassapps.g2-preview-dashboard-ext-layout", "action.glassapps.g2-upload-dashboard-ext-layout", "action.glassapps.g2-dashboard-ext-move-widget", "action.glassapps.g2-dashboard-ext-set-pos", "action.glassapps.g2-dashboard-ext-set-user-ext", "action.glassapps.g2-dashboard-ext-toggle-widget")
                    "/apps/health-device" -> setOf("action.glassapps.g2-push-notification-settings", "action.glassapps.g2-set-whitelist-disabled", "action.glassapps.g2-audio-report-start", "action.glassapps.g2-audio-report-stop", "action.glassapps.g2-simulate-audio-report-end", "action.glassapps.ring-set-go-more-pkey", "action.glassapps.ring-activate-go-more-local", "action.glassapps.ring-send-offline-algo-key", "action.glassapps.g2-retry-ring-bind", "action.glassapps.go-more-raw-clear", "action.glassapps.go-more-raw-export", "action.glassapps.go-more-ready-export", "action.glassapps.r1-health-analyze-raw")
                    "/more/settings/units" -> setOf("action.settings.g2-set-universe")
                    "/more/settings/advanced" -> setOf("action.settings.g2-send-ring-info")
                    "/apps/image-hub" -> setOf("action.glassapps.g2-even-hub-show-sample-image", "action.glassapps.g2-even-hub-rebuild-image", "action.glassapps.g2-even-hub-set-imu", "action.glassapps.g2-even-hub-show-menu", "action.glassapps.g2-even-hub-show-bitmap")
                    "/apps/firmware" -> setOf("action.glassapps.r1-firmware-update-latest", "action.glassapps.g2-firmware-update-latest", "action.glassapps.clear-ota-state")
                    "/apps/navigation" -> setOf("action.glassapps.g2-navigation-start", "action.glassapps.g2-navigation-recalc", "action.glassapps.g2-navigation-arrive", "action.glassapps.g2-navigation-stop", "action.glassapps.g2-navigation-switch-transport")
                    else -> emptySet()
                }
                val actions = destinations.firstOrNull { it.path == path }?.actions.orEmpty()
                    .filterNot { it in panelActions || (path == "/ai" && it.startsWith("action.ai.")) || it.startsWith("action.devices.") || it.startsWith("action.dashboard.disconnect") || it == "action.dashboard.g2-retry-auth" }
                items(actions) { action -> ActionButton(action, current) }
            }
        }
    }
}

internal fun title(path: String): String = path.substringAfterLast('/').ifEmpty { "Home" }
    .replace('-', ' ').split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.titlecase(Locale.getDefault()) } }

@Composable
private fun ActionButton(action: String, session: EvenRealities?) {
    if (SettingControl(action, session)) return
    val simple = setOf(
        "action.dashboard.g2-send-time-sync", "action.console.ring-time-sync",
        "action.console.g2-send-heartbeat-now", "action.console.g2-refresh-config",
        "action.console.ring-start-hrv", "action.glassapps.r1-health-heart-rate-test",
        "action.glassapps.r1-health-heart-rate-stop", "action.glassapps.r1-health-hrv-test",
        "action.glassapps.r1-health-spo2-test", "action.glassapps.r1-health-vivo-test",
        "action.glassapps.r1-health-force-awake-sleep", "action.glassapps.ring-request-go-more-status", "action.glassapps.r1-health-sport-start", "action.glassapps.r1-health-sport-stop"
    )
    val number = when (action) {
        "action.settings.g2-set-brightness" -> Triple("level", 2f, 100f)
        "action.settings.g2-set-x-coordinate", "action.settings.g2-set-y-coordinate" -> Triple("level", 0f, 10f)
        "action.settings.g2-set-app-page" -> Triple("page", 0f, 10f)
        "action.glassapps.g2-set-language-index" -> Triple("index", 0f, 255f)
        "action.glassapps.g2-set-dashboard-auto-close" -> Triple("value", 0f, 255f)
        "action.glassapps.g2-translate-mode-switch" -> Triple("mode", 0f, 2f)
        else -> null
    }
    val destructive = action in setOf("action.settings.g2-restore-factory", "action.settings.g2-quick-restart", "action.settings.ring-unpair", "action.settings.g2-unpair-glasses", "action.tools.g2-unpair-ring")
    val imu = action == "action.glassapps.g2-even-hub-set-imu"
    val daily = action == "action.glassapps.r1-health-request-daily"
    val supported = action in simple || number != null || destructive || imu || daily
    val reported = session?.deviceSettings?.collectAsState()?.value?.let {
        when (action) {
            "action.settings.g2-set-brightness" -> it.brightness
            "action.settings.g2-set-x-coordinate" -> it.xCoordinate
            "action.settings.g2-set-y-coordinate" -> it.yCoordinate
            "action.settings.g2-set-app-page" -> it.appPage
            else -> null
        }
    }
    var input by remember(action, reported == null) { mutableFloatStateOf(if (action.endsWith("brightness")) 80f else reported?.toFloat() ?: 0f) }
    var enabled by remember(action) { mutableStateOf(false) }
    var confirm by remember(action) { mutableStateOf(false) }
    var version by remember(action) { mutableStateOf("") }
    var interval by remember(action) { mutableStateOf("100") }
    fun submit() {
        val payload = when {
            number != null -> JSONObject().put(number.first, input.toInt())
            imu -> JSONObject().put("enabled", enabled).put("intervalMs", interval.toLongOrNull() ?: 0L)
            daily -> JSONObject().put("firmwareVersion", version)
            else -> JSONObject()
        }
        session?.performAction(action, payload.toString())
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(when { action.contains("unpair") -> "Unpair device?"; action.endsWith("factory") -> "Reset glasses?"; else -> "Restart glasses?" }) },
        text = { Text(when { action.contains("unpair") -> "This requests unpairing and may disconnect the device."; action.endsWith("factory") -> "This requests a factory reset on the connected glasses."; else -> "This restarts the connected glasses and ends the current connection." }) },
        confirmButton = { TextButton(onClick = { confirm = false; submit() }) { Text("Confirm") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
    Column(Modifier.fillMaxWidth()) {
        if (number != null) {
            Text("${number.first.replaceFirstChar { it.uppercase() }} ${input.toInt()}")
            if (action.startsWith("action.settings.")) Text("On the glasses: ${reported ?: "unknown"}",
                Modifier.testTag("reported-" + action.replace('.', '-')), style = MaterialTheme.typography.bodySmall)
            Slider(value = input.coerceIn(number.second, number.third), onValueChange = { input = it }, valueRange = number.second..number.third, modifier = Modifier.testTag("slider-" + action.replace('.', '-')))
        }
        if (daily) OutlinedTextField(version, { version = it }, label = { Text("Connected R1 firmware version") })
        if (imu) OutlinedTextField(interval, { interval = it }, label = { Text("Interval in milliseconds") })
        if (imu) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title(action.substringAfterLast('.')))
            Switch(checked = enabled, onCheckedChange = { enabled = it }, modifier = Modifier.testTag("toggle-" + action.replace('.', '-')))
        }
        OutlinedButton(
            onClick = { if (destructive) confirm = true else submit() },
            enabled = supported && session != null && (!daily || version.isNotBlank()),
            modifier = Modifier.fillMaxWidth().testTag(action.replace('.', '-'))
        ) { Text(title(action.substringAfterLast('.'))) }
        if (!supported) Text("This control is unavailable in this build.", Modifier.testTag("unsupported-action"), style = MaterialTheme.typography.bodySmall)
    }
}
