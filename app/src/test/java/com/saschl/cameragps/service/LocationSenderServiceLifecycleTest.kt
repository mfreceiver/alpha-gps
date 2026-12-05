package com.saschl.cameragps.service

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.core.content.getSystemService
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.debug.DebugHooks
import com.saschl.cameragps.debug.PhotoLibrarySize
import com.saschl.cameragps.debug.RuntimeOverrides
import com.saschl.cameragps.debug.VirtualFix
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiEntryResult
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionTerminal
import kotlinx.coroutines.launch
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

/** The id the transmission notification is shown under, from the standby notification on. */
private const val TRANSMISSION_NOTIFICATION_ID = 404

/** What the app's own components send when a camera is to be let go; the camera is under `address`. */
private val STOP_ACTIONS = listOf(
    "com.saschl.cameragps.ACTION_DEVICE_DISAPPEARED",
    "com.saschl.cameragps.ACTION_REQUEST_SHUTDOWN",
    "com.saschl.cameragps.ACTION_DISCONNECT_DEVICE",
)

/** The providers the app's location source may listen to; a fix is offered on each of them. */
private val LOCATION_PROVIDERS = listOf(
    LocationManager.GPS_PROVIDER,
    LocationManager.NETWORK_PROVIDER,
    LocationManager.FUSED_PROVIDER,
)

/**
 * Drives [LocationSenderService] at its real entries on Robolectric, with the real app behind it
 * ([CameraGpsApplication] and its [AppServices]): `onStartCommand` and `onTaskRemoved`.
 *
 * The camera is the debug build's virtual camera, reached through the transport seam the debug
 * package installs, so a connect command really ends in a transmitting session; the Wi-Fi browse
 * session is the real controller over that camera's photo library.
 *
 * What is asserted is what the user and the system see: the stickiness returned to the system,
 * the foreground notification and its channel, whether the service stopped itself, whether the
 * Bluetooth and location session and the Wi-Fi session are still there, and what the service
 * writes into the run log.
 *
 * Robolectric's own service shadow takes every `startForeground()`; [LocationForegroundServiceTypeShadow]
 * adds the rule the platform has applied since Android 14, so that the missing-permission path is
 * the one a device takes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CameraGpsApplication::class, shadows = [LocationForegroundServiceTypeShadow::class])
class LocationSenderServiceLifecycleTest {
    private lateinit var rig: HostAppRig
    private lateinit var services: AppServices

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
    }

    @After
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `swiping the app away ends the Wi-Fi session only and keeps Bluetooth, location and the foreground session`() {
        val camera = virtualCamera(photoLibrary = true)
        val service = startConnectedService(camera)
        val wifi = services.wifiRemote
        // The phone has a fix and the camera receives it.
        deliverFix(latitude = 52.52, longitude = 13.40)
        assertTrue("the camera never received the phone's location", cameraReceived(camera, latitude = 52.52, longitude = 13.40))
        // The user is on the camera's photo page: the browse session is open and its dates are in.
        wifi.onAppVisibilityChanged(true)
        var entry: WifiEntryResult? = null
        services.scope.launch { entry = wifi.switchPurpose(WifiRemoteVisit(camera, WifiSessionPurpose.Browse)) }
        assertTrue(rig.await { entry != null })
        assertEquals(WifiEntryResult.Started, entry)
        assertTrue(rig.await { wifi.owner.value == camera && wifiState(camera)?.phase == WifiRemotePhase.Ready })
        wifi.browseDates(camera)
        assertTrue(rig.await { !wifiState(camera)?.photoBrowser?.dates.isNullOrEmpty() })
        assertEquals(BleSessionPhase.Transmitting, session(camera)?.phase)

        service.onTaskRemoved(null)

        // Wi-Fi: the session is ended and the camera is no longer claimed.
        assertTrue("the Wi-Fi session outlived the task", rig.await { wifi.owner.value == null })
        rig.settle()
        val wifiState = requireNotNull(wifiState(camera))
        assertEquals(WifiRemotePhase.Idle, wifiState.phase)
        assertFalse(wifiState.photoBrowser.open)
        assertTrue(wifiState.photoBrowser.dates.isEmpty())
        val logs = rig.logs()
        // The controller's own account of it, as the run log page shows it: asked to disconnect,
        // cancelled, cleaned up. On a phone the cleanup is what closes the camera connection.
        assertTrue(logs.contains("Wi-Fi remote attempt=1 disconnect requested"))
        assertTrue(logs.contains("Wi-Fi remote attempt=1 cancelled"))
        assertTrue(logs.any { it.startsWith("Wi-Fi remote attempt=1 cleanup complete; failure=null") })
        // Bluetooth and location: the session is where it was, and a new fix still reaches the camera.
        assertEquals(BleSessionPhase.Transmitting, session(camera)?.phase)
        assertTrue(services.transport.isConnected(camera))
        deliverFix(latitude = 52.53, longitude = 13.41)
        assertTrue("the camera stopped receiving the phone's location", cameraReceived(camera, latitude = 52.53, longitude = 13.41))
        // The service: still in the foreground under its notification, not stopped by itself.
        val shadow = shadowOf(service)
        assertFalse(shadow.isStoppedBySelf)
        assertFalse(shadow.isForegroundStopped)
        assertEquals(TRANSMISSION_NOTIFICATION_ID, shadow.lastForegroundNotificationId)
        assertTrue(rig.postedNotifications().isNotEmpty())
        assertTrue(LocationSenderService.isRunning)
        assertTrue(logs.contains("Task removed; ending Wi-Fi only, keeping BLE/GPS foreground service"))
        assertFalse(logs.contains("Destroyed service"))
    }

    @Test
    fun `swiping the app away while the camera's Wi-Fi is still being joined cancels the join`() {
        val camera = virtualCamera(photoLibrary = true, latencyMs = 600)
        val service = startConnectedService(camera)
        val wifi = services.wifiRemote
        wifi.onAppVisibilityChanged(true)
        var entry: WifiEntryResult? = null
        services.scope.launch { entry = wifi.switchPurpose(WifiRemoteVisit(camera, WifiSessionPurpose.Browse)) }
        assertTrue(rig.await { entry != null })
        assertEquals(WifiEntryResult.Started, entry)
        // The join is under way: the camera is claimed, and takes 600 ms of clock per step.
        assertTrue("the Wi-Fi join never started", rig.await { wifi.owner.value == camera && wifiState(camera)?.phase == WifiRemotePhase.PreparingCamera })

        service.onTaskRemoved(null)

        assertTrue("the Wi-Fi join outlived the task", rig.await { wifi.owner.value == null })
        rig.settle()
        assertEquals(WifiRemotePhase.Idle, requireNotNull(wifiState(camera)).phase)
        val logs = rig.logs()
        assertTrue(logs.contains("Wi-Fi remote attempt=1 disconnect requested"))
        assertTrue(logs.contains("Wi-Fi remote attempt=1 cancelled"))
        assertTrue(logs.any { it.startsWith("Wi-Fi remote attempt=1 cleanup complete; failure=null") })
        // Bluetooth and the foreground session are untouched.
        assertEquals(BleSessionPhase.Transmitting, session(camera)?.phase)
        assertTrue(services.transport.isConnected(camera))
        val shadow = shadowOf(service)
        assertFalse(shadow.isStoppedBySelf)
        assertFalse(shadow.isForegroundStopped)
        assertEquals(TRANSMISSION_NOTIFICATION_ID, shadow.lastForegroundNotificationId)
        assertTrue(LocationSenderService.isRunning)
    }

    @Test
    fun `a connect command without the location permission never goes to the foreground and is not restarted`() {
        rig.deny(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, POST_NOTIFICATIONS)
        val camera = virtualCamera(photoLibrary = false)
        // The device page's request for this camera, made and handed over the way the page does it
        // before it asks the system for the service; the page is left waiting for how it ends.
        val request = requireNotNull(services.connectionRequests.request(camera, DeviceConnectionSource.Connect)) {
            "the camera is not associated"
        }
        val receipt = services.connectionRequests.deliver(request) { null }
        val intent = request.serviceIntent(rig.app)
        val service = rig.startService(LocationSenderService::class.java, intent)

        val result = service.onStartCommand(intent, 0, 1)

        rig.settle()
        val shadow = shadowOf(service)
        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(shadow.isStoppedBySelf)
        assertNull(shadow.lastForegroundNotification)
        assertTrue(rig.postedNotifications().isEmpty())
        assertFalse(LocationSenderService.isRunning)
        assertFalse(services.transport.isConnected(camera))
        assertNull(session(camera))
        assertTrue(rig.logs().any { it.startsWith("Failed to start foreground service due to missing permissions") })
        // The page gets its answer: not connected, and why.
        val terminal = runBlocking { withTimeoutOrNull(2_000) { receipt.awaitTerminal() } }
        assertEquals(DeviceConnectionTerminal(request.id, DeviceConnectionOutcome.Failed(BleFailureReason.PermissionMissing)), terminal)

        // The same camera and the same command go through once the permission is granted.
        rig.grant(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, POST_NOTIFICATIONS)
        val again = rig.startService(LocationSenderService::class.java, connectIntent(camera))
        assertEquals(Service.START_REDELIVER_INTENT, again.onStartCommand(connectIntent(camera), 0, 1))
        assertTrue(rig.await { session(camera)?.phase == BleSessionPhase.Transmitting })
    }

    @Test
    fun `a stop command for a service without a foreground session stops it without going to the foreground`() {
        val camera = virtualCamera(photoLibrary = false)
        for (action in STOP_ACTIONS) {
            val intent = Intent(rig.app, LocationSenderService::class.java).setAction(action).putExtra("address", camera)
            val service = rig.startService(LocationSenderService::class.java, intent)

            val result = service.onStartCommand(intent, 0, 7)

            val shadow = shadowOf(service)
            assertEquals(action, Service.START_NOT_STICKY, result)
            assertEquals(action, 7, shadow.stopSelfId)
            assertTrue(action, shadow.isStoppedBySelf)
            assertNull(action, shadow.lastForegroundNotification)
        }
        rig.settle()
        assertEquals(
            STOP_ACTIONS.size,
            rig.logs().count { it == "Ignoring stop-related request because no foreground session is running" },
        )
        assertFalse(LocationSenderService.isRunning)
        assertTrue(rig.postedNotifications().isEmpty())
        assertFalse(services.transport.hasConnection(camera))
        assertNull(session(camera))
    }

    @Test
    fun `a connect command goes to the foreground before the camera answers and is redelivered`() {
        val camera = virtualCamera(photoLibrary = false, latencyMs = 600)
        val service = rig.startService(LocationSenderService::class.java, connectIntent(camera))

        val result = service.onStartCommand(connectIntent(camera), 0, 1)

        // Back from the call: the notification is up and the camera has not answered yet.
        val shadow = shadowOf(service)
        assertEquals(Service.START_REDELIVER_INTENT, result)
        assertEquals(TRANSMISSION_NOTIFICATION_ID, shadow.lastForegroundNotificationId)
        val posted = rig.postedNotifications().single()
        assertEquals("general_notification_channel", posted.channelId)
        assertEquals("Standby", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(Notification.FLAG_ONGOING_EVENT, posted.flags and Notification.FLAG_ONGOING_EVENT)
        assertTrue(LocationSenderService.isRunning)
        // The camera is being connected and has not answered: its answer is 600 ms of clock away.
        assertTrue("the service never started connecting the camera", rig.await { session(camera)?.phase == BleSessionPhase.Connecting })
        assertFalse(services.transport.isConnected(camera))

        // Then the camera answers, the session transmits, and the phone's location reaches it.
        assertTrue(rig.await { session(camera)?.phase == BleSessionPhase.Transmitting })
        assertTrue(services.transport.isConnected(camera))
        deliverFix(latitude = 52.52, longitude = 13.40)
        assertTrue("the camera never received the phone's location", cameraReceived(camera, latitude = 52.52, longitude = 13.40))
        assertEquals(TRANSMISSION_NOTIFICATION_ID, shadow.lastForegroundNotificationId)
    }

    @Test
    fun `either location permission is enough for the foreground session`() {
        for (permission in listOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)) {
            rig.deny(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
            rig.grant(permission)
            val camera = virtualCamera(photoLibrary = false)
            val service = rig.startService(LocationSenderService::class.java, connectIntent(camera))

            val result = service.onStartCommand(connectIntent(camera), 0, 1)

            assertEquals(permission, Service.START_REDELIVER_INTENT, result)
            assertEquals(permission, TRANSMISSION_NOTIFICATION_ID, shadowOf(service).lastForegroundNotificationId)
        }
    }

    /** The debug build's virtual camera with photos to browse, connected through the real service. */
    private fun startConnectedService(camera: String): LocationSenderService {
        val service = rig.startService(LocationSenderService::class.java, connectIntent(camera))
        assertEquals(Service.START_REDELIVER_INTENT, service.onStartCommand(connectIntent(camera), 0, 1))
        assertTrue("the camera never started transmitting", rig.await { session(camera)?.phase == BleSessionPhase.Transmitting })
        return service
    }

    private fun virtualCamera(photoLibrary: Boolean, latencyMs: Int = 0): String {
        val controller = (DebugHooks.overrides as RuntimeOverrides).controller
        val camera = controller.add("Lifecycle camera")
        controller.set(
            camera.mac,
            latency = latencyMs,
            photos = if (photoLibrary) PhotoLibrarySize.Small else PhotoLibrarySize.Off,
        )
        return camera.mac
    }

    /** A fix from the phone's location hardware, handed to the app the way the system hands it over. */
    private fun deliverFix(latitude: Double, longitude: Double) {
        val manager = shadowOf(rig.app.getSystemService<LocationManager>()!!)
        // Offered on every provider the app may listen to; only a listener on that provider gets it.
        for (provider in LOCATION_PROVIDERS) {
            manager.simulateLocation(
                Location(provider).apply {
                    this.latitude = latitude
                    this.longitude = longitude
                    accuracy = 5f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                },
            )
        }
    }

    /** Whether the camera has received the fix at [latitude] / [longitude], within the usual wait. */
    private fun cameraReceived(camera: String, latitude: Double, longitude: Double): Boolean {
        val expected = VirtualFix(latitude, longitude)
        return rig.await { cameraRecord(camera)?.lastFix == expected }
    }

    private fun cameraRecord(camera: String) = (DebugHooks.overrides as RuntimeOverrides).controller.find(camera)

    /** The command the app sends to connect a camera: the service, and the camera under `address`. */
    private fun connectIntent(camera: String): Intent =
        Intent(rig.app, LocationSenderService::class.java).putExtra("address", camera)

    private fun session(camera: String) = services.orchestrator.registry.get(camera)

    private fun wifiState(camera: String): WifiRemoteState? = session(camera)?.wifiRemote
}
