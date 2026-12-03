package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionStatus

/**
 * One pending "open remote shooting once Bluetooth is up" request.
 *
 * Tapping Remote shooting while the link is down asks for the link first, like photo transfer does.
 * The request opens the tool exactly once, when the link comes up. It is dropped by an attempt that
 * ends without a link and by [cancel] (the user picked the other tool, opened the guide, or left the
 * page), so a later, unrelated connection can never open the tool behind the user's back.
 *
 * The object is not saved across configuration changes: after a rotation the tap is simply made again.
 */
internal class RemoteEntryRequest {
    /** True while a link is being waited for. */
    var pending: Boolean = false
        private set

    /** The attempt this request belongs to has already been seen connecting. */
    private var attempted = false

    /** Ask for the link. [status] is the link status at the moment of the tap. */
    fun request(status: DeviceConnectionStatus) {
        pending = true
        attempted = status == DeviceConnectionStatus.Connecting
    }

    fun cancel() {
        pending = false
        attempted = false
    }

    /**
     * Feed every change of the link status. Returns true exactly once: for a pending request whose
     * link just came up. A failed attempt (connecting, then no link) drops the request; the "no link"
     * seen before the attempt starts does not.
     */
    fun onStatus(status: DeviceConnectionStatus): Boolean {
        if (!pending) return false
        return when (status) {
            DeviceConnectionStatus.Connected -> {
                pending = false
                true
            }
            DeviceConnectionStatus.Connecting -> {
                attempted = true
                false
            }
            DeviceConnectionStatus.Disconnected -> {
                if (attempted) pending = false
                false
            }
        }
    }
}
