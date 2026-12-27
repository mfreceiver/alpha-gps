package com.saschl.cameragps.service.transport

import com.saschl.cameragps.service.transport.GattConnectionRegistry.StartResult
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the GATT connection registry. They exist because the app unit-test
 * source set has no Robolectric: the registry is extracted from AndroidBleTransport so
 * the retire/replace vs callback race can be covered without a real BluetoothGatt.
 */
class GattConnectionRegistryTest {

    private class FakeGatt(val id: Int)

    @Test
    fun `physical disconnect with unanswered location keeps autoConnect handle parked`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        val token = BleOperationToken()
        val write = BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, byteArrayOf(1))
        assertTrue(registry.register("AA", gatt))
        assertTrue(registry.activate(gatt, "AA") {})
        assertTrue(registry.startOperation("AA", write, token, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        val retired = registry.disconnectLink(gatt, "AA") {}!!
        assertTrue(retired.replacementPending)
        assertNull(registry.update(gatt, "AA") { it })
        val replacement = FakeGatt(2)
        assertTrue(registry.finishReplacement("AA", retired, replacement))
        assertSame(replacement, registry.entry("AA")?.gatt)
        assertFalse(registry.isActive("AA"))
        assertTrue(registry.entry("AA")!!.disconnectedReported)
    }

    @Test
    fun `location timeout retires only unanswered originating handle and reports link loss`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val old = FakeGatt(1)
        val replacement = FakeGatt(2)
        val token = BleOperationToken()
        val uuid = SonyBluetoothConstants.CHARACTERISTIC_UUID
        val write = BleOperation.Write(uuid, byteArrayOf(1))
        var reports = 0
        assertTrue(registry.register("AA", old))
        assertTrue(registry.activate(old, "AA") {})
        assertFalse(registry.startOperation("AA", write, token, ::unexpectedBusyRetry) { _, _ -> StartResult.Rejected })
        assertNull(registry.retireOperation("AA", token) { reports++ })
        assertTrue(registry.startOperation("AA", write, token, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertSame(old, registry.retireOperation("AA", token) { reports++ }?.gatt)
        assertEquals(1, reports)
        assertEquals(1L, registry.linkEpoch("AA"))
        assertTrue(registry.finishReplacement("AA", registry.entry("AA")!!, replacement))
        assertTrue(registry.activate(replacement, "AA") {})
        assertNull(registry.retireOperation("AA", token) { reports++ })
        assertNull(registry.update(old, "AA") { it.operation?.complete(
            BleTransportEvent.CharacteristicWritten("AA", uuid, BleOperationStatus.Success)) })
        assertSame(replacement, registry.entry("AA")?.gatt)
        assertEquals(1, reports)
    }

    @Test
    fun `only matching successful location reply restores replacement budget`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val old = FakeGatt(1)
        val current = FakeGatt(2)
        val uuid = SonyBluetoothConstants.CHARACTERISTIC_UUID
        val write = BleOperation.Write(uuid, byteArrayOf(1))
        registry.register("AA", old)
        registry.activate(old, "AA") {}
        val first = BleOperationToken()
        registry.startOperation("AA", write, first, ::unexpectedBusyRetry) { _, _ -> StartResult.Started }
        val pending = registry.retireOperation("AA", first)!!
        assertTrue(registry.finishReplacement("AA", pending, current))
        registry.activate(current, "AA") {}
        val handshake = BleOperationToken(isRequiredHandshakeStep = true)
        registry.startOperation("AA", write, handshake, ::unexpectedBusyRetry) { _, _ -> StartResult.Started }
        val success = BleTransportEvent.CharacteristicWritten("AA", uuid, BleOperationStatus.Success)
        assertNotNull(registry.update(current, "AA") { it.complete(success) })
        assertTrue(registry.entry("AA")!!.locationReplacementUsed)
        val failed = BleOperationToken()
        registry.startOperation("AA", write, failed, ::unexpectedBusyRetry) { _, _ -> StartResult.Started }
        assertNull(registry.update(current, "AA") { it.complete(success.copy(characteristicUuid = "other")) })
        assertNull(registry.update(old, "AA") { it.complete(success) })
        assertNotNull(registry.update(current, "AA") { it.complete(success.copy(status = BleOperationStatus.Failure)) })
        assertTrue(registry.entry("AA")!!.locationReplacementUsed)
        val final = BleOperationToken()
        registry.startOperation("AA", write, final, ::unexpectedBusyRetry) { _, _ -> StartResult.Started }
        val retired = registry.retireOperation("AA", final)!!
        assertFalse(retired.replacementPending)
        assertFalse(registry.has("AA"))
    }

    @Test
    fun `replacement failure and retirement during creation release ownership`() = runBlocking {
        for (mode in 0..5) {
            val registry = GattConnectionRegistry<FakeGatt>()
            val old = FakeGatt(1)
            val token = BleOperationToken()
            registry.register("AA", old)
            registry.activate(old, "AA") {}
            registry.startOperation("AA", BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, byteArrayOf(1)), token, ::unexpectedBusyRetry) { _, _ -> StartResult.Started }
            val pending = registry.retireOperation("AA", token)!!
            when (mode) {
                0 -> assertFalse(registry.finishReplacement("AA", pending, null))
                1 -> { registry.retire("AA"); assertFalse(registry.finishReplacement("AA", pending, FakeGatt(2))) }
                2 -> { registry.retireAll(); assertFalse(registry.finishReplacement("AA", pending, FakeGatt(2))) }
                3 -> { registry.pauseForUser("AA"); assertFalse(registry.finishReplacement("AA", pending, FakeGatt(2))) }
                4 -> { registry.retireParkedHandle("AA", {}) { error("disconnect already reported") }; assertFalse(registry.finishReplacement("AA", pending, FakeGatt(2))) }
                else -> {
                    registry.retire("AA")
                    val newer = FakeGatt(3)
                    assertTrue(registry.register("AA", newer))
                    assertFalse(registry.finishReplacement("AA", pending, FakeGatt(2)))
                    assertSame(newer, registry.entry("AA")?.gatt)
                    registry.retire("AA")
                }
            }
            assertFalse(registry.has("AA"))
            assertTrue(registry.register("AA", FakeGatt(4)))
        }
    }

    @Test
    fun `pause removes tainted active handle and prevents timeout reconnection`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val old = FakeGatt(1)
        val token = BleOperationToken()
        registry.register("AA", old)
        registry.activate(old, "AA") {}
        registry.startOperation("AA", BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, byteArrayOf(1)), token, ::unexpectedBusyRetry) { _, _ -> StartResult.Started }
        val (removed, wasActive) = registry.pauseForUser("AA")
        assertSame(old, removed?.gatt)
        assertTrue(wasActive)
        assertNull(registry.retireOperation("AA", token))
        assertNull(registry.update(old, "AA") { it })
        assertFalse(registry.has("AA"))
    }

    @Test
    fun `consumed location response prevents timeout retirement`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        val token = BleOperationToken()
        val uuid = SonyBluetoothConstants.CHARACTERISTIC_UUID
        assertTrue(registry.register("AA", gatt))
        assertTrue(registry.activate(gatt, "AA") {})
        assertTrue(registry.startOperation("AA", BleOperation.Write(uuid, byteArrayOf(1)), token, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertSame(token, registry.update(gatt, "AA") { it.operation?.complete(
            BleTransportEvent.CharacteristicWritten("AA", uuid, BleOperationStatus.Success)) }?.token)
        assertNull(registry.retireOperation("AA", token) { error("answered write must not disconnect") })
        assertSame(gatt, registry.entry("AA")?.gatt)
    }

    @Test
    fun `unanswered ordinary write cannot be replaced by a new write on the same handle`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        val old = BleOperationToken()
        val fresh = BleOperationToken()
        val uuid = SonyBluetoothConstants.CHARACTERISTIC_UUID
        val write = BleOperation.Write(uuid, byteArrayOf(1))
        val answer = BleTransportEvent.CharacteristicWritten("AA", uuid.uppercase(), BleOperationStatus.Success)
        assertTrue(registry.register("AA", gatt))
        assertTrue(registry.activate(gatt, "AA") {})
        assertTrue(registry.startOperation("AA", write, old, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertFalse(registry.startOperation("AA", write, fresh, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertSame(old, registry.update(gatt, "AA") { it.operation?.complete(answer) }?.token)
        assertTrue(registry.startOperation("AA", write, fresh, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertSame(fresh, registry.update(gatt, "AA") { it.operation?.complete(answer) }?.token)
    }

    @Test
    fun `register refuses a duplicate address and reports it`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val first = FakeGatt(1)
        val second = FakeGatt(2)

        assertTrue(registry.register("AA", first))
        assertFalse(registry.register("AA", second))
        assertSame(first, registry.entry("AA")?.gatt)
        assertEquals(1, registry.size)
    }

    @Test
    fun `a late callback after a replacement cannot touch the new connection`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val old = FakeGatt(1)
        val new = FakeGatt(2)
        registry.register("AA", old)

        // Replace the entry (retire + register the same address).
        registry.retire("AA")
        registry.register("AA", new)
        registry.update(new, "AA") {
            it.isActive = true
            it.mtu = 123
        }

        val applied = AtomicBoolean(false)
        // Late callback from the old GATT: must be rejected and leave the new entry intact.
        val result = registry.update(old, "AA") {
            applied.set(true)
            it.isActive = false
            it.mtu = 23
        }

        assertNull(result)
        assertFalse(applied.get())
        val entry = registry.entry("AA")
        assertNotNull(entry)
        assertSame(new, entry?.gatt)
        assertTrue(entry?.isActive == true)
        assertEquals(23 + 100, entry?.mtu)
        assertEquals(1, registry.activeCount())
    }

    @Test
    fun `duplicate Connected is ignored while a parked handle can reconnect`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val first = FakeGatt(1)
        val second = FakeGatt(2)
        assertTrue(registry.register("AA", first))
        var reports = 0

        assertTrue(registry.activate(first, "AA") { reports++ })
        assertFalse(registry.activate(first, "AA") { reports++ })
        assertTrue(registry.pause("AA"))
        assertTrue(registry.activate(first, "AA") { reports++ })
        registry.retire("AA")
        assertTrue(registry.register("AA", second))
        assertFalse(registry.activate(first, "AA") { reports++ })
        assertTrue(registry.activate(second, "AA") { reports++ })
        assertEquals(3, reports)
    }

    @Test
    fun `unanswered setup retires only its originating handle and rejects its late results`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val first = FakeGatt(1)
        val second = FakeGatt(2)
        val other = FakeGatt(3)
        val old = BleOperationToken(isRequiredHandshakeStep = true)
        val current = BleOperationToken(isRequiredHandshakeStep = true)
        val otherToken = BleOperationToken()
        val write = BleOperation.Write("shared", byteArrayOf(1))

        fun activate(address: String, gatt: FakeGatt) {
            assertTrue(registry.register(address, gatt))
            registry.update(gatt, address) { it.isActive = true }
        }

        activate("AA", first)
        activate("BB", other)
        assertTrue(registry.startOperation("AA", write, old, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertTrue(registry.startOperation("BB", write, otherToken, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertFalse(registry.startOperation("AA", write, current, ::unexpectedBusyRetry) { _, _ -> error("must drain or retire first") })
        assertSame(first, registry.retireOperation("AA", old)?.gatt)
        activate("AA", second)
        assertTrue(registry.startOperation("AA", write, current, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })

        val answer = BleTransportEvent.CharacteristicWritten("AA", "shared", BleOperationStatus.Success)
        repeat(2) {
            assertNull(registry.update(first, "AA") { it.operation?.complete(answer) })
            assertNull(registry.update(second, "AA") { it.operation?.complete(answer.copy(characteristicUuid = "other")) })
        }
        assertNull(registry.retireOperation("AA", old))
        assertSame(second, registry.entry("AA")?.gatt)
        assertSame(current, registry.update(second, "AA") { it.operation?.complete(answer) }?.token)
        assertNull(registry.update(second, "AA") { it.operation?.complete(answer) })
        assertSame(otherToken, registry.update(other, "BB") { it.operation?.complete(answer.copy(identifier = "BB")) }?.token)
    }

    @Test
    fun `busy setup fails immediately and answered setup allows another operation`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        val refused = BleOperationToken(isRequiredHandshakeStep = true)
        val rejected = BleOperationToken(isRequiredHandshakeStep = true)
        val retry = BleOperationToken(isRequiredHandshakeStep = true)
        val write = BleOperation.Write("shared", byteArrayOf(1))
        assertTrue(registry.register("AA", gatt))
        registry.update(gatt, "AA") { it.isActive = true }

        for (refusal in listOf(StartResult.Rejected, StartResult.Busy)) {
            assertFalse(registry.startOperation("AA", write, refused, ::unexpectedBusyRetry) { _, isRetry ->
                assertFalse(isRetry)
                refusal
            })
            assertNull(registry.retireOperation("AA", refused))
        }
        assertTrue(registry.startOperation("AA", write, rejected, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        val refusal = BleTransportEvent.CharacteristicWritten("AA", "shared", BleOperationStatus.Failure)
        assertSame(rejected, registry.update(gatt, "AA") { it.operation?.complete(refusal) }?.token)
        assertTrue(registry.startOperation("AA", write, retry, ::unexpectedBusyRetry) { _, _ -> StartResult.Started })
        assertNull(registry.retireOperation("AA", rejected))
    }

    @Test
    fun `busy characteristic and DD01 subscription get one retry and at most one answer`() = runBlocking {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        val dd01 = SonyBluetoothConstants.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA
        val operations = listOf(
            BleOperation.Write("write", byteArrayOf(1)) to
                BleTransportEvent.CharacteristicWritten("AA", "write", BleOperationStatus.Success),
            BleOperation.Subscribe(dd01, true) to
                BleTransportEvent.SubscriptionChanged("AA", dd01, true, BleOperationStatus.Success),
        )
        assertTrue(registry.register("AA", gatt))
        assertTrue(registry.activate(gatt, "AA") {})

        for ((request, response) in operations) {
            for (retryResult in StartResult.entries) {
                val token = BleOperationToken()
                val attempts = mutableListOf<Boolean>()
                val started = registry.startOperation("AA", request, token, awaitBusyRetry = {
                    assertEquals(listOf(false), attempts)
                    assertNull(registry.update(gatt, "AA") { it.operation?.complete(response) })
                    true
                }) { actualGatt, isRetry ->
                    assertSame(gatt, actualGatt)
                    attempts += isRetry
                    if (isRetry) retryResult else StartResult.Busy
                }
                assertEquals(listOf(false, true), attempts)
                assertEquals(retryResult == StartResult.Started, started)
                val result = registry.update(gatt, "AA") { it.operation?.complete(response) }
                assertSame(token.takeIf { started }, result?.token)
                assertNull(registry.update(gatt, "AA") { it.operation?.complete(response) })
            }
        }
    }

    @Test
    fun `busy retry cannot cross an autoConnect reconnect or a handle replacement`() = runBlocking {
        val request = BleOperation.Write("write", byteArrayOf(1))
        for (replace in listOf(false, true)) {
            val registry = GattConnectionRegistry<FakeGatt>()
            val gatt = FakeGatt(1)
            assertTrue(registry.register("AA", gatt))
            assertTrue(registry.activate(gatt, "AA") {})
            val started = registry.startOperation("AA", request, BleOperationToken(), awaitBusyRetry = {
                val activeGatt = if (replace) {
                    assertSame(gatt, registry.retire("AA")?.gatt)
                    FakeGatt(2).also { assertTrue(registry.register("AA", it)) }
                } else {
                    assertTrue(registry.pause("AA"))
                    gatt
                }
                assertTrue(registry.activate(activeGatt, "AA") {})
                true
            }) { _, isRetry ->
                assertFalse(isRetry)
                StartResult.Busy
            }
            assertFalse(started)
            assertNull(registry.entry("AA")?.operation)
        }
    }

    private fun unexpectedBusyRetry(): Nothing = error("No retry expected")

    @Test
    fun `callback handling is serialized with retirement`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        registry.register("AA", gatt)

        val insideCallback = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val retireFinished = AtomicBoolean(false)

        val callbackThread = thread(isDaemon = true) {
            registry.update(gatt, "AA") {
                insideCallback.countDown()
                releaseCallback.await()
                it.isActive = true
            }
        }

        assertTrue(insideCallback.await(5, TimeUnit.SECONDS))

        val retireThread = thread(isDaemon = true) {
            registry.retire("AA")
            retireFinished.set(true)
        }

        try {
            // Wait until retirement actually contends for the monitor held by the callback.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (retireThread.state != Thread.State.BLOCKED &&
                !retireFinished.get() && System.nanoTime() < deadline
            ) {
                Thread.yield()
            }
            assertEquals(Thread.State.BLOCKED, retireThread.state)
            assertFalse(retireFinished.get())
        } finally {
            releaseCallback.countDown()
            callbackThread.join(5000)
            retireThread.join(5000)
        }
        assertTrue(retireFinished.get())
        assertNull(registry.entry("AA"))

        // After retirement the same callback target is rejected for good.
        assertNull(registry.update(gatt, "AA") { it.isActive = true })
    }

    @Test
    fun `size counts pending handles while activeCount does not`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        registry.register("AA", FakeGatt(1))
        registry.register("BB", FakeGatt(2))

        assertEquals(2, registry.size)
        assertEquals(0, registry.activeCount())

        registry.update(registry.entry("AA")!!.gatt, "AA") { it.isActive = true }
        assertEquals(1, registry.activeCount())
        assertEquals(2, registry.size)
    }

    @Test
    fun `retireIfParked removes only inactive handles and rejects their late callbacks`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val parked = FakeGatt(1)
        val live = FakeGatt(2)
        registry.register("AA", parked)
        registry.register("BB", live)
        registry.update(live, "BB") { it.isActive = true }

        // A live link is never retired by the parked-handle path.
        assertNull(registry.retireIfParked("BB"))
        assertSame(live, registry.entry("BB")?.gatt)

        val retired = registry.retireIfParked("AA")
        assertSame(parked, retired?.gatt)
        assertEquals(1, registry.size)
        assertNull(registry.entry("AA"))
        // Unknown address: nothing to retire.
        assertNull(registry.retireIfParked("CC"))
        // Late callback of the parked handle must not reach the event channel.
        assertNull(registry.update(parked, "AA") { it.isActive = true })
    }

    @Test
    fun `retireAll retires every handle so late callbacks are all rejected`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatts = listOf(FakeGatt(1), FakeGatt(2))
        gatts.forEachIndexed { index, gatt -> registry.register("A$index", gatt) }

        val retired = registry.retireAll()
        assertEquals(2, retired.size)
        assertEquals(0, registry.size)

        gatts.forEachIndexed { index, gatt ->
            assertNull(registry.update(gatt, "A$index") { it.isActive = true })
        }
    }

    @Test
    fun `a pending handle owes a disconnected report until a callback or pause delivers one`() {
        val registry = GattConnectionRegistry<FakeGatt>()

        // Fresh registration: connect still pending, nothing reported — a retire owes a
        // synthetic Disconnected or the session above stays Connecting forever.
        val pending = FakeGatt(1)
        registry.register("AA", pending)
        assertFalse(registry.entry("AA")!!.disconnectedReported)

        // The real GATT Disconnected callback marks the handle as reported.
        registry.update(pending, "AA") {
            it.isActive = false
            it.disconnectedReported = true
        }
        assertTrue(registry.entry("AA")!!.disconnectedReported)

        // pause() emits a synthetic Disconnected itself, so it counts as reported too.
        val active = FakeGatt(2)
        registry.register("BB", active)
        registry.update(active, "BB") { it.isActive = true }
        assertTrue(registry.pause("BB"))
        assertTrue(registry.entry("BB")!!.disconnectedReported)
    }

    @Test
    fun `a non-manual disconnect advances the epoch once before parked retirement`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        assertTrue(registry.register("AA", gatt))
        assertTrue(registry.activate(gatt, "AA") {})
        assertEquals(0L, registry.linkEpoch("AA"))

        val emittedEpochs = mutableListOf<Long>()
        registry.disconnectLink(gatt, "AA") {
            assertFalse(registry.isActive("AA"))
            emittedEpochs += registry.linkEpoch("AA")
        }
        assertTrue(registry.retireParkedHandle("AA", { assertSame(gatt, it) }) {
            emittedEpochs += registry.linkEpoch("AA")
        })
        registry.disconnectLink(gatt, "AA") { error("Retired callback emitted a disconnect") }

        assertEquals(listOf(1L), emittedEpochs)
        assertEquals(1L, registry.linkEpoch("AA"))
        assertEquals(0L, registry.linkEpoch("BB"))
    }

    @Test
    fun `manual disconnect and pause leave the epoch unchanged`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        assertTrue(registry.register("AA", gatt))
        assertTrue(registry.activate(gatt, "AA") {})
        assertSame(gatt, registry.retire("AA")?.gatt)
        registry.disconnectLink(gatt, "AA") { error("Manual close callback emitted a second disconnect") }
        assertEquals(0L, registry.linkEpoch("AA"))

        val paused = FakeGatt(2)
        assertTrue(registry.register("AA", paused))
        assertTrue(registry.activate(paused, "AA") {})
        assertTrue(registry.pause("AA"))
        assertTrue(registry.retireParkedHandle("AA", {}) { error("Pause already reported the disconnect") })
        assertEquals(0L, registry.linkEpoch("AA"))
    }

    @Test
    fun `retiring a pending handle advances the epoch when it reports its first disconnect`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        assertTrue(registry.register("AA", gatt))
        assertEquals(0L, registry.linkEpoch("AA"))

        val emittedEpochs = mutableListOf<Long>()
        assertTrue(registry.retireParkedHandle("AA", { assertSame(gatt, it) }) {
            emittedEpochs += registry.linkEpoch("AA")
        })
        assertFalse(registry.retireParkedHandle("AA", {}) { error("Handle is already gone") })
        assertEquals(listOf(1L), emittedEpochs)
    }

    @Test
    fun `retireConnecting removes a pending or handshaking handle and reports exactly one loss`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val pending = FakeGatt(1)
        assertTrue(registry.register("AA", pending))
        var closes = 0
        var reports = 0

        assertTrue(registry.retireConnecting("AA", { false }, { gatt ->
            assertEquals(pending, gatt)
            closes++
        }) { reports++ })
        assertNull(registry.entry("AA"))
        assertEquals(1, closes)
        assertEquals(1, reports)
        assertEquals(1L, registry.linkEpoch("AA"))

        val handshaking = FakeGatt(2)
        assertTrue(registry.register("AA", handshaking))
        registry.update(handshaking, "AA") { it.isActive = true }
        assertTrue(registry.retireConnecting("AA", { false }, { closes++ }) { reports++ })
        assertEquals(2, closes)
        assertEquals(2, reports)
        assertFalse(registry.isActive("AA"))
    }

    @Test
    fun `retireConnecting leaves a ready connection untouched`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val gatt = FakeGatt(1)
        assertTrue(registry.register("AA", gatt))
        assertTrue(registry.activate(gatt, "AA") {})

        assertFalse(registry.retireConnecting("AA", { true }, { error("Ready handle was closed") }) {
            error("Ready handle reported a disconnect")
        })
        assertSame(gatt, registry.entry("AA")?.gatt)
        assertTrue(registry.isActive("AA"))
    }

    @Test
    fun `the handle retired is the one removed under the lock, never its replacement`() {
        val registry = GattConnectionRegistry<FakeGatt>()
        val old = FakeGatt(1)
        val replacement = FakeGatt(2)
        assertTrue(registry.register("AA", old))

        assertTrue(registry.retireConnecting("AA", { false }, {
            assertSame(old, it)
            // Closing the old GATT may race the next visit registering a new handle.
            assertTrue(registry.register("AA", replacement))
        }) {})
        assertSame(replacement, registry.entry("AA")?.gatt)
        assertNull(registry.update(old, "AA") { it.mtu = 100 })
        assertEquals(23, registry.entry("AA")?.mtu)
    }
}
