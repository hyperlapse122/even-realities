package dev.h82.evenrealities.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.LinkPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object HubImageInput {
    const val MAX_PIXELS = 1024 * 1024
    fun sampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0) { "Image dimensions are invalid" }
        var sample = 1
        while (((width.toLong() + sample - 1) / sample) * ((height.toLong() + sample - 1) / sample) > MAX_PIXELS) sample *= 2
        return sample
    }
    fun fixture(): JSONObject {
        val pixels = JSONArray()
        for (y in 0 until 8) for (x in 0 until 8) {
            val value = if ((x + y) % 2 == 0) 230 else 32
            pixels.put((0xff000000L or (value.toLong() shl 16) or (value.toLong() shl 8) or value.toLong()))
        }
        return JSONObject().put("width", 8).put("height", 8).put("argb", pixels).put("title", "Raw fixture")
    }
    fun decode(context: Context, uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // Reading only the size returns no bitmap, so a null here says nothing about the image.
        (context.contentResolver.openInputStream(uri) ?: error("Could not open image")).use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight); inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: error("Could not decode image")
        val orientation = runCatching { context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(270f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
        }
        return if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, false).also { if (it !== decoded) decoded.recycle() }
    }
    fun payload(bitmap: Bitmap, title: String): JSONObject {
        require(bitmap.width.toLong() * bitmap.height <= MAX_PIXELS) { "Image is too large" }
        val pixels = IntArray(bitmap.width * bitmap.height); bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val argb = JSONArray(); pixels.forEach { argb.put(it.toLong() and 0xffff_ffffL) }
        return JSONObject().put("title", title).put("width", bitmap.width).put("height", bitmap.height).put("argb", argb)
    }
}

@Composable
internal fun ImageHubPanel(session: EvenRealities?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot = session?.snapshot?.collectAsState()?.value
    val ready = snapshot?.links?.any { it.role == DeviceRole.G2_RIGHT && it.phase == LinkPhase.READY } == true
    var title by remember { mutableStateOf("EvenRealities") }
    var body by remember { mutableStateOf("Hello from EvenRealities") }
    var menu by remember { mutableStateOf("Translate\nNote\nQuicklist\nEven AI") }
    var interval by remember { mutableStateOf("200") }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            try { image = withContext(Dispatchers.IO) { HubImageInput.decode(context, uri) }; status = "Image selected." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Could not decode image." }
            finally { loading = false }
        }
    }
    fun send(action: String, body: JSONObject = JSONObject().put("title", title)) {
        if (session == null) return
        scope.launch {
            try { session.submitAction(action, body.toString()); status = "Request queued; progress below reflects acknowledgments." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Image request failed." }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Image preview", style = MaterialTheme.typography.titleLarge)
        Text(if (snapshot?.hubPageOpen == true) "Page open" else "Page closed")
        if (snapshot != null) Text("${snapshot.hubFragmentsSent}/${snapshot.hubFragmentsTotal} acknowledged fragments · ${snapshot.hubBytesSent} bytes")
        session?.glassFeatures?.collectAsState()?.value?.let { HubReport(it.hub, it.image) }
        snapshot?.hubError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedTextField(title, { title = it }, label = { Text("Page title") }, modifier = Modifier.fillMaxWidth())
        image?.let { Image(it.asImageBitmap(), contentDescription = "Selected image preview", modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)); Text("${it.width} × ${it.height} pixels", Modifier.testTag("image-hub-size"), style = MaterialTheme.typography.bodySmall) }
        ActionConstraint("action.glassapps.g2-even-hub-show-bitmap")
        OutlinedButton(enabled = !loading, onClick = { picker.launch(arrayOf("image/*")) }) { Text("Choose image") }
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-even-hub-show-bitmap"), enabled = ready && !loading && image != null && snapshot?.hubImageActive != true, onClick = {
            val selected = image ?: return@OutlinedButton
            scope.launch {
                loading = true
                try {
                    val body = withContext(Dispatchers.Default) { HubImageInput.payload(selected, title) }
                    session?.submitAction("action.glassapps.g2-even-hub-show-bitmap", body.toString())
                    status = "Image request queued; progress reflects acknowledgments."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { status = e.message ?: "Could not send image." }
                finally { loading = false }
            }
        }) { Text("Show selected image") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-even-hub-show-sample-image"), enabled = ready && snapshot?.hubImageActive != true, onClick = { send("action.glassapps.g2-even-hub-show-sample-image") }) { Text("Sample") }
            OutlinedButton(enabled = ready && snapshot?.hubImageActive != true, onClick = { send("action.glassapps.g2-even-hub-show-bitmap", HubImageInput.fixture()) }) { Text("Test pattern") }
            OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-even-hub-rebuild-image"), enabled = ready && snapshot?.hubPageOpen == true && snapshot.hubImageActive != true, onClick = { send("action.glassapps.g2-even-hub-rebuild-image") }) { Text("Refresh") }
        }
        Row {
            OutlinedButton(enabled = ready && snapshot?.hubImageActive == true, onClick = { send("action.glassapps.g2-even-hub-cancel-image") }) { Text("Cancel image") }
            TextButton(modifier = Modifier.testTag("action-console-g2-even-hub-close"), enabled = ready && snapshot?.hubPageOpen == true, onClick = { send("action.console.g2-even-hub-close", JSONObject()) }) { Text("Close page") }
        }
        OutlinedTextField(body, { body = it }, label = { Text("Page text") }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(modifier = Modifier.testTag("action-console-g2-even-hub-show"), enabled = ready && title.isNotBlank() && body.isNotBlank(), onClick = { send("action.console.g2-even-hub-show", JSONObject().put("title", title).put("body", body)) }) { Text("Show text page") }
        Text("Motion and menu", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(interval, { interval = it }, label = { Text("IMU interval (100–1000 ms)") }, singleLine = true)
        Row {
            listOf(true to "Enable IMU", false to "Disable IMU").forEach { (enabled, label) -> TextButton(modifier = Modifier.testTag(if (enabled) "action-glassapps-g2-even-hub-set-imu" else "action-glassapps-g2-even-hub-set-imu-off"), enabled = ready && interval.toLongOrNull() in 100L..1000L, onClick = { send("action.glassapps.g2-even-hub-set-imu", JSONObject().put("enabled", enabled).put("intervalMs", interval.toLong())) }) { Text(label) } }
        }
        OutlinedTextField(menu, { menu = it }, label = { Text("Menu items, one per line") }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(modifier = Modifier.testTag("action-glassapps-g2-even-hub-show-menu"), enabled = ready && menu.lineSequence().any { it.isNotBlank() }, onClick = {
            val items = JSONArray(); menu.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(10).forEachIndexed { i, name -> items.put(JSONObject().put("name", name).put("itemId", i + 1)) }
            send("action.glassapps.g2-even-hub-show-menu", JSONObject().put("title", title).put("items", items))
        }) { Text("Show menu") }
        if (status.isNotBlank()) Text(status)
    }
}
