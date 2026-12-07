package com.saschl.cameragps.service.transport

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGatt

/**
 * The four cleanup entries of [AndroidBleTransport] at the real entry while the app has lost the
 * Bluetooth connect permission. Cleanup is started by a user who is leaving the camera, by a
 * camera that disappeared, or by the service going away, and none of them can ask for the
 * permission back: the handle has to be forgotten here whatever the stack says. An entry that
 * gave up instead would leave the app believing in a connection it no longer has — the service
 * would never stop, and a cancelled attempt would still be counted as a link.
 *
 * A revoked permission reaches the transport from two sides, and both are played here: it is
 * already gone when the entry is called, and it disappears between the entry and the call, so
 * that only the stack's refusal shows it. Robolectric never checks the permission itself; the
 * GATT shadow refuses `disconnect()` and `close()` on request.
 *
 * What is asserted is what the caller sees: the return value, the transport's own view of the
 * connection, how often the handle was offered for release, its link generation, and the events
 * that reach the transport's consumers.
 *
 * The two connection-priority requests are played the same way, with their own switch: the
 * stack's refusal of `requestConnectionPriority` in the connect callback and after the
 * handshake. On a phone the first runs on the app's main thread and the second ends the
 * handshake, so neither may throw; the link is left as it is either way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [RevokedPermissionShadowBluetoothGatt::class])
class AndroidBleTransportPermissionRevokedTest {

    private lateinit var context: Application
    private lateinit var adapter: BluetoothAdapter
    private lateinit var transport: AndroidBleTransport

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
        adapter = requireNotNull(bluetoothManager.adapter)
        shadowOf(adapter).setEnabled(true)
        RevokedPermissionShadowBluetoothGatt.refusing = false
        RevokedPermissionShadowBluetoothGatt.refusingPriority = false
        transport = AndroidBleTransport(context, bluetoothManager)
    }

    @After
    fun tearDown() {
        // The teardown releases what a test left behind; the stack answers it again.
        RevokedPermissionShadowBluetoothGatt.refusing = false
        RevokedPermissionShadowBluetoothGatt.refusingPriority = false
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        transport.disconnectAll()
    }

    @Test
    fun `a manual disconnect forgets the camera and is reported although the stack refuses it`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA.lowercase()))
        val gatt = gattsOf(camera).single()
        appLosesThePermission()

        assertTrue(transport.disconnectDevice(CAMERA.lowercase()))

        assertFalse(transport.hasConnection(CAMERA))
        assertEquals(0, transport.connectionCount())
        assertEquals(1, shadowOf(gatt).disconnectAttempts)
        assertEquals(1, shadowOf(gatt).closeAttempts)
        // The session hears that the link is gone, with the reason spelled out and no status
        // code (the stack never reported one).
        val disconnect = nextEvent() as BleTransportEvent.Disconnected
        assertEquals(CAMERA, disconnect.identifier)
        assertTrue(disconnect.isManual)
        assertNull(disconnect.statusCode)
        assertEquals("local GATT close", disconnect.statusUnavailableReason)
        assertNull(nextEvents(1))
    }

    @Test
    fun `a parked handle of a camera that left is retired and its disconnect reported although the stack refuses`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA.lowercase()))
        val gatt = gattsOf(camera).single()
        appLosesThePermission()

        assertTrue(transport.retireParkedHandle(CAMERA.lowercase()))

        assertFalse(transport.hasConnection(CAMERA))
        assertFalse(transport.isHandleParked(CAMERA))
        assertEquals(1, shadowOf(gatt).closeAttempts)
        val disconnect = nextEvent() as BleTransportEvent.Disconnected
        assertEquals(CAMERA, disconnect.identifier)
        assertFalse(disconnect.isManual)
        assertEquals("parked handle retired after camera disappeared", disconnect.statusUnavailableReason)
        // The retired link is a closed generation of its own: a late callback of the handle can
        // no longer pass for the camera's current link.
        assertEquals(1, transport.linkEpoch(CAMERA))
        // Nothing follows the retirement, and retiring again is a no-op.
        assertNull(nextEvents(1))
        assertFalse(transport.retireParkedHandle(CAMERA))
        assertEquals(1, shadowOf(gatt).closeAttempts)
    }

    @Test
    fun `a cancelled connection attempt is retired and its disconnect reported although the stack refuses`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA.lowercase()))
        val gatt = gattsOf(camera).single()
        appLosesThePermission()

        assertTrue(transport.retireConnectingHandle(CAMERA.lowercase()) { false })

        assertFalse(transport.hasConnection(CAMERA))
        assertEquals(0, transport.connectionCount())
        assertEquals(1, shadowOf(gatt).closeAttempts)
        val disconnect = nextEvent() as BleTransportEvent.Disconnected
        assertEquals(CAMERA, disconnect.identifier)
        assertEquals("connection attempt cancelled", disconnect.statusUnavailableReason)
        assertEquals(1, transport.linkEpoch(CAMERA))
        assertNull(nextEvents(1))
    }

    @Test
    fun `a handle that is already ready is not retired by a cancelled attempt, permission or not`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA.lowercase()))
        val gatt = gattsOf(camera).single()
        appLosesThePermission()

        assertFalse(transport.retireConnectingHandle(CAMERA.lowercase()) { true })

        // The revocation changes nothing about the decision: the ready handle is kept and never
        // offered for release.
        assertTrue(transport.hasConnection(CAMERA))
        assertEquals(1, transport.connectionCount())
        assertEquals(0, shadowOf(gatt).disconnectAttempts)
        assertEquals(0, shadowOf(gatt).closeAttempts)
        assertNull(nextEvents(1))
    }

    @Test
    fun `disconnecting everything still releases the remaining handles after the stack refused the first`() {
        val first = bondedCamera(CAMERA)
        val second = bondedCamera(OTHER_CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(OTHER_CAMERA))
        val firstGatt = gattsOf(first).single()
        val secondGatt = gattsOf(second).single()
        assertEquals(2, transport.connectionCount())
        appLosesThePermission()

        transport.disconnectAll()

        // Every handle is forgotten, and every one of them was offered for release.
        assertEquals(0, transport.connectionCount())
        assertEquals(1, shadowOf(firstGatt).closeAttempts)
        assertEquals(1, shadowOf(secondGatt).closeAttempts)
        assertNull(nextEvents(1))
    }

    @Test
    fun `a permission that disappears between the entry and the call still retires the handle`() {
        val manually = bondedCamera(CAMERA)
        val parked = bondedCamera(OTHER_CAMERA)
        val cancelled = bondedCamera(THIRD_CAMERA)
        listOf(CAMERA, OTHER_CAMERA, THIRD_CAMERA).forEach {
            assertEquals(ConnectStartResult.Started, transport.connectWithResult(it))
        }
        // The entry still sees the permission; only the stack has taken it back by the time the
        // handle is released.
        stackRefusesTheApp()

        assertTrue(transport.disconnectDevice(CAMERA))
        assertTrue(transport.retireParkedHandle(OTHER_CAMERA))
        assertTrue(transport.retireConnectingHandle(THIRD_CAMERA) { false })

        assertEquals(0, transport.connectionCount())
        listOf(manually, parked, cancelled).forEach { assertEquals(1, shadowOf(gattsOf(it).single()).closeAttempts) }
        val events = requireNotNull(nextEvents(3))
        assertEquals(listOf(CAMERA, OTHER_CAMERA, THIRD_CAMERA), events.map { it.identifier })
        assertEquals(
            listOf("local GATT close", "parked handle retired after camera disappeared", "connection attempt cancelled"),
            events.map { (it as BleTransportEvent.Disconnected).statusUnavailableReason },
        )
        assertEquals(1, transport.linkEpoch(OTHER_CAMERA))
        assertEquals(1, transport.linkEpoch(THIRD_CAMERA))
    }

    @Test
    fun `once the permission is back the camera connects again on a fresh handle`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val retired = gattsOf(camera).single()
        appLosesThePermission()
        assertTrue(transport.retireConnectingHandle(CAMERA) { false })
        nextEvents(1)

        stackAnswersTheAppAgain()
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))

        assertEquals(1, transport.connectionCount())
        val fresh = gattsOf(camera).last()
        assertFalse(retired === fresh)
        assertEquals(0, shadowOf(fresh).closeAttempts)
        assertNull(nextEvents(1))
    }

    @Test
    fun `a late callback on a handle whose release was refused cannot affect the fresh handle`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val retired = gattsOf(camera).single()
        val retiredCallback = callbackOf(retired)

        appLosesThePermission()
        assertTrue(transport.retireConnectingHandle(CAMERA) { false })
        nextEvents(1)
        assertEquals(1, shadowOf(retired).closeAttempts)

        stackAnswersTheAppAgain()
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val fresh = gattsOf(camera).last()
        assertFalse(retired === fresh)
        callbackOf(fresh).onConnectionStateChange(fresh, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        assertEquals(CAMERA, (nextEvent() as BleTransportEvent.Connected).identifier)
        val activeEpoch = transport.linkEpoch(CAMERA)

        // The retired handle was refused release by the stack and still delivers a late callback.
        retiredCallback.onConnectionStateChange(retired, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)

        assertTrue(transport.hasConnection(CAMERA))
        assertEquals(1, transport.connectedCount())
        assertEquals(1, transport.connectionCount())
        assertEquals(activeEpoch, transport.linkEpoch(CAMERA))
        assertEquals(0, shadowOf(fresh).closeAttempts)
        assertNull(nextEvents(1))
    }

    @Test
    fun `a connection the stack reports while refusing the priority request is a connection all the same`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val gatt = gattsOf(camera).single()
        stackRefusesThePriorityRequest()

        stackReports(callbackOf(gatt), gatt, BluetoothProfile.STATE_CONNECTED)

        // The handle was activated and announced; only the interval stays as the camera set it.
        assertEquals(CAMERA, (nextEvent() as BleTransportEvent.Connected).identifier)
        assertTrue(transport.isConnected(CAMERA))
        assertEquals(1, transport.connectedCount())
        assertEquals(1, shadowOf(gatt).priorityRequests)
        assertNull(nextEvents(1))

        // The camera leaves: the end of the link reaches the session as for any other camera,
        // and the handle parks for the camera's return like any other.
        callbackOf(gatt).onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        assertEquals(CAMERA, (nextEvent() as BleTransportEvent.Disconnected).identifier)
        assertFalse(transport.isConnected(CAMERA))
        assertEquals(0, transport.connectedCount())
        assertTrue(transport.isHandleParked(CAMERA))
        assertEquals(0, shadowOf(gatt).closeAttempts)

        // And it comes back by itself once the stack serves the app again: the parked handle
        // reports a new link, announced the same way, with the short interval it asks for.
        stackAnswersTheAppAgain()
        stackReports(callbackOf(gatt), gatt, BluetoothProfile.STATE_CONNECTED)
        assertEquals(CAMERA, (nextEvent() as BleTransportEvent.Connected).identifier)
        assertTrue(transport.isConnected(CAMERA))
        assertEquals(2, shadowOf(gatt).priorityRequests)
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_HIGH, shadowOf(gatt).connectionPriority)
        assertNull(nextEvents(1))
    }

    @Test
    fun `a priority request after the handshake that the stack refuses leaves the link as it is`() {
        val camera = bondedCamera(CAMERA)
        assertEquals(ConnectStartResult.Started, transport.connectWithResult(CAMERA))
        val gatt = gattsOf(camera).single()
        callbackOf(gatt).onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        assertEquals(CAMERA, (nextEvent() as BleTransportEvent.Connected).identifier)
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_HIGH, shadowOf(gatt).connectionPriority)
        stackRefusesThePriorityRequest()

        transport.relaxConnection(CAMERA.lowercase())

        // The request was made and refused: the interval is unchanged, and the link is neither
        // released nor reported gone.
        assertEquals(2, shadowOf(gatt).priorityRequests)
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_HIGH, shadowOf(gatt).connectionPriority)
        assertTrue(transport.isConnected(CAMERA))
        assertEquals(1, transport.connectedCount())
        assertEquals(0, shadowOf(gatt).disconnectAttempts)
        assertEquals(0, shadowOf(gatt).closeAttempts)
        assertNull(nextEvents(1))
    }

    /** The app lost the permission before the cleanup was asked for: no check can pass any more. */
    private fun appLosesThePermission() {
        shadowOf(context).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        stackRefusesTheApp()
    }

    /** The stack refuses the app's calls; the app's own view of its permissions still says yes. */
    private fun stackRefusesTheApp() {
        RevokedPermissionShadowBluetoothGatt.refusing = true
    }

    /** The stack lets the link through but refuses to change its interval for this app. */
    private fun stackRefusesThePriorityRequest() {
        RevokedPermissionShadowBluetoothGatt.refusingPriority = true
    }

    private fun stackAnswersTheAppAgain() {
        RevokedPermissionShadowBluetoothGatt.refusing = false
        RevokedPermissionShadowBluetoothGatt.refusingPriority = false
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
    }

    /** A bonded camera; the adapter hands this same instance to the transport. */
    private fun bondedCamera(address: String): BluetoothDevice =
        requireNotNull(adapter.getRemoteDevice(address)).also {
            shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
        }

    /** Every GATT handle the transport opened on [camera], oldest first. */
    private fun gattsOf(camera: BluetoothDevice): List<BluetoothGatt> =
        shadowOf(camera).getBluetoothGatts().toList()

    private fun callbackOf(gatt: BluetoothGatt): BluetoothGattCallback =
        requireNotNull(shadowOf(gatt).getGattCallback())

    /**
     * Hands the transport the stack's connection report for [gatt]. On a phone it arrives on
     * the app's main thread, where an escaping exception ends the process: the test fails when
     * the callback throws instead of returning.
     */
    private fun stackReports(callback: BluetoothGattCallback, gatt: BluetoothGatt, state: Int) {
        try {
            callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, state)
        } catch (e: RuntimeException) {
            throw AssertionError("The connection report threw for the app: $e", e)
        }
    }

    private fun shadowOf(gatt: BluetoothGatt): RevokedPermissionShadowBluetoothGatt =
        Shadow.extract(gatt)

    /** The next event of the transport; the test fails when none arrives in time. */
    private fun nextEvent(): BleTransportEvent = requireNotNull(nextEvents(1)).single()

    /**
     * The next [count] events of the transport, or null when fewer arrive in time. Cleanup
     * publishes synchronously, so the wait only exists to prove that nothing follows.
     */
    private fun nextEvents(count: Int): List<BleTransportEvent>? =
        runBlocking { withTimeoutOrNull(500) { transport.events.take(count).toList() } }

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:01"
        const val OTHER_CAMERA = "AA:BB:CC:DD:EE:02"
        const val THIRD_CAMERA = "AA:BB:CC:DD:EE:03"
    }
}

/**
 * Robolectric's GATT shadow, plus the stack's side of a revoked connect permission: while
 * [refusing] is set, `disconnect()` and `close()` throw the `SecurityException` the platform
 * throws for an app it no longer serves, and nothing is released. Every handle counts how often
 * it was offered for release, whether or not the stack accepted it. The same refusal for the
 * link's priority is switched separately ([refusingPriority]), so that the stack can still
 * release a handle while it refuses to change the interval, and the other way round.
 */
@Implements(BluetoothGatt::class)
class RevokedPermissionShadowBluetoothGatt : ShadowBluetoothGatt() {
    var disconnectAttempts = 0
        private set
    var closeAttempts = 0
        private set

    /** How often the app asked for a link interval, accepted or refused. */
    var priorityRequests = 0
        private set

    @Implementation
    override fun disconnect() {
        disconnectAttempts++
        if (refusing) throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to call disconnect")
        super.disconnect()
    }

    @Implementation
    override fun close() {
        closeAttempts++
        if (refusing) throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to call close")
        super.close()
    }

    @Implementation
    override fun requestConnectionPriority(priority: Int): Boolean {
        priorityRequests++
        if (refusingPriority) {
            throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to call requestConnectionPriority")
        }
        return super.requestConnectionPriority(priority)
    }

    companion object {
        /** Whether the stack currently refuses to release a handle for this app. */
        @JvmStatic
        var refusing = false

        /** Whether the stack currently refuses to change a link's interval for this app. */
        @JvmStatic
        var refusingPriority = false
    }
}
