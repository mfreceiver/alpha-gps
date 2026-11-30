package com.saschl.cameragps.ui.device

import com.saschl.cameragps.ui.pairing.PairingBondState

/**
 * The Connect button of one camera page.
 *
 * It is the only entry that may open a pairing request for a saved camera, and the only one that
 * re-enables it. The automatic entries (photo transfer, a presence event, a service callback) never
 * come through here: they never show a pairing dialog and never lift the user's own disconnect.
 *
 * - [connectRequested]: the bond is read first. A paired camera takes the existing manual connect
 *   at once; an unpaired or bonding one opens a pairing request instead (a confirmation, or taking
 *   over the pairing the system is already running). Bluetooth off, a missing permission or an
 *   unusable camera are shown by that request; the user retries once it is fixed. Either way the
 *   system's association is checked first: a camera removed, or associated again under the same
 *   address, is another one and is neither connected nor paired on behalf of this page's.
 * - [pairingBonded]: the request this page asked for ended in a bond. The camera is connected
 *   once, without a second tap, and only while this page still owns it.
 * - [retire]: the page is gone (Back, camera removed, another page shown). From then on a late
 *   bond reports nothing and reconnects nothing.
 */
internal class DeviceConnectGate(
    private val address: String,
    private val readBondState: () -> PairingBondState,
    private val connect: () -> Unit,
    private val requestPairing: () -> Unit,
    /**
     * Whether the system still has this page's association (same address, and where the platform
     * has ids, the same id): true/false, or null when the association cannot be read at all (the
     * Nearby devices permission is missing). The page's camera object is the one it was made for;
     * the check keeps a tap on a page that outlived a removal/re-association from reaching the
     * camera now at that address. An unreadable association is not a changed one: the tap goes on
     * to the bond read, which shows the missing permission and the way to grant it.
     */
    private val isCurrent: () -> Boolean? = { true },
) {
    private var retired = false

    /** True while this page is the owner of a request for [candidate]. */
    fun owns(candidate: String): Boolean = candidate.equals(address, ignoreCase = true)

    /** The page's Connect button was tapped for [candidate]. */
    fun connectRequested(candidate: String) {
        if (retired || !owns(candidate)) return
        // Another association under the same address is not this page's camera: no bond read, no
        // pairing request and no connect for it. The refreshed list/page takes over from here.
        if (isCurrent() == false) return
        if (readBondState() == PairingBondState.Bonded) {
            connect()
            return
        }
        requestPairing()
    }

    /**
     * The bond of the request this page's Connect button asked for is confirmed: connect. The
     * request outlives a recreation of the page (it is saved with its address), so a page that was
     * recreated while its request was still running connects too.
     */
    fun pairingBonded() {
        if (retired) return
        connect()
    }

    /** The page is gone: nothing that arrives later may reconnect the camera. */
    fun retire() {
        retired = true
    }
}
