package com.sasch.cameragps.sharednew.ui.device

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.remote.wifi.WifiLoggingTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Device page (M2): connection slot, photo-transfer entry, and age display. */
@OptIn(ExperimentalCoroutinesApi::class)
class DevicePageTest : WifiLoggingTest() {
    private val connected = DeviceConnectionStatus.Connected
    private val connecting = DeviceConnectionStatus.Connecting
    private val disconnected = DeviceConnectionStatus.Disconnected

    @Test
    fun displayClockStopsWithThePageAndRefreshesExpiredSignalOnRestart() = withMain {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.CREATED
        val rssi = MutableStateFlow<Long?>(null)
        val updates = mutableListOf<Long>()
        backgroundScope.launch {
            owner.lifecycle.runDeviceDisplayClock(rssi, { currentTime }, { updates += it })
        }
        runCurrent()
        assertTrue(updates.isEmpty())

        owner.lifecycle.currentState = Lifecycle.State.STARTED
        runCurrent()
        assertEquals(listOf(0L), updates)
        rssi.value = currentTime - 5_000
        val expiry = checkNotNull(rssiStaleInMillis(rssi.value, currentTime))
        advanceTimeBy(expiry)
        runCurrent()
        assertEquals(listOf(0L, expiry), updates)

        owner.lifecycle.currentState = Lifecycle.State.CREATED
        rssi.value = currentTime - 5_000
        advanceTimeBy(120.seconds)
        runCurrent()
        assertEquals(listOf(0L, expiry), updates)

        owner.lifecycle.currentState = Lifecycle.State.STARTED
        runCurrent()
        assertEquals(listOf(0L, expiry, currentTime), updates)
        assertTrue(isRssiStale(rssi.value, updates.last()))
        owner.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    @Test
    fun displayClockWakesWhenAWriteStopsBeingJustNow() = withMain {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.STARTED
        val writes = MutableStateFlow<Long?>(null)
        val updates = mutableListOf<Long>()
        backgroundScope.launch {
            owner.lifecycle.runDeviceDisplayClock(flowOf(null), { currentTime }, { updates += it }, writes)
        }

        advanceTimeBy(5_000)
        val writtenAt = currentTime
        writes.value = writtenAt
        runCurrent()
        advanceTimeBy(JUST_NOW_MILLIS)
        assertEquals(RelativeAge.JustNow, relativeAge(writtenAt, updates.last()))
        runCurrent()
        assertEquals(writtenAt + JUST_NOW_MILLIS, updates.last())
        assertEquals(RelativeAge.Minutes(1), relativeAge(writtenAt, updates.last()))
        owner.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    @Test
    fun onlyPublishesSessionChangesForTheDisplayedCamera() = withMain {
        val initial = session(BleSessionPhase.SyncingTime)
        val controls = Controls(mapOf(ID to initial))
        val source = Flags(enabled = true)
        val model = DeviceDetailViewModel(source, Actions(mutableListOf(), source, controls), controls)
        val observed = mutableListOf<CameraSession?>()
        backgroundScope.launch { model.observeSession("aa:bb").collect { observed += it } }
        runCurrent()

        controls.set(CameraSession("CC:DD", phase = BleSessionPhase.Transmitting))
        runCurrent()
        assertEquals(listOf<CameraSession?>(initial), observed)

        val updated = session(BleSessionPhase.Transmitting)
        controls.set(updated)
        runCurrent()
        assertEquals(listOf<CameraSession?>(initial, updated), observed)
    }

    @Test
    fun connectionSlotOffersOneControlPerState() {
        assertEquals(ConnectionAction.Disconnect, connectionAction(connected, PendingConnection.None))
        assertEquals(ConnectionAction.CancelConnecting, connectionAction(connecting, PendingConnection.None))
        assertEquals(ConnectionAction.CancelConnecting, connectionAction(disconnected, PendingConnection.Connecting))
        assertEquals(ConnectionAction.Connect, connectionAction(disconnected, PendingConnection.None))
        for (status in DeviceConnectionStatus.entries) {
            assertEquals(ConnectionAction.None, connectionAction(status, PendingConnection.Disconnecting), "$status")
        }
    }

    @Test
    fun headlineFollowsTheLinkAndTheUsersPendingRequest() {
        assertEquals(ConnectionHeadline.Connected, connectionHeadline(connected, PendingConnection.None))
        assertEquals(ConnectionHeadline.Connecting, connectionHeadline(connecting, PendingConnection.None))
        assertEquals(ConnectionHeadline.Connecting, connectionHeadline(disconnected, PendingConnection.Connecting))
        assertEquals(ConnectionHeadline.Disconnecting, connectionHeadline(connected, PendingConnection.Disconnecting))
        assertEquals(ConnectionHeadline.Disconnected, connectionHeadline(disconnected, PendingConnection.None))
    }

    @Test
    fun sevenPageStatesPutAtMostOnePrimaryActionInReach() {
        val now = 1_000_000L
        val linked = session(BleSessionPhase.Transmitting)
        fun model(phase: BleSessionPhase, live: CameraLiveStatus? = null, bond: DeviceBondSnapshot? = null) =
            devicePagePresentation(session(phase), PendingConnection.None, live, null, now, bond)
        val paused = devicePagePresentation(linked.copy(locationDisabledByCamera = true), PendingConnection.None, null, null, now)
        val weak = CameraLiveStatus(ID, linked.phase, rssiDbm = -86, rssiAtMillis = now)
        val cases = listOf(
            Triple(model(linked.phase), DevicePageState.Connected, null),
            Triple(model(BleSessionPhase.SyncingTime), DevicePageState.Connecting, DeviceRecoveryAction.Cancel),
            Triple(model(BleSessionPhase.Disconnected), DevicePageState.Disconnected, DeviceRecoveryAction.Connect),
            Triple(model(BleSessionPhase.Error), DevicePageState.LinkFailure, DeviceRecoveryAction.Connect),
            Triple(paused, DevicePageState.LocationPaused, DeviceRecoveryAction.Troubleshoot(GuideTopic.LocationLink)),
            Triple(model(linked.phase, weak), DevicePageState.WeakSignal, null),
            Triple(model(BleSessionPhase.Disconnected, bond = DeviceBondSnapshot.Unbonded), DevicePageState.Unpaired, DeviceRecoveryAction.Connect),
        )
        cases.forEach { (model, state, recovery) ->
            assertEquals(state, model.state)
            assertEquals(recovery, model.recovery)
            val photoIsPrimary = recovery == null || recovery == DeviceRecoveryAction.Cancel
            assertEquals(if (photoIsPrimary) CapsuleRole.Primary else CapsuleRole.Tonal, model.photoRole, "$state")
        }
    }

    @Test
    fun onlyAConfirmedUnbondedSnapshotAsksToPair() {
        fun model(bond: DeviceBondSnapshot) = devicePagePresentation(null, PendingConnection.None, null, null, 0, bond)
        assertEquals(DevicePageState.Unpaired, model(DeviceBondSnapshot.Unbonded).state)
        assertEquals(DevicePageState.Pairing, model(DeviceBondSnapshot.Bonding).state)
        assertNull(model(DeviceBondSnapshot.Bonding).recovery)
        assertEquals(DevicePageState.Disconnected, model(DeviceBondSnapshot.Bonded).state)
        assertTrue(model(DeviceBondSnapshot.Unknown).pairingUnknown)
        assertEquals(DevicePageState.LinkFailure, model(DeviceBondSnapshot.PermissionMissing).state)
    }

    @Test
    fun relativeAgeIsCoarse() {
        val now = 10 * 24.hours.inWholeMilliseconds
        assertEquals(RelativeAge.Never, relativeAge(null, now))
        assertEquals(RelativeAge.JustNow, relativeAge(now - 59.seconds.inWholeMilliseconds, now))
        assertEquals(RelativeAge.JustNow, relativeAge(now + 5_000, now)) // clock skew is not "in the future"
        assertEquals(RelativeAge.Minutes(5), relativeAge(now - 5.minutes.inWholeMilliseconds, now))
        assertEquals(RelativeAge.Hours(2), relativeAge(now - 2.hours.inWholeMilliseconds, now))
        assertEquals(RelativeAge.Days(3), relativeAge(now - 3 * 24.hours.inWholeMilliseconds, now))
    }

    @Test
    fun relativeAgeAtExactBoundaries() {
        val at = 1_000_000L
        assertEquals(RelativeAge.JustNow, relativeAge(at, at + 59_999L))
        assertEquals(RelativeAge.Minutes(1), relativeAge(at, at + 60_000L))
        assertEquals(RelativeAge.Minutes(59), relativeAge(at, at + 3_599_999L))
        assertEquals(RelativeAge.Hours(1), relativeAge(at, at + 3_600_000L))
        assertEquals(RelativeAge.Hours(23), relativeAge(at, at + 86_399_999L))
        assertEquals(RelativeAge.Days(1), relativeAge(at, at + 86_400_000L))
        assertEquals(RelativeAge.JustNow, relativeAge(at, at - 1L))
    }

    @Test
    fun nextAgeChangeIsExactAtEveryBoundary() {
        val at = 1_000_000L
        assertNull(nextAgeChangeMillis(null, at))
        assertEquals(at + 60_000L, nextAgeChangeMillis(at, at + 1L))
        assertEquals(at + 120_000L, nextAgeChangeMillis(at, at + 60_000L))
        assertEquals(at + 120_000L, nextAgeChangeMillis(at, at + 119_999L))
        assertEquals(at + 3_600_000L, nextAgeChangeMillis(at, at + 3_599_999L))
        assertEquals(at + 7_200_000L, nextAgeChangeMillis(at, at + 3_600_000L))
        assertEquals(at + 86_400_000L, nextAgeChangeMillis(at, at + 86_399_999L))
        assertEquals(at + 2 * 86_400_000L, nextAgeChangeMillis(at, at + 86_400_000L))
        assertEquals(at + 60_000L, nextAgeChangeMillis(at, at - 1L))
    }

    @Test
    fun locationWritingIsActiveOnlyWhileTransmitting() {
        assertFalse(locationWritingActive(null))
        assertFalse(locationWritingActive(session(BleSessionPhase.SyncingTime)))
        assertTrue(locationWritingActive(session(BleSessionPhase.Transmitting)))
    }

    @Test
    fun photoTransferOnAReadyLinkOpensAtOnceWithoutTouchingBluetooth() = withMain {
        val rig = photoRig(initial = BleSessionPhase.Transmitting)
        rig.model.requestPhotoTransfer("aa:bb")
        val ready = assertNotNull(rig.model.photoReady.value)
        assertTrue(rig.model.consumePhotoTransferReady(ready))
        assertFalse(rig.model.consumePhotoTransferReady(ready))
        rig.model.requestPhotoTransfer("aa:bb")
        assertNull(rig.model.photoReady.value)
        assertEquals(1, rig.actions.requestIds.size)
        assertEquals(emptyList(), rig.calls)
        rig.model.abandonPhotoTransfer()
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
    }

    @Test
    fun fastDoubleTapStartsOneConnectionAndConsumesItsReadyEventOnce() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer("aa:bb")
        rig.model.requestPhotoTransfer(ID)
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), rig.calls)
        assertEquals(1, rig.actions.requestIds.size)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)

        rig.controls.set(session(BleSessionPhase.Connecting))
        rig.controls.set(session(BleSessionPhase.SyncingTime))
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)
        rig.controls.set(session(BleSessionPhase.Transmitting))
        assertNull(rig.model.photoReady.value) // Live state alone cannot authorize navigation.
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        val ready = assertNotNull(rig.model.photoReady.value)
        assertEquals(rig.actions.requestIds.single(), ready.requestId)
        assertTrue(rig.model.consumePhotoTransferReady(ready))
        assertFalse(rig.model.consumePhotoTransferReady(ready))
    }

    @Test
    fun remoteShootingRidesThePhotoRouteAndKeepsItsPurposeUntilTheEntryIsRetired() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer("aa:bb", purpose = ToolPurpose.Remote)
        assertEquals(ToolPurpose.Remote, rig.model.toolPurpose.value)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)

        rig.actions.finish(DeviceConnectionOutcome.Cancelled)
        assertEquals(PhotoTransferEntry.Failed, rig.model.photoTransfer.value)
        assertEquals(ToolPurpose.Remote, rig.model.toolPurpose.value)
        assertNull(rig.model.photoReady.value)

        rig.model.abandonPhotoTransfer()
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
        assertEquals(ToolPurpose.Photo, rig.model.toolPurpose.value)
        // Nothing is left that could open the tool later.
        assertFalse(rig.model.consumePhotoTransferReady(PhotoTransferReady("any")))
    }

    @Test
    fun theNextPhotoRequestTakesTheEntryBackFromAFailedRemoteRequest() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer("aa:bb", purpose = ToolPurpose.Remote)
        rig.actions.finish(DeviceConnectionOutcome.Cancelled)
        assertEquals(PhotoTransferEntry.Failed, rig.model.photoTransfer.value)

        rig.model.requestPhotoTransfer("aa:bb")
        assertEquals(ToolPurpose.Photo, rig.model.toolPurpose.value)
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        val ready = assertNotNull(rig.model.photoReady.value)
        assertTrue(rig.model.consumePhotoTransferReady(ready))
        assertEquals(ToolPurpose.Photo, rig.model.toolPurpose.value)
    }

    @Test
    fun aToolTapExplainsItselfWithoutTouchingTheConnectionCard() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer("aa:bb", purpose = ToolPurpose.Remote)
        assertEquals(ToolPurpose.Remote, rig.model.toolWaiting.value)
        // The card keeps reading the real link: a request that may fail a frame later must not
        // flicker through "connecting" and back.
        assertEquals(PendingConnection.None, rig.model.connection.value.pending)
        assertNull(rig.model.connection.value.failure)

        rig.actions.finish(DeviceConnectionOutcome.Cancelled)
        assertNull(rig.model.toolWaiting.value)
        assertEquals(ToolNoticeKind.Failed, rig.model.toolNotice.value?.kind)
        assertEquals(PendingConnection.None, rig.model.connection.value.pending)
        assertNull(rig.model.connection.value.failure)
    }

    @Test
    fun aPhotoTapRaisesThePhotoNoticeAndADisabledCameraAsksForAConnection() = withMain {
        val rig = photoRig(Flags(enabled = false, log = mutableListOf()))
        rig.model.requestPhotoTransfer("aa:bb")
        assertEquals(PhotoTransferEntry.NeedsConnect, rig.model.photoTransfer.value)
        assertEquals(ToolNoticeKind.NeedsConnect, rig.model.toolNotice.value?.kind)
        // A refusal on the spot never raises the waiting bar: no words that flash and change.
        assertNull(rig.model.toolWaiting.value)
    }

    @Test
    fun aToolTapOnALinkedCameraRaisesNoNotice() = withMain {
        val rig = photoRig(initial = BleSessionPhase.Connected)
        rig.model.requestPhotoTransfer("aa:bb", purpose = ToolPurpose.Remote)
        assertNull(rig.model.toolNotice.value)
        assertNull(rig.model.toolWaiting.value)
    }

    @Test
    fun leavingThePageRetiresTheWaitingBar() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer("aa:bb")
        assertEquals(ToolPurpose.Photo, rig.model.toolWaiting.value)
        rig.model.abandonPhotoTransfer()
        assertNull(rig.model.toolWaiting.value)
    }

    @Test
    fun aPhotoTapTakesOverAWaitingRemoteRequest() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer("aa:bb", purpose = ToolPurpose.Remote)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)

        rig.model.requestPhotoTransfer("aa:bb")
        assertEquals(ToolPurpose.Photo, rig.model.toolPurpose.value)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)

        rig.actions.finish(DeviceConnectionOutcome.Connected)
        val ready = assertNotNull(rig.model.photoReady.value)
        assertTrue(rig.model.consumePhotoTransferReady(ready))
        assertEquals(ToolPurpose.Photo, rig.model.toolPurpose.value)
    }

    @Test
    fun aRemoteTapTakesOverAWaitingPhotoRequest() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer("aa:bb")
        rig.model.requestPhotoTransfer("aa:bb", purpose = ToolPurpose.Remote)
        assertEquals(ToolPurpose.Remote, rig.model.toolPurpose.value)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)

        rig.actions.finish(DeviceConnectionOutcome.Connected)
        val ready = assertNotNull(rig.model.photoReady.value)
        assertTrue(rig.model.consumePhotoTransferReady(ready))
        assertEquals(ToolPurpose.Remote, rig.model.toolPurpose.value)
    }

    @Test
    fun photoTransferDoesNotSwitchOnACameraWithoutARecord() = withMain {
        val source = Records(recorded = false)
        val rig = photoRig(source)
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.NeedsConnect, rig.model.photoTransfer.value)
        assertEquals(emptyList(), rig.calls)
        assertEquals(emptyList(), source.enabledWrites)
        assertEquals(emptyList(), source.ensured)
        assertEquals(PendingConnection.None, rig.model.connection.value.pending)
        assertNull(rig.model.photoReady.value)
    }

    @Test
    fun photoTransferDoesNotLiftAManualDisconnect() = withMain {
        val source = Records(recorded = true, enabled = false)
        val rig = photoRig(source)
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.NeedsConnect, rig.model.photoTransfer.value)
        assertEquals(emptyList(), rig.calls)
        assertEquals(emptyList(), source.enabledWrites)
        assertEquals(PendingConnection.None, rig.model.connection.value.pending)
        assertNull(rig.model.photoReady.value)
    }

    @Test
    fun photoTransferConnectsAnAlreadyEnabledCameraWithoutWritingItsIntent() = withMain {
        val source = Records(recorded = true, enabled = true)
        val rig = photoRig(source)
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), rig.calls)
        assertEquals(emptyList(), source.enabledWrites)
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        assertTrue(rig.model.consumePhotoTransferReady(assertNotNull(rig.model.photoReady.value)))
    }

    @Test
    fun transferJoinsAnExplicitConnectThatHasNotPublishedItsFirstPhaseYet() = withMain {
        val rig = photoRig()
        rig.model.connect(ID)
        rig.model.connect(ID)
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        val ready = assertNotNull(rig.model.photoReady.value)
        assertEquals(rig.actions.requestIds.last(), ready.requestId)
        assertTrue(rig.model.consumePhotoTransferReady(ready))
        assertEquals(2, rig.actions.requestIds.size)
        assertEquals(1, rig.calls.count { it.startsWith("connect") })
    }

    @Test
    fun photoEntryExplainsPendingDisconnectAndRetiresTheHintWhenItSettles() = withMain {
        val rig = photoRig(initial = BleSessionPhase.Transmitting)
        rig.model.disconnect(ID)
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.Disconnecting, rig.model.photoTransfer.value)
        assertEquals(1, rig.actions.requestIds.size)
        rig.controls.set(session(BleSessionPhase.Disconnected))
        assertEquals(PhotoTransferEntry.Disconnecting, rig.model.photoTransfer.value)
        rig.actions.finish(DeviceConnectionOutcome.Disconnected)
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
    }

    @Test
    fun sameFrameFailureWithoutAnObservedConnectingPhaseShowsImmediatelyAndCanRetry() = withMain {
        val rig = photoRig(initial = BleSessionPhase.Error)
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)

        rig.controls.set(session(BleSessionPhase.Connecting))
        rig.controls.set(session(BleSessionPhase.Error))
        rig.actions.finish(DeviceConnectionOutcome.Failed(BleFailureReason.GattFailure))
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(PhotoTransferEntry.Failed, rig.model.photoTransfer.value)
        assertEquals(ToolNoticeKind.Failed, rig.model.toolNotice.value?.kind)
        assertEquals(DeviceConnectionUiState(), rig.model.connection.value)
        assertNull(rig.model.photoReady.value)

        rig.calls.clear()
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), rig.calls)
    }

    @Test
    fun aCameraThatNeverAnswersFailsAfterTheTimeout() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID)
        advanceTimeBy(29.seconds)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)
        advanceTimeBy(2.seconds)
        assertEquals(PhotoTransferEntry.Failed, rig.model.photoTransfer.value)
        assertNull(rig.model.photoReady.value)
    }

    @Test
    fun successAtTheDeadlineDoesNotNavigateAndKeepsBluetooth() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID)
        advanceTimeBy(30.seconds)
        // The scheduled timeout has not run yet at this timestamp.
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        assertEquals(PhotoTransferEntry.Failed, rig.model.photoTransfer.value)
        assertNull(rig.model.photoReady.value)
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), rig.calls)
    }

    @Test
    fun successAfterTheDeadlineCannotReviveACompletedWait() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID)
        advanceTimeBy(31.seconds)
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        assertEquals(PhotoTransferEntry.Failed, rig.model.photoTransfer.value)
        assertNull(rig.model.photoReady.value)
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), rig.calls)
    }

    @Test
    fun aLateTerminalAfterCancellingDoesNotReconnectOrOpenWiFi() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID)
        val old = rig.actions.last
        rig.calls.clear()
        rig.model.beginVisit(ID, 1, "visit")
        rig.model.cancelConnecting(ID)
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
        assertEquals(emptyList(), rig.calls)
        assertTrue(rig.source.isDeviceEnabled(ID))
        old.complete(DeviceConnectionOutcome.Connected)
        advanceTimeBy(31.seconds)
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
        assertNull(rig.model.photoReady.value)
        assertFalse(rig.calls.any { it.startsWith("connect") || it.startsWith("disconnect") })
    }

    @Test
    fun retryAfterTimeoutCanJoinTheBluetoothAttemptThatWasLeftRunning() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID)
        val firstId = rig.actions.requestIds.single()
        advanceTimeBy(31.seconds)
        assertEquals(PhotoTransferEntry.Failed, rig.model.photoTransfer.value)
        rig.model.requestPhotoTransfer(ID)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)
        assertEquals(1, rig.calls.count { it.startsWith("connect") })
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        val ready = assertNotNull(rig.model.photoReady.value)
        assertNotEquals(firstId, ready.requestId)
        assertTrue(rig.model.consumePhotoTransferReady(ready))
    }

    @Test
    fun reloadingThePageKeepsTheRequestAndItsUndeliveredReadyEvent() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID, 1)
        rig.model.load(ID, "Camera")
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, rig.model.photoTransfer.value)
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        rig.model.load(ID, "Camera")
        assertTrue(rig.model.consumePhotoTransferReady(assertNotNull(rig.model.photoReady.value)))
        assertEquals(1, rig.actions.requestIds.size)
    }

    @Test
    fun leavingThePageDropsWaitingAndAlreadyProducedReadinessWithoutDisconnecting() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID)
        rig.model.abandonPhotoTransfer()
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
        assertNull(rig.model.photoReady.value)

        rig.controls.set(session(BleSessionPhase.Transmitting))
        rig.model.requestPhotoTransfer(ID)
        val ready = assertNotNull(rig.model.photoReady.value)
        rig.model.abandonPhotoTransfer()
        assertFalse(rig.model.consumePhotoTransferReady(ready))
        assertFalse(rig.calls.any { it.startsWith("disconnect") })
    }

    @Test
    fun oldAssociationTerminalCannotNavigateOrClearTheNewAssociationRequest() = withMain {
        val rig = photoRig()
        rig.model.requestPhotoTransfer(ID, 1)
        val old = rig.actions.last
        // New owner at the same address. Android uses a different ViewModel key for it.
        rig.actions.association = 2
        val newModel = DeviceDetailViewModel(rig.source, rig.actions, rig.controls, clock = testScheduler.timeSource)
        newModel.requestPhotoTransfer(ID, 2)
        old.complete(DeviceConnectionOutcome.Connected)
        assertNull(rig.model.photoReady.value)
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, newModel.photoTransfer.value)
        assertNull(newModel.photoReady.value)
        rig.actions.finish(DeviceConnectionOutcome.Connected)
        val ready = assertNotNull(newModel.photoReady.value)
        assertEquals(rig.actions.requestIds.last(), ready.requestId)
        assertTrue(newModel.consumePhotoTransferReady(ready))
    }

    @Test
    fun cancelWhileConnectingOnlyAbortsThisAttempt() = withMain {
        val rig = photoRig()
        rig.model.connect(ID)
        assertEquals(PendingConnection.Connecting, rig.model.connection.value.pending)
        rig.controls.set(session(BleSessionPhase.Connecting))
        assertEquals(
            ConnectionAction.CancelConnecting,
            connectionAction(deviceConnectionStatus(rig.controls.sessions.value[ID]), rig.model.connection.value.pending),
        )
        rig.calls.clear()

        rig.model.beginVisit(ID, 1, "visit")
        rig.model.cancelConnecting(ID)
        assertEquals(emptyList(), rig.calls)
        assertTrue(rig.source.isDeviceEnabled(ID))
        assertEquals(PendingConnection.None, rig.model.connection.value.pending)
        assertEquals(PhotoTransferEntry.Idle, rig.model.photoTransfer.value)
        assertEquals(1, rig.actions.cancelledVisits.size)

        rig.actions.finish(DeviceConnectionOutcome.Disconnected)
        assertEquals(PendingConnection.None, rig.model.connection.value.pending)
        assertNull(rig.model.photoReady.value)
        assertTrue(rig.source.isDeviceEnabled(ID))
    }

    @Test
    fun sameViewModelResubmitsOnceForEachRouteVisit() = withMain {
        val rig = photoRig()
        rig.model.beginVisit(ID, 1, "first")
        rig.model.load(ID, "Camera")
        rig.model.beginVisit(ID, 1, "first")
        rig.model.load(ID, "Camera")
        assertEquals(listOf("first"), rig.actions.begunVisits)
        assertEquals(1, rig.actions.resumeCount)

        rig.model.cancelConnecting(ID, 1)
        assertEquals(listOf("first"), rig.actions.cancelledVisits)
        rig.model.endVisit(ID, "first")
        rig.model.beginVisit(ID, 1, "second")
        assertEquals(listOf("first", "second"), rig.actions.begunVisits)
        assertEquals(2, rig.actions.resumeCount)
    }

    @Test
    fun liveStatusAndSignalMonitoringUseTheNormalisedAddress() = withMain {
        val observed = mutableListOf<String>()
        val released = mutableListOf<String>()
        val status = CameraLiveStatus(address = ID, phase = BleSessionPhase.Transmitting)
        val live = object : DeviceLiveStatusSource {
            override fun observe(address: String): Flow<CameraLiveStatus?> {
                observed += address
                return flowOf(status)
            }

            override fun acquireSignalMonitoring(address: String): () -> Unit = { released += address }
        }
        val rig = photoRig()
        val model = DeviceDetailViewModel(rig.source, rig.actions, rig.controls, live)

        assertEquals(status, model.liveStatus("aa:bb").first())
        val release = model.acquireSignalMonitoring("aa:bb")
        assertEquals(emptyList(), released)
        release()
        assertEquals(listOf(ID), observed)
        assertEquals(listOf(ID), released)
    }

    private fun session(phase: BleSessionPhase) = CameraSession(ID, phase = phase)

    private class PhotoRig(
        val model: DeviceDetailViewModel,
        val source: DeviceDetailDataSource,
        val controls: Controls,
        val actions: Actions,
        val calls: MutableList<String>,
    )

    private fun TestScope.photoRig(
        source: DeviceDetailDataSource? = null,
        initial: BleSessionPhase? = null,
    ): PhotoRig {
        val calls = mutableListOf<String>()
        val flags = source ?: Flags(enabled = true, log = calls)
        val controls = Controls(initial?.let { mapOf(ID to session(it)) }.orEmpty())
        val actions = Actions(calls, flags, controls)
        return PhotoRig(DeviceDetailViewModel(flags, actions, controls, clock = testScheduler.timeSource), flags, controls, actions, calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun withMain(block: suspend TestScope.() -> Unit) {
        val dispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) { block() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class Controls(initial: Map<String, CameraSession>) : CameraAutoCorrectionControls {
        private val state = MutableStateFlow(initial)
        override val sessions: StateFlow<Map<String, CameraSession>> = state
        fun set(session: CameraSession) { state.value = state.value + (session.identifier to session) }
        override fun refreshAutoCorrectionSettings(identifier: String) = Unit
        override fun setAutoCorrectionSetting(identifier: String, setting: CameraAutoCorrectionSetting, enabled: Boolean) = Unit
    }

    private class Actions(
        private val log: MutableList<String>,
        private val source: DeviceDetailDataSource,
        private val controls: Controls,
    ) : DeviceDetailServiceActions {
        val requestIds = mutableListOf<String>()
        var resumeCount = 0
        override fun resumeConnection(deviceAddress: String, associationId: Int?): Boolean {
            resumeCount++
            return true
        }

        val begunVisits = mutableListOf<String>()
        val cancelledVisits = mutableListOf<String>()
        private val attempts = mutableMapOf<Int, CompletableDeferred<DeviceConnectionOutcome>>()
        lateinit var last: CompletableDeferred<DeviceConnectionOutcome>
            private set
        var association = 1

        fun finish(outcome: DeviceConnectionOutcome) {
            assertTrue(last.complete(outcome))
        }

        override fun beginDeviceVisit(deviceAddress: String, associationId: Int?, visitId: String) {
            begunVisits += visitId
        }

        override suspend fun cancelAttempt(
            deviceAddress: String,
            associationId: Int?,
            visitId: String,
        ): Boolean {
            cancelledVisits += visitId
            return true
        }

        override fun isConnectionOwnerCurrent(deviceAddress: String, associationId: Int?) =
            associationId == null || associationId == association

        override suspend fun requestConnection(
            deviceAddress: String,
            action: DeviceConnectionAction,
            associationId: Int?,
            requestId: String,
        ): DeviceConnectionReceipt {
            requestIds += requestId
            val association = associationId ?: association
            if (action == DeviceConnectionAction.Photo) {
                val existing = attempts[association]
                if (existing != null && !existing.isCompleted) {
                    return DeviceConnectionReceipt.Accepted(requestId, DeviceConnectionAcceptance.JoinedAttempt, existing)
                }
                if (controls.sessions.value[deviceAddress]?.isLocationReady == true) {
                    return DeviceConnectionReceipt.Accepted(
                        requestId, DeviceConnectionAcceptance.JoinedAttempt,
                        CompletableDeferred(DeviceConnectionOutcome.Connected),
                    )
                }
                if (!source.isDeviceEnabled(deviceAddress)) {
                    return DeviceConnectionReceipt.Rejected(requestId, DeviceConnectionRejection.NeedsConnect)
                }
            } else {
                source.setDeviceEnabled(deviceAddress, action == DeviceConnectionAction.Connect)
            }
            val enabled = action != DeviceConnectionAction.Disconnect
            log += "observe $deviceAddress $enabled"
            log += "${if (enabled) "connect" else "disconnect"} $deviceAddress"
            val outcome = CompletableDeferred<DeviceConnectionOutcome>()
            last = outcome
            attempts[association] = outcome
            return DeviceConnectionReceipt.Accepted(requestId, DeviceConnectionAcceptance.NewAttempt, outcome)
        }

        override fun startAlwaysOn(deviceAddress: String) { log += "startAlwaysOn" }
        override fun requestShutdown(deviceAddress: String) { log += "shutdown" }
    }

    /**
     * A small in-memory row: [recorded] says whether the camera has one at all, [enabled] what it
     * says. A missing row reads as not enabled, like the page's own load.
     */
    private class Records(
        private val recorded: Boolean,
        var enabled: Boolean = true,
    ) : DeviceDetailDataSource {
        val ensured = mutableListOf<String>()
        val enabledWrites = mutableListOf<Boolean>()
        private var alwaysOn = false

        override suspend fun ensureDeviceExists(deviceId: String, deviceName: String?) {
            ensured += deviceId
        }

        override suspend fun isDeviceEnabled(deviceId: String) = recorded && enabled
        override suspend fun isAlwaysOnEnabled(deviceId: String) = recorded && alwaysOn
        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) {
            enabledWrites += enabled
            this.enabled = enabled
        }

        override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) {
            alwaysOn = enabled
        }

        override suspend fun getStoredDeviceName(deviceId: String): StoredDeviceName? = null
        override suspend fun setDeviceName(deviceId: String, name: String) = Unit
    }

    private class Flags(
        var enabled: Boolean,
        private val log: MutableList<String> = mutableListOf(),
    ) : DeviceDetailDataSource {
        override suspend fun ensureDeviceExists(deviceId: String, deviceName: String?) = Unit
        override suspend fun isDeviceEnabled(deviceId: String) = enabled
        override suspend fun isAlwaysOnEnabled(deviceId: String) = false
        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) { this.enabled = enabled; log += "enabled=$enabled" }
        override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
        override suspend fun getStoredDeviceName(deviceId: String): StoredDeviceName? = null
        override suspend fun setDeviceName(deviceId: String, name: String) = Unit
    }

    private companion object {
        const val ID = "AA:BB"
    }
}
