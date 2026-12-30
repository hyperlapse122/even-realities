package dev.h82.evenrealities.example

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import dev.h82.evenrealities.bindings.G2Installation
import dev.h82.evenrealities.bindings.G2InstallationStatus
import dev.h82.evenrealities.bindings.FirmwareRequest
import dev.h82.evenrealities.bindings.FirmwareFiles
import dev.h82.evenrealities.bindings.FirmwareRequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal object FirmwareInput {
    fun read(input: InputStream, size: Int, checkCancelled: () -> Unit = {}): ByteArray {
        val out = ByteArrayOutputStream(size)
        val buffer = ByteArray(8192)
        while (true) {
            checkCancelled()
            val n = input.read(buffer); if (n < 0) break
            require(out.size() + n <= size) { "Selected file has the wrong size." }
            out.write(buffer, 0, n)
        }
        checkCancelled()
        require(out.size() == size) { "Selected file has the wrong size." }
        return out.toByteArray()
    }
}
internal object G2BundleInput {
    const val VERSION = "2.5.1.12"
    const val SIZE = 4_627_169
    fun read(input: InputStream, checkCancelled: () -> Unit = {}): ByteArray = FirmwareInput.read(input, SIZE, checkCancelled)
}

@Composable
internal fun FirmwarePanel(session: EvenRealities?, downloader: FirmwareDownload = officialDownloads) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot = session?.snapshot?.collectAsState()?.value
    var selected by remember { mutableStateOf<Uri?>(null) }
    var role by remember { mutableStateOf(DeviceRole.G2_RIGHT) }
    var dedicated by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var pendingRequest by remember { mutableStateOf<FirmwareRequest?>(null) }
    var official by remember { mutableStateOf<FirmwareFiles?>(null) }
    var workGeneration by remember { mutableIntStateOf(0) }
    var resetMessage by remember { mutableStateOf("") }
    var resetRing by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pickerGeneration by remember { mutableIntStateOf(-1) }
    var verificationJob by remember(session) { mutableStateOf<Job?>(null) }
    var verifying by remember(session) { mutableStateOf(false) }
    DisposableEffect(session) { onDispose { pendingRequest?.cancel(); readJob?.cancel(); verificationJob?.cancel() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (pickerGeneration == workGeneration) { selected = uri; if (uri != null) official = null; status = if (uri == null) "Selection cancelled." else "Bundle selected. The SDK verifies its pinned hashes before transfer." }
    }
    val phase = snapshot?.g2OtaPhase
    val active = starting || (phase != null && phase !in setOf("Complete", "Cancelled", "Failed"))
    val selectedLink = snapshot?.links?.firstOrNull { it.role == role && it.phase == LinkPhase.READY }
    val ready = selectedLink != null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("G2 firmware update", style = MaterialTheme.typography.titleLarge)
        Text("Choose a pinned ${G2BundleInput.VERSION} bundle or explicitly get the official firmware, then update one lens at a time. Physical-device behavior has not been verified.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(DeviceRole.G2_RIGHT to "Right", DeviceRole.G2_LEFT to "Left").forEach { (candidate, label) ->
                FilterChip(selected = role == candidate, modifier = Modifier.testTag("g2-firmware-lens-${label.lowercase()}"), enabled = !active && !loading, onClick = { role = candidate }, label = { Text(label) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(modifier = Modifier.testTag("g2-firmware-dedicated"), checked = dedicated, enabled = !active && !loading, onCheckedChange = { dedicated = it })
            Text("Use a dedicated firmware connection")
        }
        OutlinedButton(enabled = !active && !loading, onClick = { pickerGeneration = ++workGeneration; picker.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) }) { Text("Choose firmware bundle") }
        OutlinedButton(modifier = Modifier.testTag("g2-firmware-get"), enabled = !active && !loading, onClick = {
            val ticket = ++workGeneration
            readJob = scope.launch {
                loading = true
                var request: FirmwareRequest? = null
                try {
                    request = FirmwareRequest(context.cacheDir.resolve("firmware").absolutePath, role, G2BundleInput.VERSION)
                    pendingRequest = request
                    val acquired = prepareOfficialFirmware(request, downloader)
                    currentCoroutineContext().ensureActive()
                    official = acquired.files; selected = null; status = if (acquired.fromCache) "Verified cached firmware is ready." else "Verified official firmware is ready."
                } catch (e: CancellationException) { if (workGeneration == ticket) status = "Firmware preparation cancelled."; throw e }
                catch (e: Exception) { if (workGeneration == ticket) status = firmwarePreparationError(e) }
                finally { request?.close(); if (workGeneration == ticket) { pendingRequest = null; loading = false } }
            }
        }) { Text("Get official firmware") }
        TextButton(enabled = !active && !loading, onClick = {
            val ticket = ++workGeneration
            readJob = scope.launch {
                loading = true
                var request: FirmwareRequest? = null
                try {
                    request = FirmwareRequest(context.cacheDir.resolve("firmware").absolutePath, role, G2BundleInput.VERSION)
                    pendingRequest = request
                    val files = prepareOfflineFirmware(request)
                    currentCoroutineContext().ensureActive()
                    official = files; selected = null; status = "Verified cached firmware is ready."
                } catch (e: CancellationException) { if (workGeneration == ticket) status = "Firmware preparation cancelled."; throw e }
                catch (e: Exception) { if (workGeneration == ticket) status = firmwarePreparationError(e) }
                finally { request?.close(); if (workGeneration == ticket) { pendingRequest = null; loading = false } }
            }
        }) { Text("Use cached firmware offline") }
        ActionConstraint("action.glassapps.g2-firmware-update-latest")
        Button(modifier = Modifier.testTag("action-glassapps-g2-firmware-update-latest"), enabled = session != null && ready && (selected != null || official != null) && !active && !loading, onClick = { confirm = true }) { Text("Update selected lens") }
        if (phase != null) {
            Text(modifier = Modifier.testTag("g2-firmware-progress"), text = "$phase · component ${snapshot.g2OtaComponent + 1u}/${snapshot.g2OtaComponentCount} · ${snapshot.g2OtaOffset} bytes")
            snapshot.g2OtaError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        snapshot?.g2Installation?.let { Text(installationLabel(it)) }
        if (snapshot?.g2Installation != null && snapshot.g2Installation?.status != G2InstallationStatus.CONFIRMED) {
            OutlinedButton(enabled = session != null && !active && !verifying, onClick = {
                val current = session ?: return@OutlinedButton
                verificationJob = scope.launch {
                    verifying = true
                    try { status = installationLabel(current.reconnectG2AndVerifyInstallation()) }
                    catch (_: kotlinx.coroutines.TimeoutCancellationException) { status = "Version readback timed out; installation is not yet confirmed." }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { status = "Could not reconnect the original lenses and read the version; installation is not yet confirmed." }
                    finally { verifying = false }
                }
            }) { Text("Reconnect lenses and verify version") }
            if (verifying) TextButton(onClick = { verificationJob?.cancel() }) { Text("Cancel version check") }
        }
        Row {
            OutlinedButton(enabled = active && !starting && session != null, onClick = { session?.performAction("action.firmware.cancel") }) { Text("Cancel transfer") }
            TextButton(modifier = Modifier.testTag("action-glassapps-clear-ota-state"), onClick = {
                workGeneration++
                val generation = workGeneration
                pendingRequest?.cancel(); readJob?.cancel(); verificationJob?.cancel(); pendingRequest = null; readJob = null
                loading = false; starting = false; selected = null; official = null; confirm = false; status = ""
                resetRing?.invoke()
                resetMessage = "Clearing firmware state…"
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    try { session?.clearFirmwareState(); if (workGeneration == generation) resetMessage = "Firmware state cleared." }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { if (workGeneration == generation) resetMessage = "Could not clear firmware state." }
                }
            }) { Text("Clear firmware state") }
        }
        if (loading) OutlinedButton(onClick = { pendingRequest?.cancel(); readJob?.cancel() }) { Text("Cancel file preparation") }
        if (status.isNotBlank()) Text(status, Modifier.testTag("g2-firmware-status"))
        if (resetMessage.isNotBlank()) Text(resetMessage, Modifier.testTag("firmware-reset-status"))
        HorizontalDivider()
        R1FirmwarePanel(session, downloader) { resetRing = it }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("Update ${if (role == DeviceRole.G2_RIGHT) "right" else "left"} lens?") },
        text = { Text("The SDK will verify the selected bundle. Keep the lens connected throughout the transfer.") },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = {
            confirm = false; val uri = selected; val cached = official; if (uri == null && cached == null) return@TextButton; val selectedRole = role
            val selectedId = selectedLink?.deviceId ?: return@TextButton
            val useDedicated = dedicated
            val ticket = ++workGeneration
            readJob = scope.launch {
                loading = true
                try {
                    val bundle = cached?.bundle ?: withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        context.contentResolver.openInputStream(requireNotNull(uri))?.use { G2BundleInput.read(it) { job.ensureActive() } } ?: error("Could not open bundle.")
                    }
                    currentCoroutineContext().ensureActive()
                    loading = false; starting = true
                    if (useDedicated) session?.startG2FirmwareInstall(selectedRole, selectedId, G2BundleInput.VERSION, bundle)
                    else session?.startG2FirmwareUpdate(selectedRole, G2BundleInput.VERSION, bundle)
                    status = "Transfer requested; progress below is based on firmware acknowledgments."
                } catch (e: CancellationException) { if (workGeneration == ticket) status = "File preparation cancelled."; throw e }
                catch (e: Exception) { if (workGeneration == ticket) status = userMessage(e, "Could not start the update.") }
                finally { if (workGeneration == ticket) { loading = false; starting = false } }
            }
        }) { Text("Start update") } }
    )
}

@Composable
private fun R1FirmwarePanel(session: EvenRealities?, downloader: FirmwareDownload, registerReset: ((() -> Unit)?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot = session?.snapshot?.collectAsState()?.value
    val transfer = session?.r1FirmwareStatus?.collectAsState()?.value
    val rings = snapshot?.devices?.filter { it.role == DeviceRole.R1 }.orEmpty()
    var selectedPeer by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf("2.5.1.0007") }
    var initUri by remember { mutableStateOf<Uri?>(null) }
    var appUri by remember { mutableStateOf<Uri?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var starting by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var pendingRequest by remember { mutableStateOf<FirmwareRequest?>(null) }
    var official by remember { mutableStateOf<FirmwareFiles?>(null) }
    var workGeneration by remember { mutableIntStateOf(0) }
    val reset by rememberUpdatedState<() -> Unit>({
        workGeneration++
        pendingRequest?.cancel(); readJob?.cancel(); pendingRequest = null; readJob = null
        reading = false; starting = false; selectedPeer = null; initUri = null; appUri = null
        official = null; confirm = false; message = ""
    })
    DisposableEffect(Unit) {
        registerReset { reset() }
        onDispose { registerReset(null) }
    }
    DisposableEffect(Unit) { onDispose { pendingRequest?.cancel(); readJob?.cancel() } }
    var initPickerGeneration by remember { mutableIntStateOf(-1) }
    var appPickerGeneration by remember { mutableIntStateOf(-1) }
    val initPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (initPickerGeneration == workGeneration) { initUri = it; if (it != null) official = null } }
    val appPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (appPickerGeneration == workGeneration) { appUri = it; if (it != null) official = null } }
    val active = reading || starting || transfer?.stage !in setOf(null, "Idle", "Complete", "Cancelled", "Failed")
    Text("R1 firmware update", style = MaterialTheme.typography.titleLarge)
    Text("Choose a discovered ring and matching signed files, or explicitly get the official firmware. The SDK checks pinned bytes before disconnecting. Physical device updates remain unverified.")
    rings.forEach { ring ->
        FilterChip(modifier = Modifier.testTag("r1-firmware-ring"), selected = selectedPeer == ring.deviceId, enabled = !active, onClick = { selectedPeer = ring.deviceId }, label = { Text(ring.name.ifBlank { ring.deviceId }) })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("2.5.1.0007", "2.5.0.0005").forEach { candidate ->
            FilterChip(selected = version == candidate, enabled = !active, onClick = { version = candidate; official = null }, label = { Text(candidate) })
        }
    }
    OutlinedButton(enabled = !active, onClick = { initPickerGeneration = ++workGeneration; initPicker.launch(arrayOf("*/*")) }) { Text(if (initUri == null) "Choose init packet" else "Init packet selected") }
    OutlinedButton(enabled = !active, onClick = { appPickerGeneration = ++workGeneration; appPicker.launch(arrayOf("*/*")) }) { Text(if (appUri == null) "Choose application" else "Application selected") }
    OutlinedButton(modifier = Modifier.testTag("r1-firmware-get"), enabled = !active, onClick = {
        val chosenVersion = version
        val ticket = ++workGeneration
        readJob = scope.launch {
            reading = true
            var request: FirmwareRequest? = null
            try {
                request = FirmwareRequest(context.cacheDir.resolve("firmware").absolutePath, DeviceRole.R1, chosenVersion)
                pendingRequest = request
                val acquired = prepareOfficialFirmware(request, downloader)
                currentCoroutineContext().ensureActive()
                official = acquired.files; initUri = null; appUri = null; message = if (acquired.fromCache) "Verified cached firmware is ready." else "Verified official firmware is ready."
            } catch (e: CancellationException) { if (workGeneration == ticket) message = "Firmware preparation cancelled."; throw e }
            catch (e: Exception) { if (workGeneration == ticket) message = firmwarePreparationError(e) }
            finally { request?.close(); if (workGeneration == ticket) { pendingRequest = null; reading = false } }
        }
    }) { Text("Get official firmware") }
    TextButton(enabled = !active, onClick = {
        val chosenVersion = version
        val ticket = ++workGeneration
        readJob = scope.launch {
            reading = true
            var request: FirmwareRequest? = null
            try {
                request = FirmwareRequest(context.cacheDir.resolve("firmware").absolutePath, DeviceRole.R1, chosenVersion)
                pendingRequest = request
                val files = prepareOfflineFirmware(request)
                currentCoroutineContext().ensureActive()
                official = files; initUri = null; appUri = null; message = "Verified cached firmware is ready."
            } catch (e: CancellationException) { if (workGeneration == ticket) message = "Firmware preparation cancelled."; throw e }
            catch (e: Exception) { if (workGeneration == ticket) message = firmwarePreparationError(e) }
            finally { request?.close(); if (workGeneration == ticket) { pendingRequest = null; reading = false } }
        }
    }) { Text("Use cached firmware offline") }
    ActionConstraint("action.glassapps.r1-firmware-update-latest")
    Button(modifier = Modifier.testTag("action-glassapps-r1-firmware-update-latest"), enabled = !active && selectedPeer != null && (official != null || (initUri != null && appUri != null)) && session != null, onClick = { confirm = true }) { Text("Update selected ring") }
    transfer?.let { result ->
        Text(modifier = Modifier.testTag("r1-firmware-progress"), text = "${result.stage}${result.progress?.let { " · ${it.offset}/${it.total} acknowledged bytes" }.orEmpty()}")
        result.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (result.retries.isNotEmpty()) Text("Retries: ${result.retries.size}")
        result.notices.takeLast(5).forEach { Text("${it.label}: ${it.summary}", style = MaterialTheme.typography.bodySmall) }
    }
    if (reading) OutlinedButton(onClick = { pendingRequest?.cancel(); readJob?.cancel() }) { Text("Cancel file preparation") }
    if (active && !reading && !starting) OutlinedButton(onClick = { session?.cancelR1FirmwareUpdate() }) { Text("Cancel R1 update") }
    if (message.isNotBlank()) Text(message, Modifier.testTag("r1-firmware-status"))
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Update selected ring?") },
        text = { Text("The ring may disconnect and enter its bootloader. Keep it powered and nearby.") },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = {
            confirm = false
            val ring = selectedPeer ?: return@TextButton
            val init = initUri
            val app = appUri
            val cached = official
            if (cached == null && (init == null || app == null)) return@TextButton
            val chosenVersion = version
            val ticket = ++workGeneration
            readJob = scope.launch {
                reading = true
                try {
                    val artifacts = if (cached != null) cached.initPacket to cached.application else withContext(Dispatchers.IO) {
                        val job = currentCoroutineContext()
                        fun read(uri: Uri, size: Int): ByteArray = context.contentResolver.openInputStream(uri)?.use { input ->
                            FirmwareInput.read(input, size) { job.ensureActive() }
                        } ?: error("Could not open selected file.")
                        read(requireNotNull(init), 141) to read(requireNotNull(app), if (chosenVersion == "2.5.1.0007") 624_852 else 619_252)
                    }
                    currentCoroutineContext().ensureActive()
                    reading = false; starting = true
                    session?.startR1FirmwareUpdate(ring, chosenVersion, artifacts.first, artifacts.second)
                    message = "Validation started; progress uses firmware acknowledgments."
                } catch (e: CancellationException) { if (workGeneration == ticket) message = "File preparation cancelled."; throw e }
                catch (e: Exception) { if (workGeneration == ticket) message = userMessage(e, "Could not start update.") }
                finally { if (workGeneration == ticket) { reading = false; starting = false } }
            }
        }) { Text("Start update") } })
}

internal fun installationLabel(result: G2Installation): String = when (result.status) {
    G2InstallationStatus.ACCEPTED -> "Update accepted; installed version ${result.expectedVersion} is not yet confirmed."
    G2InstallationStatus.UNAVAILABLE -> "Installed version could not be confirmed (expected ${result.expectedVersion})."
    G2InstallationStatus.MISMATCH -> "Installed version ${result.observedVersion ?: "unknown"} differs from expected ${result.expectedVersion}."
    G2InstallationStatus.CONFIRMED -> "Installed version ${result.observedVersion ?: result.expectedVersion} confirmed by device."
}

/** The bindings put the field name of an SDK error in front of its text. */
internal fun userMessage(error: Exception, fallback: String): String =
    error.message?.takeIf { it.isNotBlank() } ?: fallback

internal fun firmwarePreparationError(error: Exception): String = when (error) {
    is FirmwareRequestException.Timeout -> "Firmware download timed out. Try again."
    is FirmwareRequestException.DownloadFailed -> "Firmware download failed. Try again."
    is FirmwareRequestException.HttpStatus -> "Firmware server returned HTTP ${error.status}.${if (error.retryable) " Try again." else ""}"
    is FirmwareRequestException.SourceSizeMismatch -> "Firmware download was ${if (error.larger) "larger" else "shorter"} than expected."
    is FirmwareRequestException.OfflineMiss -> "No cached firmware is available offline."
    is FirmwareRequestException.OfflineInvalid -> "Cached firmware failed verification. Download it again."
    is FirmwareRequestException.Cancelled -> "Firmware preparation cancelled."
    is FirmwareRequestException.InvalidData -> "Firmware verification failed."
    is FirmwareRequestException.Io -> "Firmware cache could not be read or written."
    else -> userMessage(error, "Could not prepare firmware.")
}
