package com.saschl.cameragps.service.transport

import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent

/**
 * Retires the parked (inactive) handle of the camera at [mac]: the one piece of wiring behind
 * [AndroidBleTransport.retireParkedHandle]. The transport delegates here and nothing else, and a
 * test that drives the retirement through a real [GattConnectionRegistry] calls this same function
 * instead of copying its wiring.
 *
 * Order and effects, unchanged from the inline original:
 * 1. the registry removes the handle under its lock (nothing happens, and `false` is returned,
 *    while the link is active or the handle is already gone) and rejects that handle's late
 *    callbacks from here on;
 * 2. [close] releases the handle, exactly once;
 * 3. only when the handle never reported its disconnect, one synthetic
 *    [BleTransportEvent.Disconnected] goes to [emit], ending the session that is still stuck in
 *    `Connecting`.
 *
 * @param close releases the retired handle (GATT disconnect + close).
 * @param emit delivers the synthetic disconnect to the transport's event channel.
 * @return true when a parked handle was retired.
 */
internal fun <G : Any> GattConnectionRegistry<G>.retireParkedConnection(
    mac: String,
    close: (G) -> Unit,
    emit: (BleTransportEvent.Disconnected) -> Unit,
): Boolean {
    val address = mac.uppercase()
    return retireParkedHandle(address, close) {
        emit(
            BleTransportEvent.Disconnected(
                address,
                statusCode = null,
                statusUnavailableReason = "parked handle retired after camera disappeared",
            ),
        )
    }
}
