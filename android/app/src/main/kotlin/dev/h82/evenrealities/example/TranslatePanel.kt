package dev.h82.evenrealities.example

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.h82.evenrealities.EvenRealities
import dev.h82.evenrealities.bindings.TranslationSnapshot
import dev.h82.evenrealities.bindings.localHubTranslate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val PAIRS = listOf("en-ja" to "English to Japanese", "en-zh" to "English to Chinese", "en-en" to "English to English")
/** Codes that the glasses use for a translation session. */
internal object TranslateControl { const val OPEN = 1; const val CLOSE = 2; const val PAUSE = 3; const val RESUME = 4 }

private fun targetLanguage(pair: String) = pair.substringAfter('-').trim().ifEmpty { "en" }

/** Uses the host model when it is on. Only an unavailable model falls back to the sample. */
internal suspend fun translateText(source: String, pair: String, host: HostInference?): InferenceAnswer {
    val target = targetLanguage(pair)
    val sample = { text: String -> localHubTranslate(text, target).dst }
    if (host == null) return InferenceAnswer(sample(source))
    return answerWithFallback(source, sample) { host.translate(source, target) }
}

@Composable
internal fun TranslatePanel(session: EvenRealities?) {
    val context = LocalContext.current
    val inference = remember { context.getSharedPreferences("inference", Context.MODE_PRIVATE) }
    val translation = session?.snapshot?.collectAsState()?.value?.translation
    TranslateContent(
        enabled = session != null, translation = translation,
        host = { InferencePreferences(inference).host() },
        capture = { captureGlassesSpeech(requireNotNull(session)) },
        send = { action, body -> session?.submitAction("action.glassapps.$action", body.toString()) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslateContent(
    enabled: Boolean, translation: TranslationSnapshot?, host: () -> HostInference?,
    capture: suspend () -> ByteArray, send: suspend (String, JSONObject) -> Unit,
) {
    val prefs = LocalContext.current.getSharedPreferences("translate", Context.MODE_PRIVATE)
    val scope = rememberCoroutineScope()
    var pair by remember { mutableStateOf(prefs.getString("pair", "en-ja").orEmpty()) }
    var source by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var useAudio by remember { mutableStateOf(prefs.getBoolean("use_audio", false)) }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }

    fun run(work: suspend () -> Unit) {
        job?.cancel()
        var started: Job? = null
        started = scope.launch {
            try { work() }
            catch (_: TimeoutCancellationException) { status = "No speech arrived from the glasses. Check both lenses and try again." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "Could not translate." }
            finally { if (job === started) job = null }
        }
        if (started.isActive) job = started
    }
    suspend fun deliver(text: String, client: HostInference?, translated: String = "") {
        val answer = if (translated.isNotBlank()) InferenceAnswer(translated) else translateText(text, pair, client)
        send("g2-translate-send-result", JSONObject().put("source", text).put("target", answer.text).put("endFlag", true))
        status = answer.fallback?.let { "$it A sample translation was sent." } ?: "Translation sent. The glasses do not confirm it."
    }
    fun control(command: Int, body: JSONObject = JSONObject()) =
        body.put("command", command).put("languagePair", pair).put("useAudio", useAudio)
    fun start() = run {
        val client = host()
        if (client == null) { status = ""; send("g2-translate-control", control(TranslateControl.OPEN).put("demo", true)); return@run }
        send("g2-translate-control", control(TranslateControl.OPEN).put("samples", JSONArray()))
        status = "Listening through the glasses…"
        val pcm = capture()
        status = "Translating…"
        val heard = client.transcribe(pcm, pair.substringBefore('-').trim())
        source = heard
        deliver(heard, client)
    }
    fun choose(value: String) {
        pair = value.trim().ifEmpty { "en-ja" }
        prefs.edit().putString("pair", pair).putBoolean("use_audio", useAudio).apply()
        status = "Language pair saved on this phone."
        if (enabled) run { send("g2-translate-set-language-pair", JSONObject().put("languagePair", pair).put("useAudio", useAudio).put("demo", host() == null)) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Translate", style = MaterialTheme.typography.titleLarge)
        translation?.let {
            InfoRow("Session", when { it.paused -> "Paused"; it.active -> "Active"; else -> "Not active" }, "translate-session", live = true)
            InfoRow("Original", it.lastSource ?: NOT_REPORTED, "translate-last-source")
            InfoRow("Translation", it.lastTarget ?: NOT_REPORTED, "translate-last-target")
            it.error?.let { error -> Text(error, Modifier.testTag("translate-error"), color = MaterialTheme.colorScheme.error) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PAIRS.forEach { (code, label) -> FilterChip(pair == code, { choose(code) }, { Text(label) }, Modifier.testTag("translate-pair-$code")) }
        }
        OutlinedTextField(pair, { pair = it }, label = { Text("Language pair") }, modifier = Modifier.fillMaxWidth().testTag("translate-pair"))
        OutlinedButton({ choose(pair) }, Modifier.testTag("action-glassapps-g2-translate-set-language-pair")) { Text("Save language pair") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Use glasses audio"); Switch(useAudio, { useAudio = it; prefs.edit().putBoolean("use_audio", it).apply() })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ start() }, Modifier.testTag("action-glassapps-g2-translate-control"), enabled = enabled && pair.isNotBlank()) { Text("Start") }
            listOf("Pause" to TranslateControl.PAUSE, "Resume" to TranslateControl.RESUME, "Stop" to TranslateControl.CLOSE).forEach { (label, command) ->
                TextButton({
                    if (command == TranslateControl.CLOSE) { job?.cancel(); status = "" }
                    scope.launch {
                        try { send("g2-translate-control", control(command)) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { status = e.message ?: "Could not control the translation." }
                    }
                }, Modifier.testTag("action-glassapps-g2-translate-control-$command"), enabled = enabled && pair.isNotBlank()) { Text(label) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "", 1 to "-mode-1").forEach { (mode, suffix) ->
                TextButton({ run { send("g2-translate-mode-switch", JSONObject().put("mode", mode)) } },
                    Modifier.testTag("action-glassapps-g2-translate-mode-switch$suffix"), enabled = enabled) { Text("Firmware mode code $mode") }
            }
        }
        OutlinedTextField(source, { source = it }, label = { Text("Original text") }, modifier = Modifier.fillMaxWidth().testTag("translate-source"))
        OutlinedTextField(target, { target = it }, label = { Text("Your translation (optional)") }, modifier = Modifier.fillMaxWidth().testTag("translate-target"))
        Button({ run { status = "Translating…"; deliver(source.trim(), host(), target.trim()) } },
            Modifier.testTag("action-glassapps-g2-translate-send-result"), enabled = enabled && source.isNotBlank()) { Text("Send translation") }
        if (status.isNotBlank()) InfoRow("Translation status", status, "translate-status", live = true)
        Text("With host-local inference on, text and glasses speech go to your host for translation. Otherwise the app sends sample translations.", style = MaterialTheme.typography.bodySmall)
    }
}
