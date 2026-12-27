package com.sasch.cameragps.sharednew.ui.device

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.location.PhoneLocationFix
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.bluetooth.status.SignalLevel
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Read-only live status for the device page (signal, GPS write counters, time correction). Android
 * passes the orchestrator's `liveStatus` hub; tests and hosts without it use [None].
 */
interface DeviceLiveStatusSource {
    fun observe(address: String): Flow<CameraLiveStatus?>

    /** Starts signal polling for [address] while the page is visible; call the result to release it. */
    fun acquireSignalMonitoring(address: String): () -> Unit

    /** Phone-level: accuracy and time of the phone's latest location fix (no coordinates). */
    fun observePhoneLocation(): Flow<PhoneLocationFix?> = flowOf(null)

    object None : DeviceLiveStatusSource {
        override fun observe(address: String): Flow<CameraLiveStatus?> = flowOf(null)
        override fun acquireSignalMonitoring(address: String): () -> Unit = {}
    }
}

/**
 * What the user can do about the Bluetooth link from the Ⓘ dialog.
 */
enum class ConnectionAction {
    /** Ⓘ dialog: small danger-outlined "Disconnect" capsule with a confirmation dialog. */
    Disconnect,

    /** "Cancel" while the link is being set up (= stop trying, like a manual disconnect). */
    CancelConnecting,

    /** Tonal "Connect" capsule. */
    Connect,

    /** Disconnect in flight: nothing to tap. */
    None,
}

fun connectionAction(status: DeviceConnectionStatus, pending: PendingConnection): ConnectionAction = when {
    pending == PendingConnection.Disconnecting -> ConnectionAction.None
    status == DeviceConnectionStatus.Connected -> ConnectionAction.Disconnect
    status == DeviceConnectionStatus.Connecting || pending == PendingConnection.Connecting ->
        ConnectionAction.CancelConnecting
    else -> ConnectionAction.Connect
}

/** Headline of the connection status line. */
enum class ConnectionHeadline { Connected, Connecting, Disconnecting, Disconnected }

fun connectionHeadline(status: DeviceConnectionStatus, pending: PendingConnection): ConnectionHeadline = when {
    pending == PendingConnection.Disconnecting -> ConnectionHeadline.Disconnecting
    status == DeviceConnectionStatus.Connected -> ConnectionHeadline.Connected
    status == DeviceConnectionStatus.Connecting || pending == PendingConnection.Connecting -> ConnectionHeadline.Connecting
    else -> ConnectionHeadline.Disconnected
}

/** Presentation of the Bluetooth prerequisite for photo transfer. */
enum class PhotoTransferEntry {
    Idle,
    ConnectingBluetooth,
    Opening,
    Disconnecting,
    Failed,

    /**
     * Bluetooth is not ready, but the camera is switched off or was never paired: the entry does
     * not connect it by itself, and points at the page's Connect button instead.
     */
    NeedsConnect,
}

/** Coarse quality of the phone's own location fix, from its horizontal accuracy radius. */
enum class LocationSignalLevel { Strong, Medium, Weak, Unknown }

/** A fix older than this no longer describes the phone's current location quality. */
const val LOCATION_FIX_MAX_AGE_MILLIS: Long = 2 * 60_000L

/** Accuracy radius (metres) up to which a fix reads as [LocationSignalLevel.Strong]. */
const val LOCATION_STRONG_MAX_METERS: Double = 10.0

/** Accuracy radius (metres) up to which a fix reads as [LocationSignalLevel.Medium]. */
const val LOCATION_MEDIUM_MAX_METERS: Double = 30.0

/**
 * ≤ 10 m strong, ≤ 30 m medium, larger weak. No fix, an accuracy that is not a positive finite
 * number (Android reports 0 when the provider has no estimate), or a fix older than
 * [LOCATION_FIX_MAX_AGE_MILLIS] is [LocationSignalLevel.Unknown]. A fix time slightly ahead of the
 * phone clock counts as fresh.
 */
fun locationSignalLevel(accuracyMeters: Double?, fixTimeMillis: Long?, nowMillis: Long): LocationSignalLevel {
    if (accuracyMeters == null || fixTimeMillis == null) return LocationSignalLevel.Unknown
    if (accuracyMeters.isNaN() || accuracyMeters.isInfinite() || accuracyMeters <= 0.0) {
        return LocationSignalLevel.Unknown
    }
    if (nowMillis - fixTimeMillis > LOCATION_FIX_MAX_AGE_MILLIS) return LocationSignalLevel.Unknown
    return when {
        accuracyMeters <= LOCATION_STRONG_MAX_METERS -> LocationSignalLevel.Strong
        accuracyMeters <= LOCATION_MEDIUM_MAX_METERS -> LocationSignalLevel.Medium
        else -> LocationSignalLevel.Weak
    }
}

/** An RSSI reading older than this no longer says anything about the link now (sampling is every 10 s). */
const val RSSI_STALE_AFTER_MILLIS: Long = 30_000L

/** Readings below this (dBm) mean the camera is too far away for a dependable link. */
const val RSSI_WEAK_BELOW_DBM: Int = -85

/** No reading, or none newer than [RSSI_STALE_AFTER_MILLIS]: the signal ring is drawn muted. */
fun isRssiStale(rssiAtMillis: Long?, nowMillis: Long): Boolean =
    rssiAtMillis == null || nowMillis - rssiAtMillis > RSSI_STALE_AFTER_MILLIS

/**
 * Milliseconds from [nowMillis] until the reading taken at [rssiAtMillis] turns stale
 * ([isRssiStale]); null when there is no reading or it is stale already. The page waits exactly
 * this long instead of relying on its coarse page clock.
 */
fun rssiStaleInMillis(rssiAtMillis: Long?, nowMillis: Long): Long? {
    if (rssiAtMillis == null || isRssiStale(rssiAtMillis, nowMillis)) return null
    return rssiAtMillis + RSSI_STALE_AFTER_MILLIS + 1 - nowMillis
}

/**
 * A fresh reading strictly below [RSSI_WEAK_BELOW_DBM]. Stale readings and values outside what an
 * Android stack reports (positive, or -127 and below = not available) never count as weak.
 */
fun isSignalWeak(rssiDbm: Int?, rssiAtMillis: Long?, nowMillis: Long): Boolean =
    rssiDbm != null && rssiDbm <= 0 && rssiDbm > -127 &&
        rssiDbm < RSSI_WEAK_BELOW_DBM && !isRssiStale(rssiAtMillis, nowMillis)

/** Read-only Android bond snapshot for the current association. */
enum class DeviceBondSnapshot { Bonded, Unbonded, Bonding, BluetoothOff, PermissionMissing, Unknown }

internal enum class DevicePageState {
    Connected, Connecting, Disconnecting, Disconnected, LinkFailure,
    LocationPaused, LocationWriteFailure, WeakSignal, Unpaired, Pairing,
}

internal sealed interface DeviceRecoveryAction {
    data object Connect : DeviceRecoveryAction
    /** Cancels only this page visit's pending connection; the camera stays enabled. */
    data object Cancel : DeviceRecoveryAction
    /** Opens the system Bluetooth settings; offered only when the host can do it. */
    data object OpenBluetoothSettings : DeviceRecoveryAction
    /** Opens this app's page in the system settings; offered only when the host can do it. */
    data object OpenAppSettings : DeviceRecoveryAction
    data class Troubleshoot(val topic: GuideTopic) : DeviceRecoveryAction
}

internal sealed interface GpsReceipt {
    data class Written(val age: RelativeAge) : GpsReceipt
    data object WaitingForCamera : GpsReceipt
    data object WaitingForPhone : GpsReceipt
    data object Approximate : GpsReceipt
    data object AccuracyUnknown : GpsReceipt
    data object AccuracyExcessive : GpsReceipt
    data object Expired : GpsReceipt
    data object Unknown : GpsReceipt
}

internal data class DevicePagePresentation(
    val state: DevicePageState,
    val connected: Boolean,
    val receipt: GpsReceipt,
    val lastConfirmedWrite: RelativeAge,
    val phoneAccuracyMeters: Double?,
    val phoneLocationLevel: LocationSignalLevel,
    val writesThisLink: Int?,
    val timeSync: TimeSyncInfo?,
    val signal: SignalLevel,
    val signalStale: Boolean,
    val weakSignal: Boolean,
    val writeFailed: Boolean,
    val linkFailure: BleFailureReason?,
    val pairingUnknown: Boolean,
    val recovery: DeviceRecoveryAction?,
) {
    val photoRole: CapsuleRole
        get() = when (recovery) {
            // While a recovery owns the primary role, the photo entry steps back to Tonal.
            DeviceRecoveryAction.Connect, DeviceRecoveryAction.OpenBluetoothSettings,
            DeviceRecoveryAction.OpenAppSettings, is DeviceRecoveryAction.Troubleshoot -> CapsuleRole.Tonal
            else -> CapsuleRole.Primary
        }
}

internal fun devicePagePresentation(
    session: CameraSession?,
    pending: PendingConnection,
    live: CameraLiveStatus?,
    phoneFix: PhoneLocationFix?,
    nowMillis: Long,
    bond: DeviceBondSnapshot? = null,
    remoteRecovery: Boolean = false,
    canOpenGuide: Boolean = true,
    requestFailure: BleFailureReason? = null,
    /** The host can open the system Bluetooth settings (see [DeviceRecoveryAction.OpenBluetoothSettings]). */
    canOpenBluetoothSettings: Boolean = false,
    /** The host can open this app's system settings page (see [DeviceRecoveryAction.OpenAppSettings]). */
    canOpenAppSettings: Boolean = false,
): DevicePagePresentation {
    val connection = connectionHeadline(deviceConnectionStatus(session), pending)
    val connected = connection == ConnectionHeadline.Connected
    // The hub retains historical timestamps. Only a transmitting snapshot with a positive
    // session-scoped count can turn the retained timestamp into this connection's result.
    val current = live?.takeIf { connected && it.phase == BleSessionPhase.Transmitting }
    val gps = current?.gps
    val lastWrite = relativeAge(live?.lastWriteAtMillis, nowMillis)
    val delivery = current?.delivery
    val locationLevel = if (delivery == LocationDeliveryState.Expired || delivery == LocationDeliveryState.WaitingForFix)
        LocationSignalLevel.Unknown else locationSignalLevel(phoneFix?.accuracyMeters, phoneFix?.timeMillis, nowMillis)
    val accuracy = phoneFix?.accuracyMeters?.takeUnless { locationLevel == LocationSignalLevel.Unknown }
    val weak = isSignalWeak(current?.rssiDbm, current?.rssiAtMillis, nowMillis)
    val failedAt = gps?.lastFailureAtMillis
    val writtenAt = gps?.lastWriteAtMillis
    val writeFailed = delivery == LocationDeliveryState.WriteFailed ||
        (delivery == null && gps != null && gps.failedCount > 0 && failedAt != null &&
            (writtenAt == null || failedAt > writtenAt))
    val timeSync = timeSyncInfo(current?.timeSync, nowMillis)
    val lastLinkFailure = requestFailure ?: session?.failure?.reason ?: live?.lastFailure?.reason
    val linkFailure = when {
        connection != ConnectionHeadline.Disconnected -> null
        bond == DeviceBondSnapshot.PermissionMissing -> BleFailureReason.PermissionMissing
        bond == DeviceBondSnapshot.BluetoothOff -> BleFailureReason.BluetoothOff
        lastLinkFailure != null -> lastLinkFailure
        session?.phase == BleSessionPhase.Error -> BleFailureReason.Unknown
        else -> null
    }
    val state = when (connection) {
        ConnectionHeadline.Disconnecting -> DevicePageState.Disconnecting
        ConnectionHeadline.Connecting -> DevicePageState.Connecting
        ConnectionHeadline.Disconnected -> when {
            bond == DeviceBondSnapshot.Bonding -> DevicePageState.Pairing
            bond == DeviceBondSnapshot.Unbonded -> DevicePageState.Unpaired
            linkFailure != null -> DevicePageState.LinkFailure
            else -> DevicePageState.Disconnected
        }
        ConnectionHeadline.Connected -> when {
            session?.locationDisabledByCamera == true || delivery == LocationDeliveryState.DisabledByCamera -> DevicePageState.LocationPaused
            writeFailed -> DevicePageState.LocationWriteFailure
            weak -> DevicePageState.WeakSignal
            else -> DevicePageState.Connected
        }
    }
    val receipt = when (delivery) {
        LocationDeliveryState.WaitingForFix -> GpsReceipt.WaitingForPhone
        LocationDeliveryState.Expired -> GpsReceipt.Expired
        LocationDeliveryState.ApproximateAuthorization -> GpsReceipt.Approximate
        LocationDeliveryState.UnknownAccuracy -> GpsReceipt.AccuracyUnknown
        LocationDeliveryState.ExcessiveAccuracyRadius -> GpsReceipt.AccuracyExcessive
        LocationDeliveryState.WaitingForWrite -> GpsReceipt.WaitingForCamera
        LocationDeliveryState.Written -> if (lastWrite != RelativeAge.Never) GpsReceipt.Written(lastWrite) else GpsReceipt.Unknown
        LocationDeliveryState.WriteFailed, LocationDeliveryState.DisabledByCamera, null -> GpsReceipt.Unknown
    }
    val guide = when (state) {
        DevicePageState.LocationPaused -> if (remoteRecovery) GuideTopic.Remote else GuideTopic.LocationLink
        DevicePageState.LocationWriteFailure -> GuideTopic.Repair
        DevicePageState.LinkFailure -> GuideTopic.Repair.takeIf { linkFailure == BleFailureReason.AuthenticationFailed }
        else -> GuideTopic.LocationLink.takeIf {
            timeSync?.kind == TimeSyncInfoKind.Failed || timeSync?.kind == TimeSyncInfoKind.Rejected
        }
    }
    val recovery = when {
        guide != null && canOpenGuide -> DeviceRecoveryAction.Troubleshoot(guide)
        state == DevicePageState.Connecting -> DeviceRecoveryAction.Cancel
        // Bluetooth off or a missing permission is fixed in the phone's settings, so that is the
        // primary action when the host can take the user there; without it Connect stays.
        state == DevicePageState.LinkFailure && linkFailure == BleFailureReason.BluetoothOff &&
            canOpenBluetoothSettings -> DeviceRecoveryAction.OpenBluetoothSettings
        state == DevicePageState.LinkFailure && linkFailure == BleFailureReason.PermissionMissing &&
            canOpenAppSettings -> DeviceRecoveryAction.OpenAppSettings
        state == DevicePageState.Disconnected || state == DevicePageState.Unpaired ||
            state == DevicePageState.LinkFailure -> DeviceRecoveryAction.Connect
        else -> null
    }
    return DevicePagePresentation(
        state = state,
        connected = connected,
        receipt = receipt,
        lastConfirmedWrite = lastWrite,
        phoneAccuracyMeters = accuracy,
        phoneLocationLevel = locationLevel,
        writesThisLink = gps?.writtenCount,
        timeSync = timeSync,
        signal = current?.signalLevel ?: SignalLevel.Unknown,
        signalStale = isRssiStale(current?.rssiAtMillis, nowMillis),
        weakSignal = weak,
        writeFailed = writeFailed,
        linkFailure = linkFailure,
        pairingUnknown = bond == DeviceBondSnapshot.Unknown && connection == ConnectionHeadline.Disconnected,
        recovery = recovery,
    )
}

/** Coarse "x ago" of a past timestamp (last GPS write). */
sealed interface RelativeAge {
    data object Never : RelativeAge
    data object JustNow : RelativeAge
    data class Minutes(val value: Long) : RelativeAge
    data class Hours(val value: Long) : RelativeAge
    data class Days(val value: Long) : RelativeAge
}

internal const val JUST_NOW_MILLIS = 60_000L

fun relativeAge(atMillis: Long?, nowMillis: Long): RelativeAge {
    if (atMillis == null) return RelativeAge.Never
    val age = (nowMillis - atMillis).coerceAtLeast(0)
    return when {
        age < JUST_NOW_MILLIS -> RelativeAge.JustNow
        age < 1.hours.inWholeMilliseconds -> RelativeAge.Minutes(age / 1.minutes.inWholeMilliseconds)
        age < 1.days.inWholeMilliseconds -> RelativeAge.Hours(age / 1.hours.inWholeMilliseconds)
        else -> RelativeAge.Days(age / 1.days.inWholeMilliseconds)
    }
}

/**
 * The exact wall-clock time when [relativeAge] next changes for [atMillis], or null when there is
 * no write timestamp to age. [nowMillis] on a boundary returns the following boundary.
 */
internal fun nextAgeChangeMillis(atMillis: Long?, nowMillis: Long): Long? {
    if (atMillis == null) return null
    val age = (nowMillis - atMillis).coerceAtLeast(0)
    val minute = 1.minutes.inWholeMilliseconds
    val hour = 1.hours.inWholeMilliseconds
    val day = 1.days.inWholeMilliseconds
    return when {
        age < minute -> atMillis + minute
        age < hour -> atMillis + (age / minute + 1) * minute
        age < day -> atMillis + (age / hour + 1) * hour
        else -> atMillis + (age / day + 1) * day
    }
}
