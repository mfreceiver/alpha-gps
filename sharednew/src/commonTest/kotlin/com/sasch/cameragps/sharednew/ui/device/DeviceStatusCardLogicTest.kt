package com.sasch.cameragps.sharednew.ui.device

import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.PhoneLocationFix
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.bluetooth.status.GpsWriteStats
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncStatus
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Device-page result sentence and concurrent GPS, clock and signal conditions. */
class DeviceStatusCardLogicTest {
    private val now = 1_000_000_000L

    @Test
    fun receiptFailureRendersItsReasonEvenWithoutASessionFailureSnapshot() {
        val result = devicePagePresentation(
            session = CameraSession("AA:BB", phase = BleSessionPhase.Error),
            pending = PendingConnection.None,
            live = null,
            phoneFix = null,
            nowMillis = now,
            requestFailure = BleFailureReason.Timeout,
        )
        assertEquals(DevicePageState.LinkFailure, result.state)
        assertEquals(BleFailureReason.Timeout, result.linkFailure)
        assertEquals(DeviceRecoveryAction.Connect, result.recovery)
    }

    @Test
    fun locationSignalBoundariesAreInclusive() {
        assertEquals(LocationSignalLevel.Strong, locationSignalLevel(3.0, now, now))
        assertEquals(LocationSignalLevel.Strong, locationSignalLevel(10.0, now, now))
        assertEquals(LocationSignalLevel.Medium, locationSignalLevel(10.01, now, now))
        assertEquals(LocationSignalLevel.Medium, locationSignalLevel(30.0, now, now))
        assertEquals(LocationSignalLevel.Weak, locationSignalLevel(30.01, now, now))
        assertEquals(LocationSignalLevel.Weak, locationSignalLevel(500.0, now, now))
    }

    @Test
    fun missingOrInvalidAccuracyIsUnknown() {
        assertEquals(LocationSignalLevel.Unknown, locationSignalLevel(null, now, now))
        assertEquals(LocationSignalLevel.Unknown, locationSignalLevel(5.0, null, now))
        assertEquals(LocationSignalLevel.Unknown, locationSignalLevel(-1.0, now, now))
        // Android reports 0 when the provider has no accuracy estimate.
        assertEquals(LocationSignalLevel.Unknown, locationSignalLevel(0.0, now, now))
        assertEquals(LocationSignalLevel.Unknown, locationSignalLevel(Double.NaN, now, now))
        assertEquals(LocationSignalLevel.Unknown, locationSignalLevel(Double.POSITIVE_INFINITY, now, now))
    }

    @Test
    fun aFixOlderThanTwoMinutesIsUnknown() {
        assertEquals(LocationSignalLevel.Strong, locationSignalLevel(5.0, now - LOCATION_FIX_MAX_AGE_MILLIS, now))
        assertEquals(LocationSignalLevel.Unknown, locationSignalLevel(5.0, now - LOCATION_FIX_MAX_AGE_MILLIS - 1, now))
        // A fix stamped slightly ahead of the phone clock is still current.
        assertEquals(LocationSignalLevel.Medium, locationSignalLevel(20.0, now + 1_000, now))
    }

    private val linked = CameraSession("AA:BB", BleSessionPhase.Transmitting)
    private val current = CameraLiveStatus(linked.identifier, linked.phase)

    private fun presentation(
        session: CameraSession? = linked,
        live: CameraLiveStatus? = current,
        fix: PhoneLocationFix? = null,
        pending: PendingConnection = PendingConnection.None,
        remoteRecovery: Boolean = false,
    ) = devicePagePresentation(session, pending, live, fix, now, remoteRecovery = remoteRecovery)

    @Test
    fun onlyAConfirmedWriteInThisLinkBecomesTheCurrentResult() {
        val retained = current.copy(delivery = LocationDeliveryState.WaitingForWrite, gps = GpsWriteStats(queuedCount = 1, lastWriteAtMillis = now - 1_000))
        val firstWritePending = presentation(live = retained, fix = PhoneLocationFix(4.0, now - 1_000))
        assertEquals(GpsReceipt.WaitingForCamera, firstWritePending.receipt)
        assertEquals(RelativeAge.JustNow, firstWritePending.lastConfirmedWrite)
        assertEquals(GpsReceipt.WaitingForPhone, presentation(live = retained.copy(delivery = LocationDeliveryState.WaitingForFix)).receipt)
        assertEquals(
            GpsReceipt.WaitingForPhone,
            presentation(live = retained.copy(delivery = LocationDeliveryState.WaitingForFix), fix = PhoneLocationFix(4.0, now - LOCATION_FIX_MAX_AGE_MILLIS - 1)).receipt,
        )
        assertEquals(GpsReceipt.Unknown, presentation(live = null).receipt)
        assertEquals(GpsReceipt.Unknown, presentation(live = retained.copy(phase = BleSessionPhase.Connecting)).receipt)

        val acknowledged = current.copy(delivery = LocationDeliveryState.Written, gps = GpsWriteStats(writtenCount = 1, lastWriteAtMillis = now - 59_999))
        assertEquals(GpsReceipt.Written(RelativeAge.JustNow), presentation(live = acknowledged).receipt)
        val minute = acknowledged.copy(gps = acknowledged.gps.copy(lastWriteAtMillis = now - 60_000))
        assertEquals(GpsReceipt.Written(RelativeAge.Minutes(1)), presentation(live = minute).receipt)
    }

    @Test
    fun precisionRestrictionsAreDistinctFromConfirmedWrites() {
        val expected = mapOf(
            LocationDeliveryState.ApproximateAuthorization to GpsReceipt.Approximate,
            LocationDeliveryState.UnknownAccuracy to GpsReceipt.AccuracyUnknown,
            LocationDeliveryState.ExcessiveAccuracyRadius to GpsReceipt.AccuracyExcessive,
        )
        for ((delivery, receipt) in expected) {
            val model = presentation(live = current.copy(delivery = delivery, gps = GpsWriteStats(writtenCount = 1, lastWriteAtMillis = now)))
            assertEquals(DevicePageState.Connected, model.state)
            assertEquals(receipt, model.receipt)
            assertEquals(RelativeAge.JustNow, model.lastConfirmedWrite)
        }
    }

    @Test
    fun expiredAndRecoveredFixDoNotReuseHistoricalWrite() {
        val historical = current.copy(gps = GpsWriteStats(writtenCount = 1, lastWriteAtMillis = now - 1_000))
        val fix = PhoneLocationFix(4.0, now)
        val expired = presentation(live = historical.copy(delivery = LocationDeliveryState.Expired), fix = fix)
        assertEquals(LocationSignalLevel.Unknown, expired.phoneLocationLevel)
        assertNull(expired.phoneAccuracyMeters)
        assertEquals(GpsReceipt.Expired, expired.receipt)
        assertEquals(RelativeAge.JustNow, expired.lastConfirmedWrite)
        val waiting = presentation(live = historical.copy(delivery = LocationDeliveryState.WaitingForWrite), fix = fix)
        assertEquals(GpsReceipt.WaitingForCamera, waiting.receipt)
        assertEquals(GpsReceipt.Written(RelativeAge.JustNow), presentation(live = historical.copy(delivery = LocationDeliveryState.Written)).receipt)
        assertEquals(DevicePageState.LocationWriteFailure, presentation(live = historical.copy(delivery = LocationDeliveryState.WriteFailed)).state)
        assertEquals(DevicePageState.LocationPaused, presentation(live = historical.copy(delivery = LocationDeliveryState.DisabledByCamera)).state)
    }

    @Test
    fun timeSyncShowsResultsAndDistinguishesUnconfirmedFromApplied() {
        val expected = mapOf(
            TimeSyncOutcome.Applied to TimeSyncInfoKind.Applied,
            TimeSyncOutcome.Unconfirmed to TimeSyncInfoKind.Unconfirmed,
            TimeSyncOutcome.Rejected to TimeSyncInfoKind.Rejected,
            TimeSyncOutcome.Failed to TimeSyncInfoKind.Failed,
        )
        TimeSyncOutcome.entries.forEach { outcome ->
            val withTime = current.copy(timeSync = TimeSyncStatus(outcome, now - 65_000))
            val model = presentation(live = withTime)
            assertEquals(expected[outcome], model.timeSync?.kind, "$outcome")
            if (outcome in expected) assertEquals(RelativeAge.Minutes(1), model.timeSync?.age)
            assertNull(presentation(session = linked.copy(phase = BleSessionPhase.SyncingTime), live = withTime).timeSync)
        }
    }

    @Test
    fun failedWriteStaysVisibleUntilAConfirmedWriteSupersedesIt() {
        val failing = GpsWriteStats(writtenCount = 2, failedCount = 1, lastWriteAtMillis = now - 10, lastFailureAtMillis = now)
        val model = presentation(live = current.copy(gps = failing))
        assertEquals(DevicePageState.LocationWriteFailure, model.state)
        assertEquals(RelativeAge.JustNow, model.lastConfirmedWrite)
        assertTrue(presentation(live = current.copy(gps = failing.copy(writtenCount = 0, lastWriteAtMillis = null))).writeFailed)
        val recovered = failing.copy(writtenCount = 3, lastWriteAtMillis = now + 10)
        assertFalse(presentation(live = current.copy(gps = recovered)).writeFailed)
    }

    @Test
    fun pauseKeepsClockRejectionAndWeakSignalVisible() {
        val paused = linked.copy(locationDisabledByCamera = true)
        val problems = current.copy(
            gps = GpsWriteStats(failedCount = 1, lastFailureAtMillis = now),
            timeSync = TimeSyncStatus(TimeSyncOutcome.Rejected, now),
            rssiDbm = -86,
            rssiAtMillis = now,
        )
        val model = presentation(session = paused, live = problems)
        assertEquals(DevicePageState.LocationPaused, model.state)
        assertEquals(DeviceRecoveryAction.Troubleshoot(GuideTopic.LocationLink), model.recovery)
        assertTrue(model.writeFailed)
        assertEquals(TimeSyncInfoKind.Rejected, model.timeSync?.kind)
        assertTrue(model.weakSignal)
        assertEquals(
            DeviceRecoveryAction.Troubleshoot(GuideTopic.Remote),
            presentation(session = paused, remoteRecovery = true).recovery,
        )

        val handshaking = presentation(session = paused.copy(phase = BleSessionPhase.EnablingGps), live = problems)
        assertEquals(DevicePageState.Connecting, handshaking.state)
        assertNull(handshaking.timeSync)
        assertFalse(handshaking.weakSignal)
        assertFalse(handshaking.writeFailed)
        assertEquals(DevicePageState.Disconnecting, presentation(session = paused, pending = PendingConnection.Disconnecting).state)
    }

    @Test
    fun rssiIsStaleOnlyAfterThirtySeconds() {
        assertEquals(false, isRssiStale(now - RSSI_STALE_AFTER_MILLIS, now))
        assertEquals(true, isRssiStale(now - RSSI_STALE_AFTER_MILLIS - 1, now))
        assertEquals(true, isRssiStale(null, now))
    }

    @Test
    fun rssiStaleWaitIsTheExactTimeToExpiry() {
        val now = 1_000_000L
        assertEquals(null, rssiStaleInMillis(null, now))
        assertEquals(null, rssiStaleInMillis(now - RSSI_STALE_AFTER_MILLIS - 1, now))
        val wait = rssiStaleInMillis(now - 10_000, now)!!
        assertEquals(false, isRssiStale(now - 10_000, now + wait - 1))
        assertEquals(true, isRssiStale(now - 10_000, now + wait))
        // A reading stamped slightly ahead of the phone clock is fresh.
        assertEquals(false, isRssiStale(now + 1_000, now))
    }

    @Test
    fun weakSignalIsStrictlyBelowMinus85AndFresh() {
        assertEquals(false, isSignalWeak(-85, now, now))
        assertEquals(true, isSignalWeak(-86, now, now))
        assertEquals(true, isSignalWeak(-120, now, now))
        // Stale or missing readings never claim a weak signal; neither do "not available" values.
        assertEquals(false, isSignalWeak(-90, now - RSSI_STALE_AFTER_MILLIS - 1, now))
        assertEquals(false, isSignalWeak(-90, null, now))
        assertEquals(false, isSignalWeak(null, now, now))
        assertEquals(false, isSignalWeak(-127, now, now))
        assertEquals(false, isSignalWeak(127, now, now))
    }

    @Test
    fun onlyFreshWeakSignalChangesTheStateWhileKeepingTheGpsReceipt() {
        val weak = current.copy(delivery = LocationDeliveryState.Written, rssiDbm = -86, rssiAtMillis = now, gps = GpsWriteStats(writtenCount = 1, lastWriteAtMillis = now))
        val fresh = presentation(live = weak)
        assertEquals(DevicePageState.WeakSignal, fresh.state)
        assertEquals(GpsReceipt.Written(RelativeAge.JustNow), fresh.receipt)
        assertNull(fresh.recovery)
        val stale = presentation(live = weak.copy(rssiAtMillis = now - RSSI_STALE_AFTER_MILLIS - 1))
        assertEquals(DevicePageState.Connected, stale.state)
        assertFalse(stale.weakSignal)
        assertTrue(stale.signalStale)
    }

    @Test
    fun retainedBleFailureReportsItsReasonOnlyWhileDisconnected() {
        for (reason in BleFailureReason.entries) {
            val withFailure = current.copy(lastFailure = BleFailure(reason))
            val model = presentation(session = null, live = withFailure)
            assertEquals(DevicePageState.LinkFailure, model.state)
            assertEquals(reason, model.linkFailure)
            assertNull(presentation(session = linked.copy(phase = BleSessionPhase.Connecting), live = withFailure).linkFailure)
            val action = if (reason == BleFailureReason.AuthenticationFailed) {
                DeviceRecoveryAction.Troubleshoot(GuideTopic.Repair)
            } else DeviceRecoveryAction.Connect
            assertEquals(action, model.recovery)
        }
    }

    @Test
    fun recoveryTargetsMatchActualFailureAndHostCapabilities() {
        fun failed(reason: BleFailureReason) = current.copy(lastFailure = BleFailure(reason))

        fun failedPage(
            reason: BleFailureReason,
            canOpenGuide: Boolean = true,
            canOpenBluetoothSettings: Boolean = false,
            canOpenAppSettings: Boolean = false,
        ) = devicePagePresentation(
            session = null,
            pending = PendingConnection.None,
            live = failed(reason),
            phoneFix = null,
            nowMillis = now,
            canOpenGuide = canOpenGuide,
            canOpenBluetoothSettings = canOpenBluetoothSettings,
            canOpenAppSettings = canOpenAppSettings,
        )

        // Bluetooth off and a missing permission are fixed in the phone's settings. That is the
        // action when the host can take the user there, and only then.
        val settings = mapOf(
            BleFailureReason.BluetoothOff to DeviceRecoveryAction.OpenBluetoothSettings,
            BleFailureReason.PermissionMissing to DeviceRecoveryAction.OpenAppSettings,
        )
        for ((reason, action) in settings) {
            assertEquals(DevicePageState.LinkFailure, failedPage(reason).state)
            assertEquals(DeviceRecoveryAction.Connect, failedPage(reason).recovery)
            assertEquals(
                action,
                failedPage(reason, canOpenBluetoothSettings = true, canOpenAppSettings = true).recovery,
            )
            // Only the matching way out is offered; the other failure keeps Connect.
            assertEquals(
                if (reason == BleFailureReason.BluetoothOff) action else DeviceRecoveryAction.Connect,
                failedPage(reason, canOpenBluetoothSettings = true).recovery,
            )
            assertEquals(
                if (reason == BleFailureReason.PermissionMissing) action else DeviceRecoveryAction.Connect,
                failedPage(reason, canOpenAppSettings = true).recovery,
            )
            // Like Connect, a settings action leaves the primary role to photo transfer.
            assertEquals(
                CapsuleRole.Tonal,
                failedPage(reason, canOpenBluetoothSettings = true, canOpenAppSettings = true).photoRole,
            )
        }
        // Authentication is fixed at the camera: the repair guide stays ahead of the settings.
        assertEquals(
            DeviceRecoveryAction.Troubleshoot(GuideTopic.Repair),
            failedPage(
                BleFailureReason.AuthenticationFailed, canOpenBluetoothSettings = true, canOpenAppSettings = true,
            ).recovery,
        )
        // Without a guide to open, the authentication failure falls back to Connect as before.
        assertEquals(
            DeviceRecoveryAction.Connect,
            failedPage(
                BleFailureReason.AuthenticationFailed,
                canOpenGuide = false,
                canOpenBluetoothSettings = true,
                canOpenAppSettings = true,
            ).recovery,
        )
        // No other failure is addressed by the phone's settings.
        for (reason in BleFailureReason.entries - settings.keys - BleFailureReason.AuthenticationFailed) {
            assertEquals(
                DeviceRecoveryAction.Connect,
                failedPage(reason, canOpenBluetoothSettings = true, canOpenAppSettings = true).recovery,
            )
        }
        // Controls: a link being made keeps its cancel; a working link keeps the primary role.
        assertEquals(
            DeviceRecoveryAction.Cancel,
            devicePagePresentation(
                session = linked.copy(phase = BleSessionPhase.Connecting),
                pending = PendingConnection.Connecting,
                live = failed(BleFailureReason.BluetoothOff),
                phoneFix = null,
                nowMillis = now,
                canOpenBluetoothSettings = true,
                canOpenAppSettings = true,
            ).recovery,
        )
        val working = devicePagePresentation(
            session = linked,
            pending = PendingConnection.None,
            live = current,
            phoneFix = null,
            nowMillis = now,
            canOpenBluetoothSettings = true,
            canOpenAppSettings = true,
        )
        assertNull(working.recovery)
        assertEquals(CapsuleRole.Primary, working.photoRole)
    }
}
