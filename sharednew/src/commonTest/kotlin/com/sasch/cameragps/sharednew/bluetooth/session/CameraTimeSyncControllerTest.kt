package com.sasch.cameragps.sharednew.bluetooth.session

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.Logger
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.coordinator.LocationPacketBuilder
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationQueue
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.TestBleTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony

@OptIn(ExperimentalCoroutinesApi::class)
class CameraTimeSyncControllerTest {
    private val logger = RecordingLogger()

    @BeforeTest
    fun captureLogs() {
        KmLogging.setLoggers(logger)
    }

    @AfterTest
    fun restoreLogs() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    @Test
    fun fallbackAndSpringForwardEncodeWallTimeAndDstFromTheSameOffsets() {
        fun packet(utc: String, dst: Int) =
            LocationPacketBuilder.buildTimeSyncPacket(Instant.parse(utc), 60, dst)
        assertContentEquals(
            byteArrayOf(12, 0, 0, 7, 0xEA.toByte(), 10, 25, 2, 59, 59, 1, 1, 0),
            packet("2026-10-25T00:59:59Z", 60),
        )
        assertContentEquals(
            byteArrayOf(12, 0, 0, 7, 0xEA.toByte(), 10, 25, 2, 0, 0, 0, 1, 0),
            packet("2026-10-25T01:00:00Z", 0),
        )
        assertEquals(1, packet("2026-03-29T00:59:59Z", 0)[7].toInt())
        assertEquals(3, packet("2026-03-29T01:00:00Z", 60)[7].toInt())
        val negative = LocationPacketBuilder.buildTimeSyncPacket(
            Instant.parse("2026-01-01T01:00:00Z"),
            -210,
            0
        )
        assertContentEquals(
            byteArrayOf(12, 0, 0, 7, 0xE9.toByte(), 12, 31, 21, 30, 0, 0, -3, 30),
            negative
        )
    }

    @Test
    fun timeSyncSuffixUsesSignedStandardHoursAndAbsoluteMinutesIndependentlyOfDst() {
        val cases = listOf(
            0 to byteArrayOf(0, 0),
            60 to byteArrayOf(1, 0),
            330 to byteArrayOf(5, 30),
            345 to byteArrayOf(5, 45),
            570 to byteArrayOf(9, 30),
            -210 to byteArrayOf(-3, 30),
            -300 to byteArrayOf(-5, 0),
            -570 to byteArrayOf(-9, 30),
        )
        for ((standard, expected) in cases) {
            for (dst in listOf(0, 30, 60)) {
                val packet = LocationPacketBuilder.buildTimeSyncPacket(
                    Instant.parse("2026-10-25T01:00:00Z"), standard, dst,
                )
                assertContentEquals(
                    expected,
                    packet.copyOfRange(11, 13),
                    "standard=$standard, DST=$dst"
                )
                assertEquals(if (dst > 0) 1 else 0, packet[10].toInt())
            }
        }
    }

    @Test
    fun timeSyncPacketMatchesFixedReferenceTable() {
        for (row in referenceRows()) {
            assertPacket(
                "${row.label}: whole packet",
                row.expected,
                LocationPacketBuilder.buildTimeSyncPacket(Instant.parse(row.utc), row.standard, row.dst),
            )
        }
    }

    @Test
    fun referenceTablePacketsReachTheTimeSyncCharacteristicAndConfirmApplied() = runTest {
        // The time-sync characteristic's own address, spelled the way the protocol does (the
        // Bluetooth base UUID with the 16-bit number CC13) instead of the production constant: a
        // typo in that constant would otherwise be repeated by the transport stand-in and pass.
        val timeSyncCharacteristic = "0000cc13-0000-1000-8000-00805f9b34fb"
        for (row in referenceRows()) {
            logger.messages.clear()
            val f = Fixture(backgroundScope, timeSyncCharacteristic)
            f.time = CameraTime(Instant.parse(row.utc), row.standard, row.dst)
            f.start("A")
            runCurrent()
            val write = f.transport.writes().single()
            assertTrue(
                timeSyncCharacteristic.equals(write.characteristicUuid, ignoreCase = true),
                "${row.label}: characteristic written to (${write.characteristicUuid})",
            )
            assertPacket("${row.label}: bytes written to the time-sync characteristic", row.expected, write.value)
            assertEquals(listOf("A"), f.completed, row.label)
            f.notify("A", result())
            runCurrent()
            assertEquals(TimeSyncOutcome.Applied to null, f.outcomes.last(), row.label)
            assertTrue(logger.messages.any { "camera applied time/area" in it }, row.label)
        }
    }

    @Test
    fun capabilityParserDistinguishesUnsupportedFromUnknown() {
        assertEquals(true, parseTimeAreaSupport(byteArrayOf(6, 0, 2, 1, 0, 4, 1)))
        assertEquals(false, parseTimeAreaSupport(byteArrayOf(3, 0, 4, 0)))
        assertEquals(false, parseTimeAreaSupport(byteArrayOf(3, 0, 2, 1)))
        for (malformed in listOf(
            byteArrayOf(),
            byteArrayOf(0),
            byteArrayOf(3, 0, 4),
            byteArrayOf(4, 0, 4, 1),
            byteArrayOf(3, 0, 4, 2)
        )) {
            assertNull(parseTimeAreaSupport(malformed))
        }
    }

    @Test
    fun resultParserRejectsTruncatedUnrelatedAndMalformedNotifications() {
        assertEquals(CameraTimeSettingResult(true, 0u), CameraTimeSettingResult.parse(result()))
        assertEquals(
            CameraTimeSettingResult(false, 2u),
            CameraTimeSettingResult.parse(result(false, 2))
        )
        assertEquals(
            CameraTimeSettingResult(false, UInt.MAX_VALUE),
            CameraTimeSettingResult.parse(byteArrayOf(7, 0, 4, 0, -1, -1, -1, -1))
        )
        for (malformed in listOf(
            byteArrayOf(),
            result().copyOf(7),
            result() + 0,
            result().apply { this[0] = 6 },
            result().apply { this[2] = 3 },
            result().apply { this[3] = 2 })) {
            assertNull(CameraTimeSettingResult.parse(malformed))
        }
    }

    @Test
    fun subscribesBeforeWritingAndAcceptsResultBeforeWriteCallback() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.earlyResult = result()
        f.transport.holdWrite = true
        f.start("a")
        runCurrent()
        assertEquals(
            listOf(
                Sony.CAMERA_SUPPORT_UUID,
                Sony.INITIAL_SETTING_RESULT_UUID,
                Sony.TIME_SYNC_CHARACTERISTIC_UUID
            ),
            f.transport.operations.map { (_, op) ->
                when (op) {
                    is BleOperation.Read -> op.characteristicUuid
                    is BleOperation.Subscribe -> op.characteristicUuid
                    is BleOperation.Write -> op.characteristicUuid
                    else -> error("Unexpected operation")
                }
            },
        )
        assertTrue(f.completed.isEmpty())
        f.transport.completeWrite("A")
        runCurrent()
        assertEquals(listOf("A"), f.completed)
        assertTrue(logger.messages.any { "camera applied time/area" in it })
        assertTrue(logger.debugMessages.any { "CC13 sending=0c000007ea0a19023b3b010100" in it })
        assertTrue(logger.debugMessages.any { "CC0E received=0700040100000000, awaitingResult=true" in it })
        advanceTimeBy(30_001)
        runCurrent()
        assertFalse(logger.messages.any { "result timed out" in it })
    }

    @Test
    fun rejectionIsReportedWithoutUndoingHandshakeCompletion() = runTest {
        val f = Fixture(backgroundScope)
        f.start("A")
        runCurrent()
        assertEquals(listOf("A"), f.completed)
        f.notify("A", result(false, 1))
        runCurrent()
        assertTrue(logger.messages.any { "camera rejected time/area (reason=1)" in it })
        assertTrue(f.registry.get("A")!!.isLocationReady)
    }

    @Test
    fun otherCamerasAndOtherResultTypesCannotConfirmThisAttempt() = runTest {
        val f = Fixture(backgroundScope)
        f.start("A")
        runCurrent()
        f.notify("B", result())
        f.notify("A", result().apply { this[2] = 3 })
        f.notify("A", byteArrayOf(7, 0, 4))
        runCurrent()
        assertTrue(logger.debugMessages.any { "CC0E received=070004, awaitingResult=true" in it })
        assertTrue(logger.debugMessages.any { "ignoring malformed or unrelated CC0E" in it })
        assertFalse(logger.messages.any { "camera applied" in it })
        advanceTimeBy(30_001)
        runCurrent()
        assertTrue(logger.messages.any { "result timed out" in it })
        f.notify("A", result())
        runCurrent()
        assertFalse(logger.messages.any { "camera applied" in it })
        assertTrue(logger.debugMessages.any { "ignoring CC0E with no pending attempt" in it })
    }

    @Test
    fun missingCapabilityAndResultCharacteristicsKeepInitialAndDstRefreshWorking() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.characteristics.remove(Sony.CAMERA_SUPPORT_UUID)
        f.transport.characteristics.remove(Sony.INITIAL_SETTING_RESULT_UUID)
        f.start("A")
        runCurrent()
        assertEquals(1, f.transport.operations.size)
        assertEquals(listOf("A"), f.completed)
        assertTrue(logger.messages.any { "camera result unavailable" in it })
        f.registry.updateIfPresent("A") {
            it.copy(
                autoTimeCorrection = CameraSettingState(true, true),
                autoAreaAdjustment = CameraSettingState(true, true),
            )
        }
        f.time = f.time.copy(dstOffsetMinutes = 0)
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(2, f.transport.writes().size)
        assertEquals(0, f.transport.writes().last().value[10].toInt())
        assertEquals(listOf("A"), f.completed)
    }

    @Test
    fun unsupportedOrMissingDirectCommandStillCompletesAndDoesNotRefresh() = runTest {
        for (missingCommand in listOf(false, true)) {
            val f = Fixture(backgroundScope)
            if (missingCommand) f.transport.characteristics.remove(Sony.TIME_SYNC_CHARACTERISTIC_UUID)
            else f.transport.support = byteArrayOf(3, 0, 4, 0)
            f.start("A")
            runCurrent()
            assertEquals(listOf("A"), f.completed)
            f.time = f.time.copy(dstOffsetMinutes = 0)
            advanceTimeBy(60_001)
            runCurrent()
            assertTrue(f.transport.writes().isEmpty())
            f.controller.clearAll()
        }
    }

    @Test
    fun unreadableCapabilityFallsBackToCharacteristicPresence() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.readStatus = BleOperationStatus.Failure
        f.transport.earlyResult = result()
        f.start("A")
        runCurrent()
        assertEquals(1, f.transport.writes().size)
        assertEquals(listOf("A"), f.completed)
        // A failed CC0D read only leaves the support unknown; the camera can still confirm the time.
        assertEquals(TimeSyncOutcome.Applied, f.outcomes.last().first)
    }

    @Test
    fun subscriptionFailureDoesNotPreventWritingOrWaitForUnobservableResult() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.subscribeStatus = BleOperationStatus.AuthError
        f.start("A")
        runCurrent()
        assertEquals(1, f.transport.writes().size)
        assertEquals(listOf("A"), f.completed)
        assertTrue(logger.messages.any { "result subscription failed" in it })
        assertTrue(logger.messages.any { "camera result unavailable" in it })
    }

    @Test
    fun unchangedOffsetsDoNotResyncButFallbackAndZoneChangeDoWithoutGps() = runTest {
        val f = Fixture(backgroundScope)
        f.start("A")
        runCurrent()
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(1, f.transport.writes().size)

        f.time = CameraTime(Instant.parse("2026-10-25T01:00:00Z"), 60, 0)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(2, f.transport.writes().size)
        assertContentEquals(
            byteArrayOf(2, 0, 0, 0, 1, 0),
            f.transport.writes().last().value.copyOfRange(7, 13)
        )
        f.notify("A", result())
        runCurrent()

        f.time = f.time.copy(standardOffsetMinutes = -300)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(3, f.transport.writes().size)
        // Automatic refreshes must not re-complete the BLE handshake.
        assertEquals(listOf("A"), f.completed)
    }

    @Test
    fun changedDstSplitWithTheSameTotalOffsetStillResyncsEachCamera() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.earlyResult = result()
        f.start("A")
        f.start("B")
        runCurrent()
        assertEquals(2, f.transport.writes().size)
        f.time = f.time.copy(standardOffsetMinutes = 120, dstOffsetMinutes = 0)
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(4, f.transport.writes().size)
        assertEquals(2, f.completed.size)
        for (packet in f.transport.writes().takeLast(2)) {
            assertEquals(0, packet.value[10].toInt())
            assertEquals(2, packet.value[11].toInt())
        }
    }

    @Test
    fun eitherCorrectionOptOutDefersRefreshUntilEnabled() = runTest {
        for (setting in CameraAutoCorrectionSetting.entries) {
            logger.debugMessages.clear()
            val f = Fixture(backgroundScope)
            f.start("A")
            runCurrent()
            f.registry.updateIfPresent("A") {
                when (setting) {
                    CameraAutoCorrectionSetting.Time -> it.copy(
                        autoTimeCorrection = CameraSettingState(
                            true,
                            false
                        )
                    )

                    CameraAutoCorrectionSetting.Area -> it.copy(
                        autoAreaAdjustment = CameraSettingState(
                            true,
                            false
                        )
                    )
                }
            }
            f.time = f.time.copy(dstOffsetMinutes = 0)
            advanceTimeBy(30_001)
            runCurrent()
            assertEquals(1, f.transport.writes().size)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(1, logger.debugMessages.count { "refresh skipped: autoTime=" in it })
            f.registry.updateIfPresent("A") {
                it.copy(
                    autoTimeCorrection = CameraSettingState(
                        true,
                        true
                    ), autoAreaAdjustment = CameraSettingState(true, true)
                )
            }
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(2, f.transport.writes().size)
            f.controller.clearAll()
        }
    }

    @Test
    fun invalidSettingReadLogsRawValueWithoutPresentingRetainedValueAsNewReading() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.earlyResult = result()
        f.start("A")
        runCurrent()
        for (setting in CameraAutoCorrectionSetting.entries) {
            f.transport.characteristics += setting.characteristicUuid
        }
        val settings = CameraAutoCorrectionController(f.port, f.registry, backgroundScope)
        f.transport.support = byteArrayOf(1)
        settings.refresh("A")
        runCurrent()
        assertTrue(f.registry.get("A")!!.autoTimeCorrection.enabled == true)
        f.transport.support = byteArrayOf(2)
        settings.refresh("A")
        runCurrent()
        assertTrue(f.registry.get("A")!!.autoTimeCorrection.failed)
        assertTrue(f.registry.get("A")!!.autoTimeCorrection.enabled == true)
        for (setting in CameraAutoCorrectionSetting.entries) {
            assertTrue(logger.debugMessages.any {
                "$setting read=" in it && "raw=02, parsedEnabled=null, effectiveEnabled=true" in it
            })
        }
    }

    @Test
    fun packetDiagnosticsAreOnlyEmittedWhenDebugLoggingIsEnabled() = runTest {
        logger.debugEnabled = false
        val f = Fixture(backgroundScope)
        f.transport.earlyResult = result()
        f.start("A")
        runCurrent()
        assertTrue(logger.debugMessages.isEmpty())
        assertTrue(logger.messages.any { "camera applied time/area" in it })
    }

    @Test
    fun failedRefreshIsLoggedOncePerOffsetChangeWithoutRestartingHandshake() = runTest {
        val f = Fixture(backgroundScope)
        f.start("A")
        runCurrent()
        f.transport.writeStatus = BleOperationStatus.Failure
        f.time = f.time.copy(dstOffsetMinutes = 0)
        advanceTimeBy(90_001)
        runCurrent()
        assertEquals(2, f.transport.writes().size)
        assertEquals(listOf("A"), f.completed)
        assertTrue(logger.messages.any { "write failed" in it })
        assertTrue(f.registry.get("A")!!.isLocationReady)
    }

    @Test
    fun clearingAndReconnectCancelOldWaitersAndOffsetMonitors() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.holdWrite = true
        f.start("A")
        runCurrent()
        f.controller.clear("A")
        f.queue.cancelOperations("A", "disconnected")
        f.notify("A", result())
        f.transport.completeWrite("A")
        runCurrent()
        assertTrue(f.completed.isEmpty())
        f.transport.holdWrite = false
        f.start("A")
        runCurrent()
        assertEquals(listOf("A"), f.completed)
        f.controller.clearAll()
        f.time = f.time.copy(dstOffsetMinutes = 0)
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(2, f.transport.writes().size)
        assertFalse(logger.messages.any { "camera applied" in it })
    }

    @Test
    fun statusReportsInProgressThenAppliedOrRejectedWithReason() = runTest {
        val applied = Fixture(backgroundScope)
        applied.start("A")
        runCurrent()
        assertEquals(listOf<Pair<TimeSyncOutcome, Long?>>(TimeSyncOutcome.InProgress to null), applied.outcomes)
        applied.notify("A", result())
        runCurrent()
        assertEquals(TimeSyncOutcome.Applied to null, applied.outcomes.last())

        val rejected = Fixture(backgroundScope)
        rejected.start("B")
        runCurrent()
        rejected.notify("B", result(false, 2))
        runCurrent()
        assertEquals(
            listOf<Pair<TimeSyncOutcome, Long?>>(
                TimeSyncOutcome.InProgress to null,
                TimeSyncOutcome.Rejected to 2L,
            ),
            rejected.outcomes,
        )
    }

    @Test
    fun statusReportsUnconfirmedWhenCameraNeverAnswersOrCannotNotify() = runTest {
        val silent = Fixture(backgroundScope)
        silent.start("A")
        runCurrent()
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(TimeSyncOutcome.Unconfirmed, silent.outcomes.last().first)

        val noSubscription = Fixture(backgroundScope)
        noSubscription.transport.subscribeStatus = BleOperationStatus.AuthError
        noSubscription.start("B")
        runCurrent()
        assertEquals(TimeSyncOutcome.Unconfirmed, noSubscription.outcomes.last().first)
    }

    @Test
    fun statusReportsUnsupportedAndFailedWrite() = runTest {
        val unsupported = Fixture(backgroundScope)
        unsupported.transport.support = byteArrayOf(3, 0, 4, 0)
        unsupported.start("A")
        runCurrent()
        assertEquals(listOf<Pair<TimeSyncOutcome, Long?>>(TimeSyncOutcome.Unsupported to null), unsupported.outcomes)

        val failed = Fixture(backgroundScope)
        failed.transport.writeStatus = BleOperationStatus.Failure
        failed.start("B")
        runCurrent()
        assertEquals(TimeSyncOutcome.Failed, failed.outcomes.last().first)
    }

    private class Fixture(
        scope: CoroutineScope,
        timeSyncCharacteristic: String = Sony.TIME_SYNC_CHARACTERISTIC_UUID,
    ) {
        val registry = CameraSessionRegistry()
        val transport = Transport(timeSyncCharacteristic)
        val queue = BleOperationQueue(transport, scope)
        val port = QueuedBleGattPort(queue, transport, registry)
        var time = CameraTime(Instant.parse("2026-10-25T00:59:59Z"), 60, 60)
        val outcomes = mutableListOf<Pair<TimeSyncOutcome, Long?>>()
        val controller = CameraTimeSyncController(
            port, registry, scope,
            onStatus = { _, outcome, reason -> outcomes += outcome to reason },
        ) { time }
        val completed = mutableListOf<String>()

        init {
            scope.launch {
                transport.events.collect { event ->
                    queue.onTransportEvent(event)
                    if (event is BleTransportEvent.CharacteristicChanged) controller.onResult(
                        event.identifier,
                        event.value
                    )
                }
            }
        }

        fun start(identifier: String) {
            val id = identifier.uppercase()
            registry.upsert(id) { it.copy(phase = BleSessionPhase.SyncingTime) }
            controller.synchronize(id) {
                completed += id
                registry.updateIfPresent(id) { it.copy(phase = BleSessionPhase.Transmitting) }
                controller.onDeviceReady(id)
            }
        }

        fun notify(id: String, value: ByteArray) = transport.emit(
            BleTransportEvent.CharacteristicChanged(
                id,
                Sony.INITIAL_SETTING_RESULT_UUID,
                value
            )
        )
    }

    /** [timeSyncCharacteristic] is the address the stand-in advertises and acknowledges; the reference case
     * passes the protocol's literal so that a typo in the production constant cannot be mirrored here. */
    private class Transport(
        private val timeSyncCharacteristic: String = Sony.TIME_SYNC_CHARACTERISTIC_UUID,
    ) : TestBleTransport() {
        private val channel = Channel<BleTransportEvent>(Channel.UNLIMITED)
        override val events = channel.receiveAsFlow()
        val characteristics = mutableSetOf(
            timeSyncCharacteristic,
            Sony.CAMERA_SUPPORT_UUID,
            Sony.INITIAL_SETTING_RESULT_UUID
        )
        val operations = mutableListOf<Pair<String, BleOperation>>()
        var support = byteArrayOf(3, 0, 4, 1)
        var readStatus = BleOperationStatus.Success
        var subscribeStatus = BleOperationStatus.Success
        var writeStatus = BleOperationStatus.Success
        var holdWrite = false
        var earlyResult: ByteArray? = null
        fun emit(event: BleTransportEvent) {
            channel.trySend(correlate(event))
        }

        fun writes() = operations.map { it.second }.filterIsInstance<BleOperation.Write>()
        fun completeWrite(id: String) = emit(
            BleTransportEvent.CharacteristicWritten(
                id,
                timeSyncCharacteristic,
                writeStatus
            )
        )

        override fun isConnected(identifier: String) = true
        override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
            characteristicUuid in characteristics

        override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) =
            hasCharacteristic(identifier, characteristicUuid)

        override fun initiateDiscoverServices(identifier: String) = false
        override fun initiateRead(identifier: String, characteristicUuid: String): Boolean {
            operations += identifier to BleOperation.Read(characteristicUuid)
            emit(
                BleTransportEvent.CharacteristicRead(
                    identifier,
                    characteristicUuid,
                    support,
                    readStatus
                )
            )
            return true
        }

        override fun initiateSubscribe(
            identifier: String,
            characteristicUuid: String,
            enable: Boolean
        ): Boolean {
            operations += identifier to BleOperation.Subscribe(characteristicUuid, enable)
            emit(
                BleTransportEvent.SubscriptionChanged(
                    identifier,
                    characteristicUuid,
                    enable,
                    subscribeStatus
                )
            )
            return true
        }

        override fun initiateWrite(
            identifier: String,
            characteristicUuid: String,
            value: ByteArray
        ): Boolean {
            operations += identifier to BleOperation.Write(characteristicUuid, value)
            earlyResult?.let {
                emit(
                    BleTransportEvent.CharacteristicChanged(
                        identifier,
                        Sony.INITIAL_SETTING_RESULT_UUID,
                        it
                    )
                )
            }
            if (!holdWrite) completeWrite(identifier)
            return true
        }
    }

    private class RecordingLogger : Logger {
        val messages = mutableListOf<String>()
        val debugMessages = mutableListOf<String>()
        var debugEnabled = true
        override fun verbose(tag: String, msg: String) = Unit
        override fun debug(tag: String, msg: String) {
            debugMessages += msg
        }
        override fun info(tag: String, msg: String) {
            messages += msg
        }

        override fun warn(tag: String, msg: String, t: Throwable?) {
            messages += msg
        }

        override fun error(tag: String, msg: String, t: Throwable?) {
            messages += msg
        }

        override fun isLoggingVerbose() = false
        override fun isLoggingDebug() = debugEnabled
        override fun isLoggingInfo() = true
        override fun isLoggingWarning() = true
        override fun isLoggingError() = true
    }

    private data class ReferenceRow(
        val label: String,
        val utc: String,
        val standard: Int,
        val dst: Int,
        val expected: String,
    )

    private companion object {
        fun result(applied: Boolean = true, reason: Byte = 0) =
            byteArrayOf(7, 0, 4, if (applied) 1 else 0, 0, 0, 0, reason)

        /**
         * Fixed wall-clock rows for the 13 time-sync bytes: length marker, two reserved
         * bytes, local year/month/day and time, DST switch, signed standard hour and its
         * minutes. Expected packets are literal hex text that shares nothing with the builder.
         */
        fun referenceRows() = listOf(
            ReferenceRow(
                "leap day crosses midnight into March at +05:45",
                "2024-02-29T23:45:59Z", 345, 0, "0C 00 00 07 E8 03 01 05 1E 3B 00 05 2D",
            ),
            ReferenceRow(
                "negative offset crosses New Year backwards at -03:30",
                "2025-01-01T00:15:00Z", -210, 0, "0C 00 00 07 E8 0C 1F 14 2D 00 00 FD 1E",
            ),
            ReferenceRow(
                "positive offset with DST crosses New Year forwards at +10:30 plus 30 min",
                "2024-12-31T13:00:00Z", 630, 30, "0C 00 00 07 E9 01 01 00 00 00 01 0A 1E",
            ),
            ReferenceRow(
                "zero offset keeps the UTC wall clock",
                "2024-02-29T00:00:00Z", 0, 0, "0C 00 00 07 E8 02 1D 00 00 00 00 00 00",
            ),
        )

        /** Whole-packet comparison against literal hex text; every byte is reported unsigned. */
        fun assertPacket(label: String, expectedText: String, actual: ByteArray) {
            val expected = bytes(expectedText)
            if (actual.size != expected.size) {
                fail(
                    "$label: expected ${expected.size} bytes <$expectedText> but was " +
                        "${actual.size} bytes <${hex(actual)}>"
                )
            }
            val index = expected.indices.firstOrNull { expected[it] != actual[it] }
            if (index != null) {
                fail(
                    "$label: byte[$index] expected ${hex(expected[index])} but was ${hex(actual[index])}; " +
                        "expected <$expectedText> but was <${hex(actual)}>"
                )
            }
        }

        fun bytes(hexText: String): ByteArray =
            hexText.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

        fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { hex(it) }

        /** Two hex digits of the unsigned value, so 0xFD is never reported as -3. */
        fun hex(byte: Byte): String {
            val value = byte.toInt() and 0xFF
            return HEX_DIGITS[value shr 4].toString() + HEX_DIGITS[value and 0x0F]
        }

        const val HEX_DIGITS = "0123456789ABCDEF"
    }
}
