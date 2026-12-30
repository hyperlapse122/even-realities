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
    val data = LinkedBlockingQueue<ByteArray>()
    val starts = AtomicInteger(); val stops = AtomicInteger(); val releases = AtomicInteger()
    override fun start() { starts.incrementAndGet() }
    override fun read(buffer: ByteArray): Int { val next = data.take(); next.copyInto(buffer); return next.size }
    override fun stop() { stops.incrementAndGet(); data.offer(byteArrayOf()) }
    override fun release() { releases.incrementAndGet() }
}
class PhoneMicrophoneTest {
    @Test fun providerIsNotCalledWhileRecordingAndReceivesStoppedPcm() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{\"text\":\"Phone question\"}"))
            server.enqueue(MockResponse().setBody("{\"text\":\"Answer to Phone question\"}")); server.start()
            val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input }); val host = HostInference(server.url("/").toString())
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
        val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input }); val glasses = GlassesMicCapture()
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
        val mic = PhoneMicrophone(this, { factories.incrementAndGet(); input }, dispatcher)
        try {
            mic.start(); mic.stop(); busy.countDown()
            withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
            assertEquals(0, factories.get()); assertEquals(0, input.releases.get()); assertTrue(mic.pcm().isEmpty())
        } finally { busy.countDown(); mic.close(); dispatcher.close() }
    }
    @Test fun permissionDenialAndNativeStartFailureAreTyped() = runBlocking {
        for ((exception, code) in listOf(SecurityException("private denial") to "permission_denied", IllegalStateException("private failure") to "unavailable")) {
            val mic = PhoneMicrophone(this, { throw exception })
            try {
                mic.start(); val state = withTimeout(5_000) { mic.state.first { it.errorCode == code && !it.starting } }
                assertFalse(state.running); assertFalse(state.error.orEmpty().contains("private"))
            } finally { mic.close() }
        }
    }
    @Test fun duplicateStartIsRejectedAndInterruptedReadReleasesRecorder() = runBlocking {
        val entered = CountDownLatch(1); val finish = CountDownLatch(1); val releases = AtomicInteger(); val starts = AtomicInteger()
        val input = object : PhonePcmInput {
            override fun start() { starts.incrementAndGet() }
            override fun read(buffer: ByteArray): Int { entered.countDown(); finish.await(); return -6 }
            override fun stop() { finish.countDown() }
            override fun release() { releases.incrementAndGet() }
        }
        val mic = PhoneMicrophone(this, { input })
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
            override fun start() { starts.incrementAndGet(); entered.countDown(); release.await() }
            override fun read(buffer: ByteArray): Int = error("Cancelled start must not read")
            override fun stop() { stops.incrementAndGet() }
            override fun release() { freed.incrementAndGet() }
        }
        val mic = PhoneMicrophone(this, { input })
        try {
            mic.start(); assertTrue(entered.await(5, TimeUnit.SECONDS)); assertTrue(mic.state.value.starting)
            mic.stop(); mic.start(); assertEquals("already_running", mic.state.value.errorCode)
            release.countDown(); withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
            assertEquals(1, starts.get()); assertEquals(1, stops.get()); assertEquals(1, freed.get()); assertNull(mic.stoppedPcmOrNull())
        } finally { release.countDown(); mic.close() }
    }
    @Test fun stopDuringRecorderCreationDoesNotStartTheLateRecorder() = runBlocking {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val input = FakePhoneInput()
        val mic = PhoneMicrophone(this, { entered.countDown(); release.await(); input })
        try {
            mic.start(); assertTrue(entered.await(5, TimeUnit.SECONDS)); mic.stop()
            release.countDown(); withTimeout(5000) { mic.state.first { !it.running && !it.starting } }
            assertEquals(0, input.starts.get()); assertEquals(1, input.releases.get()); assertTrue(mic.pcm().isEmpty())
        } finally { release.countDown(); mic.close() }
    }
    @Test fun closeStopsAndPermanentlyRejectsNewCaptures() = runBlocking {
        val input = FakePhoneInput(); val mic = PhoneMicrophone(this, { input })
        mic.start(); withTimeout(5_000) { mic.state.first { it.running } }
        mic.close(); withTimeout(5_000) { mic.state.first { !it.running && !it.starting } }
        mic.start(); assertEquals("disposed", mic.state.value.errorCode)
        assertEquals(1, input.starts.get()); assertEquals(1, input.releases.get()); assertTrue(mic.pcm().isEmpty())
    }
}
