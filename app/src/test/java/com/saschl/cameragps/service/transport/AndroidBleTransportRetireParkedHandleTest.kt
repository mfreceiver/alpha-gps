package com.saschl.cameragps.service.transport

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGatt.GATT_SUCCESS
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import androidx.test.core.app.ApplicationProvider
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBluetoothGatt

/**
 * Drives [AndroidBleTransport.retireParkedHandle] at the real entry: the production transport on
 * Robolectric's Bluetooth stack, GATT callbacks delivered by hand. Robolectric records every
 * `connectGatt` per device and keeps the callback the transport registered, so the stack's
 * connection-state callbacks can be replayed against the real handle.
 *
 * What is asserted is what the caller sees: the return value, the transport's own view of the
 * connection, how often the handle was released, and the events that reach its consumers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [CountingShadowBluetoothGatt::class])
class AndroidBleTransportRetireParkedHandleTest {

    private lateinit var adapter: android.bluetooth.BluetoothAdapter
    private lateinit var transport: AndroidBleTransport

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
        adapter = requireNotNull(bluetoothManager.adapter)
        shadowOf(adapter).setEnabled(true)
        transport = AndroidBleTransport(context, bluetoothManager)
    }

    @After
    fun tearDown() {
        transport.disconnectAll()
    }

    @Test
    fun `retiring a handle that never reported a disconnect closes it once and reports one disconnect`() {
        val camera = bondedCamera(CAMERA)
        // A pending handle: connectGatt returned, the stack has not said anything yet.
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA.lowercase()))
        val gatt = gattsOf(camera).single()
        assertTrue(transport.isHandleParked(CAMERA))

        assertTrue(transport.retireParkedHandle(CAMERA.lowercase()))

        // The handle is gone from the transport and was released exactly once.
        assertFalse(transport.hasConnection(CAMERA))
        assertFalse(transport.isHandleParked(CAMERA))
        assertEquals(1, closeCount(gatt))
        // The session hears one disconnect for the camera, with the reason spelled out and no
        // status code (the stack never reported one).
        val disconnect = nextEvent() as BleTransportEvent.Disconnected
        assertEquals(CAMERA, disconnect.identifier)
        assertNull(disconnect.statusCode)
        assertFalse(disconnect.isManual)
        assertEquals("parked handle retired after camera disappeared", disconnect.statusUnavailableReason)
        // Nothing follows the retirement, and retiring again is a no-op.
        assertNull(nextEvents(1))
        assertFalse(transport.retireParkedHandle(CAMERA))
        assertEquals(1, closeCount(gatt))
        assertNull(nextEvents(1))
    }

    @Test
    fun `retiring a parked handle that already reported its disconnect closes it without a second report`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val gatt = gattsOf(camera).single()
        val callback = callbackOf(gatt)

        // The stack brings the link up: the handle is live, and a live link is not retired.
        callback.onConnectionStateChange(gatt, GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        assertEquals(CAMERA, (nextEvent() as BleTransportEvent.Connected).identifier)
        assertFalse(transport.isHandleParked(CAMERA))
        assertFalse(transport.retireParkedHandle(CAMERA))
        assertTrue(transport.hasConnection(CAMERA))
        assertEquals(0, closeCount(gatt))
        assertNull(nextEvents(1))

        // The stack drops the link: that disconnect is reported, and the handle parks.
        callback.onConnectionStateChange(gatt, GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        val reported = nextEvent() as BleTransportEvent.Disconnected
        assertEquals(CAMERA, reported.identifier)
        assertEquals(0, reported.statusCode)
        assertTrue(transport.isHandleParked(CAMERA))
        assertTrue(transport.hasConnection(CAMERA))
        assertEquals(0, closeCount(gatt))

        assertTrue(transport.retireParkedHandle(CAMERA))

        // Released, once; and no synthetic disconnect on top of the one already reported.
        assertFalse(transport.hasConnection(CAMERA))
        assertEquals(1, closeCount(gatt))
        assertNull(nextEvents(1))
    }

    @Test
    fun `a late disconnect callback of a retired handle cannot end the connection that replaced it`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val oldGatt = gattsOf(camera).single()
        val callback = callbackOf(oldGatt)
        callback.onConnectionStateChange(oldGatt, GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        nextEvents(1)

        // The camera disappears: its parked handle is retired, and a later Connect opens a fresh
        // handle that the stack brings up.
        assertTrue(transport.retireParkedHandle(CAMERA))
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val newGatt = gattsOf(camera).last()
        assertFalse(oldGatt === newGatt)
        callback.onConnectionStateChange(newGatt, GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        assertEquals(CAMERA, (nextEvent() as BleTransportEvent.Connected).identifier)
        assertFalse(transport.isHandleParked(CAMERA))

        // The old handle's callback arrives late, after both its retirement and its replacement.
        callback.onConnectionStateChange(oldGatt, GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)

        // The new connection is untouched: still live, never released, no disconnect reported.
        assertFalse(transport.isHandleParked(CAMERA))
        assertTrue(transport.hasConnection(CAMERA))
        assertEquals(1, transport.connectedCount())
        assertEquals(1, transport.connectionCount())
        assertEquals(0, closeCount(newGatt))
        assertEquals(1, closeCount(oldGatt))
        assertNull(nextEvents(1))
    }

    /** A bonded camera; the adapter hands this same instance to the transport. */
    private fun bondedCamera(address: String): BluetoothDevice =
        requireNotNull(adapter.getRemoteDevice(address)).also {
            shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
        }

    /** Every GATT handle the transport opened on [camera], oldest first. */
    private fun gattsOf(camera: BluetoothDevice): List<BluetoothGatt> =
        shadowOf(camera).getBluetoothGatts().toList()

    /** The callback the transport registered with [gatt]. */
    private fun callbackOf(gatt: BluetoothGatt): android.bluetooth.BluetoothGattCallback =
        requireNotNull(shadowOf(gatt).getGattCallback())

    private fun closeCount(gatt: BluetoothGatt): Int =
        Shadow.extract<CountingShadowBluetoothGatt>(gatt).closeCount

    /** The next event of the transport; the test fails when none arrives in time. */
    private fun nextEvent(): BleTransportEvent = requireNotNull(nextEvents(1)).single()

    /**
     * The next [count] events of the transport, or null when fewer arrive in time. Retirement
     * publishes synchronously, so the wait only exists to prove that nothing follows.
     */
    private fun nextEvents(count: Int): List<BleTransportEvent>? =
        runBlocking { withTimeoutOrNull(500) { transport.events.take(count).toList() } }

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:01"
    }
}

/**
 * Robolectric's GATT shadow, plus a per-handle count of `close()` calls: the stock shadow only
 * remembers whether a handle was closed, not how often.
 */
@Implements(BluetoothGatt::class)
class CountingShadowBluetoothGatt : ShadowBluetoothGatt() {
    var closeCount = 0
        private set

    @Implementation
    override fun close() {
        closeCount++
        super.close()
    }
}
