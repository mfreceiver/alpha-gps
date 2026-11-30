package com.saschl.cameragps.ui.device

import com.saschl.cameragps.ui.pairing.PairingBondState

/**
 * What the system's association of a camera page is right now, as far as its Connect tap may use it.
 */
internal enum class AssociationState {
    /** The system still has this page's association: the bond decides what the tap does. */
    Current,

    /** The association is gone, or another one has the same address: the tap does nothing. */
    Changed,

    /**
     * Whether the system still has the association cannot be read (the Nearby devices permission
     * is missing). The tap may only open the prompt that offers the permission; it never connects.
     */
    Blocked,
}

/**
 * The Connect button of one camera page.
 *
 * It is the only entry that may open a pairing request for a saved camera, and the only one that
 * re-enables it. The automatic entries (photo transfer, a presence event, a service callback) never
 * come through here: they never show a pairing dialog and never lift the user's own disconnect.
 *
 * - [connectRequested]: the system's association is decided first. Only one that is still current
 *   ([AssociationState.Current]) lets the bond decide: a paired camera takes the existing manual
 *   connect at once, an unpaired or bonding one opens a pairing request (a confirmation, or taking
 *   over the pairing the system is already running). A camera removed, or associated again under the
 *   same address, is another one and is neither connected nor paired on behalf of this page's
 *   ([AssociationState.Changed]). An association that cannot be read right now is
 *   [AssociationState.Blocked]: the tap only opens the request, whose own bond read shows the
 *   missing permission and the way to grant it — a bond that reads as BONDED meanwhile does not
 *   connect, because nothing confirmed that it is this page's camera.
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
     * The system's association for this page right now (same address, and where the platform has
     * ids the same id). The page's camera object is the one it was made for; the check keeps a tap
     * on a page that outlived a removal/re-association from reaching the camera now at that
     * address, and from connecting one whose association cannot be confirmed.
     */
    private val associationState: () -> AssociationState = { AssociationState.Current },
) {
    private var retired = false

    /** True while this page is the owner of a request for [candidate]. */
    fun owns(candidate: String): Boolean = candidate.equals(address, ignoreCase = true)

    /** The page's Connect button was tapped for [candidate]. */
    fun connectRequested(candidate: String) {
        if (retired || !owns(candidate)) return
        when (associationState()) {
            // Another association under the same address, or none, is not this page's camera: no
            // bond read, no pairing request and no connect for it. The refreshed list/page takes
            // over from here.
            AssociationState.Changed -> return
            // Not confirmable right now: only the prompt path, never a connect.
            AssociationState.Blocked -> {
                requestPairing()
                return
            }
            AssociationState.Current -> Unit
        }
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
