package com.sasch.cameragps.sharednew.bluetooth.session

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleFailureStage
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.TestBleTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.sasch.cameragps.sharednew.database.FakeCameraDeviceDao
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.notification.TransmissionNotificationCoordinator
import com.sasch.cameragps.sharednew.ui.device.DevicePageState
import com.sasch.cameragps.sharednew.ui.device.DeviceRecoveryAction
import com.sasch.cameragps.sharednew.ui.device.PendingConnection
import com.sasch.cameragps.sharednew.ui.device.devicePagePresentation
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony

/** The characteristic and the bytes of a write, compared without the identity of its ByteArray. */
private fun writeContent(operation: BleOperation): Pair<String, String>? =
    (operation as? BleOperation.Write)?.let { it.characteristicUuid to it.value.contentToString() }

@OptIn(ExperimentalCoroutinesApi::class)
class CameraLocationLinkingTest {
    @BeforeTest
    fun disablePlatformLogging() {
        KmLogging.setLoggers()
    }

    @AfterTest
    fun restorePlatformLogging() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    @Test
    fun timeResultWaitAndRejectionDoNotGateGpsOrRestartHandshake() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasTimeResult = true
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        f.fix()
        runCurrent()
        assertTrue(f.transport.locationWrites().isNotEmpty())
        f.notify("A", Sony.INITIAL_SETTING_RESULT_UUID, byteArrayOf(7, 0, 4, 0, 0, 0, 0, 1))
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertEquals(1, f.transport.operations.count { it.second == BleOperation.DiscoverServices })
    }

    @Test
    fun optionalTimeWriteFailuresIncludingAuthAndInitiationFailureStillStartGps() = runTest {
        for (status in BleOperationStatus.entries) {
            val f = Fixture(backgroundScope)
            f.transport.timeWriteStatus = status
            f.connect("A")
            runCurrent()
            assertTrue(f.session("A").isLocationReady)
            assertTrue(f.source.active)
            assertEquals(0, f.session("A").pairingRetryCount)
            f.orchestrator.shutdownAll()
        }
        val f = Fixture(backgroundScope)
        f.transport.rejectTimeWrite = true
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertTrue(f.source.active)
    }

    @Test
    fun timedOutTimeWriteReleasesHandshakeAndLateCallbackCannotCompleteItAgain() = runTest {
        val f = Fixture(backgroundScope)
        val completed = mutableListOf<OrchestratorEvent.HandshakeCompleted>()
        backgroundScope.launch {
            f.orchestrator.events.collect { if (it is OrchestratorEvent.HandshakeCompleted) completed += it }
        }
        runCurrent()
        f.transport.holdTimeWrite = true
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.SyncingTime, f.session("A").phase)
        advanceTimeBy(15_001)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertTrue(f.source.active)
        assertEquals(1, completed.size)
        f.transport.completeWrite("A", Sony.TIME_SYNC_CHARACTERISTIC_UUID)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertEquals(1, completed.size)
        assertEquals(1, f.transport.operations.count { it.second == BleOperation.DiscoverServices })
    }

    @Test
    fun wifiCredentialsWaitForQueuedMtuCompletion() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.transport.operations.clear()
        f.transport.wifiMtu = 517
        val setup = async { f.orchestrator.prepareCameraWifi("A") }
        runCurrent()
        assertEquals<List<Pair<String, BleOperation>>>(
            listOf("A" to BleOperation.RequestMtu(517)),
            f.transport.operations
        )
        // An unrelated device's callback must not unblock credential reads.
        f.transport.emit(BleTransportEvent.MtuChanged("B", 517, BleOperationStatus.Success))
        runCurrent()
        assertEquals(1, f.transport.operations.size)
        f.transport.emit(BleTransportEvent.MtuChanged("A", 185, BleOperationStatus.Success))
        runCurrent()
        assertEquals("DIRECT-camera", setup.await()?.ssid)
        assertTrue(f.transport.operations.drop(1).any { it.second is BleOperation.Read })
    }

    @Test
    fun refusedMtuStillAllowsCamerasSupportingLongReads() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.transport.wifiMtu = 517
        val setup = async { f.orchestrator.prepareCameraWifi("A") }
        runCurrent()
        f.transport.emit(BleTransportEvent.MtuChanged("A", 23, BleOperationStatus.Failure))
        runCurrent()
        assertEquals("DIRECT-camera", setup.await()?.ssid)
    }

    @Test
    fun missingMtuCallbackAllowsWifiBootstrapAfterThreeSeconds() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.transport.operations.clear()
        f.transport.wifiMtu = 517
        val setup = async { f.orchestrator.prepareCameraWifi("A") }
        advanceTimeBy(2_999)
        assertEquals(listOf(BleOperation.RequestMtu(517)), f.transport.operations.map { it.second })

        advanceTimeBy(1)
        runCurrent()
        val start = f.transport.operations[1].second
        assertTrue(start is BleOperation.Write)
        assertEquals(Sony.WIFI_ON_UUID, start.characteristicUuid)
        assertTrue(setup.isCompleted)
        assertEquals("DIRECT-camera", setup.await()?.ssid)
    }

    @Test
    fun wifiWithoutManualMtuNegotiationKeepsExistingSequence() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.transport.operations.clear()
        val setup = async { f.orchestrator.prepareCameraWifi("A") }
        runCurrent()
        assertEquals("DIRECT-camera", setup.await()?.ssid)
        assertTrue(f.transport.operations.first().second is BleOperation.Write)
        assertTrue(f.transport.operations.none { it.second is BleOperation.RequestMtu })
    }

    @Test
    fun cancelledMtuWaitNeverStartsCameraWifi() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.transport.operations.clear()
        f.transport.wifiMtu = 517
        val setup = async { f.orchestrator.prepareCameraWifi("A") }
        runCurrent()
        setup.cancel()
        f.transport.emit(BleTransportEvent.MtuChanged("A", 185, BleOperationStatus.Success))
        runCurrent()
        assertEquals<List<Pair<String, BleOperation>>>(
            listOf("A" to BleOperation.RequestMtu(517)),
            f.transport.operations
        )
    }

    @Test
    fun connectionAndReconnectionStartDiscoveryWithoutAdvancingTime() = runTest {
        val f = Fixture(backgroundScope)
        repeat(2) {
            f.connect("A")
            runCurrent()

            assertEquals("A" to BleOperation.DiscoverServices, f.transport.operations.first())
            assertTrue(f.session("A").isLocationReady)
            assertEquals(0L, testScheduler.currentTime)

            f.transport.connected.remove("A")
            f.transport.emit(BleTransportEvent.Disconnected("A", null))
            runCurrent()
            f.transport.operations.clear()
        }
    }

    @Test
    fun subscribesBeforeTheUnchangedHandshakeAndSupportsCamerasWithoutDd01() = runTest {
        for (hasStatus in listOf(true, false)) {
            val f = Fixture(backgroundScope)
            f.transport.hasLocationStatus = hasStatus
            f.connect("A")
            runCurrent()
            val setup = listOf(
                BleOperation.Read(Sony.CHARACTERISTIC_READ_UUID),
                BleOperation.Write(
                    Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
                    Sony.GPS_ENABLE_COMMAND
                ),
                BleOperation.Write(
                    Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
                    Sony.GPS_ENABLE_COMMAND
                ),
            )
            val expected = if (hasStatus) {
                listOf(
                    BleOperation.Subscribe(
                        Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA,
                        true
                    )
                ) + setup
            } else setup
            assertEquals(expected, f.transport.operations.map { it.second }.drop(1).dropLast(1))
            assertTrue(f.session("A").isLocationReady)
            f.orchestrator.shutdownAll()
        }
    }

    @Test
    fun rejectedUnlockAndLockReachHandshakeError() = runTest {
        for (lock in listOf(false, true)) {
            val f = Fixture(backgroundScope)
            if (lock) f.transport.gpsLockWriteStatus = BleOperationStatus.Failure
            else f.transport.gpsUnlockWriteStatus = BleOperationStatus.Failure
            f.connect("A")
            runCurrent()

            // The failure is answered, so the queue moves on and the handshake must not wait forever.
            assertEquals(BleSessionPhase.Error, f.session("A").phase)
            assertEquals(
                BleFailure(BleFailureReason.GattFailure, BleFailureStage.Handshake),
                f.session("A").failure,
            )
            assertEquals(f.session("A").failure, f.orchestrator.liveStatus.statusOf("A")?.lastFailure)
            assertEquals(if (lock) 2 else 1, f.gpsSetupWrites().size) // nothing follows the rejected step
            assertTrue(f.transport.operations.none { (_, op) ->
                op is BleOperation.Write && op.characteristicUuid == Sony.TIME_SYNC_CHARACTERISTIC_UUID
            })
            f.fix()
            runCurrent()
            assertFalse(f.source.active)
            assertTrue(f.transport.locationWrites().isEmpty())
            f.orchestrator.shutdownAll()
        }
    }

    @Test
    fun retryAfterRejectedLockRediscoversAndReachesReady() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.gpsLockWriteStatus = BleOperationStatus.Failure
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.Error, f.session("A").phase)
        val rejected = f.transport.started("A")
        val response = BleTransportEvent.CharacteristicWritten(
            "A", Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND, BleOperationStatus.Success,
        )

        // The user taps Connect on the already-connected Error handle: discovery and handshake rerun.
        f.transport.gpsLockWriteStatus = BleOperationStatus.Success
        f.transport.holdGpsLockWrites = true
        f.transport.operations.clear()
        f.orchestrator.retryDiscoveryAndHandshake("a")
        runCurrent()
        val current = f.transport.started("A")
        f.transport.emit(rejected.answer(response))
        runCurrent()
        assertEquals(BleSessionPhase.LockingGps, f.session("A").phase)
        assertEquals(1L, f.session("A").connectionGeneration)
        assertTrue(f.transport.retired.isEmpty())
        f.transport.emit(current.answer(response))
        runCurrent()

        assertTrue(f.session("A").isLocationReady)
        assertNull(f.session("A").failure)
        assertNull(f.orchestrator.liveStatus.statusOf("A")?.lastFailure)
        assertEquals(1, f.transport.operations.count { it.second == BleOperation.DiscoverServices })
        assertEquals(
            listOf(
                Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
                Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
            ),
            f.gpsSetupWrites().map { it.characteristicUuid },
        )
        f.fix()
        runCurrent()
        assertEquals(1, f.transport.locationWrites().size)
    }

    @Test
    fun releaseOrUnmatchedFailureDoesNotAbortSetup() = runTest {
        // Baseline for the two counterexamples below: a Failure callback for DD30/DD31 that
        // completes the queued GPS_ENABLE_COMMAND write while the session waits for that step
        // ends the handshake in Error (rejectedUnlockAndLockReachHandshakeError). Each
        // counterexample changes exactly one of those four conditions.

        // Only the payload differs — same UUID, same phase (EnablingGps), a queued write, failed:
        // DD30 also carries commands that are not the handshake's, and they are not rejected writes.
        val otherCommand = Fixture(backgroundScope)
        otherCommand.transport.holdReads = true
        otherCommand.transport.holdOtherGpsCommandWrites = true
        otherCommand.transport.holdGpsUnlockWrites = true
        otherCommand.connect("A")
        runCurrent()
        assertTrue(
            otherCommand.orchestrator.port.writeCharacteristic(
                "A", Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND, byteArrayOf(0x7F),
            )
        )
        otherCommand.transport.completeRead("A")
        runCurrent()
        // The other command is in flight and the handshake waits behind it, in the unlock phase.
        assertEquals(BleSessionPhase.EnablingGps, otherCommand.session("A").phase)
        assertEquals(
            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND to byteArrayOf(0x7F).contentToString(),
            writeContent(otherCommand.transport.operations.last().second),
        )
        otherCommand.transport.completeWrite(
            "A", Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND, BleOperationStatus.Failure,
        )
        runCurrent()
        // The handshake's own unlock write took its turn: the rejected other command changed nothing.
        assertEquals(BleSessionPhase.EnablingGps, otherCommand.session("A").phase)
        assertNull(otherCommand.session("A").failure)
        assertEquals(
            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND to Sony.GPS_ENABLE_COMMAND.contentToString(),
            writeContent(otherCommand.transport.operations.last().second),
        )
        otherCommand.transport.completeWrite("A", Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND)
        runCurrent()
        assertTrue(otherCommand.session("A").isLocationReady)
        assertEquals(2, otherCommand.gpsSetupWrites().size)

        // Only the match differs — same UUID, same phase (LockingGps), failed, but it completes no
        // queued write. The lock write is answered and a stale failure for the same characteristic
        // follows at once: both are routed in the same pass, so the second still meets LockingGps,
        // the phase a rejected lock write is judged in.
        val unmatched = Fixture(backgroundScope)
        unmatched.transport.holdGpsLockWrites = true
        unmatched.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.LockingGps, unmatched.session("A").phase)
        unmatched.transport.completeWrite("A", Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND)
        unmatched.transport.emit(
            BleTransportEvent.CharacteristicWritten(
                "A", Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND, BleOperationStatus.Failure,
            )
        )
        runCurrent()
        assertTrue(unmatched.session("A").isLocationReady)
        assertNull(unmatched.session("A").failure)

        // A rejected location-lock release shares DD30 with the unlock write but is not the
        // handshake's; the shared-characteristic filter that predates the rejection exit keeps it out.
        val release = Fixture(backgroundScope)
        release.transport.holdReads = true
        release.transport.failLockReleaseWrites = true
        release.connect("A")
        runCurrent()
        assertTrue(
            release.orchestrator.port.writeCharacteristic(
                "A", Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND, Sony.LOCATION_LOCK_RELEASE_COMMAND,
            )
        )
        release.transport.completeRead("A")
        runCurrent()
        assertTrue(release.session("A").isLocationReady)
        assertEquals(2, release.gpsSetupWrites().size)

        // Another characteristic failing while GPS setup is in flight.
        val other = Fixture(backgroundScope)
        other.transport.holdGpsUnlockWrites = true
        other.transport.failRemoteWrites = true
        other.connect("A")
        runCurrent()
        other.notify("A", Sony.REMOTE_STATUS_UUID, byteArrayOf(2, 0xA0.toByte(), 0))
        runCurrent()
        assertTrue(other.orchestrator.triggerRemoteShutter("A"))
        other.transport.completeWrite("A", Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND)
        runCurrent()
        assertTrue(other.transport.remoteWrites().isNotEmpty())
        assertTrue(other.session("A").isLocationReady)
    }

    @Test
    fun authFailureStillRetries() = runTest {
        val f = Fixture(backgroundScope)
        val events = mutableListOf<OrchestratorEvent>()
        backgroundScope.launch { f.orchestrator.events.collect { events += it } }
        runCurrent()
        f.transport.gpsUnlockWriteStatus = BleOperationStatus.AuthError
        f.connect("A")
        runCurrent()

        // An authentication error keeps the pairing retry branch: counted, never a handshake Error.
        assertEquals(1, f.session("A").pairingRetryCount)
        assertNotEquals(BleSessionPhase.Error, f.session("A").phase)
        assertNull(f.session("A").failure)

        f.transport.gpsUnlockWriteStatus = BleOperationStatus.Success
        advanceTimeBy(3_001)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertEquals(0, f.session("A").pairingRetryCount)
        assertNull(f.session("A").failure)
        // The rejected attempt is not resumed mid-way: the retried handshake runs unlock and lock again.
        assertEquals(
            listOf(
                Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
                Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
                Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
            ),
            f.gpsSetupWrites().map { it.characteristicUuid },
        )
        assertEquals(
            2,
            f.transport.operations.count { (_, op) ->
                op is BleOperation.Read && op.characteristicUuid == Sony.CHARACTERISTIC_READ_UUID
            },
        )
        assertFalse(events.any { it is OrchestratorEvent.PairingFailed })
    }

    @Test
    fun pureGpsFlowRequestsNoMtuAndConfirmsTimeAfterCc0dReadFailure() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasCameraSupport = true
        f.transport.cameraSupportReadStatus = BleOperationStatus.Failure
        f.transport.hasTimeResult = true
        f.transport.timeResult = byteArrayOf(7, 0, 4, 1, 0, 0, 0, 0)
        // Were the GPS-only flow to ask for the photo transfer's MTU, this is the request it would make.
        f.transport.wifiMtu = 517
        f.connect("A")
        runCurrent()

        assertTrue(f.session("A").isLocationReady)
        assertEquals(TimeSyncOutcome.Applied, f.orchestrator.liveStatus.statusOf("A")?.timeSync?.outcome)
        assertEquals(1, f.transport.operations.count { (_, op) ->
            op is BleOperation.Read && op.characteristicUuid == Sony.CAMERA_SUPPORT_UUID
        })

        // Location transmission runs on its own, up to the camera's acknowledgement of the first packet.
        f.fix()
        runCurrent()
        assertEquals(1, f.transport.locationWrites().size)
        assertEquals(1, f.orchestrator.liveStatus.statusOf("A")?.gps?.writtenCount)
        assertEquals(0, f.transport.operations.count { it.second is BleOperation.RequestMtu })
    }

    @Test
    fun linkLossEventsOnlyForConnectedLinksAndNeverReplay() = runTest {
        val f = Fixture(backgroundScope)
        val losses = mutableListOf<String>()
        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        runCurrent()
        f.connect("A")
        runCurrent()
        f.transport.connected.remove("A")
        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        runCurrent()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { f.orchestrator.linkLosses.collect { losses += it } }
        assertEquals(emptyList(), losses)
        f.connect("A")
        runCurrent()
        f.transport.connected.remove("A")
        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        f.connect("A")
        runCurrent()
        assertEquals(listOf("A"), losses)
        assertEquals(setOf("A"), f.orchestrator.connectedDevices.value)
    }

    @Test
    fun transportConnectedSetSurvivesHandshakeFailureAndTracksEachLink() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.refusedSetup = Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND
        f.connect("A")
        runCurrent()
        assertEquals(setOf("A"), f.orchestrator.connectedDevices.value)
        assertEquals(BleSessionPhase.Error, f.session("A").phase)
        f.transport.refusedSetup = null
        f.connect("B")
        runCurrent()
        assertEquals(setOf("A", "B"), f.orchestrator.connectedDevices.value)
        f.transport.connected.remove("A")
        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        runCurrent()
        assertEquals(setOf("B"), f.orchestrator.connectedDevices.value)
        f.transport.connected.remove("B")
        f.transport.emit(BleTransportEvent.Disconnected("B", null))
        runCurrent()
        assertEquals(emptySet(), f.orchestrator.connectedDevices.value)
    }

    @Test
    fun transmissionNotificationWaitsForFirstLocationAndDoesNotRepeatForGpsUpdates() = runTest {
        val f = Fixture(backgroundScope)
        val updates = mutableListOf<Int>()
        TransmissionNotificationCoordinator(
            backgroundScope,
            f.orchestrator.sessions,
            f.orchestrator.locationManager.isTransmitting,
            publisher = object : TransmissionNotificationCoordinator.Publisher {
                override suspend fun show(cameraCount: Int) {
                    updates += cameraCount
                }

                override fun showIdle() {
                    updates += 0
                }
            },
        ).start()
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertTrue(f.source.active)
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS * 2)
        runCurrent()
        assertTrue(f.transport.locationWrites().isEmpty())
        assertEquals(listOf(0), updates)

        f.fix()
        runCurrent()
        assertEquals(1, f.transport.locationWrites().size)
        assertEquals(listOf(0, 1), updates)

        f.fix()
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS * 2)
        runCurrent()
        assertTrue(f.transport.locationWrites().size > 1)
        assertEquals(listOf(0, 1), updates)

        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        runCurrent()
        assertEquals(listOf(0, 1, 0), updates)
    }

    @Test
    fun disabledStatusKeepsWarningWhileGpsAndShutterContinue() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.fix()
        f.notify("A", Sony.REMOTE_STATUS_UUID, byteArrayOf(2, 0xA0.toByte(), 0))
        runCurrent()
        assertTrue(f.orchestrator.locationManager.isTransmitting.value)
        f.notify(
            "a",
            Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA.uppercase(),
            byteArrayOf(3, 1, 2, 0)
        )
        runCurrent()
        assertTrue(f.session("A").locationDisabledByCamera)
        assertTrue(f.session("A").remoteFeatureActive)
        assertTrue(f.transport.isConnected("A"))
        assertTrue(f.orchestrator.locationManager.isActive.value)
        assertTrue(f.orchestrator.locationManager.isTransmitting.value)
        assertFalse(f.transport.operations.any { (_, op) ->
            op is BleOperation.Write && op.characteristicUuid == Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND &&
                    op.value.contentEquals(byteArrayOf(0))
        })
        val sent = f.transport.locationWrites().size
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS * 2)
        runCurrent()
        assertTrue(f.transport.locationWrites().size > sent)
        assertTrue(f.source.active)
        assertTrue(f.orchestrator.triggerRemoteShutter("A"))
        runCurrent()
        assertTrue(f.transport.operations.any { (_, op) ->
            op is BleOperation.Write && op.characteristicUuid == Sony.REMOTE_CHARACTERISTIC_UUID &&
                    op.value.contentEquals(Sony.FULL_SHUTTER_DOWN_COMMAND)
        })
    }

    @Test
    fun disabledStatusDoesNotExcludeEitherCameraFromTransmission() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        f.connect("B")
        runCurrent()
        f.fix()
        runCurrent()
        f.notify("A", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, byteArrayOf(3, 1, 2, 0))
        runCurrent()
        assertTrue(f.source.active)
        assertEquals(setOf("A", "B"), f.orchestrator.registry.readyIdentifiers())
        f.transport.operations.clear()
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertEquals(setOf("A", "B"), f.transport.locationWrites().map { it.first }.toSet())
    }

    @Test
    fun disabledStatusDuringConfigReadOrUnlockDoesNotSkipGpsSetup() = runTest {
        for (duringRead in listOf(true, false)) {
            val f = Fixture(backgroundScope)
            f.transport.holdReads = duringRead
            f.transport.holdGpsUnlockWrites = !duringRead
            f.connect("A")
            runCurrent()
            f.notify(
                "A",
                Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA,
                Sony.LOCATION_TRANSFER_DISABLED
            )
            runCurrent()
            assertTrue(f.session("A").locationDisabledByCamera)
            assertFalse(f.source.active) // The handshake must still finish first.
            if (duringRead) {
                f.transport.completeRead("A")
            } else {
                f.transport.holdGpsUnlockWrites = false
                f.transport.completeWrite("A", Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND)
            }
            runCurrent()
            assertTrue(f.session("A").isLocationReady)
            assertTrue(f.session("A").locationDisabledByCamera)
            assertTrue(f.source.active)
            val gpsWrites =
                f.transport.operations.map { it.second }.filterIsInstance<BleOperation.Write>()
                    .filter {
                        it.characteristicUuid in setOf(
                            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
                            Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
                        )
                    }
            assertEquals(
                listOf(
                    BleOperation.Write(
                        Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
                        Sony.GPS_ENABLE_COMMAND
                    ),
                    BleOperation.Write(
                        Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
                        Sony.GPS_ENABLE_COMMAND
                    ),
                ), gpsWrites
            )
            f.fix()
            runCurrent()
            assertEquals(1, f.transport.locationWrites().size)
            f.transport.connected.remove("A")
            f.transport.emit(BleTransportEvent.Disconnected("A", null))
            runCurrent()
            assertFalse(f.source.active)
            f.transport.holdReads = false
            f.connect("A")
            runCurrent()
            assertFalse(f.session("A").locationDisabledByCamera)
            assertTrue(f.session("A").isLocationReady)
            f.orchestrator.shutdownAll()
        }
    }

    @Test
    fun lateAndDuplicateStatusNotificationsOnlyUpdateTheWarning() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.fix()
        runCurrent()
        f.transport.operations.clear()
        for (disabled in listOf(true, true, false, false, true)) {
            f.notify(
                "A", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA,
                if (disabled) Sony.LOCATION_TRANSFER_DISABLED else Sony.LOCATION_TRANSFER_AVAILABLE
            )
            runCurrent()
            assertEquals(disabled, f.session("A").locationDisabledByCamera)
            assertTrue(f.session("A").isLocationReady)
            assertTrue(f.source.active)
            assertTrue(f.orchestrator.locationManager.isTransmitting.value)
            // No lock release, repeated handshake, or immediate extra GPS packet.
            assertTrue(f.transport.operations.isEmpty())
        }
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertEquals(1, f.transport.locationWrites().size)
    }

    @Test
    fun availableStatusDuringSetupDoesNotRestartOrPrematurelyCompleteTheHandshake() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.holdReads = true
        f.connect("A")
        runCurrent()
        for (value in listOf(Sony.LOCATION_TRANSFER_DISABLED, Sony.LOCATION_TRANSFER_AVAILABLE)) {
            f.notify("A", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, value)
            runCurrent()
        }
        assertFalse(f.session("A").locationDisabledByCamera)
        assertFalse(f.source.active)
        assertFalse(f.session("A").isLocationReady)
        f.transport.completeRead("A")
        runCurrent()
        assertTrue(f.source.active)
        assertEquals(1, f.transport.operations.count { (_, op) -> op is BleOperation.Read })
    }

    @Test
    fun ignoresUnknownPayloadsOtherCharacteristicsAndNotificationsAfterDisconnect() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        for (payload in listOf(
            byteArrayOf(),
            byteArrayOf(3, 1, 2),
            byteArrayOf(3, 1, 2, 1),
            byteArrayOf(3, 1, 2, 0, 0)
        )) {
            f.notify("A", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, payload)
        }
        f.notify("A", Sony.CHARACTERISTIC_READ_UUID, byteArrayOf(3, 1, 2, 0))
        runCurrent()
        assertFalse(f.session("A").locationDisabledByCamera)
        f.transport.connected.remove("A")
        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        f.notify("A", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, byteArrayOf(3, 1, 2, 0))
        runCurrent()
        assertTrue(f.orchestrator.sessions.value.isEmpty())
    }

    @Test
    fun linkDroppedForInsufficientAuthenticationIsReportedAsAnAuthenticationFailure() = runTest {
        // ATT "insufficient authentication" (0x05) and "insufficient encryption" (0x0f): the camera
        // ends a ready link when the stored pairing no longer satisfies its encryption.
        for (status in listOf(5, 15)) {
            val f = Fixture(backgroundScope)
            f.connect("A")
            runCurrent()
            assertTrue(f.session("A").isLocationReady)
            assertNull(f.orchestrator.liveStatus.statusOf("A")?.lastFailure)

            f.transport.connected.remove("A")
            f.transport.emit(BleTransportEvent.Disconnected("A", status))
            runCurrent()

            assertTrue(f.orchestrator.sessions.value.isEmpty())
            val live = f.orchestrator.liveStatus.statusOf("A")
            assertEquals(
                BleFailure(BleFailureReason.AuthenticationFailed, BleFailureStage.Handshake, status),
                live?.lastFailure,
                "GATT status $status",
            )
            // The device page reads that failure: a link failure with the pairing-repair guide,
            // not an unclassified error offering only a retry.
            val page = devicePagePresentation(null, PendingConnection.None, live, null, 0L)
            assertEquals(DevicePageState.LinkFailure, page.state, "GATT status $status")
            assertEquals(BleFailureReason.AuthenticationFailed, page.linkFailure, "GATT status $status")
            assertEquals(DeviceRecoveryAction.Troubleshoot(GuideTopic.Repair), page.recovery, "GATT status $status")
            f.orchestrator.shutdownAll()
        }
    }

    @Test
    fun linkClosedWithStatusZeroIsNotReportedAsAFailure() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        assertTrue(f.session("A").isLocationReady)

        f.transport.connected.remove("A")
        f.transport.emit(BleTransportEvent.Disconnected("A", 0))
        runCurrent()

        assertTrue(f.orchestrator.sessions.value.isEmpty())
        val live = f.orchestrator.liveStatus.statusOf("A")
        assertNull(live?.lastFailure)
        val page = devicePagePresentation(null, PendingConnection.None, live, null, 0L)
        assertNull(page.linkFailure)
        assertEquals(DevicePageState.Disconnected, page.state)
        assertEquals(DeviceRecoveryAction.Connect, page.recovery)
        f.orchestrator.shutdownAll()
    }

    @Test
    fun liveDeliveryUsesRealPerCameraGattResults() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        f.connect("B")
        runCurrent()
        fun delivery(id: String) = f.orchestrator.liveStatus.statusOf(id)!!.delivery
        assertEquals(LocationDeliveryState.WaitingForFix, delivery("A"))
        f.transport.holdLocationWrites = true
        f.fix()
        runCurrent()
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("A"))
        assertEquals(LocationDeliveryState.WaitingForWrite, delivery("B"))
        f.transport.completeWrite("A", Sony.CHARACTERISTIC_UUID)
        f.transport.completeWrite("B", Sony.CHARACTERISTIC_UUID, BleOperationStatus.Failure)
        runCurrent()
        assertEquals(LocationDeliveryState.Written, delivery("A"))
        assertEquals(LocationDeliveryState.WriteFailed, delivery("B"))
        f.notify("B", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, byteArrayOf(3, 1, 2, 0))
        runCurrent()
        assertEquals(LocationDeliveryState.DisabledByCamera, delivery("B"))
        val count = f.transport.locationWrites().size
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        assertEquals(count + 2, f.transport.locationWrites().size)
    }

    @Test
    fun disabledStatusDoesNotDropParkedLocationPacketsOrRemoteCommands() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        f.transport.holdLocationWrites = true
        f.fix()
        runCurrent()
        assertEquals(1, f.transport.locationWrites().size) // in flight, cannot recall
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent() // second location packet is now parked behind the first
        f.notify("A", Sony.REMOTE_STATUS_UUID, byteArrayOf(2, 1, 1))
        runCurrent()
        assertTrue(f.orchestrator.triggerRemoteShutter("A"))
        f.notify("A", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, byteArrayOf(3, 1, 2, 0))
        runCurrent()
        f.transport.completeWrite("A", Sony.CHARACTERISTIC_UUID)
        runCurrent()
        assertEquals(2, f.transport.locationWrites().size)
        f.transport.completeWrite("A", Sony.CHARACTERISTIC_UUID)
        runCurrent()
        assertTrue(f.transport.operations.any { (_, op) ->
            op is BleOperation.Write && op.characteristicUuid == Sony.REMOTE_CHARACTERISTIC_UUID
        })
    }

    @Test
    fun readsCameraSettingsAfterHandshakeWithoutWritingDefaultsOrRestartingSetup() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.transport.settingValues[Sony.AUTO_TIME_CORRECTION_UUID] = byteArrayOf(1)
        f.connect("A")
        runCurrent()
        assertEquals(true, f.session("A").autoTimeCorrection.enabled)
        assertEquals(false, f.session("A").autoAreaAdjustment.enabled)
        assertEquals(true, f.session("A").autoTimeCorrection.supported)
        assertEquals(true, f.session("A").autoAreaAdjustment.supported)
        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
        assertEquals(1, f.transport.operations.count { (_, op) ->
            op is BleOperation.Read && op.characteristicUuid == Sony.CHARACTERISTIC_READ_UUID
        })
        assertTrue(f.transport.operations.takeLast(2).all { (_, op) ->
            op is BleOperation.Read && CameraAutoCorrectionSetting.fromUuid(op.characteristicUuid) != null
        })
        assertTrue(f.transport.operations.none { (_, op) ->
            op is BleOperation.Write && CameraAutoCorrectionSetting.fromUuid(op.characteristicUuid) != null
        })
    }

    @Test
    fun readOnlySettingStaysUnsupportedWhileWritableSettingIsAvailable() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.transport.readOnlySettings += Sony.AUTO_TIME_CORRECTION_UUID
        f.connect("A")
        runCurrent()

        assertEquals(false, f.session("A").autoTimeCorrection.supported)
        assertEquals(null, f.session("A").autoTimeCorrection.enabled)
        assertEquals(true, f.session("A").autoAreaAdjustment.supported)
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Time, true)
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Area, true)
        runCurrent()

        assertTrue(f.transport.operations.none { (_, op) ->
            (op is BleOperation.Read && op.characteristicUuid == Sony.AUTO_TIME_CORRECTION_UUID) ||
                    (op is BleOperation.Write && op.characteristicUuid == Sony.AUTO_TIME_CORRECTION_UUID)
        })
        assertEquals(true, f.session("A").autoAreaAdjustment.enabled)
    }

    @Test
    fun writableSettingIsNotExposedUntilCameraReturnsAValidValue() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.transport.holdSettingReads = true
        f.connect("A")
        runCurrent()

        assertTrue(f.session("A").autoTimeCorrection.pending)
        assertEquals(null, f.session("A").autoTimeCorrection.supported)
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Time, true)
        runCurrent()
        assertTrue(f.transport.operations.none { (_, op) ->
            op is BleOperation.Write && CameraAutoCorrectionSetting.fromUuid(op.characteristicUuid) != null
        })

        f.transport.holdSettingReads = false
        f.transport.emit(
            BleTransportEvent.CharacteristicRead(
                "A", Sony.AUTO_TIME_CORRECTION_UUID, byteArrayOf(1), BleOperationStatus.Success,
            )
        )
        runCurrent()
        assertEquals(true, f.session("A").autoTimeCorrection.supported)
        assertEquals(true, f.session("A").autoTimeCorrection.enabled)
        assertEquals(true, f.session("A").autoAreaAdjustment.supported)
    }

    @Test
    fun failedRefreshPreservesSupportedSettingAndLastConfirmedValue() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.transport.settingValues[Sony.AUTO_TIME_CORRECTION_UUID] = byteArrayOf(1)
        f.connect("A")
        runCurrent()

        f.transport.failSettingReads = true
        f.orchestrator.refreshAutoCorrectionSettings("A")
        runCurrent()
        assertEquals(true, f.session("A").autoTimeCorrection.supported)
        assertEquals(true, f.session("A").autoTimeCorrection.enabled)
        assertTrue(f.session("A").autoTimeCorrection.failed)
        assertFalse(f.session("A").autoTimeCorrection.pending)

        f.transport.failSettingReads = false
        f.transport.settingValues[Sony.AUTO_TIME_CORRECTION_UUID] = byteArrayOf(0)
        f.orchestrator.refreshAutoCorrectionSettings("A")
        runCurrent()
        assertEquals(false, f.session("A").autoTimeCorrection.enabled)
        assertFalse(f.session("A").autoTimeCorrection.failed)
    }

    @Test
    fun settingsWaitForAcknowledgementAndRetainConfirmedValueOnFailure() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.connect("A")
        f.connect("B")
        runCurrent()
        f.transport.holdSettingWrites = true
        f.orchestrator.setAutoCorrectionSetting("a", CameraAutoCorrectionSetting.Time, true)
        f.orchestrator.setAutoCorrectionSetting("a", CameraAutoCorrectionSetting.Time, true)
        runCurrent()
        assertEquals(false, f.session("A").autoTimeCorrection.enabled)
        assertTrue(f.session("A").autoTimeCorrection.pending)
        val writes = f.transport.operations.map { it.second }.filterIsInstance<BleOperation.Write>()
            .filter { it.characteristicUuid == Sony.AUTO_TIME_CORRECTION_UUID }
        assertEquals(1, writes.size)
        assertTrue(writes.single().value.contentEquals(byteArrayOf(1)))
        f.transport.completeWrite("A", Sony.AUTO_TIME_CORRECTION_UUID)
        runCurrent()
        assertEquals(true, f.session("A").autoTimeCorrection.enabled)
        assertEquals(false, f.session("B").autoTimeCorrection.enabled)
        assertFalse(f.session("A").autoTimeCorrection.pending)
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Time, false)
        runCurrent()
        assertTrue(
            (f.transport.operations.last().second as BleOperation.Write).value.contentEquals(
                byteArrayOf(0)
            )
        )
        f.transport.emit(
            BleTransportEvent.CharacteristicWritten(
                "A", Sony.AUTO_TIME_CORRECTION_UUID, BleOperationStatus.AuthError,
            )
        )
        runCurrent()
        assertEquals(true, f.session("A").autoTimeCorrection.enabled)
        assertTrue(f.session("A").autoTimeCorrection.failed)
        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
    }

    @Test
    fun unsupportedAndMalformedSettingsStayUnknownAndCanBeRefreshed() = runTest {
        val f = Fixture(backgroundScope)
        f.connect("A")
        runCurrent()
        assertEquals(false, f.session("A").autoTimeCorrection.supported)
        val count = f.transport.operations.size
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Time, true)
        runCurrent()
        assertEquals(count, f.transport.operations.size)
        f.transport.hasAutoCorrection = true
        for (bytes in listOf(byteArrayOf(), byteArrayOf(2), byteArrayOf(1, 0))) {
            f.transport.settingValues[Sony.AUTO_TIME_CORRECTION_UUID] = bytes
            f.orchestrator.refreshAutoCorrectionSettings("A")
            runCurrent()
            assertEquals(null, f.session("A").autoTimeCorrection.enabled)
            assertTrue(f.session("A").autoTimeCorrection.supported != true)
            assertTrue(f.session("A").autoTimeCorrection.failed)
        }
        f.transport.settingValues[Sony.AUTO_TIME_CORRECTION_UUID] = byteArrayOf(1)
        f.orchestrator.refreshAutoCorrectionSettings("A")
        runCurrent()
        assertEquals(true, f.session("A").autoTimeCorrection.enabled)
        assertFalse(f.session("A").autoTimeCorrection.failed)
    }

    @Test
    fun timeoutClearsBusyAndDisconnectPreventsOldWritesUpdatingReconnectedCamera() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.connect("A")
        runCurrent()
        f.transport.holdSettingWrites = true
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Area, true)
        runCurrent()
        advanceTimeBy(15_001)
        runCurrent()
        assertTrue(f.session("A").autoAreaAdjustment.failed)
        assertFalse(f.session("A").autoAreaAdjustment.pending)
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Area, true)
        runCurrent()
        f.transport.connected.remove("A")
        f.transport.emit(BleTransportEvent.Disconnected("A", null))
        runCurrent()
        assertTrue(f.orchestrator.sessions.value.isEmpty())
        f.connect("A")
        runCurrent()
        f.transport.completeWrite("A", Sony.AUTO_AREA_ADJUSTMENT_UUID)
        runCurrent()
        assertEquals(false, f.session("A").autoAreaAdjustment.enabled)
        assertFalse(f.session("A").autoAreaAdjustment.pending)
    }

    @Test
    fun cameraSettingsRemainEditableWithLocationLinkingDisabled() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.connect("A")
        runCurrent()
        f.notify("A", Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA, byteArrayOf(3, 1, 2, 0))
        runCurrent()
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Area, true)
        runCurrent()
        assertEquals(true, f.session("A").autoAreaAdjustment.enabled)
        assertTrue(f.session("A").locationDisabledByCamera)
        assertTrue(f.source.active)
    }

    @Test
    fun failedReadsAndWritesThatCannotStartLeaveTheHandshakeReadyAndAllowRetry() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.hasAutoCorrection = true
        f.transport.failSettingReads = true
        f.connect("A")
        runCurrent()
        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
        assertTrue(f.session("A").autoTimeCorrection.failed)
        assertEquals(null, f.session("A").autoTimeCorrection.enabled)
        assertEquals(null, f.session("A").autoTimeCorrection.supported)
        f.transport.failSettingReads = false
        f.orchestrator.refreshAutoCorrectionSettings("A")
        runCurrent()
        assertEquals(false, f.session("A").autoTimeCorrection.enabled)
        f.transport.rejectSettingWrites = true
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Time, true)
        runCurrent()
        assertFalse(f.session("A").autoTimeCorrection.pending)
        assertTrue(f.session("A").autoTimeCorrection.failed)
        assertEquals(false, f.session("A").autoTimeCorrection.enabled)
        f.transport.rejectSettingWrites = false
        f.orchestrator.setAutoCorrectionSetting("A", CameraAutoCorrectionSetting.Time, true)
        runCurrent()
        assertEquals(true, f.session("A").autoTimeCorrection.enabled)
        assertFalse(f.session("A").autoTimeCorrection.failed)
    }

    @Test
    fun cc09AvailabilityDoesNotControlBluetoothRemoteOrSuppressProbes() = runTest {
        val f = Fixture(backgroundScope)
        f.dao.remoteEnabled = true
        f.transport.hasCameraStatus = true
        f.connect("A")
        runCurrent()
        // The app no longer auto-starts remote monitoring after the handshake (the UI
        // entry points are gone); enable it explicitly to exercise the FF01/FF02 path.
        f.orchestrator.setRemoteMonitoring("A", true)
        runCurrent()
        assertFalse(f.session("A").remoteFeatureActive)
        assertTrue(f.transport.operations.none { (_, op) ->
            op == BleOperation.Subscribe(Sony.CAMERA_STATUS_UUID, true) ||
                    op == BleOperation.Read(Sony.CAMERA_STATUS_UUID)
        })
        f.notify("A", Sony.CAMERA_STATUS_UUID, byteArrayOf(3, 0, 3, 1))
        runCurrent()
        assertFalse(f.session("A").remoteFeatureActive)
        advanceTimeBy(501)
        runCurrent()
        assertTrue(f.transport.remoteWrites().isNotEmpty())
        assertTrue(f.session("A").remoteFeatureActive)
        f.notify("A", Sony.CAMERA_STATUS_UUID, byteArrayOf(3, 0, 3, 0))
        runCurrent()
        assertTrue(f.session("A").remoteFeatureActive)
        assertTrue(f.session("A").isLocationReady)
    }

    @Test
    fun remoteWriteFailureResumesProbesAndRecoversWithoutCc09Notifications() = runTest {
        val f = Fixture(backgroundScope)
        f.dao.remoteEnabled = true
        f.transport.hasCameraStatus = true
        f.connect("A")
        runCurrent()
        // The app no longer auto-starts remote monitoring after the handshake (the UI
        // entry points are gone); enable it explicitly to exercise the FF01/FF02 path.
        f.orchestrator.setRemoteMonitoring("A", true)
        runCurrent()
        advanceTimeBy(501)
        runCurrent()
        assertTrue(f.session("A").remoteFeatureActive)
        f.transport.failRemoteWrites = true
        assertTrue(f.orchestrator.triggerRemoteShutter("A"))
        runCurrent()
        assertFalse(f.session("A").remoteFeatureActive)
        f.transport.operations.clear()
        advanceTimeBy(3_501)
        runCurrent()
        assertTrue(f.transport.remoteWrites().size >= 2)
        assertFalse(f.session("A").remoteFeatureActive)
        f.transport.failRemoteWrites = false
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(f.session("A").remoteFeatureActive)
        f.transport.operations.clear()
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(f.transport.remoteWrites().isEmpty())
    }

    @Test
    fun ff02RefusalResumesProbesEvenWhenCc09ReportsAvailable() = runTest {
        val f = Fixture(backgroundScope)
        f.dao.remoteEnabled = true
        f.transport.hasCameraStatus = true
        f.connect("A")
        runCurrent()
        // The app no longer auto-starts remote monitoring after the handshake (the UI
        // entry points are gone); enable it explicitly to exercise the FF01/FF02 path.
        f.orchestrator.setRemoteMonitoring("A", true)
        runCurrent()
        advanceTimeBy(501)
        runCurrent()
        assertTrue(f.session("A").remoteFeatureActive)
        f.transport.failRemoteWrites = true
        f.notify("A", Sony.REMOTE_STATUS_UUID, byteArrayOf(2, 0xC3.toByte(), 0))
        f.notify("A", Sony.CAMERA_STATUS_UUID, byteArrayOf(3, 0, 3, 1))
        runCurrent()
        assertFalse(f.session("A").remoteFeatureActive)
        f.transport.operations.clear()
        advanceTimeBy(501)
        runCurrent()
        assertTrue(f.transport.remoteWrites().isNotEmpty())
        f.orchestrator.setRemoteMonitoring("A", false)
        f.transport.operations.clear()
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(f.transport.remoteWrites().isEmpty())
    }

    @Test
    fun slowCameraResumesAtNewestFixWhileOtherCameraKeepsReceivingUpdates() = runTest {
        val f = Fixture(backgroundScope)
        f.source.elapsed = { testScheduler.currentTime }
        f.connect("A")
        f.connect("B")
        runCurrent()
        f.transport.slowLocationDevices += "A"

        f.fix(elapsed = testScheduler.currentTime)
        runCurrent()
        repeat(24) {
            f.fix(latitude = 52.0 + it / 100.0, elapsed = testScheduler.currentTime)
            runCurrent()
            advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS)
            runCurrent()
        }
        // Both cameras remain ready, but only B receives every tick.
        assertEquals(25, f.transport.locationWrites().count { it.first == "B" })
        assertEquals(9, f.transport.locationWrites().count { it.first == "A" })
        f.fix(latitude = 53.0, elapsed = testScheduler.currentTime)
        runCurrent()
        advanceTimeBy(Sony.LOCATION_UPDATE_INTERVAL_MS)
        runCurrent()
        val writes = f.transport.locationWrites()
        val latestPacket = (writes.last { it.first == "B" }.second as BleOperation.Write).value
        val beforeRecovery = writes.count { it.first == "A" }
        f.transport.slowLocationDevices.clear()
        f.transport.completeWrite("A", Sony.CHARACTERISTIC_UUID)
        runCurrent()
        val writesAfterRecovery = f.transport.locationWrites().filter { it.first == "A" }
        assertEquals(beforeRecovery + 1, writesAfterRecovery.size)
        assertTrue(latestPacket.contentEquals((writesAfterRecovery.last().second as BleOperation.Write).value))
    }

    @Test
    fun successfulUnlockDoesNotRefillTheAuthBudgetForLock() = runTest {
        val f = Fixture(backgroundScope, PairingRetryPolicy(maxRetries = 2, retryDelayMs = 100, firstRetryDelayMs = 0))
        val failures = mutableListOf<OrchestratorEvent.PairingFailed>()
        backgroundScope.launch {
            f.orchestrator.events.collect { if (it is OrchestratorEvent.PairingFailed) failures += it }
        }
        runCurrent()
        f.transport.gpsLockWriteStatus = BleOperationStatus.AuthError
        f.connect("A")
        runCurrent()
        assertEquals(4, f.gpsSetupWrites().size) // Original attempt and the immediate retry.
        advanceTimeBy(101)
        runCurrent()
        assertEquals(6, f.gpsSetupWrites().size)
        assertEquals(BleSessionPhase.Error, f.session("A").phase)
        assertEquals(BleFailureReason.AuthenticationFailed, f.session("A").failure?.reason)
        assertEquals(listOf(OrchestratorEvent.PairingFailed("A")), failures)

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(6, f.gpsSetupWrites().size)
        f.transport.holdGpsLockWrites = true
        f.orchestrator.retryDiscoveryAndHandshake("A")
        runCurrent()
        assertEquals(0, f.session("A").pairingRetryCount)
        f.transport.completeWrite("A", Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND, BleOperationStatus.AuthError)
        runCurrent()
        assertEquals(1, f.session("A").pairingRetryCount)
        f.transport.completeWrite("A", Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND)
        runCurrent()
        assertTrue(f.session("A").isLocationReady)
        assertEquals(1, failures.size)
    }

    @Test
    fun pendingConfigReadRetrySurvivesLaterSubscriptionAuthError() = runTest {
        // DD01+DD21 camera, Android production policy: the first auth retry is immediate, later
        // ones wait retryDelayMs. DD21's config read auth-fails twice, so its retry is still
        // waiting when DD01's second subscription attempt auth-fails too. The pending DD21 retry
        // must survive that unrelated step's auth error, fire, and complete the handshake.
        val f = Fixture(backgroundScope, PairingRetryPolicy(maxRetries = 10, retryDelayMs = 100, firstRetryDelayMs = 0))
        val dd01 = Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA
        f.transport.subscribeStatuses[dd01] = BleOperationStatus.AuthError
        f.transport.configReadStatus = BleOperationStatus.AuthError
        f.connect("A")
        runCurrent()
        val readsBefore = f.transport.operations.count { it.second is BleOperation.Read }
        f.transport.subscribeStatuses[dd01] = BleOperationStatus.Success
        f.transport.configReadStatus = BleOperationStatus.Success
        advanceTimeBy(101)
        runCurrent()
        assertTrue(f.transport.operations.count { it.second is BleOperation.Read } > readsBefore)
        assertEquals(BleSessionPhase.Transmitting, f.session("A").phase)
        assertTrue(f.session("A").isLocationReady)
    }

    @Test
    fun lateAndUnownedConfigAnswersNeverRestartGpsSetup() = runTest {
        val f = Fixture(backgroundScope)
        f.transport.holdGpsUnlockWrites = true
        f.connect("A")
        runCurrent()
        for (phase in listOf(BleSessionPhase.EnablingGps, BleSessionPhase.Transmitting)) {
            assertEquals(phase, f.session("A").phase)
            val setup = f.gpsSetupWrites().size
            // Even a matched queue operation must belong to this round's config step.
            f.transport.holdReads = true
            f.orchestrator.port.readCharacteristic("A", Sony.CHARACTERISTIC_READ_UUID)
            runCurrent()
            for (status in BleOperationStatus.entries) {
                f.transport.emit(BleTransportEvent.CharacteristicRead(
                    "A", Sony.CHARACTERISTIC_READ_UUID, byteArrayOf(0, 0, 0, 0, 2), status,
                ))
            }
            runCurrent()
            assertEquals(phase, f.session("A").phase)
            assertEquals(setup, f.gpsSetupWrites().size)
            assertEquals(0, f.session("A").pairingRetryCount)
            assertFalse(f.session("A").hasRetriedConfigRead)
            if (phase == BleSessionPhase.EnablingGps) {
                f.transport.holdReads = false
                f.transport.completeWrite("A", Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND)
                runCurrent()
            }
        }
    }

    @Test
    fun unansweredRequiredStepReachesExactlyOneTimeout() = runTest {
        val steps = mapOf(
            Sony.CHARACTERISTIC_READ_UUID to BleSessionPhase.ReadingConfig,
            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND to BleSessionPhase.EnablingGps,
            Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND to BleSessionPhase.LockingGps,
        )
        for ((uuid, phase) in steps) {
            val f = Fixture(backgroundScope)
            val phases = mutableListOf<BleSessionPhase?>()
            // Collect unconfined so back-to-back StateFlow updates are recorded, not conflated.
            val collector = backgroundScope.launch(
                start = CoroutineStart.UNDISPATCHED,
                context = UnconfinedTestDispatcher(testScheduler),
            ) {
                f.orchestrator.sessions.collect { sessions -> phases += sessions["A"]?.phase }
            }
            f.transport.heldSetup = "A" to uuid
            f.connect("A")
            runCurrent()
            assertEquals(phase, f.session("A").phase)
            f.connect("B")
            runCurrent()
            f.fix()
            runCurrent()

            advanceTimeBy(15_001)
            runCurrent()
            assertEquals(BleSessionPhase.Error, f.session("A").phase)
            val failure = BleFailure(BleFailureReason.Timeout, BleFailureStage.Handshake)
            assertEquals(failure, f.session("A").failure)
            assertEquals(failure, f.orchestrator.liveStatus.statusOf("A")?.lastFailure)
            assertEquals(listOf("A"), f.transport.retired)
            assertFalse(f.transport.isConnected("A"))
            assertTrue(f.dao.isDeviceEnabled("A"))
            assertTrue(f.dao.enableWrites.isEmpty())

            val aOperations = f.transport.operations.count { it.first == "A" }
            val bWrites = f.transport.locationWrites().size
            f.orchestrator.retryDiscoveryAndHandshake("A")
            advanceTimeBy(104_999)
            runCurrent()
            assertEquals(aOperations, f.transport.operations.count { it.first == "A" })
            assertEquals(1, phases.count { it == BleSessionPhase.Error })
            assertEquals(1, f.summaries.count { "end=error" in it && "reason=Timeout" in it })
            assertTrue(f.session("B").isLocationReady)
            f.fix()
            runCurrent()
            assertTrue(f.transport.locationWrites().size > bWrites)
            assertTrue(f.transport.locationWrites().all { it.first == "B" })
            collector.cancel()
            f.orchestrator.shutdownAll()
        }
    }

    @Test
    fun delayedLockAnswerFromFirstConnectionCannotReadyTheSecond() = runTest {
        val lock = Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND
        val unlock = Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND
        for (oldUuid in listOf(lock, unlock)) {
            for (deliveries in 0..2) {
                val f = Fixture(backgroundScope)
                f.startWithHeldLock()
                runCurrent()
                val old = f.transport.started("A")
                advanceTimeBy(15_001)
                runCurrent()
                assertFalse(f.transport.isConnected("A"))

                f.transport.holdGpsLockWrites = false
                f.connect("B")
                runCurrent()
                f.startWithHeldLock()
                runCurrent()
                val current = f.transport.started("A")
                assertNotEquals(old.token, current.token)
                assertEquals(2L, f.session("A").connectionGeneration)
                assertEquals(BleSessionPhase.LockingGps, f.session("A").phase)
                repeat(deliveries) {
                    f.transport.emit(old.answer(BleTransportEvent.CharacteristicWritten("A", oldUuid, BleOperationStatus.Success)))
                    runCurrent()
                    assertEquals(BleSessionPhase.LockingGps, f.session("A").phase)
                }
                f.transport.emit(current.answer(BleTransportEvent.CharacteristicWritten("A", unlock, BleOperationStatus.Success)))
                runCurrent()
                assertEquals(BleSessionPhase.LockingGps, f.session("A").phase)
                f.fix()
                runCurrent()
                assertTrue(f.transport.locationWrites().any { it.first == "B" })
                assertTrue(f.transport.locationWrites().none { it.first == "A" })

                val answer = current.answer(BleTransportEvent.CharacteristicWritten("A", lock, BleOperationStatus.Success))
                f.transport.emit(answer)
                runCurrent()
                f.transport.emit(answer)
                runCurrent()
                assertTrue(f.session("A").isLocationReady)
                assertNull(f.session("A").failure)
                assertEquals(2, f.summaries.count { "end=ready" in it })
                assertEquals(1, f.summaries.count { "end=error" in it })
                f.orchestrator.shutdownAll()
            }
        }
    }

    @Test
    fun requiredStepRefusedBeforeAttEndsImmediatelyAndCanRetry() = runTest {
        for (uuid in listOf(
            Sony.CHARACTERISTIC_READ_UUID,
            Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
            Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
        )) {
            val f = Fixture(backgroundScope)
            f.transport.refusedSetup = uuid
            f.connect("A")
            runCurrent()

            assertEquals(BleSessionPhase.Error, f.session("A").phase)
            assertEquals(BleFailure(BleFailureReason.GattFailure, BleFailureStage.Handshake), f.session("A").failure)
            assertTrue(f.transport.isConnected("A"))
            assertTrue(f.transport.retired.isEmpty())
            assertTrue("/notInitiated" in f.summaries.single())

            f.transport.refusedSetup = null
            f.orchestrator.retryDiscoveryAndHandshake("A")
            runCurrent()
            assertTrue(f.session("A").isLocationReady)
            assertEquals(1L, f.session("A").connectionGeneration)
            f.orchestrator.shutdownAll()
        }
    }

    private class Fixture(scope: CoroutineScope, pairingPolicy: PairingRetryPolicy = PairingRetryPolicy()) {
        val source = FakeSource()
        val transport = FakeTransport()
        val dao = FakeDao()
        val summaries = mutableListOf<String>()
        val orchestrator =
            CameraSessionOrchestrator(transport, source, dao, scope, pairingPolicy, attemptSink = summaries::add)
                .also { it.start() }

        fun connect(id: String) {
            transport.connected.add(id)
            transport.emit(BleTransportEvent.Connected(id))
        }

        fun startWithHeldLock() {
            transport.holdGpsLockWrites = true
            connect("A")
        }

        fun session(id: String) = orchestrator.registry.get(id)!!
        fun notify(id: String, uuid: String, bytes: ByteArray) =
            transport.emit(BleTransportEvent.CharacteristicChanged(id, uuid, bytes))

        /** The handshake's own DD30/DD31 writes (GPS_ENABLE_COMMAND), never a lock release. */
        fun gpsSetupWrites(): List<BleOperation.Write> =
            transport.operations.map { it.second }.filterIsInstance<BleOperation.Write>().filter {
                it.characteristicUuid in setOf(
                    Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND,
                    Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND,
                ) && it.value.contentEquals(Sony.GPS_ENABLE_COMMAND)
            }

        fun fix(latitude: Double = 52.52, elapsed: Long? = null) {
            source.channel.trySend(
                GeoLocation(latitude, 13.405, 5.0, Clock.System.now().toEpochMilliseconds(), elapsed)
            )
        }
    }

    private class FakeSource : LocationSource {
        val channel = Channel<GeoLocation>(Channel.UNLIMITED)
        override val locations = channel.receiveAsFlow()
        var elapsed: () -> Long? = { null }
        override fun elapsedRealtimeMillis() = elapsed()
        var active = false
        override fun start(): Boolean {
            active = true; return true
        }

        override fun stop() {
            active = false
        }

        override fun hasPreciseAuthorization() = true
    }

    private class FakeTransport : TestBleTransport() {
        val channel = Channel<BleTransportEvent>(Channel.UNLIMITED)
        override val events = channel.receiveAsFlow()
        val connected = mutableSetOf<String>()
        val operations = mutableListOf<Pair<String, BleOperation>>()
        var heldSetup: Pair<String, String>? = null
        var refusedSetup: String? = null
        val retired = mutableListOf<String>()

        override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) {
            if (started(identifier).token === token && connected.remove(identifier)) retired += identifier
        }
        var hasLocationStatus = true
        var hasCameraStatus = false
        var hasTimeResult = false
        var timeWriteStatus = BleOperationStatus.Success
        var rejectTimeWrite = false
        var holdTimeWrite = false
        var failRemoteWrites = false
        var hasAutoCorrection = false
        val readOnlySettings = mutableSetOf<String>()
        var holdSettingWrites = false
        var rejectSettingWrites = false
        var failSettingReads = false
        var holdSettingReads = false
        val settingValues = mutableMapOf<String, ByteArray>()
        var holdReads = false
        var holdLocationWrites = false
        val slowLocationDevices = mutableSetOf<String>()
        var holdGpsUnlockWrites = false
        var holdGpsLockWrites = false
        /** DD30/DD31 writes of some other command, neither GPS_ENABLE_COMMAND nor the lock release. */
        var holdOtherGpsCommandWrites = false
        var failLockReleaseWrites = false
        var gpsUnlockWriteStatus = BleOperationStatus.Success
        var gpsLockWriteStatus = BleOperationStatus.Success
        /** Per-characteristic status override for subscription changes; defaults to Success. */
        val subscribeStatuses = mutableMapOf<String, BleOperationStatus>()
        /** Status reported for the config read (DD21); defaults to Success. */
        var configReadStatus = BleOperationStatus.Success
        var hasCameraSupport = false
        var cameraSupportReadStatus = BleOperationStatus.Success
        var timeResult: ByteArray? = null
        var wifiMtu: Int? = null
        override fun wifiMtuRequest(identifier: String) = wifiMtu
        override fun initiateMtuRequest(identifier: String, mtu: Int): Boolean {
            operations += identifier to BleOperation.RequestMtu(mtu)
            return true
        }
        fun emit(event: BleTransportEvent) {
            channel.trySend(correlate(event))
        }

        fun locationWrites() = operations.filter { (_, op) ->
            op is BleOperation.Write && op.characteristicUuid == Sony.CHARACTERISTIC_UUID
        }

        fun remoteWrites() = operations.filter { (_, op) ->
            op is BleOperation.Write && op.characteristicUuid == Sony.REMOTE_CHARACTERISTIC_UUID
        }

        override fun isConnected(identifier: String) = identifier in connected
        override fun hasCharacteristic(identifier: String, characteristicUuid: String) =
            if (characteristicUuid == Sony.CAMERA_STATUS_UUID) hasCameraStatus
            else if (characteristicUuid == Sony.CAMERA_SUPPORT_UUID) hasCameraSupport
            else if (characteristicUuid == Sony.INITIAL_SETTING_RESULT_UUID) hasTimeResult
            else if (CameraAutoCorrectionSetting.fromUuid(characteristicUuid) != null) hasAutoCorrection
            else characteristicUuid != Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA || hasLocationStatus

        override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) =
            hasCharacteristic(
                identifier,
                characteristicUuid
            ) && characteristicUuid !in readOnlySettings

        override fun initiateDiscoverServices(identifier: String): Boolean {
            operations += identifier to BleOperation.DiscoverServices
            emit(BleTransportEvent.ServicesDiscovered(identifier, true))
            return true
        }

        override fun initiateRead(identifier: String, characteristicUuid: String): Boolean {
            operations += identifier to BleOperation.Read(characteristicUuid)
            if (characteristicUuid == refusedSetup) return false
            if (heldSetup == identifier to characteristicUuid) return true
            val credential = when (characteristicUuid) {
                Sony.WIFI_SSID_UUID -> "DIRECT-camera"
                Sony.WIFI_PASSWORD_UUID -> "password"
                Sony.WIFI_BSSID_UUID -> ""
                else -> null
            }
            if (credential != null) {
                emit(
                    BleTransportEvent.CharacteristicRead(
                        identifier,
                        characteristicUuid,
                        byteArrayOf(3, 0, 0) + credential.encodeToByteArray(),
                        BleOperationStatus.Success
                    )
                )
                return true
            }
            if (characteristicUuid == Sony.CAMERA_SUPPORT_UUID) {
                emit(
                    BleTransportEvent.CharacteristicRead(
                        identifier,
                        characteristicUuid,
                        byteArrayOf(3, 0, 4, 1),
                        cameraSupportReadStatus,
                    )
                )
            } else if (CameraAutoCorrectionSetting.fromUuid(characteristicUuid) != null) {
                if (holdSettingReads) return true
                emit(
                    BleTransportEvent.CharacteristicRead(
                        identifier, characteristicUuid,
                        settingValues[characteristicUuid] ?: byteArrayOf(0),
                        if (failSettingReads) BleOperationStatus.Failure else BleOperationStatus.Success
                    )
                )
            } else if (!holdReads) completeRead(identifier, configReadStatus)
            return true
        }

        fun completeRead(
            id: String,
            status: BleOperationStatus = BleOperationStatus.Success,
        ) = emit(
            BleTransportEvent.CharacteristicRead(
                id,
                Sony.CHARACTERISTIC_READ_UUID,
                byteArrayOf(0, 0, 0, 0, 2),
                status,
            )
        )

        override fun initiateWrite(
            identifier: String,
            characteristicUuid: String,
            value: ByteArray
        ): Boolean {
            operations += identifier to BleOperation.Write(characteristicUuid, value)
            if (characteristicUuid == refusedSetup) return false
            if (heldSetup == identifier to characteristicUuid) return true
            if (characteristicUuid == Sony.TIME_SYNC_CHARACTERISTIC_UUID) {
                timeResult?.let { emit(BleTransportEvent.CharacteristicChanged(identifier, Sony.INITIAL_SETTING_RESULT_UUID, it)) }
                if (rejectTimeWrite) return false
                if (!holdTimeWrite) emit(
                    BleTransportEvent.CharacteristicWritten(
                        identifier,
                        characteristicUuid,
                        timeWriteStatus
                    )
                )
                return true
            }
            if (rejectSettingWrites && CameraAutoCorrectionSetting.fromUuid(characteristicUuid) != null) return false
            if (holdSettingWrites && CameraAutoCorrectionSetting.fromUuid(characteristicUuid) != null) return true
            val unlock = characteristicUuid == Sony.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND
            val lock = characteristicUuid == Sony.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND
            if (unlock || lock) {
                // DD30 is shared with the location-lock release, which is not a handshake step.
                val release = unlock && value.contentEquals(Sony.LOCATION_LOCK_RELEASE_COMMAND)
                // Neither of those: some other command that shares the characteristic.
                val other = !release && !value.contentEquals(Sony.GPS_ENABLE_COMMAND)
                val held = when {
                    other -> holdOtherGpsCommandWrites
                    unlock -> holdGpsUnlockWrites
                    else -> holdGpsLockWrites
                }
                if (!held) emit(
                    BleTransportEvent.CharacteristicWritten(
                        identifier,
                        characteristicUuid,
                        when {
                            release -> if (failLockReleaseWrites) BleOperationStatus.Failure else BleOperationStatus.Success
                            other -> BleOperationStatus.Success
                            unlock -> gpsUnlockWriteStatus
                            else -> gpsLockWriteStatus
                        },
                    )
                )
                return true
            }
            val holdLocation = characteristicUuid == Sony.CHARACTERISTIC_UUID &&
                (holdLocationWrites || identifier in slowLocationDevices)
            if (!holdLocation) completeWrite(identifier, characteristicUuid)
            return true
        }

        fun completeWrite(
            id: String,
            uuid: String,
            status: BleOperationStatus = BleOperationStatus.Success,
        ) = emit(
            BleTransportEvent.CharacteristicWritten(
                id, uuid,
                if (failRemoteWrites && uuid == Sony.REMOTE_CHARACTERISTIC_UUID)
                    BleOperationStatus.Failure else status,
            )
        )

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
                    subscribeStatuses[characteristicUuid] ?: BleOperationStatus.Success
                )
            )
            return true
        }
    }

    /**
     * The table as this session's tests see it: nothing saved, remote control switched on when the
     * test says so, and every enable write kept for the assertions.
     */
    private class FakeDao : CameraDeviceDAO by FakeCameraDeviceDao() {
        var remoteEnabled = false
        val enableWrites = mutableListOf<Pair<String, Boolean>>()
        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) {
            enableWrites += deviceId to enabled
        }
        override suspend fun isRemoteControlEnabled(address: String) = remoteEnabled
    }
}
