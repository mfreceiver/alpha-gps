package com.sasch.cameragps.sharednew.remote.wifi

import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult
import com.sasch.cameragps.sharednew.bluetooth.transport.summaryLabel
import com.sasch.cameragps.sharednew.database.logging.AttemptSummary
import com.sasch.cameragps.sharednew.database.logging.attemptClockMs

/** The stage a camera Wi-Fi preparation was in when it ended; the MTU request precedes the bootstrap itself. */
internal enum class WifiPrepareStage { mtu, status, start, ssid, password, bssid }

/**
 * How a camera Wi-Fi preparation ended. The summary only describes the outcome; the return
 * value and the exception of the preparation are what they were before.
 */
internal enum class WifiPrepareEnd {
    ready,

    /** The camera was not ready for location transmission, so nothing was attempted. */
    bluetoothRequired,

    /**
     * The BLE link was gone before anything was attempted, or dropped while the SSID/password
     * polls waited for the camera. A drop in another stage ends differently: while the Wi-Fi
     * start write is outstanding it is [startFailed], and once the credentials are read and only
     * the optional BSSID read is outstanding the preparation still ends as [ready].
     */
    linkLost,

    /** The camera lacks a characteristic the preparation needs. */
    unavailable,

    /** The camera's Wi-Fi was stopping and never reached a state in which it may be started again. */
    stopWaitFailed,

    /**
     * The Wi-Fi start command could not be delivered, or its write was still outstanding when
     * the link dropped (the lane hands it back as cancelled). The start therefore never counted
     * as accepted; the later SSID/password polls report [linkLost] instead.
     */
    startFailed,

    /** The camera reported a Wi-Fi startup error. */
    cameraError,

    /** The start was accepted or Wi-Fi was already on, but no usable credentials were read. */
    credentialsUnavailable,

    /** The preparation's own time budget expired. */
    timeout,
    cancelled,

    /**
     * Cancelled because the user asked for it: the connection overlay's Cancel, which the
     * Wi-Fi controller records on the preparation before it cancels the attempt. Every other
     * cancellation — Back, the background policy, a lost link, a shutdown — stays [cancelled].
     */
    userCancelled,

    /** Any other failure. */
    failed,
}

/** A counter never reports more than this, however long the preparation polls. */
private const val COUNTER_LIMIT = 255

private fun Int.counted() = if (this < COUNTER_LIMIT) this + 1 else this

/**
 * The one summary line of a camera Wi-Fi preparation (see [AttemptSummary]): the last stage,
 * the result, how many CC06 and CC07 reads were refused and how many succeeded with an
 * unusable payload, and the link's cached MTU. The orchestrator starts it before its MTU
 * request, the bootstrap records its own stages and reads, and whichever of them ends the
 * preparation seals it.
 *
 * Counts and labels only: an SSID, password or BSSID never reaches this object, not even its
 * length — an unusable credential is just one more parse failure.
 */
internal class WifiPreparationSummary private constructor(private val attempt: AttemptSummary) {
    /** Cached link MTU, read at the moment the line is emitted; `null` prints as unknown. */
    var cachedMtu: () -> Int? = { null }

    private var stage = WifiPrepareStage.mtu
    private var requestedMtu: Int? = null
    private var mtuResult = "skipped"
    private var cc06ReadFailures = 0
    private var cc06ParseFailures = 0
    private var cc07ReadFailures = 0
    private var cc07ParseFailures = 0

    fun stage(stage: WifiPrepareStage) {
        this.stage = stage
    }

    /** An explicit MTU request was sent before the bootstrap; its answer follows in [mtuResult]. */
    fun mtuRequested(requested: Int) {
        requestedMtu = requested
        mtuResult = "pending"
    }

    fun mtuResult(result: BleOperationResult) {
        mtuResult = result.summaryLabel()
    }

    fun readFailed(isSsid: Boolean) {
        if (isSsid) cc06ReadFailures = cc06ReadFailures.counted() else cc07ReadFailures = cc07ReadFailures.counted()
    }

    fun parseFailed(isSsid: Boolean) {
        if (isSsid) cc06ParseFailures = cc06ParseFailures.counted() else cc07ParseFailures = cc07ParseFailures.counted()
    }

    /**
     * Emits the line. The bootstrap seals it at its exit and the orchestrator calls it again
     * from its own exit paths; only the first call emits, later ones change nothing.
     */
    fun finish(end: WifiPrepareEnd) {
        attempt.put("stage", stage.name)
        attempt.put("mtuRequest", requestedMtu?.toString() ?: "none")
        attempt.put("mtuResult", mtuResult)
        attempt.put("cc06ReadFailures", cc06ReadFailures.toString())
        attempt.put("cc06ParseFailures", cc06ParseFailures.toString())
        attempt.put("cc07ReadFailures", cc07ReadFailures.toString())
        attempt.put("cc07ParseFailures", cc07ParseFailures.toString())
        attempt.put("cachedMtu", cachedMtu()?.toString() ?: "unknown")
        attempt.put("total", "${attempt.elapsedMs()}ms")
        attempt.finish(end)
    }

    companion object {
        fun begin(nowMs: () -> Long = ::attemptClockMs, emit: (String) -> Unit): WifiPreparationSummary =
            WifiPreparationSummary(AttemptSummary.begin("Wi-Fi prepare", nowMs, emit))
    }
}
