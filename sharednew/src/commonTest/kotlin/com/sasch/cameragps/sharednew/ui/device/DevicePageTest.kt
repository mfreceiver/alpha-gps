package com.sasch.cameragps.sharednew.ui.device

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraBattery
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.remote.wifi.WifiLoggingTest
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Device page (M2): connection slot, photo-transfer entry, battery and age display. */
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
        val model = model(mutableListOf(), controls)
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
    fun photoTransferOpensOnlyOnAReadyLinkAndConnectsFirstOtherwise() {
        assertEquals(PhotoTransferAction.Open, photoTransferAction(connected, PendingConnection.None))
        assertEquals(PhotoTransferAction.Wait, photoTransferAction(connecting, PendingConnection.None))
        assertEquals(PhotoTransferAction.Wait, photoTransferAction(disconnected, PendingConnection.Connecting))
        assertEquals(PhotoTransferAction.ConnectFirst, photoTransferAction(disconnected, PendingConnection.None))
        assertEquals(PhotoTransferAction.Ignore, photoTransferAction(connected, PendingConnection.Disconnecting))
    }

    @Test
    fun batteryIsUnknownWithoutACacheAndShowsItsAgeOnlyPastThirtyMinutes() {
        val now = 100.hours.inWholeMilliseconds
        fun cached(age: Long) = CameraBattery(80, obtainedAtMillis = now - age, cameraId = "AA:BB")

        assertEquals(BatteryDisplay.Unknown, batteryDisplay(null, now))
        assertEquals(BatteryDisplay.Value(80, null), batteryDisplay(cached(0), now))
        assertEquals(BatteryDisplay.Value(80, null), batteryDisplay(cached(30.minutes.inWholeMilliseconds), now))
        assertEquals(BatteryDisplay.Value(80, 31), batteryDisplay(cached(31.minutes.inWholeMilliseconds), now))
        assertEquals(BatteryDisplay.Value(80, 180), batteryDisplay(cached(3.hours.inWholeMilliseconds), now))
        assertEquals(BatteryDisplay.Unknown, batteryDisplay(cached(25.hours.inWholeMilliseconds), now))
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
    fun locationWritingIsActiveOnlyWhileTransmitting() {
        assertFalse(locationWritingActive(null))
        assertFalse(locationWritingActive(session(BleSessionPhase.SyncingTime)))
        assertTrue(locationWritingActive(session(BleSessionPhase.Transmitting)))
    }

    @Test
    fun photoTransferOnAReadyLinkOpensAtOnceWithoutTouchingBluetooth() = withMain {
        var opens = 0
        val calls = mutableListOf<String>()
        val model = model(calls, Controls(mapOf(ID to session(BleSessionPhase.Transmitting))))

        model.requestPhotoTransfer("aa:bb") { opens++ }
        assertEquals(1, opens)
        assertEquals(emptyList(), calls)
        model.requestPhotoTransfer("aa:bb") { error("Repeated tap before page disposal") }
        model.abandonPhotoTransfer()
        assertEquals(PhotoTransferEntry.Idle, model.photoTransfer.value)
    }

    @Test
    fun photoTransferConnectsBluetoothFirstAndOpensOnceTheLinkIsReady() = withMain {
        var opens = 0
        val calls = mutableListOf<String>()
        val controls = Controls(emptyMap())
        val model = model(calls, controls)

        model.requestPhotoTransfer("aa:bb") { opens++ }
        // The camera was already switched on: the entry connects it like the Connect button but
        // does not write the flag again (the older behavior re-enabled it here).
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), calls)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)

        model.requestPhotoTransfer("aa:bb") { error("Unexpected navigation") } // repeated tap while waiting
        assertEquals(2, calls.size)

        controls.set(session(BleSessionPhase.Connecting))
        controls.set(session(BleSessionPhase.SyncingTime))
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
        controls.set(session(BleSessionPhase.Transmitting))
        assertEquals(1, opens)
    }

    /**
     * A camera without a record (associated, its pairing never completed) is not switched on by
     * the photo entry: no record is made, no presence observation is registered and the service is
     * not started. The page points at Connect instead.
     */
    @Test
    fun photoTransferDoesNotSwitchOnACameraWithoutARecord() = withMain {
        val calls = mutableListOf<String>()
        val source = Records(recorded = false)
        val model = DeviceDetailViewModel(source, Actions(calls), Controls(emptyMap()))

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }

        assertEquals(PhotoTransferEntry.NeedsConnect, model.photoTransfer.value)
        assertEquals(emptyList<String>(), calls)
        assertEquals(emptyList<Boolean>(), source.enabledWrites)
        assertEquals(emptyList<String>(), source.ensured)
        assertEquals(PendingConnection.None, model.pending.value)
    }

    /** A manual disconnect is the user's persisted intent; the photo entry must not lift it. */
    @Test
    fun photoTransferDoesNotLiftAManualDisconnect() = withMain {
        val calls = mutableListOf<String>()
        val source = Records(recorded = true, enabled = false)
        val model = DeviceDetailViewModel(source, Actions(calls), Controls(emptyMap()))

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }

        assertEquals(PhotoTransferEntry.NeedsConnect, model.photoTransfer.value)
        assertEquals(emptyList<String>(), calls)
        assertEquals(emptyList<Boolean>(), source.enabledWrites)
        assertEquals(PendingConnection.None, model.pending.value)
    }

    /** An already enabled camera is connected by the photo entry, without enabling it again. */
    @Test
    fun photoTransferConnectsAnAlreadyEnabledCamera() = withMain {
        var opens = 0
        val calls = mutableListOf<String>()
        val source = Records(recorded = true, enabled = true)
        val controls = Controls(emptyMap())
        val model = DeviceDetailViewModel(source, Actions(calls), controls)

        model.requestPhotoTransfer("AA:BB") { opens++ }
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), calls)
        assertEquals(emptyList<Boolean>(), source.enabledWrites)

        controls.set(session(BleSessionPhase.Transmitting))
        assertEquals(1, opens)
    }

    @Test
    fun transferWaitsForAnExplicitConnectThatHasNotPublishedItsFirstPhaseYet() = withMain {
        val calls = mutableListOf<String>()
        val controls = Controls(emptyMap())
        val model = model(calls, controls)
        model.connect(ID)
        var opens = 0
        model.requestPhotoTransfer(ID) { opens++ }
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
        controls.set(session(BleSessionPhase.Transmitting))
        assertEquals(1, opens)
        assertEquals(1, calls.count { it.startsWith("connect") })
    }

    @Test
    fun photoEntryExplainsPendingDisconnectAndRetiresTheHintWhenItSettles() = withMain {
        val controls = Controls(mapOf(ID to session(BleSessionPhase.Transmitting)))
        val model = model(mutableListOf(), controls)
        model.disconnect(ID)
        model.requestPhotoTransfer(ID) { error("Unexpected navigation") }
        assertEquals(PhotoTransferEntry.Disconnecting, model.photoTransfer.value)
        controls.set(session(BleSessionPhase.Disconnected))
        assertEquals(PhotoTransferEntry.Idle, model.photoTransfer.value)
    }

    @Test
    fun aFailedAttemptShowsFailedAndTheNextTapRetries() = withMain {
        val calls = mutableListOf<String>()
        // A previous attempt left the session in Error: that must not fail the new one at once.
        val controls = Controls(mapOf(ID to session(BleSessionPhase.Error)))
        val model = model(calls, controls)

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)

        controls.set(session(BleSessionPhase.Connecting))
        controls.set(session(BleSessionPhase.Error))
        assertEquals(PhotoTransferEntry.Failed, model.photoTransfer.value)

        calls.clear()
        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
        assertEquals(listOf("observe AA:BB true", "connect AA:BB"), calls)
    }

    @Test
    fun aCameraThatNeverAnswersFailsAfterTheTimeout() = withMain {
        val model = model(mutableListOf(), Controls(emptyMap()))

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }
        advanceTimeBy(29.seconds)
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
        advanceTimeBy(2.seconds)
        assertEquals(PhotoTransferEntry.Failed, model.photoTransfer.value)
    }

    @Test
    fun aLateTransmittingAfterTheTimeoutDoesNotResurrectAFailedEntry() = withMain {
        val calls = mutableListOf<String>()
        val controls = Controls(emptyMap())
        val model = model(calls, controls)

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }
        calls.clear() // drop the initial connect; a late event must not issue a new one
        advanceTimeBy(31.seconds)
        assertEquals(PhotoTransferEntry.Failed, model.photoTransfer.value)

        // The camera answers after the wait already gave up: the retired attempt's job is gone,
        // so the late Transmitting must not turn the entry into Ready (which would open Wi-Fi).
        controls.set(session(BleSessionPhase.Transmitting))
        advanceTimeBy(1.seconds)
        assertEquals(PhotoTransferEntry.Failed, model.photoTransfer.value)
        assertFalse(calls.any { it.startsWith("connect") }, "no fresh connect from a late event")
    }

    @Test
    fun aLateTransmittingAfterCancellingWhileConnectingNeitherReconnectsNorOpensWiFi() = withMain {
        val calls = mutableListOf<String>()
        val controls = Controls(emptyMap())
        val model = model(calls, controls)

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
        controls.set(session(BleSessionPhase.Connecting))
        calls.clear()

        model.cancelConnecting("AA:BB")
        assertEquals(PhotoTransferEntry.Idle, model.photoTransfer.value)
        assertEquals(listOf("enabled=false", "observe AA:BB false", "disconnect AA:BB"), calls)

        // A late Transmitting from the cancelled attempt must neither re-open Wi-Fi (Ready) nor
        // start connecting again.
        controls.set(session(BleSessionPhase.Transmitting))
        advanceTimeBy(31.seconds)
        assertEquals(PhotoTransferEntry.Idle, model.photoTransfer.value)
        assertFalse(calls.any { it.startsWith("connect") })
    }

    @Test
    fun aTransmittingDuringARetrySatisfiesTheNewAttempt() = withMain {
        var opens = 0
        val calls = mutableListOf<String>()
        val controls = Controls(emptyMap())
        val model = model(calls, controls)

        model.requestPhotoTransfer("AA:BB") { opens++ }
        advanceTimeBy(31.seconds)
        assertEquals(PhotoTransferEntry.Failed, model.photoTransfer.value)

        // Immediate retry. The session registry exposes only the current phase per camera id —
        // there is no attempt/generation identity at this layer, so a Transmitting emission during
        // the new wait cannot be attributed to the old attempt. That is sound here: Transmitting
        // truthfully reports the link carrying location data, which is exactly the precondition
        // the new request waits for; a stale Error/Disconnected is already excluded by the
        // attemptSeen rule (see requestPhotoTransfer).
        model.requestPhotoTransfer("AA:BB") { opens++ }
        assertEquals(PhotoTransferEntry.ConnectingBluetooth, model.photoTransfer.value)
        controls.set(session(BleSessionPhase.Connecting))
        controls.set(session(BleSessionPhase.Transmitting))
        assertEquals(1, opens)
    }

    @Test
    fun leavingThePageDropsAPendingEntrySoWiFiNeverOpensLater() = withMain {
        val calls = mutableListOf<String>()
        val controls = Controls(emptyMap())
        val model = model(calls, controls)

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }
        model.abandonPhotoTransfer()
        controls.set(session(BleSessionPhase.Transmitting))

        assertEquals(PhotoTransferEntry.Idle, model.photoTransfer.value)
        // Bluetooth itself is left alone: no disconnect.
        assertFalse(calls.any { it.startsWith("disconnect") })
    }

    @Test
    fun aNewPhotoEntryAfterAbandonConsumesReadyExactlyOnce() = withMain {
        val controls = Controls(emptyMap())
        val model = model(mutableListOf(), controls)
        var oldOpens = 0
        var newOpens = 0
        model.requestPhotoTransfer(ID) { oldOpens++ }
        model.abandonPhotoTransfer()
        model.requestPhotoTransfer(ID) { newOpens++ }
        controls.set(session(BleSessionPhase.Transmitting))
        model.requestPhotoTransfer(ID) { newOpens++ }
        assertEquals(0, oldOpens)
        assertEquals(1, newOpens)
    }

    @Test
    fun cancelWhileConnectingIsAPersistedManualDisconnect() = withMain {
        val calls = mutableListOf<String>()
        val source = Flags(enabled = true, log = calls)
        val controls = Controls(emptyMap())
        val model = DeviceDetailViewModel(source, Actions(calls), controls)

        model.requestPhotoTransfer("AA:BB") { error("Unexpected navigation") }
        assertEquals(PendingConnection.Connecting, model.pending.value)
        controls.set(session(BleSessionPhase.Connecting)) // the link is being set up (autoConnect)
        assertEquals(ConnectionAction.CancelConnecting, connectionAction(deviceConnectionStatus(controls.sessions.value[ID]), model.pending.value))
        calls.clear()

        model.cancelConnecting("AA:BB")

        assertEquals(listOf("enabled=false", "observe AA:BB false", "disconnect AA:BB"), calls)
        assertFalse(source.enabled)
        assertEquals(PendingConnection.Disconnecting, model.pending.value)
        assertEquals(PhotoTransferEntry.Idle, model.photoTransfer.value)
        assertFalse(calls.any { it.startsWith("connect") })

        controls.set(session(BleSessionPhase.Disconnected))
        assertEquals(PendingConnection.None, model.pending.value)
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
        val model = DeviceDetailViewModel(Flags(enabled = true), Actions(mutableListOf()), Controls(emptyMap()), live)

        assertEquals(status, model.liveStatus("aa:bb").first())
        val release = model.acquireSignalMonitoring("aa:bb")
        assertEquals(emptyList(), released)
        release()
        assertEquals(listOf(ID), observed)
        assertEquals(listOf(ID), released)
    }

    private fun session(phase: BleSessionPhase) = CameraSession(ID, phase = phase)

    private fun model(calls: MutableList<String>, controls: Controls) =
        DeviceDetailViewModel(Flags(enabled = true, log = calls), Actions(calls), controls)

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

    private class Actions(private val log: MutableList<String>) : DeviceDetailServiceActions {
        override fun startAlwaysOn(deviceAddress: String) { log += "startAlwaysOn" }
        override fun requestShutdown(deviceAddress: String) { log += "shutdown" }
        override fun connect(deviceAddress: String) { log += "connect $deviceAddress" }
        override fun disconnect(deviceAddress: String) { log += "disconnect $deviceAddress" }
        override fun setPresenceObservation(deviceAddress: String, enabled: Boolean) { log += "observe $deviceAddress $enabled" }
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
