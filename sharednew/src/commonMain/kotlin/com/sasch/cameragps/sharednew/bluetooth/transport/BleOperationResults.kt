package com.sasch.cameragps.sharednew.bluetooth.transport

/**
 * Stable, payload-free word for an operation result in diagnostics: the kind of outcome as an
 * enum-like label, never the result's `toString` (a success carries the bytes that were read).
 */
internal fun BleOperationResult.summaryLabel(): String = when (this) {
    is BleOperationResult.Success -> "ok"
    is BleOperationResult.Failure -> when (status) {
        BleOperationStatus.Success -> "ok"
        BleOperationStatus.Failure -> "failed"
        BleOperationStatus.AuthError -> "authError"
    }
    BleOperationResult.Timeout -> "timeout"
    BleOperationResult.NotInitiated -> "notInitiated"
    BleOperationResult.Cancelled -> "cancelled"
}
