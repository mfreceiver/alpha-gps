package com.sasch.cameragps.sharednew.bluetooth.transport

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BleOperationQueueTest {
    @Test
    fun locationWriteTimeoutRetiresItsTokenButRefusalAndOtherWritesDoNot() = runTest {
        val transport = Transport(refused = "refused")
        val started = mutableListOf<BleOperationToken>()
        val queue = BleOperationQueue(transport, backgroundScope, operationTimeoutMs = 100,
            onOperationStarted = { _, _, token -> started += token })
        val refused = async { queue.execute("A", BleOperation.Write("refused", byteArrayOf(1))) }
        runCurrent()
        assertEquals(BleOperationResult.NotInitiated, refused.await())
        val other = async { queue.execute("A", BleOperation.Write("other", byteArrayOf(1))) }
        runCurrent()
        advanceTimeBy(101)
        runCurrent()
        assertEquals(BleOperationResult.Timeout, other.await())
        assertTrue(transport.retired.isEmpty())
        val location = async { queue.execute("A", BleOperation.Write(Sony.CHARACTERISTIC_UUID, byteArrayOf(1))) }
        runCurrent()
        advanceTimeBy(101)
        runCurrent()
        assertEquals(BleOperationResult.Timeout, location.await())
        assertEquals(listOf(started.last()), transport.retired)

        val refusingLocation = Transport(refused = Sony.CHARACTERISTIC_UUID)
        val otherQueue = BleOperationQueue(refusingLocation, backgroundScope, operationTimeoutMs = 100)
        val notStarted = async { otherQueue.execute("B", BleOperation.Write(Sony.CHARACTERISTIC_UUID, byteArrayOf(1))) }
        runCurrent()
        assertEquals(BleOperationResult.NotInitiated, notStarted.await())
        advanceTimeBy(101)
        runCurrent()
        assertTrue(refusingLocation.retired.isEmpty())
    }
    /** [refused] names a write the transport refuses to start; every other operation is accepted and never answered. */
    private class Transport(private val refused: String? = null) : TestBleTransport() {
        override val events = emptyFlow<BleTransportEvent>()
        val writes = mutableListOf<String>()
        val reads = mutableListOf<String>()
        val writeValues = mutableListOf<Pair<String, Byte>>()
        val retired = mutableListOf<BleOperationToken>()
        override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) {
            retired += token
        }
        var throwOnRead = false
        override fun isConnected(identifier: String) = true
        override fun hasCharacteristic(identifier: String, characteristicUuid: String) = true
        override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) =
            true
        override fun initiateWrite(identifier: String, characteristicUuid: String, value: ByteArray): Boolean {
            writes += characteristicUuid
            value.firstOrNull()?.let { writeValues += identifier to it }
            return characteristicUuid != refused
        }
        override fun initiateRead(identifier: String, characteristicUuid: String): Boolean {
            if (throwOnRead) error("platform rejected read")
            reads += characteristicUuid
            return true
        }

        override fun initiateSubscribe(identifier: String, characteristicUuid: String, enable: Boolean) = true
        override fun initiateDiscoverServices(identifier: String) = true
        override fun initiateMtuRequest(identifier: String, mtu: Int) = true
    }

    private fun BleOperationQueue.receiveFrom(transport: Transport, event: BleTransportEvent) =
        onTransportEvent(transport.correlate(event))

    @Test
    fun synchronousReadExceptionCompletesItsCallerAndBothLanesKeepWorking() = runTest {
        val transport = Transport().apply { throwOnRead = true }
        val queue = BleOperationQueue(transport, backgroundScope)
        val failed = async { queue.execute("A", BleOperation.Read("read")) }
        val next = async { queue.execute("A", BleOperation.Write("next", byteArrayOf(1))) }
        val other = async { queue.execute("B", BleOperation.Write("other", byteArrayOf(1))) }
        runCurrent()
        assertEquals(BleOperationResult.NotInitiated, failed.await())
        assertEquals(listOf("next", "other"), transport.writes)
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "next", BleOperationStatus.Success))
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("B", "other", BleOperationStatus.Success))
        assertEquals(BleOperationResult.Success(), next.await())
        assertEquals(BleOperationResult.Success(), other.await())
    }

    @Test
    fun workerExitSettlesCurrentAndParkedOperationsAndAllowsANewLane() = runTest {
        var failLane = true
        val transport = Transport()
        val queue = BleOperationQueue(transport, backgroundScope, shouldExecute = { _, _, _ ->
            check(!failLane)
            true
        })
        val current = async { queue.execute("A", BleOperation.Read("read")) }
        val parked = async { queue.execute("A", BleOperation.Read("parked")) }
        runCurrent()
        assertEquals(BleOperationResult.Cancelled, current.await())
        assertEquals(BleOperationResult.Cancelled, parked.await())

        failLane = false
        val next = async { queue.execute("A", BleOperation.Read("next")) }
        runCurrent()
        val bytes = byteArrayOf(1)
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicRead("A", "next", bytes, BleOperationStatus.Success))
        assertContentEquals(bytes, assertIs<BleOperationResult.Success>(next.await()).value)
    }

    @Test
    fun slowLocationLaneKeepsOnlyTheNewestParkedPacketAndDoesNotBlockAnotherCamera() = runTest {
        val transport = Transport()
        val finished = mutableListOf<BleOperationResult>()
        val queue = BleOperationQueue(transport, backgroundScope, onOperationFinished = { id, operation, result, _ ->
            if (id == "A" && operation is BleOperation.Write) finished += result
        })
        val gps = Sony.CHARACTERISTIC_UUID
        fun queueFix(id: String, value: Int, canSend: () -> Boolean = { true }) {
            assertTrue(queue.enqueueLatestLocation(id, BleOperation.Write(gps, byteArrayOf(value.toByte())), canSend))
        }

        queueFix("A", 0)
        runCurrent()
        queueFix("A", 1)
        val wifi = async { queue.execute("A", BleOperation.Read(Sony.CAMERA_STATUS_UUID)) }
        val wifiStatus = byteArrayOf(1)
        repeat(29) {
            queueFix("A", it + 2)
            advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS)
            runCurrent()
            if (testScheduler.currentTime == 30_000L) {
                queue.receiveFrom(transport, BleTransportEvent.CharacteristicRead(
                    "A", Sony.CAMERA_STATUS_UUID, wifiStatus, BleOperationStatus.Success,
                ))
                runCurrent()
                assertContentEquals(wifiStatus, assertIs<BleOperationResult.Success>(wifi.await()).value)
            }
        }
        queueFix("A", 31)
        // Earlier eligible writes timed out, but the control read entered the lane on time.
        // Settle the most recent in-flight write before verifying what survived in the slot.
        assertTrue(wifi.isCompleted)
        assertEquals(listOf(Sony.CAMERA_STATUS_UUID), transport.reads)
        assertTrue(transport.writeValues.count { it.first == "A" } < 15)
        queueFix("B", 80)
        runCurrent()
        assertEquals("B" to 80.toByte(), transport.writeValues.last())
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("B", gps, BleOperationStatus.Success))

        val count = transport.writeValues.size
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", gps, BleOperationStatus.Success))
        runCurrent()
        assertEquals(listOf("A" to 31.toByte()), transport.writeValues.drop(count))
        queueFix("A", 32) { false }
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", gps, BleOperationStatus.Success))
        runCurrent()
        assertEquals(count + 1, transport.writeValues.size)
        assertEquals(transport.writeValues.count { it.first == "A" }, finished.size)
        assertTrue(finished.all { it == BleOperationResult.Timeout || it == BleOperationResult.Success() })
    }

    @Test
    fun mtuTimeoutReleasesLaneAndLateCallbackDoesNotCompleteRead() = runTest {
        val transport = Transport()
        val queue = BleOperationQueue(transport, backgroundScope, mtuTimeoutMs = 1_250)
        val mtu = async { queue.execute("A", BleOperation.RequestMtu(517)) }
        runCurrent()
        // What the Wi-Fi bootstrap reads first once the lane is free: the camera's status.
        val read = async { queue.execute("A", BleOperation.Read(Sony.CAMERA_STATUS_UUID)) }
        advanceTimeBy(1_249)
        assertFalse(mtu.isCompleted)
        assertTrue(transport.reads.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertTrue(mtu.isCompleted)
        assertEquals(BleOperationResult.Timeout, mtu.await())
        assertEquals(listOf(Sony.CAMERA_STATUS_UUID), transport.reads)

        assertEquals(
            BleTransportRouting.None,
            queue.receiveFrom(transport, BleTransportEvent.MtuChanged("A", 185, BleOperationStatus.Success)),
        )
        runCurrent()
        assertFalse(read.isCompleted)

        val value = byteArrayOf(1, 2, 3)
        queue.receiveFrom(
            transport,
            BleTransportEvent.CharacteristicRead("A", Sony.CAMERA_STATUS_UUID, value, BleOperationStatus.Success)
        )
        runCurrent()
        assertTrue(read.isCompleted)
        assertContentEquals(value, assertIs<BleOperationResult.Success>(read.await()).value)
    }

    @Test
    fun mtuCallbackCompletesRequestWithSuccess() = runTest {
        val transport = Transport()
        val queue = BleOperationQueue(transport, backgroundScope)
        val operation = BleOperation.RequestMtu(517)
        val result = async { queue.execute("A", operation) }
        runCurrent()

        val matched = queue.receiveFrom(transport, BleTransportEvent.MtuChanged("A", 185, BleOperationStatus.Success))
        assertEquals(BleTransportRouting.Matched(operation), matched)
        runCurrent()
        assertTrue(result.isCompleted)
        assertEquals(BleOperationResult.Success(), result.await())
    }

    @Test
    fun aDuplicateCallbackMatchesNothingOnceTheOperationHasItsAnswer() = runTest {
        val transport = Transport()
        val queue = BleOperationQueue(transport, backgroundScope)
        val operation = BleOperation.Write("shared", byteArrayOf(1))
        val result = async { queue.execute("A", operation) }
        runCurrent()

        // The camera's answer, then a stale failure for the same characteristic delivered at
        // once: the lane has not yet woken up to retire the answered operation.
        assertEquals(
            BleTransportRouting.Matched(operation),
            queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "shared", BleOperationStatus.Success)),
        )
        // A repeat of the answer while the lane still holds the answered operation: told apart
        // from an event that matches nothing.
        assertEquals(
            BleTransportRouting.Duplicate(operation),
            queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "shared", BleOperationStatus.Failure)),
        )
        runCurrent()
        assertEquals(BleOperationResult.Success(), result.await())

        // Once the lane has moved on, the same late failure is just as unmatched.
        assertEquals(
            BleTransportRouting.None,
            queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "shared", BleOperationStatus.Failure)),
        )
    }

    @Test
    fun onlyTheCurrentRequiredOperationReceivesItsTerminalResult() = runTest {
        val transport = Transport()
        val reports = mutableListOf<Pair<BleOperationToken, BleOperationResult>>()
        val queue = BleOperationQueue(transport, backgroundScope, onOperationFinished = { _, _, result, token ->
            reports += token to result
        })
        val write = BleOperation.Write("shared", byteArrayOf(1))
        val first = async { queue.executeRequired("A", write, round = Any()) }
        runCurrent()
        val old = transport.started("A")
        queue.onTransportEvent(BleTransportEvent.Disconnected("A", null))
        assertEquals(BleOperationResult.Cancelled, first.await())

        val next = async { queue.executeRequired("A", write, round = Any()) }
        val other = async { queue.executeRequired("B", write, round = Any()) }
        runCurrent()
        val current = transport.started("A")
        val otherCamera = transport.started("B")
        val answer = BleTransportEvent.CharacteristicWritten("A", "shared", BleOperationStatus.Success)
        val sameUuidWrongKind = BleTransportEvent.CharacteristicRead("A", "shared", byteArrayOf(), BleOperationStatus.Success)
        for (invalid in listOf(
            answer,
            old.answer(answer),
            old.answer(answer.copy(characteristicUuid = "other")),
            current.answer(sameUuidWrongKind),
            otherCamera.answer(answer),
        )) {
            repeat(2) { assertEquals(BleTransportRouting.None, queue.onTransportEvent(invalid)) }
        }
        runCurrent()
        assertFalse(next.isCompleted)
        assertFalse(other.isCompleted)
        assertTrue(reports.isEmpty())

        val matched = current.answer(answer)
        assertIs<BleTransportRouting.Matched>(queue.onTransportEvent(matched))
        assertIs<BleTransportRouting.Duplicate>(queue.onTransportEvent(matched))
        assertEquals(BleOperationResult.Success(), next.await())
        assertFalse(other.isCompleted)
        queue.onTransportEvent(otherCamera.answer(answer.copy(identifier = "B")))
        assertEquals(BleOperationResult.Success(), other.await())
        assertEquals(listOf(current.token, otherCamera.token), reports.map { it.first })
    }

    @Test
    fun parkedRequiredOperationTimesOutWithoutRetiringTheHandle() = runTest {
        val transport = Transport()
        val queue = BleOperationQueue(transport, backgroundScope, operationTimeoutMs = 1_000)
        val blocker = async { queue.execute("A", BleOperation.DiscoverServices) }
        runCurrent()
        val setup = async { queue.executeRequired("A", BleOperation.Read("config"), round = Any()) }
        runCurrent()

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(BleOperationResult.Timeout, setup.await())
        assertFalse(blocker.isCompleted)
        assertTrue(transport.reads.isEmpty())

        queue.receiveFrom(transport, BleTransportEvent.ServicesDiscovered("A", true))
        assertEquals(BleOperationResult.Success(), blocker.await())
        runCurrent()
        assertTrue(transport.reads.isEmpty())
        assertTrue(transport.retired.isEmpty())
    }

    @Test
    fun anAnswerIsReportedBeforeItsWaiterResumes() = runTest(UnconfinedTestDispatcher()) {
        val order = mutableListOf<String>()
        val transport = Transport()
        val queue = BleOperationQueue(
            transport, backgroundScope,
            onOperationFinished = { _, operation, _, _ ->
                order += "reported:${(operation as BleOperation.Write).characteristicUuid}"
            },
        )
        val first = launch { queue.execute("A", BleOperation.Write("first", byteArrayOf(1))) }
        runCurrent()

        // The lane is busy with the first write, so the second's waiter is registered before the
        // worker reaches it. The unconditioned dispatcher resumes that waiter inside complete().
        val second = launch {
            queue.execute("A", BleOperation.Write("second", byteArrayOf(1)))
            order += "resumed:second"
        }
        runCurrent()
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "first", BleOperationStatus.Success))
        runCurrent()
        order.clear()

        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "second", BleOperationStatus.Success))
        second.join()
        first.join()

        // The summary of a step is recorded before the caller that may seal the attempt resumes.
        assertEquals(listOf("reported:second", "resumed:second"), order)
    }

    @Test
    fun observerSeesFinalResultsOfStartedOperationsOnly() = runTest {
        val transport = Transport()
        val finished = mutableListOf<Pair<String, BleOperationResult>>()
        val queue = BleOperationQueue(
            transport, backgroundScope,
            shouldExecute = { _, op, _ -> !(op is BleOperation.Write && op.characteristicUuid == "skipped") },
            onOperationFinished = { _, op, result, _ ->
                finished += (op as BleOperation.Write).characteristicUuid to result
            },
        )
        launch { queue.execute("A", BleOperation.Write("skipped", byteArrayOf(1))) }
        launch { queue.execute("A", BleOperation.Write("ok", byteArrayOf(1))) }
        runCurrent()
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "ok", BleOperationStatus.Success))
        runCurrent()
        launch { queue.execute("A", BleOperation.Write("bad", byteArrayOf(1))) }
        runCurrent()
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "bad", BleOperationStatus.Failure))
        runCurrent()
        launch { queue.execute("A", BleOperation.Write("slow", byteArrayOf(1))) }
        runCurrent()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(listOf("ok", "bad", "slow"), finished.map { it.first })
        assertTrue(finished[0].second is BleOperationResult.Success)
        assertTrue(finished[1].second is BleOperationResult.Failure)
        assertEquals(BleOperationResult.Timeout, finished[2].second)
    }

    @Test
    fun observerExceptionsNeverBreakTheLane() = runTest {
        val transport = Transport()
        val queue = BleOperationQueue(
            transport, backgroundScope,
            onOperationFinished = { _, _, _, _ -> error("observer bug") },
        )
        launch { queue.execute("A", BleOperation.Write("first", byteArrayOf(1))) }
        runCurrent()
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "first", BleOperationStatus.Success))
        runCurrent()
        launch { queue.execute("A", BleOperation.Write("second", byteArrayOf(1))) }
        runCurrent()
        assertEquals(listOf("first", "second"), transport.writes)
    }

    @Test
    fun anObserverThatThrowsACancellationExceptionNeitherEndsTheLaneNorStrandsAWaiter() = runTest {
        val transport = Transport()
        val queue = BleOperationQueue(
            transport, backgroundScope,
            onOperationStarted = { _, _, _ -> throw CancellationException("the start observer cancelled") },
            onOperationFinished = { _, _, _, _ -> throw CancellationException("the finish observer cancelled") },
        )
        val first = async { queue.execute("A", BleOperation.Write("first", byteArrayOf(1))) }
        val second = async { queue.execute("A", BleOperation.Write("second", byteArrayOf(1))) }
        runCurrent()
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "first", BleOperationStatus.Success))
        runCurrent()
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "second", BleOperationStatus.Success))
        runCurrent()

        // The observers' exceptions are their own: neither the lane's worker nor a waiter is cancelled by them.
        assertEquals(BleOperationResult.Success(), first.await())
        assertEquals(BleOperationResult.Success(), second.await())
        assertEquals(listOf("first", "second"), transport.writes)
    }

    @Test
    fun observersAreToldOncePerOperationUnderTheSameToken() = runTest {
        val transport = Transport(refused = "refused")
        val started = mutableMapOf<BleOperation, BleOperationToken>()
        val finished = mutableListOf<Triple<BleOperation, BleOperationResult, BleOperationToken>>()
        val queue = BleOperationQueue(
            transport, backgroundScope, operationTimeoutMs = 1_000,
            onOperationStarted = { _, operation, token -> started[operation] = token },
            onOperationFinished = { _, operation, result, token -> finished += Triple(operation, result, token) },
        )
        val refused = BleOperation.Write("refused", byteArrayOf(1))
        val answered = BleOperation.Write("answered", byteArrayOf(1))
        val silent = BleOperation.Write("silent", byteArrayOf(1))

        /** The reports the finish observer should have, with the types the observer itself uses. */
        fun told(vararg reports: Triple<BleOperation, BleOperationResult, BleOperationToken>) = reports.toList()

        // Handed to the transport, which refused it: told as started, then finished as NotInitiated.
        launch { queue.execute("A", refused) }
        runCurrent()
        assertEquals(listOf(refused), started.keys.toList())
        assertEquals(told(Triple(refused, BleOperationResult.NotInitiated, started.getValue(refused))), finished)

        // Answered: told when the answer is matched, not when the worker gets to it, and not twice.
        launch { queue.execute("A", answered) }
        runCurrent()
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "answered", BleOperationStatus.Success))
        assertEquals(told(Triple(answered, BleOperationResult.Success(), started.getValue(answered))), finished.drop(1))
        runCurrent()
        assertEquals(2, finished.size)

        // Never answered: the queue's own timeout, under the token the start was reported with.
        launch { queue.execute("A", silent) }
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(told(Triple(silent, BleOperationResult.Timeout, started.getValue(silent))), finished.drop(2))
        assertEquals(3, finished.size)
    }

    @Test
    fun aTornDownLaneCancelsItsCallerWithoutReportingToTheObserver() = runTest(UnconfinedTestDispatcher()) {
        val transport = Transport()
        val finished = mutableListOf<BleOperationResult>()
        val queue = BleOperationQueue(
            transport, backgroundScope,
            onOperationFinished = { _, _, result, _ -> finished += result },
        )
        val waiter = async { queue.execute("A", BleOperation.Write("first", byteArrayOf(1))) }
        runCurrent()
        assertEquals(listOf("first"), transport.writes)

        // The unconditioned dispatcher lets the worker resume inside the teardown's complete(),
        // so it would reach its own report before cancelOperations returns.
        queue.cancelOperations("A", "disconnected")
        runCurrent()

        assertEquals(BleOperationResult.Cancelled, waiter.await())
        // The caller gets its Cancelled; the finish observer hears nothing about the teardown.
        assertTrue(finished.isEmpty())
    }

    @BeforeTest fun silenceLogs() { KmLogging.setLoggers() }
    @AfterTest fun restoreLogs() { KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true))) }

    @Test
    fun cancelledParkedWifiStartNeverExecutesButInflightWriteDrains() = runTest {
        val transport = Transport()
        val queue = BleOperationQueue(transport, backgroundScope)
        val inflight = launch { queue.execute("A", BleOperation.Write("first", byteArrayOf(1))) }
        runCurrent()
        val parked = launch { queue.execute("A", BleOperation.Write("wifi-start", byteArrayOf(1))) }
        runCurrent()
        parked.cancelAndJoin()
        inflight.cancelAndJoin()
        val next = launch { queue.execute("A", BleOperation.Write("next", byteArrayOf(1))) }
        runCurrent()
        assertEquals(listOf("first"), transport.writes)
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "first", BleOperationStatus.Success))
        runCurrent()
        assertEquals(listOf("first", "next"), transport.writes)
        queue.receiveFrom(transport, BleTransportEvent.CharacteristicWritten("A", "next", BleOperationStatus.Success))
        next.join()
    }

    @Test
    fun cancelledWifiStartIsNotReissuedAfterBusy() = runTest {
        val accepted = Transport()
        val wifi = BleOperation.Write(Sony.WIFI_ON_UUID, Sony.WIFI_ON_COMMAND)
        var firstAttemptMade = false
        val transport = object : BlePeripheralTransport by accepted {
            override suspend fun initiateOperation(
                identifier: String,
                operation: BleOperation,
                token: BleOperationToken,
                canRetry: () -> Boolean,
            ): Boolean {
                if (operation === wifi) {
                    firstAttemptMade = true
                    delay(100)
                    if (!canRetry()) return false
                }
                return accepted.initiateOperation(identifier, operation, token, canRetry)
            }
        }
        val queue = BleOperationQueue(transport, backgroundScope)
        val caller = launch { queue.execute("A", wifi) }
        runCurrent()
        assertTrue(firstAttemptMade)
        caller.cancelAndJoin()
        val next = async { queue.execute("A", BleOperation.Write("next", byteArrayOf(1))) }
        runCurrent()
        assertTrue(accepted.writes.isEmpty())

        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf("next"), accepted.writes)
        queue.receiveFrom(accepted, BleTransportEvent.CharacteristicWritten("A", "next", BleOperationStatus.Success))
        assertEquals(BleOperationResult.Success(), next.await())
    }
}
