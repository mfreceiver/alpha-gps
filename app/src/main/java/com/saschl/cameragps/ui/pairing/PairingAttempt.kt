package com.saschl.cameragps.ui.pairing

/** How long the app waits for the system pairing of one camera before it asks the user again. */
internal const val PAIRING_WAIT_TIMEOUT_MILLIS: Long = 60_000L

/** What the system reports for one address right now. */
internal enum class PairingBondState {
    /** The camera is paired with this phone. */
    Bonded,

    /** A system pairing is running. */
    Bonding,

    /** The camera is not paired. */
    Unbonded,

    BluetoothOff,
    PermissionMissing,

    /** Not a usable address, or the phone has no Bluetooth adapter. */
    Unavailable,
}

/** Bond states as a broadcast names them. */
internal enum class PairingBondBroadcast { None, Bonding, Bonded, Other }

/**
 * One bond broadcast. It only says "look again": the bond store decides, and a broadcast never
 * completes a request on its own.
 */
internal data class PairingBondSignal(
    val address: String,
    val state: PairingBondBroadcast,
    val previous: PairingBondBroadcast,
)

/** How a request ended. One is delivered per request, or none when its owner was retired. */
internal enum class PairingOutcome { Bonded, Cancelled }

/** The steps of one request as the dialog shows them. */
internal sealed interface PairingStage {
    /** The bond is read for the first time; nothing is shown yet. */
    data object Reading : PairingStage

    /** The camera is not paired: the user puts it in pairing mode and confirms. */
    data object Confirm : PairingStage

    /** A system pairing is running, started here or found in flight. */
    data object Waiting : PairingStage

    /** The system ended the pairing without a bond. */
    data object Failed : PairingStage

    /** The local wait ended before the system did. */
    data object Incomplete : PairingStage

    /** Nothing can be paired until the user changes something outside this request. */
    data object BluetoothOff : PairingStage
    data object PermissionMissing : PairingStage
    data object Unavailable : PairingStage

    /** The camera is bonded; the host was told. */
    data object Bonded : PairingStage

    /** The request was left; the host was told, unless its owner was retired. */
    data object Cancelled : PairingStage
}

/** The steps the dialog is made of. */
internal val PairingStage.isDialogStage: Boolean
    get() = when (this) {
        PairingStage.Reading, PairingStage.Bonded, PairingStage.Cancelled -> false
        else -> true
    }

/** What one request needs from the platform; the Compose layer supplies Android for it. */
internal interface PairingPlatform {
    /** Reads the target's bond state as it is right now. */
    fun readBondState(): PairingBondState

    /** Asks the system to pair the target; false when it did not start. */
    fun createBond(): Boolean

    /**
     * Delivers the target's bond broadcasts to [onSignal] until the returned handle is called.
     * Null when the platform could not listen: nothing is then read, started or waited for, and
     * the request fails in a way the user can retry.
     */
    fun registerSignalListener(onSignal: (PairingBondSignal) -> Unit): (() -> Unit)?
}

internal fun interface PairingScheduler {
    /** Runs [block] once after [delayMillis] unless the returned handle is called first. */
    fun schedule(delayMillis: Long, block: () -> Unit): () -> Unit
}

/** Identifies the UI owner of a request: the same address can be requested more than once. */
internal data class PairingOwner(val address: String, val attempt: Int)

/**
 * One pairing request for one address, owned by the screen that shows it.
 *
 * The bond store is the only source of truth. Every decision re-reads it: when the request starts,
 * when the user confirms or retries, when a broadcast arrives, when the system refuses to start the
 * pairing and when the wait runs out. A broadcast only prompts that read.
 *
 * - The listener is registered before the first read, so nothing that the first read or
 *   `createBond()` races is missed. A platform that cannot listen fails the request in a way the
 *   user can retry; without the listener nothing is read, started or waited for.
 * - An unbonded camera only shows the confirmation. `createBond()` runs after the user asked for
 *   it and the bond was read again: bonded completes at once, bonding is observed, unbonded starts
 *   the pairing. A pairing found in flight is never started a second time.
 * - While waiting, the request fails only when the camera was seen bonding and is unbonded again,
 *   or when the system announced the end of a bonding and the store still says unbonded. A store
 *   that cannot be read any more (the permission went away, Bluetooth was switched off) ends the
 *   wait with that reason, not as a timeout: the user is sent to where it can be fixed.
 * - The wait is bounded. At the deadline the bond is read once more; bonded completes it, a state
 *   that cannot be read keeps its reason, and anything else ends in [PairingStage.Incomplete], and
 *   only the user's retry reads again.
 * - A terminal outcome is consumed before it is reported, so a late deadline, a repeated
 *   broadcast, a second tap or a recomposition can neither start a second pairing nor report twice.
 *
 * The class is single-threaded by contract (the main thread); the synchronization only keeps a
 * broadcast delivered on another thread from interleaving.
 */
internal class PairingAttempt(
    val owner: PairingOwner,
    private val platform: PairingPlatform,
    private val scheduler: PairingScheduler,
    private val waitTimeoutMillis: Long = PAIRING_WAIT_TIMEOUT_MILLIS,
    private val onStageChanged: (PairingStage) -> Unit = {},
    private val onFinished: (PairingOutcome) -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    var stage: PairingStage = PairingStage.Reading
        private set

    private var started = false
    private var done = false
    private var unregister: (() -> Unit)? = null
    private var cancelDeadline: (() -> Unit)? = null

    /** Number of the wait that is running; a deadline of an earlier wait is a late one. */
    private var wait = 0

    /** This wait has seen the camera in bonding, so a later unbonded is its end. */
    private var seenBonding = false

    /** True from [start] until the request ended. */
    val isActive: Boolean get() = started && !done

    /** Registers the listener, reads the bond once and opens the first step. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        // Nothing is read, started or waited for without the listener.
        if (!listen()) return
        read(initial = true)
    }

    /**
     * The user confirmed the pairing or asked to try again. Only the steps that wait for the user
     * re-read the bond, right here; a running wait or a terminal state is left alone.
     */
    @Synchronized
    fun confirm() {
        if (!isActive) return
        when (stage) {
            PairingStage.Confirm, PairingStage.Failed, PairingStage.Incomplete -> {
                stopDeadline()
                seenBonding = false
                // A request that failed because it could not listen tries the listener again first.
                if (!listen()) return
                read(initial = false)
            }
            else -> Unit
        }
    }

    /**
     * The user came back to the app, e.g. from the system Bluetooth or permission settings. A
     * request that could do nothing reads the bond again; like the first read, it only asks for a
     * confirmation and never starts a pairing by itself. A wait that ran out still needs the retry.
     *
     * A running wait reads again too, but only to notice a state that blocks it (Bluetooth off, the
     * permission, an unusable target): the host calls this when it sees that the association list
     * can no longer be read, and the user must get that reason instead of a timeout. A store that
     * is still bonding, bonded or unbonded is left to its broadcast and to the deadline.
     */
    @Synchronized
    fun resume() {
        if (!isActive) return
        when (stage) {
            PairingStage.BluetoothOff, PairingStage.PermissionMissing, PairingStage.Unavailable ->
                read(initial = true)
            PairingStage.Waiting -> recheckWait()
            else -> Unit
        }
    }

    /**
     * The user leaves the request. Only the local wait ends; the system's own pairing is not
     * cancelled, so the camera may still complete it in the background.
     */
    @Synchronized
    fun cancel() {
        if (!isActive) return
        end(PairingOutcome.Cancelled, "cancelled", "user", report = true)
    }

    /** The owner is gone (camera switched, screen destroyed): nothing more is reported. */
    @Synchronized
    fun retire() {
        if (!started || done) return
        end(PairingOutcome.Cancelled, "retired", "owner-retired", report = false)
    }

    /** A bond broadcast arrived; only a running wait listens, and only for its own camera. */
    @Synchronized
    internal fun onSignal(signal: PairingBondSignal) {
        if (!isActive || stage != PairingStage.Waiting) return
        if (!signal.address.equals(owner.address, ignoreCase = true)) return
        val state = platform.readBondState()
        when (state) {
            PairingBondState.Bonded -> end(PairingOutcome.Bonded, "bonded", "broadcast", report = true)
            PairingBondState.Bonding -> seenBonding = true
            PairingBondState.Unbonded -> {
                val systemEndedIt = signal.state == PairingBondBroadcast.None &&
                    signal.previous == PairingBondBroadcast.Bonding
                // Bonding that returned to unbonded, or an announced end that the store confirms:
                // that is a failed pairing. Anything else keeps waiting for the system.
                if (seenBonding || systemEndedIt) fail("bond-none")
            }
            else -> block(state)
        }
    }

    /**
     * Makes sure the bond broadcasts reach this request. False, and the request is a failure the
     * user can retry, when the platform cannot listen: a pairing is never started and never
     * waited for without the listener.
     */
    private fun listen(): Boolean {
        if (unregister != null) return true
        unregister = platform.registerSignalListener(::onSignal)
        if (unregister != null) return true
        logWaitEnded("failed", "no-listener")
        setStage(PairingStage.Failed)
        return false
    }

    private fun read(initial: Boolean) {
        val state = platform.readBondState()
        when (state) {
            PairingBondState.Bonded -> end(
                PairingOutcome.Bonded,
                "bonded",
                if (initial) "first-read" else "confirm-read",
                report = true,
            )
            PairingBondState.Bonding -> {
                seenBonding = true
                waitForBond()
            }
            // An unbonded camera only asks for confirmation first; once the user asked, it pairs.
            PairingBondState.Unbonded -> if (initial) setStage(PairingStage.Confirm) else startBond()
            else -> block(state)
        }
    }

    private fun startBond() {
        seenBonding = false
        // The wait (and its deadline) opens before the call: a pairing the system reports while the
        // call runs must find a request that listens and is bounded.
        waitForBond()
        if (!platform.createBond()) {
            // The system would not start it, or the permission went away under the call. One more
            // read tells whether a pairing runs anyway; it is taken over rather than started again.
            if (!isActive || stage != PairingStage.Waiting) return
            when (val state = platform.readBondState()) {
                PairingBondState.Bonded -> end(PairingOutcome.Bonded, "bonded", "refused-start-read", report = true)
                PairingBondState.Bonding -> seenBonding = true
                PairingBondState.Unbonded -> fail("start-refused")
                else -> block(state)
            }
        }
    }

    private fun waitForBond() {
        val thisWait = ++wait
        setStage(PairingStage.Waiting)
        cancelDeadline?.invoke()
        cancelDeadline = scheduler.schedule(waitTimeoutMillis) { onDeadline(thisWait) }
    }

    /** Reads the bond of a running wait again, only to notice that something blocks it. */
    private fun recheckWait() {
        when (val state = platform.readBondState()) {
            PairingBondState.BluetoothOff,
            PairingBondState.PermissionMissing,
            PairingBondState.Unavailable,
            -> block(state)
            else -> Unit
        }
    }

    @Synchronized
    private fun onDeadline(thisWait: Int) {
        // A deadline of an earlier wait, or one that fired after the wait ended, is late.
        if (!isActive || stage != PairingStage.Waiting || thisWait != wait) return
        cancelDeadline = null
        when (val state = platform.readBondState()) {
            PairingBondState.Bonded -> end(PairingOutcome.Bonded, "bonded", "deadline-read", report = true)
            // A wait that ended because the bond cannot be read (the permission went away,
            // Bluetooth was switched off) is not a timeout: the dialog keeps that reason and offers
            // the way to fix it instead of asking the user to retry a pairing that cannot run.
            PairingBondState.BluetoothOff,
            PairingBondState.PermissionMissing,
            PairingBondState.Unavailable,
            -> block(state)
            else -> {
                logWaitEnded("incomplete", "deadline")
                setStage(PairingStage.Incomplete)
            }
        }
    }

    /** The system reported no bond; the request stays open for the user's retry. */
    private fun fail(reason: String) {
        stopDeadline()
        logWaitEnded("failed", reason)
        setStage(PairingStage.Failed)
    }

    /** Nothing can be paired in this state; the user has to change something and come back. */
    private fun block(state: PairingBondState) {
        val stage = when (state) {
            PairingBondState.BluetoothOff -> PairingStage.BluetoothOff
            PairingBondState.PermissionMissing -> PairingStage.PermissionMissing
            else -> PairingStage.Unavailable
        }
        stopDeadline()
        // Coming back without having changed anything is not another ending of a wait.
        if (this.stage == stage) return
        logWaitEnded("blocked", state.name)
        setStage(stage)
    }

    private fun end(outcome: PairingOutcome, name: String, trigger: String, report: Boolean) {
        if (done) return
        // Consumed first: whatever arrives late finds a closed request.
        done = true
        release()
        stage = if (outcome == PairingOutcome.Bonded) PairingStage.Bonded else PairingStage.Cancelled
        log("Pairing attempt #${owner.attempt} ended: $name ($trigger)")
        if (report) onFinished(outcome)
    }

    private fun setStage(stage: PairingStage) {
        this.stage = stage
        onStageChanged(stage)
    }

    private fun stopDeadline() {
        cancelDeadline?.invoke()
        cancelDeadline = null
    }

    private fun release() {
        stopDeadline()
        unregister?.invoke()
        unregister = null
    }

    private fun logWaitEnded(outcome: String, reason: String) {
        log("Pairing attempt #${owner.attempt} wait ended: $outcome ($reason)")
    }
}
