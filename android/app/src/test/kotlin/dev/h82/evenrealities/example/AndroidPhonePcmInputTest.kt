package dev.h82.evenrealities.example

import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.util.ReflectionHelpers

/** The real AudioRecord adapter, with Robolectric in place of the audio hardware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPhonePcmInputTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private fun microphone(present: Boolean) = shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_MICROPHONE, present)

    @After fun clear() = ShadowAudioRecord.clearSource()

    @Test fun aPhoneWithoutAMicrophoneIsReportedAsUnavailable() = runBlocking {
        microphone(false)
        val mic = PhoneMicrophone(this, { AndroidPhonePcmInput(context) }, permission = FakePermission())
        mic.start()
        val state = withTimeout(5_000) { mic.state.first { it.error != null } }
        assertEquals("unavailable", state.errorCode)
        assertEquals(0, state.chunks)
        mic.close()
    }

    @Test fun recordsSpeechAudioAsSixteenKilohertzMonoAndKeepsTheBytes() = runBlocking {
        microphone(true)
        ShadowAudioRecord.setSourceProvider {
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                    byteArrayOf(1, 0, 2, 0).copyInto(audioData, offsetInBytes)
                    return 4
                }
            }
        }
        lateinit var input: AndroidPhonePcmInput
        val mic = PhoneMicrophone(this, { AndroidPhonePcmInput(context).also { input = it } }, permission = FakePermission())
        mic.start()
        withTimeout(5_000) { mic.state.first { it.retainedBytes >= 8 } }
        val recorder = ReflectionHelpers.getField<AudioRecord>(input, "recorder")
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, recorder.audioSource)
        assertEquals(16_000, recorder.sampleRate)
        assertEquals(1, recorder.channelCount)
        mic.stop()
        withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
        assertArrayEquals(byteArrayOf(1, 0, 2, 0, 1, 0, 2, 0), requireNotNull(mic.stoppedPcmOrNull()).copyOf(8))
        assertEquals("the recorder was released", AudioRecord.STATE_UNINITIALIZED, recorder.state)
        mic.close()
    }
}
