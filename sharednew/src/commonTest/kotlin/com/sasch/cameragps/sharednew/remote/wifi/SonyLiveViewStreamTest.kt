package com.sasch.cameragps.sharednew.remote.wifi

import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SonyLiveViewStreamTest : WifiLoggingTest() {
    private class Camera : PtpIpCommandTransport {
        val events = TestEventConnection()
        val responses = Channel<PtpIpPacket>(Channel.UNLIMITED)
        val controls = mutableListOf<Pair<Int, Int>>()
        var code = 0
        var rejectEnable = false
        override suspend fun send(packet: PtpIpPacket) {
            if (packet.type == 6) code = (packet.body[10].toInt() and 0xff) or
                ((packet.body[11].toInt() and 0xff) shl 8)
            if (packet.type == 12) {
                val value = packet.body[4].toInt()
                controls += code to value
                val response = if (rejectEnable && code == 0xd313 && value == 2) 0x2019 else 0x2001
                responses.trySend(PtpIpPacket(7, byteArrayOf(response.toByte(), (response ushr 8).toByte()) +
                    packet.body.copyOfRange(0, 4)))
            }
        }
        override suspend fun receive() = responses.receive()
    }

    private class Stream : SonyLiveViewByteStream {
        val chunks = Channel<ByteArray>(Channel.UNLIMITED)
        var closed = false
        override suspend fun read() = chunks.receiveCatching().getOrNull()
        override suspend fun close() { closed = true }
        fun frame() {
            val jpeg = testJpeg()
            chunks.trySend(byteArrayOf(16, 0, 0, 0, (jpeg.size + 34).toByte(), 0, 0, 0) +
                ByteArray(8) + jpeg + ByteArray(34))
        }
    }

    private class Fixture(
        scope: TestScope,
        version: String? = "4.00",
        controls: Set<Int> = setOf(0xd312, 0xd313),
        http: SonyLiveViewHttpTransport,
    ) {
        val camera = Camera()
        val queue = PtpIpCommandQueue(camera, scope.backgroundScope)
        val monitor = PtpIpEventMonitor(camera.events, scope.backgroundScope)
        val preview = SonyLiveViewStream(queue, SonyPtpInitializationResult.Ready(version, 310,
            SonyExtendedDeviceInfo(300, emptySet(), controls),
            PtpDeviceInfo(if (controls.isEmpty()) emptySet() else setOf(SonyPtpOperation.SDIO_CONTROL_DEVICE)), null), monitor, http,
            StandardTestDispatcher(scope.testScheduler))
        fun close() { queue.close(); monitor.close() }
    }

    private val endpoint = SonyLiveViewEndpoint.fromUrl("http://127.0.0.1/live", "127.0.0.1")

    @Test
    fun legacySessionsStreamWithoutEnableCommandsEvenWhenAdvertised() = runTest {
        for (version in listOf(null, "3.00")) {
            for (controls in listOf(emptySet(), setOf(0xd312, 0xd313))) {
                val stream = Stream().apply { frame() }
                val fixture = Fixture(this, version, controls) { stream }
                assertContentEquals(testJpeg(), fixture.preview.frames(endpoint).first().imageBytes)
                assertTrue(stream.closed)
                assertTrue(fixture.camera.controls.isEmpty())
                fixture.close()
            }
        }
    }

    @Test
    fun modernSessionWithoutEnableControlDoesNotFallBackToLegacyStartup() = runTest {
        var opens = 0
        val fixture = Fixture(this, controls = emptySet()) { opens++; Stream() }
        assertFailsWith<IllegalArgumentException> { fixture.preview.frames(endpoint).first() }
        assertEquals(0, opens)
        assertTrue(fixture.camera.controls.isEmpty())
        fixture.close()
    }

    @Test
    fun legacyCancellationAndEventLossCloseStreamWithoutDisableCommands() = runTest {
        for (eventLoss in listOf(false, true)) {
            val stream = Stream()
            val fixture = Fixture(this, version = "3.00", controls = emptySet()) { stream }
            val reading = async { runCatching { fixture.preview.frames(endpoint).first() } }
            runCurrent()
            if (eventLoss) fixture.camera.events.close() else reading.cancel()
            runCurrent()
            reading.join()
            if (eventLoss) assertTrue(reading.await().isFailure)
            assertTrue(stream.closed)
            assertTrue(fixture.camera.controls.isEmpty())
            fixture.close()
        }
    }

    @Test
    fun retriesOnlyHttpAndReleasesControlsAfterReceivingFrame() = runTest {
        val stream = Stream().apply { frame() }
        var attempts = 0
        val fixture = Fixture(this) {
            attempts++
            if (attempts == 1) throw SonyLiveViewHttpStatus(503)
            stream
        }
        val frame = fixture.preview.frames(endpoint).first()
        assertContentEquals(testJpeg(), frame.imageBytes)
        assertEquals(2, attempts)
        assertTrue(stream.closed)
        assertEquals(listOf(0xd313 to 2, 0xd313 to 1), fixture.camera.controls)
        fixture.close()
    }

    @Test
    fun logsHttp503AndButtonReopenWithTheirStreamAndAttempt() = runTest {
        val messages = mutableListOf<String>()
        KmLogging.setLoggers(object : Logger {
            override fun verbose(tag: String, msg: String) = Unit
            override fun debug(tag: String, msg: String) = Unit
            override fun info(tag: String, msg: String) { messages += msg }
            override fun warn(tag: String, msg: String, t: Throwable?) = Unit
            override fun error(tag: String, msg: String, t: Throwable?) = Unit
            override fun isLoggingVerbose() = false
            override fun isLoggingDebug() = false
            override fun isLoggingInfo() = true
            override fun isLoggingWarning() = false
            override fun isLoggingError() = false
        })
        var opens = 0
        val fixture = Fixture(this) {
            if (++opens == 1) throw SonyLiveViewHttpStatus(503)
            Stream().apply { frame() }
        }
        fixture.preview.frames(endpoint, WifiLiveViewDiagnostics(17, LiveViewTrigger.Initial)).first()
        fixture.preview.frames(endpoint, WifiLiveViewDiagnostics(17, LiveViewTrigger.RetryButton)).first()
        val byStream = messages.filter { it.startsWith("Wi-Fi live view attempt=17 stream=") }
            .groupBy { it.substringAfter("stream=").substringBefore(' ') }.values.toList()
        assertEquals(2, byStream.size)
        assertTrue(byStream[0].any { it.endsWith("httpOpen=2 trigger=Http503Retry") })
        assertTrue(byStream[1].any { it.endsWith("httpOpen=1 trigger=RetryButton") })
        for (stream in byStream) {
            assertEquals(1, stream.count { " enable response=0x2001" in it })
            assertEquals(1, stream.count { " release response=0x2001" in it })
            assertTrue(stream.all { " elapsedMs=" in it && "http://" !in it && "127.0.0.1" !in it })
        }
        fixture.close()
    }

    @Test
    fun eventLossClosesHttpAndReleasesControls() = runTest {
        val stream = Stream()
        val fixture = Fixture(this) { stream }
        val outcome = async { runCatching { fixture.preview.frames(endpoint).first() } }
        runCurrent()
        fixture.camera.events.close()
        runCurrent()
        assertTrue(outcome.await().isFailure)
        assertTrue(stream.closed)
        assertEquals(listOf(0xd313 to 2, 0xd313 to 1), fixture.camera.controls)
        fixture.close()
    }

    @Test
    fun rejectedEnableDoesNotOpenHttpAndStillDisablesControls() = runTest {
        var opens = 0
        val fixture = Fixture(this) { opens++; Stream() }
        fixture.camera.rejectEnable = true
        assertFailsWith<IllegalStateException> { fixture.preview.frames(endpoint).first() }
        assertEquals(0, opens)
        assertEquals(listOf(0xd313 to 2, 0xd313 to 1), fixture.camera.controls)
        fixture.close()
    }

    @Test
    fun cancellationWhileWaitingForFrameCleansUpAndAllowsRestart() = runTest {
        val stream = Stream()
        val fixture = Fixture(this) { stream }
        val reading = async { fixture.preview.frames(endpoint).first() }
        runCurrent()
        reading.cancel()
        runCurrent()
        reading.join()
        assertTrue(stream.closed)
        stream.frame()
        assertEquals(640, fixture.preview.frames(endpoint).first().width)
        fixture.close()
    }

    @Test
    fun slowConsumerKeepsLatestFrameWithoutOverwritingDeliveredFrame() = runTest {
        val stream = Stream()
        val fixture = Fixture(this, version = "3.00", controls = emptySet()) { stream }
        val releaseConsumer = CompletableDeferred<Unit>()
        val firstReceived = CompletableDeferred<SonyLiveViewFrame>()
        val received = mutableListOf<SonyLiveViewFrame>()
        val collecting = async {
            fixture.preview.frames(endpoint).take(2).collect { frame ->
                received += frame
                if (received.size == 1) {
                    firstReceived.complete(frame)
                    releaseConsumer.await()
                }
            }
        }
        fun sendFrame(id: Int) {
            val jpeg = testJpeg().also { it[10] = id.toByte() }
            val metadata = byteArrayOf(id.toByte(), (id + 10).toByte())
            stream.chunks.trySend(byteArrayOf(16, 0, 0, 0, jpeg.size.toByte(), 0, 0, 0,
                (16 + jpeg.size).toByte(), 0, 0, 0, metadata.size.toByte(), 0, 0, 0) + jpeg + metadata)
        }
        sendFrame(1)
        runCurrent()
        val first = firstReceived.await()
        val firstImage = testJpeg().also { it[10] = 1 }
        val firstMetadata = byteArrayOf(1, 11)
        assertContentEquals(firstImage, first.imageBytes)
        assertContentEquals(firstMetadata, first.focalMetadata)
        for (id in 2..5) {
            sendFrame(id)
            runCurrent()
        }
        assertEquals(1, received.size)
        assertContentEquals(firstImage, first.imageBytes)
        assertContentEquals(firstMetadata, first.focalMetadata)
        releaseConsumer.complete(Unit)
        runCurrent()
        collecting.await()
        assertEquals(listOf(513, 517), received.map { it.width })
        assertContentEquals(testJpeg().also { it[10] = 5 }, received[1].imageBytes)
        assertContentEquals(byteArrayOf(5, 15), received[1].focalMetadata)
        assertContentEquals(firstImage, first.imageBytes)
        assertContentEquals(firstMetadata, first.focalMetadata)
        assertTrue(stream.closed)
        fixture.close()
    }

    @Test
    fun partialFrameCannotKeepPreviewAliveIndefinitely() = runTest {
        val stream = Stream().apply { chunks.trySend(byteArrayOf(16)) }
        val fixture = Fixture(this) { stream }
        val reading = async { runCatching { fixture.preview.frames(endpoint).first() } }
        runCurrent()
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(reading.await().isFailure)
        assertTrue(stream.closed)
        fixture.close()
    }
}
