package com.saschl.cameragps.service.transport

import com.sasch.cameragps.sharednew.bluetooth.transport.BleConnectionHandle
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.sasch.cameragps.sharednew.bluetooth.transport.answers
import com.sasch.cameragps.sharednew.bluetooth.transport.isLocationWrite
import java.util.Collections
import java.util.WeakHashMap

/**
 * Serialized registry of live GATT handles, keyed by uppercase device address.
 *
 * Every mutation — connect registration, retirement (manual disconnect, disconnect-all), pause,
 * and every GATT-callback state update — runs inside this registry's monitor, and each callback
 * update verifies, atomically and before touching any state, that its handle is neither retired
 * nor replaced by a newer handle owning the address. A late callback of an old handle therefore
 * returns null and can never corrupt the connection that owns the address now (no flipping the
 * new one inactive, no MTU reset to 23, no stale events attributed to it). Events emitted inside
 * an [update] block are atomic with that update; the synthetic events of
 * [AndroidBleTransport.disconnectDevice]/[AndroidBleTransport.pauseDevice]/
 * [AndroidBleTransport.retireParkedHandle] are sent only after the registry mutation returned
 * and the monitor was released, so their ordering relative to separate mutations and other
 * synthetic events is not guaranteed by this monitor alone: it relies on
 * [AndroidBleTransport] confining those emissions to the main thread.
 *
 * Pure JVM (no Android types) so the interleavings are unit-testable; [AndroidBleTransport]
 * instantiates it with [android.bluetooth.BluetoothGatt].
 */
internal class GattConnectionRegistry<G : Any> {

    enum class StartResult { Started, Busy, Rejected }

    class Operation(request: BleOperation, val token: BleOperationToken) {
        var request: BleOperation? = request
            private set
        var started = false
        val answered: Boolean get() = request == null

        fun complete(answer: BleTransportEvent.AttResponse): BleTransportEvent.OperationCompleted? {
            if (!started) return null
            val expected = request ?: return null
            if (!answer.answers(expected)) return null
            request = null
            return BleTransportEvent.OperationCompleted(answer, token)
        }
    }

    /** One address's current handle plus the mutable per-link state callbacks own. */
    class Entry<T : Any>(val gatt: T) {
        val handle = BleConnectionHandle()
        var operation: Operation? = null
        val hasUnansweredSetup: Boolean
            get() = operation?.let { it.started && !it.answered && it.token.isRequiredHandshakeStep } == true
        val hasUnansweredLocation: Boolean
            get() = operation?.let { it.started && it.request?.isLocationWrite() == true } == true

        // A replacement must receive its own successful location response before another replacement.
        var locationReplacementUsed = false
        fun complete(response: BleTransportEvent.AttResponse): BleTransportEvent.OperationCompleted? {
            val slot = operation ?: return null
            val restoresBudget = !slot.token.isRequiredHandshakeStep && slot.request?.isLocationWrite() == true &&
                response is BleTransportEvent.CharacteristicWritten && response.status == BleOperationStatus.Success
            val completed = slot.complete(response) ?: return null
            if (restoresBudget) locationReplacementUsed = false
            return completed
        }

        var replacementPending = false
        var isActive = false
        var mtu = 23

        /**
         * `true` once this handle already produced a Disconnected — the real GATT callback or
         * the synthetic event of a pause. A handle retired while this is still false (a connect
         * that never got a single connection-state callback) owes its owner a synthetic
         * Disconnected, so the session above does not stay `Connecting` forever.
         */
        var disconnectedReported = false
    }

    private val lock = Any()

    /** Uppercased MAC → connection. Entries survive disconnects (autoConnect). */
    private val connections = LinkedHashMap<String, Entry<G>>()

    // Keep the last epoch even after retiring the handle: a page delivery may still be queued.
    private val linkEpochs = mutableMapOf<String, Long>()

    fun linkEpoch(address: String): Long = synchronized(lock) { linkEpochs[address] ?: 0L }

    fun isActive(address: String): Boolean = synchronized(lock) { connections[address]?.isActive == true }

    /**
     * Handles this transport closed itself (weak: they are closed, only their identity matters).
     * A late callback of such a handle must not reach the event channel: it would be read as
     * news about whatever new connection now owns the address.
     */
    private val retiredGatts: MutableSet<G> =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<G, Boolean>()))

    /** Registers [gatt] for [address]; false (gatt untouched) when a handle already owns it. */
    fun register(address: String, gatt: G): Boolean = synchronized(lock) {
        if (connections.containsKey(address)) {
            false
        } else {
            connections[address] = Entry(gatt)
            true
        }
    }

    /** `true` if a handle exists for this device (connected or waiting for autoConnect). */
    fun has(address: String): Boolean = synchronized(lock) { connections.containsKey(address) }

    fun entry(address: String): Entry<G>? = synchronized(lock) { connections[address] }

    /** Number of handles: active links, pending connects and autoConnect-parked alike. */
    val size: Int
        get() = synchronized(lock) { connections.size }

    /** Number of devices with a live (resumed) connection. */
    fun activeCount(): Int = synchronized(lock) { connections.values.count { it.isActive } }

    /**
     * Atomically retires the handle of [address] (manual disconnect): removed from the registry
     * and marked retired, so its late callbacks are dropped. Null when no handle exists.
     */
    fun retire(address: String): Entry<G>? = synchronized(lock) {
        connections.remove(address)?.also { retiredGatts.add(it.gatt) }
    }

    /** Emit a new connection only when this handle actually transitions from inactive to active. */
    fun activate(gatt: G, address: String, onActive: (Entry<G>) -> Unit): Boolean =
        update(gatt, address) {
            if (it.isActive) return@update false
            // An autoConnect reconnect can reuse the GATT but cannot own a previous link's retry.
            if (it.operation?.started == false) it.operation = null
            it.isActive = true
            onActive(it)
            true
        } == true

    /** Applies a current GATT's disconnect callback and publishes the loss under the same lock. */
    fun disconnectLink(gatt: G, address: String, onDisconnected: () -> Unit): Entry<G>? =
        update(gatt, address) {
            val retired = if (it.hasUnansweredSetup) retire(address) else if (it.hasUnansweredLocation) retireLocation(address, it) else null
            it.isActive = false
            it.mtu = 23
            it.disconnectedReported = true
            reportLinkLoss(address, onDisconnected)
            retired
        }

    /** Setup keeps its existing deadline semantics; location retirement requires an unanswered slot. */
    fun retireOperation(address: String, token: BleOperationToken, onLocationDisconnected: () -> Unit = {}): Entry<G>? = synchronized(lock) {
        val operation = connections[address]?.operation ?: return null
        if (!operation.started || operation.token !== token) return null
        if (!token.isRequiredHandshakeStep && operation.request?.isLocationWrite() != true) return null
        val entry = connections[address] ?: return null
        if (token.isRequiredHandshakeStep) return retire(address)
        if (!entry.isActive) return null
        retireLocation(address, entry)
        entry.isActive = false
        entry.disconnectedReported = true
        reportLinkLoss(address, onLocationDisconnected)
        entry
    }

    private fun retireLocation(address: String, entry: Entry<G>): Entry<G> {
        if (entry.locationReplacementUsed) return checkNotNull(retire(address))
        return markForReplacement(entry)
    }

    private fun markForReplacement(entry: Entry<G>): Entry<G> {
        entry.replacementPending = true
        retiredGatts.add(entry.gatt)
        return entry
    }

    /** Complete the replacement only while the original request still owns the address. */
    fun finishReplacement(address: String, expected: Entry<G>, replacement: G?): Boolean = synchronized(lock) {
        if (connections[address] !== expected || !expected.replacementPending) return false
        if (replacement == null) {
            connections.remove(address)
        } else {
            connections[address] = Entry(replacement).also { it.disconnectedReported = true; it.locationReplacementUsed = true }
        }
        replacement != null
    }

    /** Explicit pause cancels any pending replacement or tainted active handle. */
    fun pauseTainted(address: String): Pair<Entry<G>, Boolean>? = synchronized(lock) {
        val entry = connections[address] ?: return null
        if (!entry.replacementPending && !entry.hasUnansweredLocation) return null
        val wasActive = entry.isActive
        connections.remove(address)
        retiredGatts.add(entry.gatt)
        entry to wasActive
    }

    /** Atomically pause an ordinary handle or remove a tainted one. */
    fun pauseForUser(address: String): Pair<Entry<G>?, Boolean> = synchronized(lock) {
        val tainted = pauseTainted(address)
        if (tainted != null) tainted.first to tainted.second else null to pause(address)
    }

    /**
     * Reserve one slot for both attempts. It accepts a callback only after Android accepts the
     * operation. Wait for a busy retry outside the monitor, then verify the slot still belongs
     * to the same active link before touching Android again.
     */
    suspend fun startOperation(
        address: String,
        operation: BleOperation,
        token: BleOperationToken,
        awaitBusyRetry: suspend () -> Boolean,
        start: (gatt: G, retry: Boolean) -> StartResult,
    ): Boolean {
        val responseSlot = Operation(operation, token)
        try {
            val entry = synchronized(lock) {
                val entry = connections[address] ?: return false
                if (!entry.isActive || entry.hasUnansweredSetup || entry.hasUnansweredLocation) return false
                entry.operation = responseSlot
                val result = start(entry.gatt, false)
                responseSlot.started = result == StartResult.Started
                if (result != StartResult.Busy || token.isRequiredHandshakeStep) return responseSlot.started
                entry
            }
            if (!awaitBusyRetry()) return false
            return synchronized(lock) {
                if (!entry.isActive || connections[address] !== entry || entry.operation !== responseSlot) return false
                responseSlot.started = start(entry.gatt, true) == StartResult.Started
                responseSlot.started
            }
        } finally {
            if (!responseSlot.started) synchronized(lock) {
                val entry = connections[address]
                if (entry?.operation === responseSlot) entry.operation = null
            }
        }
    }

    /** Retires every handle (service teardown); the caller closes the returned GATTs. */
    fun retireAll(): List<Entry<G>> = synchronized(lock) {
        val all = connections.values.toList()
        connections.clear()
        all.forEach { retiredGatts.add(it.gatt) }
        all
    }

    /**
     * Marks the address's handle inactive (keep the GATT for autoConnect). True when it was
     * active, i.e. the caller owes a synthetic Disconnected event; that synthetic event also
     * counts as the handle's reported disconnect ([Entry.disconnectedReported]).
     */
    fun pause(address: String): Boolean = synchronized(lock) {
        val entry = connections[address] ?: return false
        if (!entry.isActive) return false
        entry.isActive = false
        entry.disconnectedReported = true
        true
    }

    /**
     * Atomically retires the address's handle, but only while it is parked (link inactive):
     * removed from the registry and marked retired. Null when no handle exists or the link is
     * still active — a handle that reconnected between the caller's check and this call keeps
     * its place.
     */
    fun retireIfParked(address: String): Entry<G>? = synchronized(lock) {
        val entry = connections[address] ?: return null
        if (entry.isActive) return null
        connections.remove(address)
        retiredGatts.add(entry.gatt)
        entry
    }

    /** A parked handle that never reported a disconnect owes one before the session can end. */
    fun retireParkedHandle(address: String, close: (G) -> Unit, onDisconnected: () -> Unit): Boolean {
        val entry = retireIfParked(address) ?: return false
        close(entry.gatt)
        if (!entry.disconnectedReported) reportLinkLoss(address, onDisconnected)
        return true
    }

    /**
     * Retires this address's handle only while it has not reached readiness (pending connect,
     * handshake in flight, or a parked autoConnect). The readiness check runs under the same lock
     * as the removal, so a link that became ready first keeps its handle. Identity is the address's
     * current entry, never a blind match by address in the caller.
     */
    fun retireConnecting(
        address: String,
        isReady: () -> Boolean,
        close: (G) -> Unit,
        onDisconnected: () -> Unit,
    ): Boolean {
        val entry = synchronized(lock) {
            val entry = connections[address] ?: return false
            if (isReady()) return false
            connections.remove(address)
            retiredGatts.add(entry.gatt)
            entry
        }
        close(entry.gatt)
        if (!entry.disconnectedReported) reportLinkLoss(address, onDisconnected)
        return true
    }

    private fun reportLinkLoss(address: String, onDisconnected: () -> Unit) = synchronized(lock) {
        linkEpochs[address] = (linkEpochs[address] ?: 0L) + 1
        onDisconnected()
    }

    /**
     * Identity-verified, serialized state update for a GATT callback: [block] runs only when
     * [gatt] is neither retired nor superseded by a newer handle for [address], and its whole
     * run is atomic w.r.t. retirement and replacement. Null = stale callback, drop it (and any
     * event it would have emitted).
     */
    fun <R> update(gatt: G, address: String, block: (Entry<G>) -> R): R? = synchronized(lock) {
        if (gatt in retiredGatts) return null
        val entry = connections[address] ?: return null
        if (entry.gatt !== gatt) return null
        block(entry)
    }
}
