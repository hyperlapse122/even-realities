package dev.h82.evenrealities.example

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object FileRequest {
    const val MAX_BYTES = 1_048_576
    fun validPath(path: String) = path.isNotBlank() && path.length <= 63 && path.all { it.code in 32..126 } && path.split('/').none { it == ".." }
    fun type(input: String): Long? = input.toLongOrNull()?.takeIf { it in 0..0xffff_ffffL }
    fun read(input: java.io.InputStream): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= MAX_BYTES) { "The selected file exceeds the app's 1 MiB limit." }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}

@Composable
internal fun FilePanel(session: EvenRealities?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Uri?>(null) }
    var path by remember { mutableStateOf("user/example.bin") }
    var type by remember { mutableStateOf("1") }
    var status by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected = it; status = if (it == null) "Selection cancelled." else "File selected." }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("File transfer", style = MaterialTheme.typography.titleLarge)
        Text("Choose a file and specify the G2 file type and destination. Files up to 1 MiB are supported here.")
        OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !reading) { Text("Choose file") }
        OutlinedTextField(path, { path = it }, label = { Text("G2 destination path") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(type, { type = it }, label = { Text("File type number") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Button(enabled = session != null && selected != null && !reading, onClick = {
            val destination = path.trim(); val fileType = FileRequest.type(type)
            if (!FileRequest.validPath(destination)) { status = "Enter an ASCII path of at most 63 characters without parent segments."; return@Button }
            if (fileType == null) { status = "Enter a file type from 0 to 4294967295."; return@Button }
            val uri = selected ?: return@Button
            scope.launch {
                reading = true
                try {
                    val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.use(FileRequest::read) ?: error("Could not open file.") }
                    val data = JSONArray().apply { bytes.forEach { put(it.toInt() and 255) } }
                    session?.performAction("action.file.upload", JSONObject().put("fileType", fileType).put("path", destination).put("data", data).toString())
                    status = "Upload requested (${bytes.size} bytes). Session errors are shown above."
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { status = userMessage(e, "Could not read the file.") }
                finally { reading = false }
            }
        }) { Text(if (reading) "Reading…" else "Upload to glasses") }
        if (status.isNotBlank()) Text(status)
    }
}
