package com.sasch.cameragps.sharednew.bluetooth.session

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.Logger
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.TestBleTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.remote.wifi.AutomaticWifiRemoteConnector
import com.sasch.cameragps.sharednew.remote.wifi.CameraNetworkEvent
import com.sasch.cameragps.sharednew.remote.wifi.CameraNetworkRequest
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony

/**
 * The one-line summary of a handshake attempt, read through the injected sink. The fake
 * transport answers every step instantly unless a test holds it, and the attempt clock is the
 * test's virtual time, so each field can be pinned to the moment its step completed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BleAttemptSummaryTest {
    @BeforeTest
    fun silenceLogs() {
        KmLogging.setLoggers()
    }

    @AfterTest
    fun restoreLogs() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    /** The `key=value` pairs of a summary line, without its fixed head. */
    private fun fields(line: String): Map<String, String> =
        line.split(" ").drop(2).associate { it.substringBefore("=") to it.substringAfter("=") }

    /** The `key=value` pairs of a Wi-Fi preparation line, without its fixed head. */
    private fun wifiFields(line: String): Map<String, String> =
        line.split(" ").drop(3).associate { it.substringBefore("=") to it.substringAfter("=") }

    private fun Fixture.summaries() = lines.filter { it.startsWith("Handshake summary ") }

    private val handshakeFields = setOf(
        "attempt", "end", "gen", "seq", "discovery", "dd01", "dd21", "dd30", "dd31", "cc0d", "cc0e", "cc13",
        "retries", "total",
    )

    @Test
    fun disconnectLogReportsLinkHistoryAndFailureOrMissingStatus() = runTest {
        val logs = mutableListOf<String>()
        KmLogging.setLoggers(object : Logger {
            override fun verbose(tag: String, msg: String) = Unit
            override fun debug(tag: String, msg: String) = Unit
            override fun info(tag: String, msg: String) {
                if (tag == "CameraSessionOrchestrator" && msg.startsWith("Device A disconnected")) logs += msg
            }
            override fun warn(tag: String, msg: String, t: Throwable?) = Unit
            override fun error(tag: String, msg: String, t: Throwable?) = Unit
            override fun isLoggingVerbose() = false
            override fun isLoggingDebug() = false
            override fun isLoggingInfo() = true
            override fun isLoggingWarning() = false
            override fun isLoggingError() = false
        })
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DISCOVER)
        f.orchestrator.onConnectRequested("a")
        f.connect("A")
        runCurrent()
        advanceTimeBy(125)
        t.connected -= "A"
        t.emit(BleTransportEvent.Disconnected("A", 133))
        runCurrent()

        f.connect("A") // A parked handle can reconnect without a new shell request.
        runCurrent()
        t.connected -= "A"
        t.emit(BleTransportEvent.Disconnected("A", 0))
        runCurrent()

        f.orchestrator.onConnectRequested("A")
        advanceTimeBy(20)
        t.emit(BleTransportEvent.Disconnected("A", null, statusUnavailableReason = "connection attempt cancelled"))
        runCurrent()

        assertEquals(
            listOf(
                "Device A disconnected (status=133, manual=false, phase=DiscoveringServices, " +
                    "wasConnected=true, sinceConnectRequestMs=125, reason=GattFailure, stage=DiscoverServices)",
                "Device A disconnected (status=0, manual=false, phase=DiscoveringServices, " +
                    "wasConnected=true, no failure mapped)",
                "Device A disconnected (status=null, no GATT status (connection attempt cancelled), " +
                    "manual=false, phase=Connecting, wasConnected=false, sinceConnectRequestMs=20, no failure mapped)",
            ),
            logs,
        )
    }

    @Test
    fun readyAndCleanupEmitOnce() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DISCOVER, DD01, DD21, DD30, DD31, CC13)
        f.connect("A")
        runCurrent()
        assertTrue(f.lines.isEmpty())

        /** Lets [ms] pass, then answers the step in flight. */
        fun step(ms: Long, answer: () -> Unit) {
            advanceTimeBy(ms)
            runCurrent()
            answer()
            runCurrent()
        }
        step(100) { t.emit(BleTransportEvent.ServicesDiscovered("A", true)) }
        step(50) { t.answerSubscribe("A", DD01) }
        step(30) { t.answerRead("A", DD21) }
        step(20) { t.answerWrite("A", DD30) }
        step(10) { t.answerWrite("A", DD31) }
        assertTrue(f.lines.isEmpty()) // not Ready yet: there is nothing to summarize
        step(40) { t.answerWrite("A", CC13) }

        assertTrue(f.session("A").isLocationReady)
        assertEquals(1, f.lines.size)
        assertTrue(f.lines.single().startsWith("Handshake summary attempt="))
        assertEquals(handshakeFields, fields(f.lines.single()).keys)
        // Offsets are completion times measured from the start of the discovery round.
        assertEquals(
            mapOf(
                "end" to "ready", "gen" to "1", "seq" to "1",
                "discovery" to "100ms/ok", "dd01" to "150ms/ok", "dd21" to "180ms/ok",
                "dd30" to "200ms/ok", "dd31" to "210ms/ok",
                "cc0d" to "missing", "cc0e" to "missing", // this camera has neither characteristic
                "cc13" to "250ms/ok", "retries" to "0", "total" to "250ms",
            ),
            fields(f.lines.single()) - "attempt",
        )

        // Ready already sealed the attempt: the disconnect and the shutdown that follow add nothing.
        t.connected -= "A"
        t.emit(BleTransportEvent.Disconnected("A", null))
        runCurrent()
        f.orchestrator.shutdownAll()
        assertEquals(1, f.lines.size)
    }

    @Test
    fun aDuplicateCallbackBehindTheAcceptedAnswerNeitherEndsTheHandshakeNorItsSummary() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DD30)
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.EnablingGps, f.session("A").phase)

        // The unlock write is answered, and a stale failure for the same characteristic follows
        // at once, before the lane wakes to retire the answered write.
        t.answerWrite("A", DD30)
        t.emit(BleTransportEvent.CharacteristicWritten("A", DD30, BleOperationStatus.Failure))
        runCurrent()

        assertTrue(f.session("A").isLocationReady)
        assertNull(f.session("A").failure)
        assertEquals(listOf("ready"), f.summaries().map { fields(it).getValue("end") })
    }

    @Test
    fun anAnswerThatTriggersReadyIsRecordedBeforeItsWaiterResumes() = runTest(UnconfinedTestDispatcher()) {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        // Every handshake step waits for the test, so each answer arrives while its lane waits;
        // the unconditioned dispatcher resumes the answer's waiters inside the matching call.
        t.hold("A", DISCOVER, DD01, DD21, DD30, DD31, CC13)
        f.connect("A")
        runCurrent()
        t.emit(BleTransportEvent.ServicesDiscovered("A", true))
        t.answerSubscribe("A", DD01)
        t.answerRead("A", DD21)
        t.answerWrite("A", DD30)
        t.answerWrite("A", DD31)
        t.answerWrite("A", CC13)
        runCurrent()

        assertTrue(f.session("A").isLocationReady)
        assertEquals("0ms/ok", fields(f.summaries().single())["cc13"])
    }

    @Test
    fun aRepeatedUnlockAnswerAdvancesTheHandshakeOnce() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DD30)
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.EnablingGps, f.session("A").phase)

        // The unlock write is answered and the same success arrives again before the lane
        // retires it: the second one is a repeat, not a second unlock.
        t.answerWrite("A", DD30)
        t.emit(BleTransportEvent.CharacteristicWritten("A", DD30, BleOperationStatus.Success))
        runCurrent()

        assertTrue(f.session("A").isLocationReady)
        val line = fields(f.summaries().single())
        assertEquals("ready", line["end"])
        assertEquals("0", line["retries"])
        assertEquals(1, t.writes.count { it.first.equals(DD31, true) })
    }

    @Test
    fun aRepeatedReleaseAnswerDoesNotUnlockGpsASecondTime() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        val lockWrites = t.writes.count { it.first.equals(DD31, true) }

        // The location-lock release shares DD30 with the handshake's unlock write. It is
        // answered, and the same success arrives again before the lane retires it.
        t.hold("A", DD30)
        assertTrue(f.orchestrator.port.writeCharacteristic("A", DD30, Sony.LOCATION_LOCK_RELEASE_COMMAND))
        runCurrent()
        t.answerWrite("A", DD30)
        t.emit(BleTransportEvent.CharacteristicWritten("A", DD30, BleOperationStatus.Success))
        runCurrent()

        // Neither callback unlocks GPS: no DD31 write follows and the Ready session stays as it was.
        assertEquals("ready", fields(f.summaries().single())["end"])
        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
        assertEquals(lockWrites, t.writes.count { it.first.equals(DD31, true) })
    }

    @Test
    fun aReleaseSuccessThatArrivesAfterTheLaneClearedDoesNotUnlockGpsAgain() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        val lockWrites = t.writes.count { it.first.equals(DD31, true) }

        // The location-lock release shares DD30 with the handshake. Its success is accepted, and
        // the lane retires it before the same success arrives once more; the repeat completes no
        // queued operation and must not reach the coordinator as a second unlock.
        t.hold("A", DD30)
        assertTrue(f.orchestrator.port.writeCharacteristic("A", DD30, Sony.LOCATION_LOCK_RELEASE_COMMAND))
        runCurrent()
        t.answerWrite("A", DD30)
        runCurrent()
        t.emit(BleTransportEvent.CharacteristicWritten("A", DD30, BleOperationStatus.Success))
        runCurrent()

        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
        assertEquals(lockWrites, t.writes.count { it.first.equals(DD31, true) })
    }

    @Test
    fun anUnlockSuccessThatArrivesAfterTheLaneClearedDoesNotScheduleASecondLock() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DD30)
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.EnablingGps, f.session("A").phase)

        // The handshake's unlock is answered and the lane retires it before the same success is
        // delivered again. The late repeat must not schedule another lock write.
        t.answerWrite("A", DD30)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        val lockWrites = t.writes.count { it.first.equals(DD31, true) }
        assertEquals(1, lockWrites)

        t.emit(BleTransportEvent.CharacteristicWritten("A", DD30, BleOperationStatus.Success))
        runCurrent()

        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
        assertEquals(lockWrites, t.writes.count { it.first.equals(DD31, true) })
    }

    @Test
    fun twoDevicesAndRetryStaySeparate() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        // Device A waits for its config read while device B is refused and then retried.
        t.hold("A", DD21)
        f.connect("A")
        runCurrent()
        t.refuseNext.add(t.key("B", DD30))
        f.connect("B")
        runCurrent()
        assertEquals(BleSessionPhase.Error, f.session("B").phase)
        assertEquals(BleSessionPhase.ReadingConfig, f.session("A").phase)
        assertEquals(1, f.summaries().size)

        f.orchestrator.retryDiscoveryAndHandshake("b")
        runCurrent()
        assertTrue(f.session("B").isLocationReady)

        advanceTimeBy(1_000)
        runCurrent()
        t.answerRead("A", DD21)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)

        val lines = f.summaries()
        assertEquals(3, lines.size)
        val attempts = lines.map { fields(it).getValue("attempt").toInt() }
        assertEquals(3, attempts.toSet().size) // one process-wide number per attempt

        // B, first round: the refused unlock write is its last completed step.
        val refused = fields(lines[0])
        assertEquals(
            mapOf(
                "end" to "error", "reason" to "GattFailure", "stage" to "Handshake", "gen" to "1", "seq" to "1",
                "discovery" to "0ms/ok", "dd01" to "0ms/ok", "dd21" to "0ms/ok", "dd30" to "0ms/failed",
                "dd31" to "notRun", "cc0d" to "missing", "cc0e" to "missing", "cc13" to "notRun",
                "retries" to "0", "total" to "0ms",
            ),
            refused - "attempt",
        )
        assertEquals(handshakeFields + setOf("reason", "stage"), refused.keys)

        // B, retry: a new discovery round on the same handle, counted from its own start.
        val retried = fields(lines[1]) - "attempt"
        assertEquals("ready", retried["end"])
        assertEquals("1", retried["gen"])
        assertEquals("2", retried["seq"])
        assertEquals("0ms/ok", retried["dd30"])
        assertEquals("0ms/ok", retried["dd31"])

        // A: only its own timeline. B's two rounds left no trace and count as no retry.
        val slow = fields(lines[2]) - "attempt"
        assertEquals(
            mapOf(
                "end" to "ready", "gen" to "1", "seq" to "1",
                "discovery" to "0ms/ok", "dd01" to "0ms/ok", "dd21" to "1000ms/ok",
                "dd30" to "1000ms/ok", "dd31" to "1000ms/ok",
                "cc0d" to "missing", "cc0e" to "missing", "cc13" to "1000ms/ok",
                "retries" to "0", "total" to "1000ms",
            ),
            slow,
        )
    }

    @Test
    fun retriesCapabilityResultsAndUnfinishedStepsAreRecorded() = runTest {
        // A refused config read is retried once: the line keeps the last result and counts the retry.
        val retried = Fixture(backgroundScope, testScheduler)
        retried.transport.refuseNext.add(retried.transport.key("A", DD21))
        retried.connect("A")
        runCurrent()
        assertTrue(retried.session("A").isLocationReady)
        val retriedLine = fields(retried.summaries().single())
        assertEquals("0ms/ok", retriedLine["dd21"])
        assertEquals("1", retriedLine["retries"])

        // CC0D is reduced to what the read established, whatever its bytes or status were. Only an
        // explicit "unsupported" skips the time-setting steps; an unknown result still runs them.
        for (case in listOf(
            CapabilityCase(byteArrayOf(3, 0, 4, 1), BleOperationStatus.Success, "supported", "0ms/ok"),
            CapabilityCase(byteArrayOf(3, 0, 4, 0), BleOperationStatus.Success, "unsupported", "notRun"),
            CapabilityCase(byteArrayOf(9, 0, 4, 1), BleOperationStatus.Success, "malformed", "0ms/ok"),
            CapabilityCase(byteArrayOf(3, 0, 4, 1), BleOperationStatus.Failure, "readFailure", "0ms/ok"),
        )) {
            val f = Fixture(backgroundScope, testScheduler)
            f.transport.present += listOf(Sony.CAMERA_SUPPORT_UUID, Sony.INITIAL_SETTING_RESULT_UUID)
            f.transport.hold("A", CC0D)
            f.connect("A")
            runCurrent()
            f.transport.answerRead("A", CC0D, case.value, case.status)
            runCurrent()
            assertTrue(f.session("A").isLocationReady)
            val line = fields(f.summaries().single())
            assertEquals("0ms/${case.expected}", line["cc0d"])
            assertEquals(case.laterSteps, line["cc0e"]) // the CC0E subscription is a step of its own
            assertEquals(case.laterSteps, line["cc13"])
        }

        // A step that never gets its answer times out in the queue; the handshake still completes.
        val silent = Fixture(backgroundScope, testScheduler)
        silent.transport.present += Sony.CAMERA_SUPPORT_UUID
        silent.transport.hold("A", CC0D)
        silent.connect("A")
        runCurrent()
        assertTrue(silent.summaries().isEmpty())
        advanceTimeBy(15_000)
        runCurrent()
        assertTrue(silent.session("A").isLocationReady)
        val silentLine = fields(silent.summaries().single())
        assertEquals("15000ms/timeout", silentLine["cc0d"])
        assertEquals("0ms/ok", silentLine["dd31"])
        assertEquals("15000ms/ok", silentLine["cc13"])

        // A link that drops while a step is in flight ends the attempt with that step still pending.
        val dropped = Fixture(backgroundScope, testScheduler)
        dropped.transport.hold("A", DD30)
        dropped.connect("A")
        runCurrent()
        dropped.transport.connected -= "A"
        dropped.transport.emit(BleTransportEvent.Disconnected("A", 133))
        runCurrent()
        val droppedLine = fields(dropped.summaries().single())
        assertEquals("cancelled", droppedLine["end"])
        assertEquals("pending", droppedLine["dd30"])
        assertEquals("notRun", droppedLine["dd31"])
        assertEquals("missing", droppedLine["cc0d"])

        // A second connection event on the same device replaces the unfinished round.
        val replaced = Fixture(backgroundScope, testScheduler)
        replaced.transport.hold("A", DD21)
        replaced.connect("A")
        runCurrent()
        replaced.connect("A")
        runCurrent()
        assertEquals(1, replaced.summaries().size)
        val replacedLine = fields(replaced.summaries().single())
        assertEquals("cancelled", replacedLine["end"])
        assertEquals("1", replacedLine["gen"])
        assertEquals("pending", replacedLine["dd21"])
    }

    @Test
    fun anAcceptedAnswerFollowedAtOnceByADisconnectLeavesTheStepAnswered() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DD30)
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.EnablingGps, f.session("A").phase)

        // The camera answers the unlock write, and the link drops before the lane wakes to retire it.
        t.connected -= "A"
        t.answerWrite("A", DD30)
        t.emit(BleTransportEvent.Disconnected("A", 133))
        runCurrent()

        val line = fields(f.summaries().single())
        assertEquals("cancelled", line["end"])
        assertEquals("0ms/ok", line["dd30"]) // accepted is accepted, even if the worker never saw it
        assertEquals("notRun", line["dd31"]) // parked behind the answered write, never started
    }

    @Test
    fun delayedAuthRetryCannotStartWorkInAReconnectedGeneration() = runTest {
        val f = Fixture(backgroundScope, testScheduler, pairingPolicy =
            PairingRetryPolicy(firstRetryDelayMs = 0, retryDelayMs = 3_000))
        val t = f.transport
        t.hold("A", DD31)
        f.connect("A")
        runCurrent()
        repeat(2) {
            t.answerWrite("A", DD31, BleOperationStatus.AuthError)
            runCurrent()
        }
        assertEquals(2, f.session("A").pairingRetryCount)
        t.emit(BleTransportEvent.Disconnected("A", null))
        runCurrent()
        t.release("A", DD31)
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        val writes = t.writes.toList()
        assertEquals(listOf("cancelled", "ready"), f.summaries().map { fields(it)["end"] })
        val ready = fields(f.summaries().last())
        assertEquals("2", ready["gen"])
        assertEquals("0", ready["retries"])

        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(writes, t.writes)
        assertEquals(2, f.summaries().size)
        assertTrue(f.session("A").isLocationReady)
    }

    @Test
    fun timedOutRoundSealsOnceAndItsOldReplyCannotFinishTheNextRound() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DD21)
        f.connect("A")
        runCurrent()
        val oldRead = t.started("A")

        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(BleSessionPhase.Error, f.session("A").phase)
        assertFalse(t.isConnected("A"))
        val failed = fields(f.summaries().single())
        assertEquals("error", failed["end"])
        assertEquals("Timeout", failed["reason"])
        assertEquals("15000ms/timeout", failed["dd21"])

        f.connect("A")
        runCurrent()
        val currentRead = t.started("A")
        val response = BleTransportEvent.CharacteristicRead(
            "A", DD21, byteArrayOf(0, 0, 0, 0, 2), BleOperationStatus.Success,
        )
        t.emit(oldRead.answer(response))
        runCurrent()
        assertEquals(BleSessionPhase.ReadingConfig, f.session("A").phase)
        assertEquals(1, f.summaries().size)

        advanceTimeBy(25)
        t.emit(currentRead.answer(response))
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        val current = fields(f.summaries()[1])
        assertEquals("ready", current["end"])
        assertEquals("2", current["gen"])
        assertEquals("25ms/ok", current["dd21"])
        assertEquals("0", current["retries"])

        t.emit(oldRead.answer(response))
        t.emit(currentRead.answer(response))
        runCurrent()
        assertEquals(2, f.summaries().size)
    }

    @Test
    fun silentAdvisorySubscriptionLeavesRequiredSetupTimeToSucceed() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        f.transport.hold("A", DD01)
        f.connect("A")
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        val line = fields(f.summaries().single())
        assertEquals("15000ms/timeout", line["dd01"])
        assertEquals("15000ms/ok", line["dd21"])
        assertEquals("ready", line["end"])
    }

    /**
     * The phases the registry shows [id]'s session in, as a collector of the sessions sees
     * them. The collector is running once this returns.
     */
    private fun TestScope.observedPhases(f: Fixture, id: String): List<BleSessionPhase> {
        val phases = mutableListOf<BleSessionPhase>()
        backgroundScope.launch { f.orchestrator.sessions.collect { sessions -> sessions[id]?.let { phases += it.phase } } }
        runCurrent()
        return phases
    }

    @Test
    fun aSupersededDiscoveryRoundCannotEndTheRoundThatReplacedIt() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        val phases = observedPhases(f, "A")

        // The first round hangs on its service discovery.
        t.hold("A", DISCOVER)
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.DiscoveringServices, f.session("A").phase)

        // The same handle reports a second connection: a new round, whose discovery parks
        // behind the first one's on the lane and is answered as soon as it is its turn.
        t.release("A", DISCOVER)
        f.connect("A")
        runCurrent()
        assertEquals(1, f.summaries().size)
        assertEquals(2, f.session("A").connectionGeneration)

        // The first round's discovery times out. That ends nothing but its own wait: the round
        // that replaced it runs its handshake to Ready, with no Error and no failure on the way.
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
        assertFalse(phases.contains(BleSessionPhase.Error))
        assertNull(f.session("A").failure)
        assertNull(f.orchestrator.registry.failures.value["A"])

        val lines = f.summaries()
        assertEquals(listOf("cancelled", "ready"), lines.map { fields(it).getValue("end") })
        val superseded = fields(lines[0])
        assertEquals("1", superseded["gen"])
        assertEquals("1", superseded["seq"])
        assertEquals("pending", superseded["discovery"])
        val current = fields(lines[1])
        assertEquals("2", current["gen"])
        assertEquals("1", current["seq"])
        assertEquals("30000ms/ok", current["discovery"])
        assertEquals("30000ms/ok", current["dd31"])
        assertEquals("0", current["retries"])
    }

    @Test
    fun aSupersededDiscoveryRoundDoesNotStartASecondHandshake() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        val phases = observedPhases(f, "A")
        t.hold("A", DISCOVER)
        f.connect("A")
        runCurrent()
        t.release("A", DISCOVER)
        f.connect("A")
        runCurrent()
        assertEquals(1, f.summaries().size)

        // The first round's discovery succeeds after the second round began. Its answer only
        // frees the lane for the second round's own discovery: the superseded round must not
        // start a handshake on top of the one the current round starts.
        t.emit(BleTransportEvent.ServicesDiscovered("A", true))
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertFalse(phases.contains(BleSessionPhase.Error))

        val lines = f.summaries()
        assertEquals(listOf("cancelled", "ready"), lines.map { fields(it).getValue("end") })
        val current = fields(lines[1])
        assertEquals("2", current["gen"])
        assertEquals("1", current["seq"])
        assertEquals("0ms/ok", current["discovery"])
        // One subscription and one config read: a second handshake would count as retries.
        assertEquals("0ms/ok", current["dd01"])
        assertEquals("0", current["retries"])
    }

    @Test
    fun aDiscoveryQueuedByAReplacedRoundIsDroppedBeforeItStarts() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        val t = f.transport
        t.hold("A", DISCOVER)
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.DiscoveringServices, f.session("A").phase)

        // Two more connection events on the same handle while the first discovery holds the lane:
        // each starts a newer round, seals the one before it, and parks its own discovery behind
        // the one in flight.
        f.connect("A")
        runCurrent()
        f.connect("A")
        runCurrent()
        assertEquals(listOf("cancelled", "cancelled"), f.summaries().map { fields(it)["end"] })
        // Only the first round's discovery ever reached the transport; the two parked ones wait.
        assertEquals(1, t.discovers)

        // The first round's discovery is answered after its round was replaced. The second
        // round's parked discovery must be dropped — its round is gone — and only the third
        // round's own discovery may reach the transport.
        t.release("A", DISCOVER)
        t.emit(BleTransportEvent.ServicesDiscovered("A", true))
        runCurrent()

        assertTrue(f.session("A").isLocationReady)
        assertEquals(2, t.discovers)
        val lines = f.summaries()
        assertEquals(listOf("cancelled", "cancelled", "ready"), lines.map { fields(it)["end"] })
        val current = fields(lines[2])
        assertEquals("3", current["gen"])
        assertEquals("1", current["seq"])
        // The current round's discovery is its own first completion, not a retry of the two
        // discoveries its predecessors queued.
        assertEquals("0ms/ok", current["discovery"])
        assertEquals("0", current["retries"])
    }

    @Test
    fun aSummarySinkThatCancelsChangesNoProtocolPath() = runTest {
        // A sink that throws a CancellationException, as a cancelled emitting coroutine would.
        val lines = mutableListOf<String>()
        val f = Fixture(backgroundScope, testScheduler) { line ->
            lines += line
            throw CancellationException("the summary sink cancelled")
        }
        val t = f.transport
        f.connect("A")
        runCurrent()

        // Ready sealed the round before the session started, and the start still happened.
        assertTrue(f.session("A").isLocationReady)
        assertTrue(f.source.active)
        assertEquals(1, lines.size)
        assertTrue(lines.single().startsWith("Handshake summary "))

        // A preparation ends in its own result instead of the sink's cancellation.
        assertEquals("DIRECT-camera", f.orchestrator.prepareCameraWifi("A")?.ssid)
        assertEquals(2, lines.size)
        assertEquals("ready", wifiFields(lines[1])["end"])

        // The collection that routes the coordinator's events outlived both lines.
        t.connected -= "A"
        t.emit(BleTransportEvent.Disconnected("A", 133))
        runCurrent()
        assertTrue(f.orchestrator.sessions.value.isEmpty())
        assertEquals(2, lines.size)
    }

    @Test
    fun discoveryTimeoutEndsTheSummaryWithEveryLaterStepNotRun() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        f.transport.hold("A", DISCOVER)
        f.connect("A")
        runCurrent()
        assertTrue(f.lines.isEmpty())
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(BleSessionPhase.Error, f.session("A").phase)
        assertEquals(
            mapOf(
                "end" to "error", "reason" to "Timeout", "stage" to "DiscoverServices", "gen" to "1", "seq" to "1",
                "discovery" to "30000ms/timeout", "dd01" to "notRun", "dd21" to "notRun", "dd30" to "notRun",
                "dd31" to "notRun", "cc0d" to "notRun", "cc0e" to "notRun", "cc13" to "notRun",
                "retries" to "0", "total" to "30000ms",
            ),
            fields(f.summaries().single()) - "attempt",
        )
    }

    @Test
    fun wifiSummaryCoversTheMtuRequestMadeBeforeTheBootstrap() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        f.connect("A")
        runCurrent()
        val t = f.transport
        val wifiKeys = setOf(
            "attempt", "end", "stage", "mtuRequest", "mtuResult", "cc06ReadFailures", "cc06ParseFailures",
            "cc07ReadFailures", "cc07ParseFailures", "cachedMtu", "total",
        )
        fun wifiLines() = f.lines.filter { it.startsWith("Wi-Fi prepare summary ") }

        // No callback within the queue's three seconds: the bootstrap still runs and the line says so.
        t.mtu = 23
        t.wifiMtu = 517
        val timedOut = async { f.orchestrator.prepareCameraWifi("A") }
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals("DIRECT-camera", timedOut.await()?.ssid)
        assertEquals(1, wifiLines().size)
        val timeoutLine = wifiFields(wifiLines().single())
        assertEquals(wifiKeys, timeoutLine.keys)
        assertEquals(
            mapOf(
                "end" to "ready", "stage" to "bssid", "mtuRequest" to "517", "mtuResult" to "timeout",
                "cc06ReadFailures" to "0", "cc06ParseFailures" to "0", "cc07ReadFailures" to "0",
                "cc07ParseFailures" to "0", "cachedMtu" to "23", "total" to "3000ms",
            ),
            timeoutLine - "attempt",
        )

        // Negotiated: the line carries the value the link uses afterwards, not the one it started with.
        val negotiated = async { f.orchestrator.prepareCameraWifi("A") }
        runCurrent()
        t.emit(BleTransportEvent.MtuChanged("A", 517, BleOperationStatus.Success))
        runCurrent()
        assertEquals("DIRECT-camera", negotiated.await()?.ssid)
        val negotiatedLine = wifiFields(wifiLines().last()) - "attempt"
        assertEquals("ready", negotiatedLine["end"])
        assertEquals("ok", negotiatedLine["mtuResult"])
        assertEquals("517", negotiatedLine["cachedMtu"])
        assertEquals("0ms", negotiatedLine["total"])

        // Leaving while the MTU answer is still awaited ends the attempt in the MTU stage.
        val left = async { f.orchestrator.prepareCameraWifi("A") }
        runCurrent()
        left.cancel()
        runCurrent()
        val leftLine = wifiFields(wifiLines().last()) - "attempt"
        assertEquals("cancelled", leftLine["end"])
        assertEquals("mtu", leftLine["stage"])
        assertEquals("517", leftLine["mtuRequest"])
        assertEquals("pending", leftLine["mtuResult"])
        assertEquals(3, wifiLines().size)

        // Without a transmitting camera nothing is requested; the attempt still has its line.
        val failure = async { runCatching { f.orchestrator.prepareCameraWifi("B") } }
        runCurrent()
        assertTrue(failure.await().isFailure)
        val refusedLine = wifiFields(wifiLines().last()) - "attempt"
        assertEquals("bluetoothRequired", refusedLine["end"])
        assertEquals("none", refusedLine["mtuRequest"])
        assertEquals("skipped", refusedLine["mtuResult"])
        assertEquals("unknown", refusedLine["cachedMtu"])
        assertEquals(4, wifiLines().size)

        // The handshake summary of the connection is unaffected by the preparations that followed it.
        assertEquals(1, f.summaries().size)
    }

    @Test
    fun onlyAnInProgressUserExitEndsAWifiPreparationAsUserCancelled() = runTest {
        val f = Fixture(backgroundScope, testScheduler)
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        /** The network request of every attempt; never answered, so an attempt with credentials waits for it. */
        val request = object : CameraNetworkRequest<Unit> {
            private val channel = Channel<CameraNetworkEvent<Unit>>(Channel.UNLIMITED)
            override val events: Flow<CameraNetworkEvent<Unit>> = channel.receiveAsFlow()
            override fun close() = Unit
        }
        // Wired as the Android shell wires it: the preparation and the user's Cancel both reach the orchestrator.
        val controller = WifiRemoteController(
            backgroundScope, f.orchestrator.registry, { _, _ -> error("the manual connector is not used") },
            f.orchestrator::claimWifiControls, f.orchestrator::releaseWifiControls,
            automaticConnector = AutomaticWifiRemoteConnector(
                prepare = f.orchestrator::prepareCameraWifi,
                request = { request },
                openCamera = { _, _, _ -> error("the camera session is never opened") },
            ),
            onUserCancelRequested = f.orchestrator::noteWifiPreparationCancelledByUser,
        )
        fun preparations() = f.lines.filter { it.startsWith("Wi-Fi prepare summary ") }.map(::wifiFields)
        val ssid = Sony.WIFI_SSID_UUID

        /** The camera answers the SSID read a cancelled attempt left in flight, as a real link would; the lane is free again. */
        fun answerOrphanedRead() {
            f.transport.answerRead("A", ssid)
            runCurrent()
        }

        // The overlay's Cancel while the camera's SSID is awaited.
        f.transport.hold("A", ssid)
        controller.connectAutomatically("A")
        runCurrent()
        assertEquals(WifiRemotePhase.PreparingCamera, f.session("A").wifiRemote.phase)
        assertTrue(preparations().isEmpty())
        controller.disconnectOnUserRequest("A")
        runCurrent()
        assertNull(controller.owner.value)
        assertEquals("userCancelled", preparations().single()["end"])
        assertEquals("ssid", preparations().single()["stage"])
        answerOrphanedRead()

        // A passive disposal (Back routing or task removal) in the same situation, then the background policy.
        controller.connectAutomatically("A")
        runCurrent()
        assertEquals(WifiRemotePhase.PreparingCamera, f.session("A").wifiRemote.phase)
        WifiRemoteVisit("A", WifiSessionPurpose.Browse).let { visit ->
            assertTrue(controller.reuseVisit(visit))
            controller.onRemoteScreenDisposed(visit)
        }
        runCurrent()
        answerOrphanedRead()
        controller.connectAutomatically("A")
        runCurrent()
        assertEquals(WifiRemotePhase.PreparingCamera, f.session("A").wifiRemote.phase)
        controller.onAppVisibilityChanged(false)
        runCurrent()
        controller.onAppVisibilityChanged(true)
        assertEquals(listOf("userCancelled", "cancelled", "cancelled"), preparations().map { it["end"] })
        answerOrphanedRead()

        // A Cancel that finds no preparation in flight — the network approval is awaited — marks nothing, so the
        // next preparation, ended by a passive disposal, is an ordinary cancellation.
        f.transport.release("A", ssid)
        controller.connectAutomatically("A")
        runCurrent()
        assertEquals(WifiRemotePhase.AwaitingNetworkApproval, f.session("A").wifiRemote.phase)
        controller.disconnectOnUserRequest("A")
        runCurrent()
        assertNull(controller.owner.value)
        f.transport.hold("A", ssid)
        controller.connectAutomatically("A")
        runCurrent()
        WifiRemoteVisit("A", WifiSessionPurpose.Browse).let { visit ->
            assertTrue(controller.reuseVisit(visit))
            controller.onRemoteScreenDisposed(visit)
        }
        runCurrent()
        assertEquals(
            listOf("userCancelled", "cancelled", "cancelled", "ready", "cancelled"),
            preparations().map { it["end"] },
        )

        // A real active exit while the camera is awaiting its SSID is still marked as the user's request;
        // the next preparation, disposed passively, is not.
        answerOrphanedRead()
        f.transport.hold("A", ssid)
        controller.connectAutomatically("A")
        runCurrent()
        assertEquals(WifiRemotePhase.PreparingCamera, f.session("A").wifiRemote.phase)
        controller.disconnectOnUserRequest("A")
        runCurrent()
        answerOrphanedRead()
        assertEquals("userCancelled", preparations().last()["end"])
        f.transport.hold("A", ssid)
        controller.connectAutomatically("A")
        runCurrent()
        WifiRemoteVisit("A", WifiSessionPurpose.Browse).let { visit ->
            assertTrue(controller.reuseVisit(visit))
            controller.onRemoteScreenDisposed(visit)
        }
        runCurrent()
        assertEquals("cancelled", preparations().last()["end"])

        // The handshake summary of the connection is unaffected by the preparations that followed it.
        assertEquals(1, f.summaries().size)
    }

    /** One CC0D answer: the bytes and status the camera gave, the normalized result, and what the CC0E/CC13 steps then show. */
    private class CapabilityCase(
        val value: ByteArray,
        val status: BleOperationStatus,
        val expected: String,
        val laterSteps: String,
    )

    private companion object {
        const val DISCOVER = "discover"
        val DD01 = Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA
        val DD21 = Sony.CHARACTERISTIC_READ_UUID
        val DD30 = Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND
        val DD31 = Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND
        val CC0D = Sony.CAMERA_SUPPORT_UUID
        val CC13 = Sony.TIME_SYNC_CHARACTERISTIC_UUID
    }

    /** [sink] replaces the default one, which collects the lines; the attempt clock is the test's virtual time. */
    private class Fixture(
        scope: CoroutineScope,
        scheduler: TestCoroutineScheduler,
        pairingPolicy: PairingRetryPolicy = PairingRetryPolicy(),
        sink: ((String) -> Unit)? = null,
    ) {
        val lines = mutableListOf<String>()
        val source = FakeSource()
        val transport = FakeTransport()
        val orchestrator = CameraSessionOrchestrator(
            transport = transport,
            locationSource = source,
            deviceDao = FakeDao(),
            scope = scope,
            pairingPolicy = pairingPolicy,
            attemptNowMs = { scheduler.currentTime },
            attemptSink = sink ?: { line -> lines += line },
        ).also { it.start() }

        fun connect(id: String) {
            transport.connected += id
            transport.emit(BleTransportEvent.Connected(id))
        }

        fun session(id: String) = orchestrator.registry.get(id)!!
    }

    /** A location source that never has a fix; [active] tells whether the session started it. */
    private class FakeSource : LocationSource {
        override val locations = flowOf<GeoLocation>()
        var active = false
        override fun start(): Boolean {
            active = true
            return true
        }

        override fun stop() {
            active = false
        }

        override fun hasPreciseAuthorization() = true
    }

    /** Answers every operation at once unless the test holds or refuses it. */
    private class FakeTransport : TestBleTransport() {
        private val channel = Channel<BleTransportEvent>(Channel.UNLIMITED)
        override val events = channel.receiveAsFlow()

        val connected = mutableSetOf<String>()

        /** Every write handed to the transport, in initiation order. */
        val writes = mutableListOf<Pair<String, ByteArray>>()

        /** Lower-cased UUIDs of the characteristics the camera has; no CC0D or CC0E unless a test adds them. */
        val present = mutableSetOf(
            DD01, DD21, DD30, DD31, CC13,
            Sony.WIFI_ON_UUID, Sony.WIFI_SSID_UUID, Sony.WIFI_PASSWORD_UUID,
        ).mapTo(mutableSetOf()) { it.lowercase() }

        /** "<device>:<step>" pairs whose answer waits for the test; a step is a UUID or "discover". */
        private val held = mutableSetOf<String>()

        /** "<device>:<uuid>" reads and writes whose next answer is a refusal. */
        val refuseNext = mutableSetOf<String>()

        var mtu: Int? = null
        var wifiMtu: Int? = null

        /** Every discovery the queue handed to this transport, however many rounds queued one. */
        var discovers = 0

        fun key(id: String, uuid: String) = "$id:${uuid.lowercase()}"

        fun hold(id: String, vararg steps: String) {
            steps.forEach { held += "$id:${it.lowercase()}" }
        }

        /** Lets the steps be answered at once again; an operation already waiting keeps waiting. */
        fun release(id: String, vararg steps: String) {
            steps.forEach { held -= "$id:${it.lowercase()}" }
        }

        fun emit(event: BleTransportEvent) {
            channel.trySend(correlate(event))
        }

        fun answerRead(id: String, uuid: String, value: ByteArray? = null, status: BleOperationStatus = BleOperationStatus.Success) =
            emit(
                BleTransportEvent.CharacteristicRead(
                    id, uuid, value ?: when (uuid.lowercase()) {
                        Sony.WIFI_SSID_UUID -> byteArrayOf(3, 0, 0) + "DIRECT-camera".encodeToByteArray()
                        Sony.WIFI_PASSWORD_UUID -> byteArrayOf(3, 0, 0) + "password".encodeToByteArray()
                        CC0D.lowercase() -> byteArrayOf(3, 0, 4, 1)
                        else -> byteArrayOf(0, 0, 0, 0, 2)
                    },
                    if (refuseNext.remove(key(id, uuid))) BleOperationStatus.Failure else status,
                )
            )

        fun answerWrite(id: String, uuid: String, status: BleOperationStatus = BleOperationStatus.Success) =
            emit(
                BleTransportEvent.CharacteristicWritten(
                    id, uuid,
                    if (refuseNext.remove(key(id, uuid))) BleOperationStatus.Failure else status,
                )
            )

        fun answerSubscribe(id: String, uuid: String, status: BleOperationStatus = BleOperationStatus.Success) =
            emit(BleTransportEvent.SubscriptionChanged(id, uuid, true, status))

        private fun waiting(id: String, step: String) = "$id:${step.lowercase()}" in held

        override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) {
            if (started(identifier).token === token) connected.remove(identifier)
        }

        override fun isConnected(identifier: String) = identifier in connected

        override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
            characteristicUuid.lowercase() in present

        override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) =
            hasCharacteristic(identifier, characteristicUuid)

        override fun currentMtu(identifier: String) = mtu.takeIf { identifier in connected }

        override fun wifiMtuRequest(identifier: String) = wifiMtu

        /** Never answered by the fake: the queue's own bound, or a test's MtuChanged event, ends the wait. */
        override fun initiateMtuRequest(identifier: String, mtu: Int) = true

        override fun initiateDiscoverServices(identifier: String): Boolean {
            discovers++
            if (waiting(identifier, DISCOVER)) return true
            emit(BleTransportEvent.ServicesDiscovered(identifier, true))
            return true
        }

        override fun initiateRead(identifier: String, characteristicUuid: String): Boolean {
            if (!waiting(identifier, characteristicUuid)) answerRead(identifier, characteristicUuid)
            return true
        }

        override fun initiateWrite(identifier: String, characteristicUuid: String, value: ByteArray): Boolean {
            writes += characteristicUuid to value
            if (!waiting(identifier, characteristicUuid)) answerWrite(identifier, characteristicUuid)
            return true
        }

        override fun initiateSubscribe(identifier: String, characteristicUuid: String, enable: Boolean): Boolean {
            if (!waiting(identifier, characteristicUuid)) answerSubscribe(identifier, characteristicUuid)
            return true
        }
    }

    private class FakeDao : CameraDeviceDAO {
        override suspend fun getAllCameraDevices() = emptyList<CameraDevice>()
        override fun observeAllDevices() = flowOf(emptyList<CameraDevice>())
        override suspend fun insertDevice(device: CameraDevice) = Unit
        override suspend fun setDeviceName(deviceId: String, name: String, isCustom: Boolean) = Unit
        override suspend fun setDeviceInfo(mac: String, model: String?, firmware: String?, readAtMillis: Long) = 0
        override suspend fun getDeviceName(address: String): String? = null
        override suspend fun deleteDevice(device: CameraDevice) = Unit
        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) = Unit
        override suspend fun findDevice(address: String): CameraDevice? = null
        override suspend fun withdrawPlaceholder(deviceId: String, expectedVersion: Long, owner: String) = 0
        override suspend fun clearDisabledPlaceholder(deviceId: String, owner: String) = 0
        override suspend fun enablePlaceholder(deviceId: String, placeholderName: String, expectedVersion: Long, owner: String) = 0
        override suspend fun isDeviceAlwaysOnEnabled(address: String) = false
        override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
        override suspend fun isDeviceEnabled(address: String) = true
        override suspend fun getAlwaysOnEnabledDeviceCount() = 0
        override suspend fun getKeepActiveDeviceCount() = 0
        override suspend fun getEnabledDeviceCount() = 0
        override suspend fun setRemoteControlEnabled(deviceId: String, enabled: Boolean) = 0
        override suspend fun isRemoteControlEnabled(address: String) = false
    }
}
