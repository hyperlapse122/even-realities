package dev.h82.evenrealities.example

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class MicPermission { UNDETERMINED, GRANTED, DENIED }
internal interface MicPermissionGate {
    suspend fun current(): MicPermission
    /** Shows the system prompt. */
    suspend fun request(): MicPermission
}

internal data class PhoneMicState(val supported: Boolean = true, val permission: MicPermission? = null, val running: Boolean = false, val starting: Boolean = false, val chunks: Long = 0, val totalBytes: Long = 0, val retainedBytes: Int = 0, val gaps: Long = 0, val error: String? = null, val errorCode: String? = null)
internal interface PhonePcmInput {
    /** Audio frames that the system threw away, given how many the reader has taken or counted as lost. */
    fun lostFrames(taken: Long): Long = 0
    /** Calls [silenced] once when the system stops passing sound to this app. */
    fun start(silenced: () -> Unit)
    fun read(buffer: ByteArray): Int
    fun stop()
    fun release()
}
@SuppressLint("MissingPermission")
internal class AndroidPhonePcmInput(context: Context) : PhonePcmInput {
    private val recorder: AudioRecord
    private val audio = context.getSystemService(AudioManager::class.java)
    private var callback: AudioManager.AudioRecordingCallback? = null
    init {
        check(context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) { "This device has no microphone." }
        val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Phone microphone is unavailable." }
        val next = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minimum, 6400)).build()
        if (next.state != AudioRecord.STATE_INITIALIZED) { next.release(); error("Could not initialize the phone microphone.") }
        recorder = next
    }
    override fun start(silenced: () -> Unit) {
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Could not start the phone microphone." }
        if (Build.VERSION.SDK_INT < 29) return
        val session = recorder.audioSessionId
        val next = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                if (Build.VERSION.SDK_INT >= 29 && configs.any { it.clientAudioSessionId == session && it.isClientSilenced }) silenced()
            }
        }
        callback = next
        audio?.registerAudioRecordingCallback(next, Handler(Looper.getMainLooper()))
    }
    override fun lostFrames(taken: Long): Long {
        val stamp = AudioTimestamp()
        if (recorder.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) != AudioRecord.SUCCESS) return 0
        // Frames beyond the buffer were overwritten before anyone read them.
        return (stamp.framePosition - taken - recorder.bufferSizeInFrames).coerceAtLeast(0)
    }
    override fun read(buffer: ByteArray) = recorder.read(buffer, 0, buffer.size)
    override fun stop() { recorder.stop() }
    override fun release() {
        callback?.let { audio?.unregisterAudioRecordingCallback(it) }
        callback = null
        recorder.release()
    }
}

/** Native phone PCM is isolated from the glasses LC3 stream. */
internal class PhoneMicrophone(
    private val scope: CoroutineScope,
    private val input: () -> PhonePcmInput,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val permission: MicPermissionGate,
    supported: Boolean = true,
) : AutoCloseable {
    private val ring = PcmRing()
    private val mutable = MutableStateFlow(PhoneMicState(supported = supported))
    val state = mutable.asStateFlow()
    private var recorder: PhonePcmInput? = null
    private var job: Job? = null
    private var closed = false

    @Synchronized fun start() {
        if (closed) { mutable.value = mutable.value.copy(error = "Phone microphone is closed.", errorCode = "disposed"); return }
        if (job != null) { mutable.value = mutable.value.copy(error = "Phone microphone is already active.", errorCode = "already_running"); return }
        if (!mutable.value.supported) { mutable.value = PhoneMicState(supported = false, error = "This phone has no microphone.", errorCode = "unavailable"); return }
        ring.clear()
        mutable.value = PhoneMicState(starting = true)
        val running = scope.launch(dispatcher, start = CoroutineStart.LAZY) {
            val owner = requireNotNull(coroutineContext[Job])
            var active: PhonePcmInput? = null
            val silenced = AtomicBoolean()
            try {
                coroutineContext.ensureActive()
                var allowed = permission.current()
                if (allowed == MicPermission.UNDETERMINED) allowed = permission.request()
                coroutineContext.ensureActive()
                synchronized(this@PhoneMicrophone) { if (job === owner && !closed) mutable.value = mutable.value.copy(permission = allowed) }
                if (allowed != MicPermission.GRANTED) throw PhoneCaptureException("permission_denied", "")
                active = input()
                coroutineContext.ensureActive()
                val opened = active
                active.start { silenced.set(true); runCatching { opened.stop() } }
                coroutineContext.ensureActive()
                synchronized(this@PhoneMicrophone) {
                    if (job !== owner || closed) throw kotlinx.coroutines.CancellationException("Capture stopped")
                    recorder = active
                    mutable.value = mutable.value.copy(running = true, starting = false)
                }
                val buffer = ByteArray(3200)
                var taken = 0L
                while (isActive) {
                    val count = active.read(buffer)
                    if (!isActive) break
                    if (count < 0 || silenced.get()) throw PhoneCaptureException("interrupted", "Phone microphone capture was interrupted.")
                    if (count > buffer.size) throw PhoneCaptureException("unavailable", "Phone microphone returned invalid audio.")
                    taken += count / 2
                    val lost = active.lostFrames(taken)
                    taken += lost
                    if (count > 0) synchronized(this@PhoneMicrophone) {
                        if (job === owner && owner.isActive && !closed) {
                            ring.append(buffer.copyOf(count))
                            val old = mutable.value
                            mutable.value = old.copy(chunks = old.chunks + 1, totalBytes = old.totalBytes + count, retainedBytes = ring.size(),
                                gaps = old.gaps + if (lost > 0) 1 else 0)
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (coroutineContext[Job]?.isActive == true) synchronized(this@PhoneMicrophone) {
                    if (job === owner && !closed) {
                        val code = when (e) { is SecurityException -> "permission_denied"; is PhoneCaptureException -> e.code; else -> "unavailable" }
                        val message = when (code) { "permission_denied" -> "Phone microphone permission was denied."; "interrupted" -> "Phone microphone capture was interrupted."; else -> "Phone microphone is unavailable." }
                        mutable.value = mutable.value.copy(error = message, errorCode = code)
                    }
                }
            } finally {
                active?.let { runCatching { it.stop() }; runCatching { it.release() } }
            }
        }
        job = running
        running.invokeOnCompletion {
            synchronized(this@PhoneMicrophone) {
                if (job === running) { recorder = null; job = null; mutable.value = mutable.value.copy(running = false, starting = false) }
            }
        }
        running.start()
    }
    @Synchronized fun stop() { job?.cancel(); runCatching { recorder?.stop() } }
    fun pcm(): ByteArray = ring.snapshot()
    @Synchronized fun stoppedPcmOrNull(): ByteArray? = if (closed || job != null) null else ring.snapshot().takeIf { it.isNotEmpty() }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        job?.cancel(); runCatching { recorder?.stop() }
        ring.clear()
        mutable.value = mutable.value.copy(retainedBytes = 0)
    }
}

private class PhoneCaptureException(val code: String, message: String) : Exception(message)

/** Android reports "never asked" and "denied for good" the same way, so the app remembers that it asked. */
internal fun micPermission(granted: Boolean, asked: Boolean, canAskAgain: Boolean) = when {
    granted -> MicPermission.GRANTED
    asked && !canAskAgain -> MicPermission.DENIED
    else -> MicPermission.UNDETERMINED
}

@Composable
internal fun rememberMicPermissionGate(): MicPermissionGate {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val pending = remember { arrayOfNulls<CompletableDeferred<Boolean>>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { pending[0]?.complete(it) }
    return remember(context) {
        val prefs = context.getSharedPreferences("phone_microphone", Context.MODE_PRIVATE)
        object : MicPermissionGate {
            override suspend fun current() = micPermission(
                granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                asked = prefs.getBoolean("asked", false),
                canAskAgain = activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true)
            override suspend fun request(): MicPermission = withContext(Dispatchers.Main.immediate) {
                val answer = CompletableDeferred<Boolean>().also { pending[0] = it }
                launcher.launch(Manifest.permission.RECORD_AUDIO)
                val granted = answer.await()
                prefs.edit().putBoolean("asked", true).apply()
                if (granted) MicPermission.GRANTED else MicPermission.DENIED
            }
        }
    }
}
