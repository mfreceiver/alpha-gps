package com.saschl.cameragps.ui.pairing

import androidx.compose.runtime.saveable.Saver

/** Where a pairing request comes from; it decides what happens once the bond is confirmed. */
internal enum class PairingRequestSource {
    /** A camera the user just associated through the system picker. */
    NewAssociation,

    /** The Connect button of a saved camera's page, whose pairing was lost. */
    DeviceConnect,
}

/** How the part of the host that follows a confirmed bond ended. */
internal enum class PairingHandoffResult {
    /** Nothing is left for the user to do. */
    Completed,

    /** The camera is paired but did not start connecting on its own; Connect on its page still works. */
    ConnectManually,
}

/**
 * The association a pairing request is about, as it was when the request was made.
 *
 * [address] always names it; [associationId] is the companion association id where the platform
 * has one (API 33+) and -1 before that, where the address alone identifies a camera. On API 33+ a
 * camera that was removed and associated again under the same address gets another id, so the two
 * are different associations and nothing that was asked for on one is done for the other.
 */
internal data class PairingAssociation(val address: String, val associationId: Int)

/**
 * A pairing request the device screen is working on. It lives in saved state, so a route change or
 * a process recreation neither loses the camera being waited for nor starts a second pairing: a
 * restored request only re-reads the association and the bond.
 *
 * [association] is fixed when the request starts. Whatever is done in the request's name (saving
 * the camera, connecting it, observing it) is checked against the association the system has at
 * that moment, so a request is never carried over to one that only shares the address.
 */
internal data class PendingPairingRequest(
    val address: String,
    val source: PairingRequestSource,
    /** Tells this request apart from earlier ones for the same address. */
    val attempt: Int,
    /** The companion association the request was made for ([PairingAssociation]); fixed when it starts. */
    val associationId: Int,
    /** The bond was confirmed and taken by the host; a taken request is never handed over again. */
    val consumed: Boolean = false,
    /** How the host's part ended; null until it has ended. */
    val result: PairingHandoffResult? = null,
) {
    val owner: PairingOwner get() = PairingOwner(address, attempt)

    val association: PairingAssociation get() = PairingAssociation(address, associationId)
}

/**
 * [PendingPairingRequest] in saved state: the request as plain values, read back as it was saved.
 * Anything that is not such a list restores as no request.
 */
internal val PendingPairingRequestSaver: Saver<PendingPairingRequest?, Any> = Saver(
    save = { request ->
        if (request == null) {
            null
        } else {
            arrayListOf(
                request.address,
                request.source.name,
                request.attempt,
                request.associationId,
                request.consumed,
                request.result?.name,
            )
        }
    },
    restore = { saved -> pendingPairingRequestOf(saved) },
)

private fun pendingPairingRequestOf(saved: Any?): PendingPairingRequest? {
    val values = saved as? List<*> ?: return null
    if (values.size != 6) return null
    val address = values[0] as? String ?: return null
    val source = PairingRequestSource.entries.firstOrNull { it.name == values[1] } ?: return null
    val attempt = values[2] as? Int ?: return null
    val associationId = values[3] as? Int ?: return null
    val consumed = values[4] as? Boolean ?: return null
    // A result this version does not know was saved by another one: not this request.
    val resultName = values[5] as? String
    val result = when {
        resultName == null -> null
        else -> PairingHandoffResult.entries.firstOrNull { it.name == resultName } ?: return null
    }
    // A result without a taken bond is not a state the request can be in.
    if (!consumed && result != null) return null
    return PendingPairingRequest(
        address = address,
        source = source,
        attempt = attempt,
        associationId = associationId,
        consumed = consumed,
        result = result,
    )
}
