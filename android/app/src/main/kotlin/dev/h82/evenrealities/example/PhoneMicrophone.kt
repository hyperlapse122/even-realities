package dev.h82.evenrealities.example

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class PhoneMicState(val running: Boolean = false, val starting: Boolean = false, val chunks: Long = 0, val totalBytes: Long = 0, val retainedBytes: Int = 0, val error: String? = null, val errorCode: String? = null)
internal interface PhonePcmInput {
    fun start()
    fun read(buffer: ByteArray): Int
    fun stop()
    fun release()
}
@SuppressLint("MissingPermission")
private class AndroidPhonePcmInput : PhonePcmInput {
    private val recorder: AudioRecord
    init {
        val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Phone microphone is unavailable." }
        val next = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minimum, 6400)).build()
        if (next.state != AudioRecord.STATE_INITIALIZED) { next.release(); error("Could not initialize the phone microphone.") }
        recorder = next
    }
    override fun start() {
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Could not start the phone microphone." }
    }
    override fun read(buffer: ByteArray) = recorder.read(buffer, 0, buffer.size)
    override fun stop() { recorder.stop() }
    override fun release() { recorder.release() }
}

/** Native phone PCM is isolated from the glasses LC3 stream. */
internal class PhoneMicrophone(
    private val scope: CoroutineScope,
    private val input: () -> PhonePcmInput = { AndroidPhonePcmInput() },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) : AutoCloseable {
    private val ring = PcmRing()
    private val mutable = MutableStateFlow(PhoneMicState())
    val state = mutable.asStateFlow()
    private var recorder: PhonePcmInput? = null
    private var job: Job? = null
    private var closed = false

    @Synchronized fun start() {
        if (closed) { mutable.value = mutable.value.copy(error = "Phone microphone is closed.", errorCode = "disposed"); return }
        if (job != null) { mutable.value = mutable.value.copy(error = "Phone microphone is already active.", errorCode = "already_running"); return }
        mutable.value = PhoneMicState(starting = true)
        val running = scope.launch(dispatcher, start = CoroutineStart.LAZY) {
            val owner = requireNotNull(coroutineContext[Job])
            var active: PhonePcmInput? = null
            try {
                coroutineContext.ensureActive()
                active = input()
                coroutineContext.ensureActive()
                active.start()
                coroutineContext.ensureActive()
                synchronized(this@PhoneMicrophone) {
                    if (job !== owner || closed) throw kotlinx.coroutines.CancellationException("Capture stopped")
                    recorder = active
                    ring.clear()
                    mutable.value = PhoneMicState(running = true)
                }
                val buffer = ByteArray(3200)
                while (isActive) {
                    val count = active.read(buffer)
                    if (!isActive) break
                    if (count < 0) throw PhoneCaptureException("interrupted", "Phone microphone capture was interrupted.")
                    if (count > buffer.size) throw PhoneCaptureException("unavailable", "Phone microphone returned invalid audio.")
                    if (count > 0) synchronized(this@PhoneMicrophone) {
                        if (job === owner && owner.isActive && !closed) {
                            ring.append(buffer.copyOf(count))
                            val old = mutable.value
                            mutable.value = old.copy(chunks = old.chunks + 1, totalBytes = old.totalBytes + count, retainedBytes = ring.size())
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
