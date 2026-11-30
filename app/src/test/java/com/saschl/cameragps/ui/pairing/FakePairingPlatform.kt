package com.saschl.cameragps.ui.pairing

/** Obviously fake Bluetooth addresses of the cameras the pairing tests use. */
internal const val CAMERA = "AA:BB:CC:DD:EE:01"
internal const val OTHER_CAMERA = "AA:BB:CC:DD:EE:02"

/**
 * A bond store the test flips by hand. Every call is recorded in order, so a test can tell what
 * was read when, and whether the listener came before the first read or the pairing call.
 */
internal class FakePairingPlatform(var bond: PairingBondState) : PairingPlatform {
    val events = mutableListOf<String>()
    var createBondCalls = 0

    /** Runs inside createBond(), before it returns: what the stack may do synchronously. */
    var onCreateBond: () -> Boolean = { true }

    /** When set, the platform cannot listen, as when a receiver registration fails. */
    var listenFails = false

    private val listeners = mutableListOf<(PairingBondSignal) -> Unit>()

    val listenerCount: Int get() = listeners.size

    override fun readBondState(): PairingBondState {
        events += "read:$bond"
        return bond
    }

    override fun createBond(): Boolean {
        createBondCalls += 1
        events += "createBond"
        return onCreateBond()
    }

    override fun registerSignalListener(onSignal: (PairingBondSignal) -> Unit): (() -> Unit)? {
        if (listenFails) {
            events += "listen-refused"
            return null
        }
        listeners += onSignal
        events += "listen"
        return {
            listeners -= onSignal
            events += "unlisten"
        }
    }

    /** A broadcast as the system delivers it: to every listener registered at this moment. */
    fun broadcast(
        state: PairingBondBroadcast,
        previous: PairingBondBroadcast,
        address: String = CAMERA,
    ) {
        events += "broadcast:$state"
        listeners.toList().forEach { it(PairingBondSignal(address, state, previous)) }
    }

    /** The store changes and the system announces it, as a finished or dropped pairing would. */
    fun becomes(bond: PairingBondState) {
        this.bond = bond
        broadcast(
            if (bond == PairingBondState.Bonded) PairingBondBroadcast.Bonded else PairingBondBroadcast.None,
            PairingBondBroadcast.Bonding,
        )
    }
}

/** Virtual time for deadlines: one only fires when the test moves time past it. */
internal class FakePairingScheduler : PairingScheduler {
    class Task(val at: Long, val block: () -> Unit) {
        var cancelled = false
    }

    private var now = 0L
    val tasks = mutableListOf<Task>()

    /** The deadlines that have not been cancelled. */
    val live: List<Task> get() = tasks.filter { !it.cancelled }

    override fun schedule(delayMillis: Long, block: () -> Unit): () -> Unit {
        val task = Task(now + delayMillis, block)
        tasks += task
        return { task.cancelled = true }
    }

    /** Moves time forward, running the deadlines that pass. */
    fun advanceBy(millis: Long) {
        val until = now + millis
        while (true) {
            val next = live.filter { it.at <= until }.minByOrNull { it.at } ?: break
            now = next.at
            next.cancelled = true
            next.block()
        }
        now = until
    }

    /** Runs a cancelled deadline anyway: its callback was already queued when it was cancelled. */
    fun fireLate(index: Int) {
        tasks[index].block()
    }
}
