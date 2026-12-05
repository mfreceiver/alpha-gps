package com.saschl.cameragps.service

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.content.ComponentName
import android.content.Intent
import android.net.MacAddress
import androidx.core.content.getSystemService
import com.saschl.cameragps.CameraGpsApplication
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val STARTED_LOG = "Starting LocationSenderService for presence of "

/**
 * Drives [CameraDeviceCompanionService] at its real entry on Robolectric, with the real app behind
 * it: the association callbacks the system delivers on API 33–35, `onDeviceAppeared(AssociationInfo)`
 * and `onDeviceDisappeared(AssociationInfo)`.
 *
 * What the service does is ask the system to start [LocationSenderService]; what is asserted is
 * exactly that: whether a start request went out, which component, which camera, on whose behalf
 * (`connectionSource`, `connectionAssociationId`), and what the service writes into the run log.
 *
 * The service waits for the app's preferences to load before it dispatches anything. The real load
 * has finished by the time a test body runs, so each test holds it open with a job it completes
 * itself.
 *
 * The API 36 entry (`onDevicePresenceEvent`) is not reached by this runner; it needs a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CameraGpsApplication::class)
class CameraDeviceCompanionServiceTest {
    private lateinit var rig: HostAppRig
    private lateinit var service: CameraDeviceCompanionService
    private lateinit var gate: CompletableJob
    private val cameraA = "aa:bb:cc:dd:ee:01"
    private val cameraB = "aa:bb:cc:dd:ee:02"

    @Before
    fun setUp() {
        rig = HostAppRig(withDatabase = true)
        rig.grant(BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        gate = Job()
        CameraGpsApplication::class.java.getDeclaredField("preferencesLoaded").apply { isAccessible = true }.set(rig.app, gate)
        service = rig.startService(CameraDeviceCompanionService::class.java, null)
    }

    @After
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `a camera that disappears while the preferences are still loading is never started`() {
        val camera = associate(1, cameraA)
        service.onDeviceAppeared(camera)
        // Still loading: the request is on hold, none has left.
        assertFalse(gate.isCompleted)
        assertNull(rig.awaitStartRequest())

        service.onDeviceDisappeared(camera)
        gate.complete()

        assertNull("the cancelled camera was started after all", rig.awaitStartRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) })
        assertTrue(rig.logs().any { it.startsWith("LocationSenderService not running, ignoring disappearance of ") })
    }

    @Test
    fun `a request for another association is still started after the first one was cancelled`() {
        val first = associate(1, cameraA)
        val second = associate(2, cameraB)
        service.onDeviceAppeared(first)
        service.onDeviceDisappeared(first)
        service.onDeviceAppeared(second)
        gate.complete()

        val request = rig.awaitStartRequest()
        assertNotNull("the second camera was never started", request)
        val started = request!!
        assertEquals(ComponentName(rig.app.packageName, LocationSenderService::class.java.name), started.component)
        assertEquals("AA:BB:CC:DD:EE:02", started.getStringExtra("address"))
        assertEquals("Presence", started.getStringExtra("connectionSource"))
        assertEquals(2, started.getIntExtra("connectionAssociationId", 0))
        assertTrue(rig.logs().contains("$STARTED_LOG${cameraB.uppercase()}"))
        // One request, for the camera that is still there; nothing follows for the cancelled one.
        assertNull(rig.awaitStartRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) && it.endsWith(cameraA.uppercase()) })
    }

    @Test
    fun `a callback that arrives without the Bluetooth permission starts nothing`() {
        val camera = associate(1, cameraA)
        rig.deny(BLUETOOTH_CONNECT)
        service.onDeviceAppeared(camera)
        gate.complete()
        assertNull(rig.awaitStartRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) })

        // The next callback, with the permission there, starts it.
        rig.grant(BLUETOOTH_CONNECT)
        service.onDeviceAppeared(camera)
        val started = rig.awaitStartRequest()
        assertNotNull("the camera was not started after the permission was granted", started)
        assertEquals("AA:BB:CC:DD:EE:01", started!!.getStringExtra("address"))
    }

    @Test
    fun `a callback that arrives without a location permission starts nothing`() {
        val camera = associate(1, cameraA)
        rig.deny(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        service.onDeviceAppeared(camera)
        gate.complete()
        assertNull(rig.awaitStartRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) })

        // The next callback, with the permission there, starts it.
        rig.grant(ACCESS_FINE_LOCATION)
        service.onDeviceAppeared(camera)
        val started = rig.awaitStartRequest()
        assertNotNull("the camera was not started after the permission was granted", started)
        assertEquals("AA:BB:CC:DD:EE:01", started!!.getStringExtra("address"))
    }

    /**
     * Registers the camera the way the system reports it to the app: associated under [id] with a
     * lower-case address, and bonded.
     */
    private fun associate(id: Int, address: String): AssociationInfo {
        // The compile-time stub only shows AssociationInfo's empty constructor; the full one is hidden.
        val info = AssociationInfo::class.java.constructors.maxBy { it.parameterCount }.newInstance(
            id,
            0,
            rig.app.packageName,
            null,
            MacAddress.fromString(address),
            "Camera $id",
            null,
            null,
            false,
            false,
            false,
            false,
            0L,
            -1L,
            0,
        ) as AssociationInfo
        shadowOf(rig.app.getSystemService<CompanionDeviceManager>()).addAssociation(info)
        shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address.uppercase())).setBondState(BluetoothDevice.BOND_BONDED)
        return info
    }
}
