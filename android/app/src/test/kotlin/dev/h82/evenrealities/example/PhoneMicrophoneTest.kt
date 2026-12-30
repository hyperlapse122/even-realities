package dev.h82.evenrealities.example

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject

private class FakePhoneInput : PhonePcmInput {
    lateinit var silence: () -> Unit
    @Volatile var lost = 0L
    val data = LinkedBlockingQueue<ByteArray>()
    val starts = AtomicInteger(); val stops = AtomicInteger(); val releases = AtomicInteger()
    override fun start(silenced: () -> Unit) { silence = silenced; starts.incrementAndGet() }
    override fun lostFrames(taken: Long) = lost.also { lost = 0 }
    override fun read(buffer: ByteArray): Int { val next = data.take(); next.copyInto(buffer); return next.size }
    override fun stop() { stops.incrementAndGet(); data.offer(byteArrayOf()) }
    override fun release() { releases.incrementAndGet() }
}
internal class FakePermission(var state: MicPermission = MicPermission.GRANTED, val answer: MicPermission = MicPermission.GRANTED) : MicPermissionGate {
    val calls = mutableListOf<String>()
    override suspend fun current(): MicPermission { calls += "current"; return state }
    override suspend fun request(): MicPermission { calls += "request"; state = answer; return answer }
}
class PhoneMicrophoneTest {
    private val permission = FakePermission()
    @Test fun providerIsNotCalledWhileRecordingAndReceivesStoppedPcm() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{\"text\":\"Phone question\"}"))
            server.enqueue(MockResponse().setBody("{\"text\":\"Answer to Phone question\"}")); server.start()
            val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input }, permission = permission); val host = HostInference(server.url("/").toString())
            try {
                mic.start(); input.data.put(byteArrayOf(1, 0, 2, 0))
                withTimeout(5000) { mic.state.first { it.retainedBytes == 4 } }
                assertNull(transcribeStoppedPhone(mic, host)); assertEquals(0, server.requestCount)
                mic.stop(); withTimeout(5000) { mic.state.first { !it.running && !it.starting } }
                val question = requireNotNull(transcribeStoppedPhone(mic, host))
                assertEquals("Answer to Phone question", host.answer(question))
                val request = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/transcribe", request.path)
                assertEquals("AQACAA==", JSONObject(request.body.readUtf8()).getString("pcm"))
                assertEquals("/generate", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
            } finally { mic.close() }
        }
    }
    @Test fun stoppedPhonePcmIsAvailableAndSeparateFromGlasses() = runBlocking {
        val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input }, permission = permission); val glasses = GlassesMicCapture()
        try {
            mic.start(); input.data.put(byteArrayOf(1, 0, 2, 0)); input.data.put(byteArrayOf(3, 0))
            withTimeout(5_000) { mic.state.first { it.retainedBytes == 6 } }
            assertNull(mic.stoppedPcmOrNull())
            assertTrue(glasses.pcm().isEmpty())
            glasses.record(byteArrayOf(0xcc.toByte(), 1), byteArrayOf(9, 0), 1)
            assertArrayEquals(byteArrayOf(9, 0), glasses.pcm())
            assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0), mic.pcm())
            mic.stop(); withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
            assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0), mic.stoppedPcmOrNull())
            assertEquals(1, input.releases.get())
        } finally { mic.close() }
        assertTrue(mic.pcm().isEmpty())
    }
    @Test fun stoppingBeforeWorkerStartsNeverCreatesRecorder() = runBlocking {
        val executor = Executors.newSingleThreadExecutor(); val busy = CountDownLatch(1); val started = CountDownLatch(1)
        executor.submit { started.countDown(); busy.await() }; assertTrue(started.await(5, TimeUnit.SECONDS))
        val dispatcher = executor.asCoroutineDispatcher(); val input = FakePhoneInput(); val factories = AtomicInteger()
        val mic = PhoneMicrophone(this, { factories.incrementAndGet(); input }, dispatcher, permission = permission)
        try {
            mic.start(); mic.stop(); busy.countDown()
            withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
            assertEquals(0, factories.get()); assertEquals(0, input.releases.get()); assertTrue(mic.pcm().isEmpty())
        } finally { busy.countDown(); mic.close(); dispatcher.close() }
    }
    @Test fun permissionDenialAndNativeStartFailureAreTyped() = runBlocking {
        for ((exception, code) in listOf(SecurityException("private denial") to "permission_denied", IllegalStateException("private failure") to "unavailable")) {
            val mic = PhoneMicrophone(this, { throw exception }, permission = permission)
            try {
                mic.start(); val state = withTimeout(5_000) { mic.state.first { it.errorCode == code && !it.starting } }
                assertFalse(state.running); assertFalse(state.error.orEmpty().contains("private"))
            } finally { mic.close() }
        }
    }
    @Test fun duplicateStartIsRejectedAndInterruptedReadReleasesRecorder() = runBlocking {
        val entered = CountDownLatch(1); val finish = CountDownLatch(1); val releases = AtomicInteger(); val starts = AtomicInteger()
        val input = object : PhonePcmInput {
            override fun start(silenced: () -> Unit) { starts.incrementAndGet() }
            override fun read(buffer: ByteArray): Int { entered.countDown(); finish.await(); return -6 }
            override fun stop() { finish.countDown() }
            override fun release() { releases.incrementAndGet() }
        }
        val mic = PhoneMicrophone(this, { input }, permission = permission)
        try {
            mic.start(); assertTrue(entered.await(5, TimeUnit.SECONDS)); mic.start()
            assertEquals("already_running", mic.state.value.errorCode); assertEquals(1, starts.get())
            finish.countDown(); val state = withTimeout(5_000) { mic.state.first { it.errorCode == "interrupted" && !it.running } }
            assertEquals("Phone microphone capture was interrupted.", state.error); assertEquals(1, releases.get())
        } finally { finish.countDown(); mic.close() }
    }
    @Test fun stopWhileNativeStartIsPendingReleasesLateRecorderAndRejectsRestart() = runBlocking {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val starts = AtomicInteger(); val stops = AtomicInteger(); val freed = AtomicInteger()
        val input = object : PhonePcmInput {
            override fun start(silenced: () -> Unit) { starts.incrementAndGet(); entered.countDown(); release.await() }
            override fun read(buffer: ByteArray): Int = error("Cancelled start must not read")
            override fun stop() { stops.incrementAndGet() }
            override fun release() { freed.incrementAndGet() }
        }
        val mic = PhoneMicrophone(this, { input }, permission = permission)
        try {
            mic.start(); assertTrue(entered.await(5, TimeUnit.SECONDS)); assertTrue(mic.state.value.starting)
            mic.stop(); mic.start(); assertEquals("already_running", mic.state.value.errorCode)
            release.countDown(); withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
            assertEquals(1, starts.get()); assertEquals(1, stops.get()); assertEquals(1, freed.get()); assertNull(mic.stoppedPcmOrNull())
        } finally { release.countDown(); mic.close() }
    }
    @Test fun stopDuringRecorderCreationDoesNotStartTheLateRecorder() = runBlocking {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val input = FakePhoneInput()
        val mic = PhoneMicrophone(this, { entered.countDown(); release.await(); input }, permission = permission)
        try {
            mic.start(); assertTrue(entered.await(5, TimeUnit.SECONDS)); mic.stop()
            release.countDown(); withTimeout(5000) { mic.state.first { !it.running && !it.starting } }
            assertEquals(0, input.starts.get()); assertEquals(1, input.releases.get()); assertTrue(mic.pcm().isEmpty())
        } finally { release.countDown(); mic.close() }
    }
    @Test fun closeStopsAndPermanentlyRejectsNewCaptures() = runBlocking {
        val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input }, permission = permission)
        mic.start(); withTimeout(5_000) { mic.state.first { it.running } }
        mic.close(); withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
        mic.start(); assertEquals("disposed", mic.state.value.errorCode)
        assertEquals(1, input.starts.get()); assertEquals(1, input.releases.get()); assertTrue(mic.pcm().isEmpty())
    }
    @Test fun systemSilencingEndsTheCaptureAsInterruptedAndKeepsTheAudioSoFar() = runBlocking {
        val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input }, permission = permission)
        try {
            mic.start(); input.data.put(byteArrayOf(1, 0))
            withTimeout(5_000) { mic.state.first { it.retainedBytes == 2 } }
            input.silence()
            val state = withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
            assertEquals("interrupted", state.errorCode); assertEquals(1, input.releases.get())
            assertArrayEquals(byteArrayOf(1, 0), mic.stoppedPcmOrNull())
            mic.start(); withTimeout(5_000) { mic.state.first { it.running } }
            assertNull(mic.state.value.errorCode); assertEquals(0, mic.state.value.chunks)
        } finally { mic.close() }
    }
    @Test fun countsEachGapWhereTheSystemDroppedAudio() = runBlocking {
        val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input }, permission = permission)
        try {
            mic.start(); input.data.put(byteArrayOf(1, 0)); withTimeout(5_000) { mic.state.first { it.chunks == 1L } }
            assertEquals(0, mic.state.value.gaps)
            input.lost = 800; input.data.put(byteArrayOf(2, 0)); withTimeout(5_000) { mic.state.first { it.chunks == 2L } }
            input.data.put(byteArrayOf(3, 0)); withTimeout(5_000) { mic.state.first { it.chunks == 3L } }
            assertEquals(1, mic.state.value.gaps)
        } finally { mic.close() }
    }

    @Test fun asksOnceAndKeepsPhoneAudioApartFromTheGlasses() = runBlocking {
        val ask = FakePermission(MicPermission.UNDETERMINED); val input = FakePhoneInput(); val glasses = GlassesMicCapture()
        val mic = PhoneMicrophone(this, { input }, permission = ask)
        try {
            assertNull(mic.state.value.permission)
            mic.start(); input.data.put(byteArrayOf(1, 0, 2, 0)); input.data.put(byteArrayOf(3, 0))
            val state = withTimeout(5_000) { mic.state.first { it.totalBytes == 6L } }
            assertEquals(listOf("current", "request"), ask.calls); assertEquals(1, input.starts.get())
            assertTrue(state.running); assertEquals(MicPermission.GRANTED, state.permission); assertNull(state.error); assertEquals(2L, state.chunks)
            assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0), mic.pcm())
            assertEquals(0L, glasses.snapshot().pcmBytes); assertEquals(0, glasses.pcm().size)
            mic.stop(); withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
            assertEquals(1, input.releases.get())
            mic.start(); withTimeout(5_000) { mic.state.first { it.running } }
            assertEquals(listOf("current", "request", "current"), ask.calls)
        } finally { mic.close() }
    }
    @Test fun denialNeverCreatesARecorderAndDropsTheOldRecording() = runBlocking {
        val denied = FakePermission(MicPermission.DENIED); val created = AtomicInteger()
        val mic = PhoneMicrophone(this, { created.incrementAndGet(); FakePhoneInput() }, permission = denied)
        try {
            mic.start(); val state = withTimeout(5_000) { mic.state.first { it.errorCode != null && !it.starting } }
            assertEquals(listOf("current"), denied.calls); assertEquals(0, created.get())
            assertEquals("permission_denied", state.errorCode); assertEquals(MicPermission.DENIED, state.permission); assertFalse(state.running)
            assertNull(mic.stoppedPcmOrNull())
        } finally { mic.close() }
        val refused = FakePermission(MicPermission.UNDETERMINED, MicPermission.DENIED)
        val second = PhoneMicrophone(this, { created.incrementAndGet(); FakePhoneInput() }, permission = refused)
        try {
            second.start(); withTimeout(5_000) { second.state.first { it.errorCode == "permission_denied" && !it.starting } }
            assertEquals(listOf("current", "request"), refused.calls); assertEquals(0, created.get())
        } finally { second.close() }
    }
    @Test fun aPhoneWithoutAMicrophoneReportsItInsteadOfRecording() = runBlocking {
        val mic = PhoneMicrophone(this, { error("No recorder may be created") }, permission = permission, supported = false)
        try {
            assertFalse(mic.state.value.supported)
            mic.start()
            assertEquals("unavailable", mic.state.value.errorCode); assertFalse(mic.state.value.supported); assertFalse(mic.state.value.running)
            assertTrue(permission.calls.isEmpty())
            mic.stop(); assertFalse(mic.state.value.running)
        } finally { mic.close() }
    }
    @Test fun invalidNativeAudioEndsTheCaptureAsUnavailable() = runBlocking {
        val released = AtomicInteger()
        val mic = PhoneMicrophone(this, { object : PhonePcmInput {
            override fun start(silenced: () -> Unit) {}
            override fun read(buffer: ByteArray) = buffer.size + 1
            override fun stop() {}
            override fun release() { released.incrementAndGet() }
        } }, permission = permission)
        try {
            mic.start(); val state = withTimeout(5_000) { mic.state.first { it.errorCode == "unavailable" && !it.running } }
            assertEquals(0L, state.chunks); assertEquals(1, released.get())
        } finally { mic.close() }
    }
    @Test fun aFailingPermissionServiceIsUnavailable() = runBlocking {
        val mic = PhoneMicrophone(this, { error("No recorder may be created") }, permission = object : MicPermissionGate {
            override suspend fun current(): MicPermission = throw IllegalStateException("service down")
            override suspend fun request() = MicPermission.GRANTED
        })
        try { mic.start(); withTimeout(5_000) { mic.state.first { it.errorCode == "unavailable" && !it.starting } }; Unit } finally { mic.close() }
    }
    @Test fun androidPermissionStateDistinguishesNeverAskedFromDenied() {
        assertEquals(MicPermission.GRANTED, micPermission(granted = true, asked = false, canAskAgain = false))
        assertEquals(MicPermission.UNDETERMINED, micPermission(granted = false, asked = false, canAskAgain = false))
        assertEquals(MicPermission.UNDETERMINED, micPermission(granted = false, asked = true, canAskAgain = true))
        assertEquals(MicPermission.DENIED, micPermission(granted = false, asked = true, canAskAgain = false))
    }
}
