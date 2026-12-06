package com.saschl.cameragps.service

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.companion.AssociationInfo
import android.companion.AssociatedDevice
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.net.MacAddress
import androidx.core.content.getSystemService
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.service.transport.RevokedPermissionShadowBluetoothGatt
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/** A real camera: without the debug prefix, every command reaches the real Bluetooth transport. */
private const val CAMERA = "AA:BB:CC:DD:EE:21"
private const val ASSOCIATION_ID = 21
private const val OTHER_CAMERA = "AA:BB:CC:DD:EE:22"
private const val OTHER_ASSOCIATION_ID = 22
private const val TRANSMISSION_NOTIFICATION_ID = 404
private const val CONNECT_START_ID = 1
private const val LATER_START_ID = 2
private const val THIRD_START_ID = 3

/**
 * The three places that ask for a camera to be let go — a manual disconnect, a camera that
 * disappeared, a connection attempt the user cancelled — with the real app behind them and the
 * Bluetooth connect permission already revoked.
 *
 * None of the three can ask for the permission back, so none of them may treat a revoked
 * permission as a reason to keep the camera: the handle has to be forgotten and the session the
 * user sees has to end. A camera that is still counted after its permission is gone keeps the
 * foreground service alive for a link it does not have.
 *
 * The camera is a real one ([CAMERA] has no debug prefix), so the commands travel through the
 * service, the app's graph and the debug build's transport seam to the real
 * [com.saschl.cameragps.service.transport.AndroidBleTransport]. What is asserted is what the user
 * and the system see: whether the camera still counts as a connection, whether it still has a
 * session, whether the link loss is on record, whether the service stopped itself, and how often
 * the camera was offered to the Bluetooth stack for release.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = CameraGpsApplication::class,
    shadows = [LocationForegroundServiceTypeShadow::class, RevokedPermissionShadowBluetoothGatt::class],
)
class LocationSenderServicePermissionRevokedTest {
    private lateinit var rig: HostAppRig
    private lateinit var services: AppServices
    private lateinit var service: LocationSenderService
    private lateinit var handle: RevokedPermissionShadowBluetoothGatt

    @Before
    fun setUp() {
        rig = HostAppRig(withDatabase = true)
        services = AppServices.from(rig.app)
        rig.grant(
            ACCESS_FINE_LOCATION,
            ACCESS_COARSE_LOCATION,
            POST_NOTIFICATIONS,
            BLUETOOTH_CONNECT,
            BLUETOOTH_SCAN,
        )
        val adapter = requireNotNull(rig.app.getSystemService<BluetoothManager>()?.adapter)
        shadowOf(adapter).setEnabled(true)
        associateCamera()
        RevokedPermissionShadowBluetoothGatt.refusing = false
        runBlocking { services.deviceDao.insertDevice(CameraDevice(mac = CAMERA, deviceEnabled = true)) }

        service = rig.startService(LocationSenderService::class.java, connectIntent())
        assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(connectIntent(), 0, CONNECT_START_ID))
        assertTrue("the connection attempt never opened a handle", rig.await { services.transport.hasConnection(CAMERA) })
        handle = Shadow.extract(shadowOf(adapter.getRemoteDevice(CAMERA)).bluetoothGatts.single())
    }

    @After
    fun tearDown() {
        RevokedPermissionShadowBluetoothGatt.refusing = false
        rig.grant(BLUETOOTH_CONNECT)
        rig.close()
    }

    @Test
    fun `a manual disconnect releases the camera although the permission was revoked`() {
        revokeConnectPermission()
        // Turning the camera's switch off is what asks for the disconnect, and what lets it finish.
        runBlocking { services.deviceDao.setDeviceEnabled(CAMERA, false) }

        assertEquals(
            Service.START_REDELIVER_INTENT,
            service.onStartCommand(command(ServiceCommandRouter.ACTION_DISCONNECT_DEVICE), 0, LATER_START_ID),
        )

        assertCameraReleased()
        assertEquals("the camera was not offered to the stack for release exactly once", 1, handle.closeAttempts)
        assertTrue(
            "the service stayed alive for a camera it let go",
            rig.await { shadowOf(service).isStoppedBySelf },
        )
    }

    @Test
    fun `a camera that disappeared is released although the permission was revoked`() {
        revokeConnectPermission()

        assertEquals(
            Service.START_REDELIVER_INTENT,
            service.onStartCommand(command(ServiceCommandRouter.ACTION_DEVICE_DISAPPEARED), 0, LATER_START_ID),
        )

        assertCameraReleased()
        assertEquals("the retired handle was not put on record as a lost link", 1L, services.transport.linkEpoch(CAMERA))
        assertEquals("the camera was not offered to the stack for release exactly once", 1, handle.closeAttempts)
        assertTrue(
            "the service stayed alive for a camera that is gone",
            rig.await { shadowOf(service).isStoppedBySelf },
        )
    }

    @Test
    fun `cancelling the connection attempt releases the camera although the permission was revoked`() {
        revokeConnectPermission()
        val visit = "device-page-visit"
        assertTrue(services.connectionRequests.beginDeviceVisit(CAMERA, ASSOCIATION_ID, visit))

        val cancelled = runBlocking { services.connectionRequests.cancelAttempt(CAMERA, ASSOCIATION_ID, visit) }

        assertTrue("the cancellation was not carried out", cancelled)
        assertCameraReleased()
        assertEquals("the cancelled attempt is still on record as a link", 1L, services.transport.linkEpoch(CAMERA))
        assertEquals("the camera was not offered to the stack for release exactly once", 1, handle.closeAttempts)
    }

    @Test
    fun `releasing a revoked camera keeps another camera active with its session and foreground notification`() {
        val adapter = requireNotNull(rig.app.getSystemService<BluetoothManager>()?.adapter)
        val retainedGatt = shadowOf(adapter.getRemoteDevice(CAMERA)).bluetoothGatts.single()
        requireNotNull(handle.getGattCallback()).onConnectionStateChange(
            retainedGatt,
            BluetoothGatt.GATT_SUCCESS,
            BluetoothProfile.STATE_CONNECTED,
        )
        assertTrue(
            "the retained camera never reached an active link and session",
            rig.await {
                services.transport.isConnected(CAMERA) &&
                    (services.orchestrator.registry.get(CAMERA)?.connectionGeneration ?: 0L) > 0L
            },
        )
        val retainedSession = requireNotNull(services.orchestrator.registry.get(CAMERA))
        assertTrue(retainedSession.connectionGeneration > 0L)
        val retainedEpoch = services.transport.linkEpoch(CAMERA)

        associateCamera(OTHER_CAMERA, OTHER_ASSOCIATION_ID)
        runBlocking { services.deviceDao.insertDevice(CameraDevice(mac = OTHER_CAMERA, deviceEnabled = true)) }
        assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(connectIntent(OTHER_CAMERA), 0, LATER_START_ID))
        assertTrue(
            "the second camera never opened a handle and connecting session",
            rig.await {
                services.transport.hasConnection(OTHER_CAMERA) &&
                    services.orchestrator.registry.get(OTHER_CAMERA)?.phase == BleSessionPhase.Connecting
            },
        )
        assertEquals(0L, services.orchestrator.registry.get(OTHER_CAMERA)?.connectionGeneration)
        assertEquals(2, services.transport.connectionCount())
        assertTrue(services.transport.isConnected(CAMERA))
        assertFalse(services.transport.isConnected(OTHER_CAMERA))
        val otherEpochBefore = services.transport.linkEpoch(OTHER_CAMERA)
        val otherHandle: RevokedPermissionShadowBluetoothGatt =
            Shadow.extract(shadowOf(adapter.getRemoteDevice(OTHER_CAMERA)).bluetoothGatts.single())

        revokeConnectPermission()
        assertEquals(
            Service.START_REDELIVER_INTENT,
            service.onStartCommand(command(ServiceCommandRouter.ACTION_DEVICE_DISAPPEARED, OTHER_CAMERA), 0, THIRD_START_ID),
        )

        assertTrue(
            "the disappeared camera was not retired from transport and orchestrator",
            rig.await {
                !services.transport.hasConnection(OTHER_CAMERA) &&
                    services.transport.linkEpoch(OTHER_CAMERA) == otherEpochBefore + 1L &&
                    services.orchestrator.registry.get(OTHER_CAMERA) == null
            },
        )
        rig.settle(200)

        assertNull(services.orchestrator.registry.get(OTHER_CAMERA))
        assertEquals(1, otherHandle.closeAttempts)

        assertTrue("the remaining camera was dropped", services.transport.isConnected(CAMERA))
        assertFalse(services.transport.isConnected(OTHER_CAMERA))
        assertEquals(1, services.transport.connectionCount())
        assertEquals(retainedEpoch, services.transport.linkEpoch(CAMERA))
        assertSame(retainedSession, services.orchestrator.registry.get(CAMERA))
        assertEquals(0, handle.closeAttempts)

        val serviceShadow = shadowOf(service)
        assertFalse(serviceShadow.isStoppedBySelf)
        assertFalse(serviceShadow.isForegroundStopped)
        assertEquals(TRANSMISSION_NOTIFICATION_ID, serviceShadow.lastForegroundNotificationId)
        val notificationManager = requireNotNull(rig.app.getSystemService<NotificationManager>())
        assertTrue(
            "expected active foreground notification $TRANSMISSION_NOTIFICATION_ID",
            notificationManager.activeNotifications.any { it.id == TRANSMISSION_NOTIFICATION_ID },
        )
    }

    /** The system has taken the permission back: the app reads it as denied, and the stack refuses every call. */
    private fun revokeConnectPermission() {
        rig.deny(BLUETOOTH_CONNECT)
        RevokedPermissionShadowBluetoothGatt.refusing = true
    }

    /** No handle is left for the camera, and the session the user is shown has ended. */
    private fun assertCameraReleased() {
        assertTrue("the camera is still counted as a connection", rig.await { !services.transport.hasConnection(CAMERA) })
        assertEquals("a handle is still counted", 0, services.transport.connectionCount())
        assertTrue("the camera still has a session", rig.await { services.orchestrator.registry.get(CAMERA) == null })
    }

    private fun connectIntent(address: String = CAMERA): Intent = command(null, address)

    private fun command(action: String?, address: String = CAMERA): Intent = Intent(rig.app, LocationSenderService::class.java).apply {
        setAction(action)
        putExtra("address", address)
    }

    /** Registers the camera the way the system reports it to the app: associated, and bonded. */
    private fun associateCamera(address: String = CAMERA, associationId: Int = ASSOCIATION_ID) {
        // The compile-time stub only shows AssociationInfo's empty constructor; the full one is
        // hidden, and asked for by its fixed parameter list.
        val constructor = AssociationInfo::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
            MacAddress::class.java,
            CharSequence::class.java,
            String::class.java,
            AssociatedDevice::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        val info = constructor.newInstance(
            associationId,
            0,
            rig.app.packageName,
            null,
            MacAddress.fromString(address),
            "Camera",
            null,
            null,
            false,
            false,
            false,
            false,
            0L,
            -1L,
            0,
        )
        shadowOf(rig.app.getSystemService<CompanionDeviceManager>()).addAssociation(info)
        val adapter = requireNotNull(rig.app.getSystemService<BluetoothManager>()?.adapter)
        shadowOf(adapter.getRemoteDevice(address)).setBondState(BluetoothDevice.BOND_BONDED)
    }
}
