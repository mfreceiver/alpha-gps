package com.saschl.cameragps.debug

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.saschl.cameragps.R

internal val latencyPresets = listOf(0, 40, 150, 500, 1500)
internal val batteryPresets = listOf(0, 5, 20, 80, 100)

internal fun presetOptions(presets: List<Int>, current: Int): List<Int> =
    if (current in presets) presets else (presets + current).sorted()

internal val VirtualCamera.canDisconnect: Boolean
    get() = link == VirtualLink.Connected || link == VirtualLink.Connecting

internal val VirtualLink.label: Int
    get() = when (this) {
        VirtualLink.Disconnected -> R.string.debug_virtual_link_disconnected
        VirtualLink.Connecting -> R.string.debug_virtual_link_connecting
        VirtualLink.Connected -> R.string.debug_virtual_link_connected
        VirtualLink.Parked -> R.string.debug_virtual_link_parked
    }

internal fun phaseLabel(phase: BleSessionPhase?): Int = when (phase) {
    null -> R.string.debug_virtual_phase_idle
    BleSessionPhase.Disconnected -> R.string.debug_virtual_link_disconnected
    BleSessionPhase.Connecting -> R.string.debug_virtual_link_connecting
    BleSessionPhase.Connected -> R.string.debug_virtual_link_connected
    BleSessionPhase.DiscoveringServices -> R.string.debug_virtual_phase_discovering
    BleSessionPhase.ReadingConfig -> R.string.debug_virtual_phase_reading
    BleSessionPhase.EnablingGps -> R.string.debug_virtual_phase_enabling
    BleSessionPhase.LockingGps -> R.string.debug_virtual_phase_locking
    BleSessionPhase.SyncingTime -> R.string.debug_virtual_phase_syncing
    BleSessionPhase.RemoteStatusProbing -> R.string.debug_virtual_phase_probing
    BleSessionPhase.Transmitting -> R.string.debug_virtual_phase_transmitting
    BleSessionPhase.Error -> R.string.debug_virtual_phase_error
}

internal val BleFailureReason.label: Int
    get() = when (this) {
        BleFailureReason.BondLost -> R.string.debug_virtual_error_bond_lost
        BleFailureReason.AuthenticationFailed -> R.string.debug_virtual_error_authentication
        BleFailureReason.Timeout -> R.string.debug_virtual_error_timeout
        BleFailureReason.OutOfRange -> R.string.debug_virtual_error_out_of_range
        BleFailureReason.BluetoothOff -> R.string.debug_virtual_error_bluetooth_off
        BleFailureReason.PermissionMissing -> R.string.debug_virtual_error_permission
        BleFailureReason.GattFailure -> R.string.debug_virtual_error_gatt
        BleFailureReason.Unknown -> R.string.debug_virtual_error_unknown
    }

internal val VirtualFailure.label: Int
    get() = when (this) {
        VirtualFailure.None -> R.string.debug_virtual_mode_none
        VirtualFailure.AuthenticationError -> R.string.debug_virtual_mode_auth
        VirtualFailure.HandshakeTimeout -> R.string.debug_virtual_mode_timeout
        VirtualFailure.LinkLoss -> R.string.debug_virtual_mode_drop
    }
