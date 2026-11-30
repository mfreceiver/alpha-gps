package com.sasch.cameragps.sharednew.remote.wifi

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.Logger
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationQueue
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony

@OptIn(ExperimentalCoroutinesApi::class)
class SonyWifiBootstrapTest {
    @BeforeTest
    fun silenceLogs() {
        KmLogging.setLoggers()
    }

    @AfterTest
    fun restoreLogs() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    private class RecordingLogger : Logger {
        val messages = mutableListOf<String>()
        override fun verbose(tag: String, msg: String) = Unit
        override fun debug(tag: String, msg: String) = Unit
        override fun info(tag: String, msg: String) { messages += msg }
        override fun warn(tag: String, msg: String, t: Throwable?) = Unit
        override fun error(tag: String, msg: String, t: Throwable?) = Unit
        override fun isLoggingVerbose() = false
        override fun isLoggingDebug() = false
        override fun isLoggingInfo() = true
        override fun isLoggingWarning() = true
        override fun isLoggingError() = true
    }

    private class FakeBle : WifiBootstrapBlePort {
        val operations = mutableListOf<BleOperation>()
        var connected = true
        var ssidReads = 0
        var hasBssid = true
        /** A characteristic the camera lacks; null when it has every one the bootstrap knows. */
        var absent: String? = null
        /** The Wi-Fi start write (and only it) is refused. */
        var refuseStart = false
        val statuses = ArrayDeque<ByteArray>()
        var fallbackStatus: ByteArray = byteArrayOf()
        var emptySsid = false

        /** Scripted SSID read answers, used before the default behaviour. */
        val ssidReplies = ArrayDeque<BleOperationResult>()
        var passwordReads = 0
        var delayPassword = false
        var password = "secret-pass"

        override fun isConnected(identifier: String) = connected
        override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
            characteristicUuid != absent && (hasBssid || characteristicUuid != Sony.WIFI_BSSID_UUID)

        override suspend fun execute(identifier: String, operation: BleOperation): BleOperationResult {
            operations += operation
            return when (operation) {
                is BleOperation.Read -> when (operation.characteristicUuid) {
                    Sony.CAMERA_STATUS_UUID -> BleOperationResult.Success(statuses.removeFirstOrNull() ?: fallbackStatus)
                    Sony.WIFI_SSID_UUID -> {
                        ssidReads++
                        if (ssidReplies.isNotEmpty()) ssidReplies.removeFirst()
                        else if (emptySsid || ssidReads == 1) BleOperationResult.Failure(BleOperationStatus.Failure)
                        else BleOperationResult.Success(byteArrayOf(3, 0, 0) + "DIRECT-A6700".encodeToByteArray())
                    }
                    Sony.WIFI_PASSWORD_UUID -> {
                        passwordReads++
                        BleOperationResult.Success(if (delayPassword && passwordReads == 1) byteArrayOf()
                            else byteArrayOf(3, 0, 0) + password.encodeToByteArray())
                    }
                    Sony.WIFI_BSSID_UUID -> BleOperationResult.Success("01:02:03:04:05:06".encodeToByteArray())
                    else -> error("Unexpected read")
                }
                is BleOperation.Write -> if (refuseStart) BleOperationResult.Failure(BleOperationStatus.Failure)
                else BleOperationResult.Success()
                else -> BleOperationResult.Success()
            }
        }
    }

    @Test
    fun bootsThroughGattQueueAndKeepsCredentialsOutOfDiagnostics() = runTest {
        val ble = FakeBle()
        val credentials = SonyWifiBootstrap(ble, credentialPollMs = 10).prepare("camera")!!
        assertEquals("DIRECT-A6700", credentials.ssid)
        assertEquals("secret-pass", credentials.password)
        assertEquals("01:02:03:04:05:06", credentials.bssid)
        assertFalse(credentials.toString().contains(credentials.password))
        assertEquals(listOf(
            Sony.CAMERA_STATUS_UUID, Sony.CAMERA_STATUS_UUID, Sony.WIFI_ON_UUID, Sony.CAMERA_STATUS_UUID,
            Sony.WIFI_SSID_UUID, Sony.WIFI_SSID_UUID, Sony.WIFI_PASSWORD_UUID, Sony.WIFI_BSSID_UUID,
        ), ble.operations.map { when (it) {
            is BleOperation.Read -> it.characteristicUuid
            is BleOperation.Write -> it.characteristicUuid
            is BleOperation.Subscribe -> it.characteristicUuid
            BleOperation.DiscoverServices -> "discover"
            is BleOperation.RequestMtu -> "mtu"
        } })
        assertContentEquals(Sony.WIFI_ON_COMMAND, (ble.operations[2] as BleOperation.Write).value)
    }

    @Test
    fun alreadyOnReadsCredentialsWithoutStartingAgain() = runTest {
        val ble = FakeBle().apply {
            statuses.add(byteArrayOf(4, 0, 1, 2, 0))
            ssidReads = 1
        }
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        val credentials = SonyWifiBootstrap(ble).prepare("camera")!!
        assertTrue(logger.messages.contains("Camera Wi-Fi status state=2 err=0"))
        assertTrue(logger.messages.contains("Camera Wi-Fi already on; skipping start command"))
        assertEquals("DIRECT-A6700", credentials.ssid)
        assertEquals("secret-pass", credentials.password)
        assertEquals("01:02:03:04:05:06", credentials.bssid)
        assertTrue(ble.operations.none { it is BleOperation.Write })
        assertEquals(1, ble.operations.filterIsInstance<BleOperation.Read>().count { it.characteristicUuid == Sony.CAMERA_STATUS_UUID })
    }

    @Test
    fun alreadyOnCredentialTimeoutIsUnavailable() = runTest {
        val ble = FakeBle().apply {
            statuses.add(byteArrayOf(4, 0, 1, 2, 0))
            emptySsid = true
        }
        val error = assertFailsWith<WifiRemoteConnectException> {
            SonyWifiBootstrap(ble, overallTimeoutMs = 100, credentialPollMs = 10).prepare("camera")
        }
        assertEquals(WifiRemoteFailure.CameraCredentialsUnavailable, error.failure)
        assertTrue(ble.operations.none { it is BleOperation.Write })
    }

    @Test
    fun missingOptionalBssidDoesNotFail() = runTest {
        val ble = FakeBle().apply { hasBssid = false; ssidReads = 1 }
        val credentials = SonyWifiBootstrap(ble).prepare("camera")!!
        assertNull(credentials.bssid)
    }

    @Test
    fun disconnectedCameraCannotStartBootstrap() = runTest {
        val ble = FakeBle().apply { connected = false }
        assertNull(SonyWifiBootstrap(ble).prepare("camera"))
        assertEquals(emptyList(), ble.operations)
    }

    @Test
    fun waitsForWifiStartupAndPasswordReadinessWithoutRepeatingStart() = runTest {
        val ble = FakeBle().apply {
            statuses.addAll(listOf(byteArrayOf(4, 0, 1, 0, 0), byteArrayOf(4, 0, 1, 1, 0), byteArrayOf(4, 0, 1, 1, 0), byteArrayOf(4, 0, 1, 2, 0)))
            delayPassword = true
        }
        val logger = RecordingLogger().also { KmLogging.setLoggers(it) }
        assertTrue(SonyWifiBootstrap(ble).prepare("camera") != null)
        assertEquals(listOf("Camera Wi-Fi status state=0 err=0", "Camera Wi-Fi status state=1 err=0", "Camera Wi-Fi status state=2 err=0"), logger.messages.filter { it.startsWith("Camera Wi-Fi status") })
        assertEquals(2, ble.passwordReads)
        assertEquals(1, ble.operations.filterIsInstance<BleOperation.Write>().size)
        val firstCredential = ble.operations.indexOfFirst { it is BleOperation.Read && it.characteristicUuid == Sony.WIFI_SSID_UUID }
        assertEquals(4, ble.operations.take(firstCredential).filterIsInstance<BleOperation.Read>().size)
    }

    private fun status(state: Int, error: Int = 0) = byteArrayOf(4, 0, 1, state.toByte(), error.toByte())

    @Test
    fun waitsForStoppingBeforeStarting() = runTest {
        val ble = FakeBle().apply { statuses.addAll(listOf(status(3), status(0), status(1), status(2))) }
        assertTrue(SonyWifiBootstrap(ble, credentialPollMs = 10, stoppingTimeoutMs = 100).prepare("camera") != null)
        assertEquals(1, ble.operations.filterIsInstance<BleOperation.Write>().size)
        val writeIndex = ble.operations.indexOfFirst { it is BleOperation.Write }
        assertEquals(2, ble.operations.take(writeIndex).filterIsInstance<BleOperation.Read>().size)
    }

    @Test
    fun retriesOnceWhenStoppingThenOffBeyondGrace() = runTest {
        val ble = FakeBle().apply { statuses.addAll(listOf(status(0), status(3), status(0), status(0), status(0), status(2))) }
        assertTrue(SonyWifiBootstrap(ble, credentialPollMs = 10, restartGraceMs = 30, nowMs = { testScheduler.currentTime }).prepare("camera") != null)
        assertEquals(2, ble.operations.filterIsInstance<BleOperation.Write>().size)
    }

    @Test
    fun startupWithinGraceDoesNotRetry() = runTest {
        val ble = FakeBle().apply { statuses.addAll(listOf(status(0), status(3), status(0), status(1), status(2))) }
        assertTrue(SonyWifiBootstrap(ble, credentialPollMs = 10, restartGraceMs = 30, nowMs = { testScheduler.currentTime }).prepare("camera") != null)
        assertEquals(1, ble.operations.filterIsInstance<BleOperation.Write>().size)
    }

    @Test
    fun stuckOffAfterRetryTimesOutWithoutThirdWrite() = runTest {
        val ble = FakeBle().apply { fallbackStatus = status(0) }
        val error = assertFailsWith<WifiRemoteConnectException> {
            SonyWifiBootstrap(ble, overallTimeoutMs = 100, credentialPollMs = 10, restartGraceMs = 30, nowMs = { testScheduler.currentTime }).prepare("camera")
        }
        assertEquals(WifiRemoteFailure.CameraCredentialsUnavailable, error.failure)
        assertEquals(2, ble.operations.filterIsInstance<BleOperation.Write>().size)
    }

    @Test
    fun cancellationDuringGraceNeverRetries() = runTest {
        val ble = FakeBle().apply { fallbackStatus = status(0) }
        val job = launch {
            SonyWifiBootstrap(ble, credentialPollMs = 10, restartGraceMs = 30, nowMs = { testScheduler.currentTime }).prepare("camera")
        }
        advanceTimeBy(20)
        job.cancel()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, ble.operations.filterIsInstance<BleOperation.Write>().size)
    }

    @Test
    fun stoppingCanBecomeAlreadyOnWithoutStart() = runTest {
        val ble = FakeBle().apply { statuses.addAll(listOf(status(3), status(2))) }
        assertTrue(SonyWifiBootstrap(ble, credentialPollMs = 10).prepare("camera") != null)
        assertTrue(ble.operations.none { it is BleOperation.Write })
    }

    @Test
    fun stoppingWaitTimeoutOrReadFailureNeverWrites() = runTest {
        val timedOut = FakeBle().apply { fallbackStatus = status(3) }
        assertNull(SonyWifiBootstrap(timedOut, credentialPollMs = 10, stoppingTimeoutMs = 30).prepare("camera"))
        assertTrue(timedOut.operations.none { it is BleOperation.Write })
        val failedRead = FakeBle().apply { statuses.add(status(3)) }
        assertNull(SonyWifiBootstrap(failedRead, credentialPollMs = 10).prepare("camera"))
        assertTrue(failedRead.operations.none { it is BleOperation.Write })
    }

    @Test
    fun boundedCredentialFailureAndCancellationNeverRepeatWifiStart() = runTest {
        val ble = FakeBle().apply { emptySsid = true }
        val error = assertFailsWith<WifiRemoteConnectException> {
            SonyWifiBootstrap(ble, overallTimeoutMs = 100, credentialPollMs = 10).prepare("camera")
        }
        assertEquals(WifiRemoteFailure.CameraCredentialsUnavailable, error.failure)
        assertEquals(1, ble.operations.filterIsInstance<BleOperation.Write>().size)
        ble.operations.clear()
        val job = launch { SonyWifiBootstrap(ble).prepare("camera") }
        runCurrent()
        job.cancel()
        runCurrent()
        assertEquals(1, ble.operations.filterIsInstance<BleOperation.Write>().size)
    }

    /** The `key=value` pairs of a preparation summary, without its fixed head. */
    private fun fields(line: String): Map<String, String> =
        line.split(" ").drop(3).associate { it.substringBefore("=") to it.substringAfter("=") }

    private val summaryKeys = setOf(
        "attempt", "end", "stage", "mtuRequest", "mtuResult", "cc06ReadFailures", "cc06ParseFailures",
        "cc07ReadFailures", "cc07ParseFailures", "cachedMtu", "total",
    )

    @Test
    fun rejectedReadAndMalformedValueCountSeparately() = runTest {
        val ble = FakeBle().apply {
            ssidReplies.addAll(listOf(
                BleOperationResult.Failure(BleOperationStatus.Failure), // the read itself was refused
                BleOperationResult.Success(byteArrayOf()), // read fine, payload unusable
            ))
        }
        val lines = mutableListOf<String>()
        val credentials = SonyWifiBootstrap(ble, credentialPollMs = 10, summarySink = lines::add).prepare("camera")!!
        assertEquals("DIRECT-A6700", credentials.ssid)
        assertEquals(3, ble.ssidReads)
        assertEquals(1, lines.size)
        assertTrue(lines.single().startsWith("Wi-Fi prepare summary attempt="))
        assertEquals(summaryKeys, fields(lines.single()).keys)
        assertEquals(
            mapOf(
                "end" to "ready", "stage" to "bssid",
                "cc06ReadFailures" to "1", "cc06ParseFailures" to "1",
                "cc07ReadFailures" to "0", "cc07ParseFailures" to "0",
            ),
            fields(lines.single()).filterKeys { it in setOf("end", "stage", "cc06ReadFailures", "cc06ParseFailures", "cc07ReadFailures", "cc07ParseFailures") },
        )

        // A value that parses but is not a usable password is one more parse failure.
        val short = FakeBle().apply { password = "short" }
        val shortLines = mutableListOf<String>()
        val error = assertFailsWith<WifiRemoteConnectException> {
            SonyWifiBootstrap(short, summarySink = shortLines::add).prepare("camera")
        }
        assertEquals(WifiRemoteFailure.CameraCredentialsUnavailable, error.failure)
        assertEquals("credentialsUnavailable", fields(shortLines.single())["end"])
        assertEquals("password", fields(shortLines.single())["stage"])
        assertEquals("0", fields(shortLines.single())["cc07ReadFailures"])
        assertEquals("1", fields(shortLines.single())["cc07ParseFailures"])
    }

    @Test
    fun everyEarlyExitIsSealedOnceWithItsOwnCause() = runTest {
        suspend fun endOf(ble: FakeBle, stoppingTimeoutMs: Long = 10_000): Pair<String, String> {
            val lines = mutableListOf<String>()
            SonyWifiBootstrap(
                ble, credentialPollMs = 10, stoppingTimeoutMs = stoppingTimeoutMs, summarySink = lines::add,
            ).prepare("camera")
            assertEquals(1, lines.size, "one line per preparation")
            val line = fields(lines.single())
            return line.getValue("end") to line.getValue("stage")
        }

        // The link is already gone; a characteristic the bootstrap needs is missing; the camera's
        // Wi-Fi never finished stopping; the start command is refused. Each is its own outcome,
        // not the generic failure, and each is one line.
        assertEquals("linkLost" to "status", endOf(FakeBle().apply { connected = false }))
        assertEquals("unavailable" to "status", endOf(FakeBle().apply { absent = Sony.WIFI_SSID_UUID }))
        assertEquals("stopWaitFailed" to "status", endOf(FakeBle().apply { fallbackStatus = status(3) }, stoppingTimeoutMs = 30))
        assertEquals("startFailed" to "start", endOf(FakeBle().apply { refuseStart = true }))
    }

    /** A transport whose writes are answered and whose SSID read waits, so the link can drop mid-read. */
    private class QueueTransport : BlePeripheralTransport {
        private val channel = Channel<BleTransportEvent>(Channel.UNLIMITED)
        override val events = channel.receiveAsFlow()
        var connected = true

        /** The write is handed to the transport but never answered by the camera. */
        var holdWrites = false
        val writes = mutableListOf<String>()

        override fun isConnected(identifier: String) = connected

        // Without CC09 and CC0C the bootstrap writes the start command, then reads credentials.
        override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
            !characteristicUuid.equals(Sony.CAMERA_STATUS_UUID, true) &&
                !characteristicUuid.equals(Sony.WIFI_BSSID_UUID, true)

        override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) = true

        override fun initiateWrite(identifier: String, characteristicUuid: String, value: ByteArray): Boolean {
            writes += characteristicUuid
            if (!holdWrites) {
                channel.trySend(BleTransportEvent.CharacteristicWritten(identifier, characteristicUuid, BleOperationStatus.Success))
            }
            return true
        }

        override fun initiateRead(identifier: String, characteristicUuid: String): Boolean {
            if (characteristicUuid.equals(Sony.WIFI_SSID_UUID, true)) return true
            channel.trySend(
                BleTransportEvent.CharacteristicRead(identifier, characteristicUuid, byteArrayOf(), BleOperationStatus.Failure),
            )
            return true
        }

        override fun initiateSubscribe(identifier: String, characteristicUuid: String, enable: Boolean) = true
        override fun initiateDiscoverServices(identifier: String) = true

        fun emit(event: BleTransportEvent) {
            channel.trySend(event)
        }
    }

    @Test
    fun aPhysicalDisconnectWhileReadingCredentialsSealsLinkLostOnce() = runTest {
        // The real queue and a real Disconnected event: the lane hands the in-flight SSID read
        // back as Cancelled, and the bootstrap sees for itself that the link is gone.
        val transport = QueueTransport()
        val queue = BleOperationQueue(transport, backgroundScope)
        val port = object : WifiBootstrapBlePort {
            override fun isConnected(identifier: String) = transport.isConnected(identifier)
            override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
                transport.hasCharacteristic(identifier, characteristicUuid)

            override suspend fun execute(identifier: String, operation: BleOperation) =
                queue.execute(identifier, operation)
        }
        backgroundScope.launch { transport.events.collect { queue.onTransportEvent(it) } }
        runCurrent()
        val lines = mutableListOf<String>()
        val preparing = async {
            runCatching { SonyWifiBootstrap(port, credentialPollMs = 10, summarySink = lines::add).prepare("camera") }
        }
        runCurrent()
        assertEquals(listOf(Sony.WIFI_ON_UUID), transport.writes)

        transport.connected = false
        transport.emit(BleTransportEvent.Disconnected("camera", 133))
        advanceTimeBy(20)
        runCurrent()

        // The accepted start no longer reaches credentials, and the attempt ends as linkLost —
        // not as the caller's cancellation — in exactly one line.
        assertTrue(preparing.isCompleted)
        assertTrue(preparing.await().isFailure)
        assertEquals(1, lines.size)
        assertEquals("linkLost", fields(lines.single()).getValue("end"))
        assertEquals("ssid", fields(lines.single()).getValue("stage"))
    }

    @Test
    fun aPhysicalDisconnectWhileTheWifiStartWriteWaitsSealsStartFailedOnce() = runTest {
        // The same real queue and Disconnected event as above, but the link drops while the start
        // command's write is the operation in flight: the lane hands that write back as Cancelled,
        // so the start was never accepted and the stage ends as startFailed rather than linkLost.
        val transport = QueueTransport().apply { holdWrites = true }
        val queue = BleOperationQueue(transport, backgroundScope)
        val port = object : WifiBootstrapBlePort {
            override fun isConnected(identifier: String) = transport.isConnected(identifier)
            override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
                transport.hasCharacteristic(identifier, characteristicUuid)

            override suspend fun execute(identifier: String, operation: BleOperation) =
                queue.execute(identifier, operation)
        }
        backgroundScope.launch { transport.events.collect { queue.onTransportEvent(it) } }
        runCurrent()
        val lines = mutableListOf<String>()
        val preparing = async {
            runCatching { SonyWifiBootstrap(port, credentialPollMs = 10, summarySink = lines::add).prepare("camera") }
        }
        runCurrent()
        assertEquals(listOf(Sony.WIFI_ON_UUID), transport.writes)

        transport.connected = false
        transport.emit(BleTransportEvent.Disconnected("camera", 133))
        runCurrent()

        assertTrue(preparing.isCompleted)
        // The start was not accepted, so the attempt returns no credentials instead of throwing.
        assertNull(preparing.await().getOrNull())
        assertEquals(1, lines.size)
        assertEquals("startFailed", fields(lines.single()).getValue("end"))
        assertEquals("start", fields(lines.single()).getValue("stage"))
    }

    @Test
    fun timeoutDiffersFromCallerCancellation() = runTest {
        // The preparation's own budget: an initial read and 100 polls, still only one summary line.
        val slow = FakeBle().apply { fallbackStatus = status(1) }
        val slowLines = mutableListOf<String>()
        val error = assertFailsWith<WifiRemoteConnectException> {
            SonyWifiBootstrap(
                slow, overallTimeoutMs = 1_000, credentialPollMs = 10,
                nowMs = { testScheduler.currentTime }, summarySink = slowLines::add,
            ).prepare("camera")
        }
        assertEquals(WifiRemoteFailure.CameraCredentialsUnavailable, error.failure)
        // An initial read plus one poll every 10 ms; whether the last poll still runs is not fixed.
        assertTrue(
            slow.operations.count { it is BleOperation.Read && it.characteristicUuid == Sony.CAMERA_STATUS_UUID } in 100..102,
        )
        assertEquals(1, slowLines.size)
        assertEquals(
            mapOf("end" to "timeout", "stage" to "status", "total" to "1000ms"),
            fields(slowLines.single()).filterKeys { it in setOf("end", "stage", "total") },
        )

        // The caller's cancellation is rethrown and never reported as a timeout.
        val cancelled = FakeBle().apply { fallbackStatus = status(1) }
        val cancelledLines = mutableListOf<String>()
        var rethrown = false
        val job = launch {
            try {
                SonyWifiBootstrap(cancelled, credentialPollMs = 10, summarySink = cancelledLines::add).prepare("camera")
            } catch (cancellation: CancellationException) {
                rethrown = true
                throw cancellation
            }
        }
        advanceTimeBy(25)
        job.cancel()
        runCurrent()
        assertTrue(rethrown)
        assertEquals(1, cancelledLines.size)
        assertEquals("cancelled", fields(cancelledLines.single())["end"])

        // Only the caller's own record that the user asked to leave makes it a user cancellation.
        val user = FakeBle().apply { fallbackStatus = status(1) }
        val userLines = mutableListOf<String>()
        val left = launch {
            SonyWifiBootstrap(
                user, credentialPollMs = 10, summarySink = userLines::add, userCancelRequested = { true },
            ).prepare("camera")
        }
        advanceTimeBy(25)
        left.cancel()
        runCurrent()
        assertEquals("userCancelled", fields(userLines.single())["end"])
    }

    @Test
    fun summaryExcludesPayloadEvenOnFailure() = runTest {
        // The camera delivered its SSID and a password; the attempt still fails on the password's length.
        val ble = FakeBle().apply { password = "short"; ssidReads = 1 }
        val lines = mutableListOf<String>()
        assertFailsWith<WifiRemoteConnectException> {
            SonyWifiBootstrap(ble, nowMs = { testScheduler.currentTime }, summarySink = lines::add).prepare("camera")
        }
        assertEquals(1, lines.size)
        val line = lines.single()
        assertEquals(summaryKeys, fields(line).keys)
        assertEquals(
            mapOf(
                "mtuRequest" to "none", "mtuResult" to "skipped", "cachedMtu" to "unknown", "total" to "0ms",
                "cc06ReadFailures" to "0", "cc06ParseFailures" to "0", "cc07ReadFailures" to "0",
                "cc07ParseFailures" to "1",
            ),
            fields(line).filterKeys { it !in setOf("attempt", "end", "stage") },
        )
        // Neither the credentials, nor their lengths, nor any other payload or message is in the line.
        for (secret in listOf("DIRECT-A6700", "short", "01:02:03:04:05:06", "CameraWifiCredentials", "ByteArray")) {
            assertFalse(line.contains(secret), "summary leaked \"$secret\": $line")
        }

        // A failure before any credential was read: one line as well.
        val failing = FakeBle().apply {
            statuses.addAll(listOf(byteArrayOf(4, 0, 1, 0, 0), byteArrayOf(4, 0, 1, 0, 5)))
        }
        val failingLines = mutableListOf<String>()
        assertNull(SonyWifiBootstrap(failing, summarySink = failingLines::add).prepare("camera"))
        assertEquals(1, failingLines.size)
        // The start command was accepted; the camera's error surfaced while its status was polled.
        assertEquals("cameraError", fields(failingLines.single())["end"])
        assertEquals("status", fields(failingLines.single())["stage"])
    }

    @Test
    fun cameraErrorStopsBeforeReadingCredentials() = runTest {
        val ble = FakeBle().apply {
            statuses.addAll(listOf(byteArrayOf(4, 0, 1, 0, 0), byteArrayOf(4, 0, 1, 0, 5)))
        }
        assertNull(SonyWifiBootstrap(ble).prepare("camera"))
        assertEquals(0, ble.ssidReads)
    }
}
