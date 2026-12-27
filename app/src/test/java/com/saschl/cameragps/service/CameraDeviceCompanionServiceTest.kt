package com.saschl.cameragps.service

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.companion.AssociatedDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.DevicePresenceEvent
import android.content.ComponentName
import android.content.Intent
import android.net.MacAddress
import androidx.core.content.getSystemService
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the companion service writes when it asks for the sender to be started; the camera's address follows. */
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
 * has finished by the time a test body runs, so the service is given a wait of the test's own
 * ([CameraDeviceCompanionService.awaitPreferencesLoaded]): it reports that a request has reached it
 * and holds that request until the test lets the load finish.
 *
 * That a request did *not* lead to a start is known only once the request has run to its end, and
 * its end is not "so many milliseconds went by": every request is followed through the job the
 * service keeps for it ([CameraDeviceCompanionService.presenceRequest]) until that job has
 * completed, and only then is the queue of starts read. A request that is granted a permission, or
 * reported again after one was granted, is a new one for another association, so that what follows
 * cannot be mistaken for the request that was refused.
 *
 * The app's graphs ([AppServices]) a test builds for its own are registered with the rig, which
 * cancels them, and the app's own graph, when the test ends.
 *
 * Android 15's framework contains the later public presence callback, so the tests invoke that
 * actual entry directly on this host. This does not simulate Android 16's system delivery.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CameraGpsApplication::class)
class CameraDeviceCompanionServiceTest {
    private lateinit var rig: HostAppRig
    private lateinit var service: CameraDeviceCompanionService

    /** Completed by the service's wait once a request has reached it. */
    private val reachedTheWait = CompletableDeferred<Unit>()

    /** What the service's requests wait for in place of the app's preferences. */
    private var preferencesLoaded: CompletableJob = Job()

    private val cameraA = "aa:bb:cc:dd:ee:01"
    private val cameraB = "aa:bb:cc:dd:ee:02"
    private val cameraC = "aa:bb:cc:dd:ee:03"

    @Before
    fun setUp() {
        rig = HostAppRig(withDatabase = true)
        rig.grant(BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        service = rig.startService(CameraDeviceCompanionService::class.java, null)
        service.awaitPreferencesLoaded = {
            reachedTheWait.complete(Unit)
            preferencesLoaded.join()
        }
    }

    @After
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `a camera that disappears while the preferences are still loading is never started`() {
        val camera = associate(1, cameraA)
        val request = appeared(camera)
        assertTrue("the request never reached the preferences wait", rig.await { reachedTheWait.isCompleted })
        assertFalse("the request went past the wait although the load is still open", request.isCompleted)

        service.onDeviceDisappeared(camera)

        // The disappearance ends the request at once, while the load is still open.
        assertTrue("the request for the camera that left did not end", finished(request))
        assertTrue("the request for the camera that left ended by itself, not by the disappearance", request.isCancelled)
        // The load finishes: what is left of the camera that left is a report of its disappearance.
        preferencesLoaded.complete()
        assertNull("the cancelled camera was started after all", rig.startedRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) })
        assertTrue(rig.logs().any { it.startsWith("LocationSenderService not running, ignoring disappearance of ") })
    }

    @Test
    fun `a request for another association is still started after the first one was cancelled`() {
        val first = associate(1, cameraA)
        val second = associate(2, cameraB)
        val cancelled = appeared(first)
        assertTrue("the first request never reached the preferences wait", rig.await { reachedTheWait.isCompleted })
        service.onDeviceDisappeared(first)
        assertTrue("the request for the camera that left did not end", finished(cancelled))

        // The load finishes and a camera that is still there is reported; its request runs at once.
        preferencesLoaded.complete()
        val request = appeared(second)
        assertTrue("the second camera's request never ended", finished(request))
        assertFalse(request.isCancelled)

        val started = rig.startedRequest()
        assertNotNull("the second camera was never started", started)
        assertEquals(ComponentName(rig.app.packageName, LocationSenderService::class.java.name), started!!.component)
        assertEquals("AA:BB:CC:DD:EE:02", started.getStringExtra("address"))
        assertEquals("Presence", started.getStringExtra("connectionSource"))
        assertEquals(2, started.getIntExtra("connectionAssociationId", 0))
        assertTrue(rig.logs().contains("$STARTED_LOG${cameraB.uppercase()}"))
        // One request, for the camera that is still there; nothing follows for the cancelled one.
        assertNull("more than one start went out", rig.startedRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) && it.endsWith(cameraA.uppercase()) })
    }

    @Test
    fun `a callback that arrives without the Bluetooth permission starts nothing`() {
        val camera = associate(1, cameraA)
        rig.deny(BLUETOOTH_CONNECT)
        val refused = appeared(camera)
        assertTrue("the request never reached the preferences wait", rig.await { reachedTheWait.isCompleted })
        preferencesLoaded.complete()
        assertTrue("the request without the permission never ended", finished(refused))
        assertNull("the camera was started without the Bluetooth permission", rig.startedRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) })

        // The permission is granted and a camera is reported again: another association, so the
        // request that follows is a new one and cannot be the one that was refused.
        rig.grant(BLUETOOTH_CONNECT)
        val later = associate(2, cameraB)
        val request = appeared(later)
        assertTrue("the request after the grant never ended", finished(request))
        val started = rig.startedRequest()
        assertNotNull("the camera was not started after the permission was granted", started)
        assertEquals("AA:BB:CC:DD:EE:02", started!!.getStringExtra("address"))
        assertEquals(2, started.getIntExtra("connectionAssociationId", 0))
        assertNull("more than one start went out", rig.startedRequest())
    }

    @Test
    fun `a callback that arrives without a location permission starts nothing`() {
        val camera = associate(1, cameraA)
        rig.deny(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        val refused = appeared(camera)
        assertTrue("the request never reached the preferences wait", rig.await { reachedTheWait.isCompleted })
        preferencesLoaded.complete()
        assertTrue("the request without the permission never ended", finished(refused))
        assertNull("the camera was started without a location permission", rig.startedRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) })

        // Only the coarse permission is granted, and another camera is reported: that is a new
        // request, for another association, and the coarse permission is enough for it.
        rig.grant(ACCESS_COARSE_LOCATION)
        val later = associate(2, cameraB)
        val request = appeared(later)
        assertTrue("the request after the grant never ended", finished(request))
        val started = rig.startedRequest()
        assertNotNull("the camera was not started after the permission was granted", started)
        assertEquals("AA:BB:CC:DD:EE:02", started!!.getStringExtra("address"))
        assertEquals(2, started.getIntExtra("connectionAssociationId", 0))
        assertNull("more than one start went out", rig.startedRequest())
    }

    @Test
    fun `either location permission is enough for a presence start`() {
        // The load has finished: every request reported from here on runs at once.
        preferencesLoaded.complete()
        // None: the rule the service asks refuses, and so does the request.
        rig.deny(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        assertFalse(LocationSenderService.hasLocationPermission(rig.app))
        val without = associate(1, cameraA)
        assertTrue("the request without any location permission never ended", finished(appeared(without)))
        assertNull("the camera was started without a location permission", rig.startedRequest())

        // Fine only.
        rig.grant(ACCESS_FINE_LOCATION)
        assertTrue(LocationSenderService.hasLocationPermission(rig.app))
        val fine = associate(2, cameraB)
        assertTrue(finished(appeared(fine)))
        assertEquals("AA:BB:CC:DD:EE:02", started()?.getStringExtra("address"))
        assertNull("more than one start went out", rig.startedRequest())

        // Coarse only.
        rig.deny(ACCESS_FINE_LOCATION)
        rig.grant(ACCESS_COARSE_LOCATION)
        assertTrue(LocationSenderService.hasLocationPermission(rig.app))
        val coarse = associate(3, cameraC)
        assertTrue(finished(appeared(coarse)))
        assertEquals("AA:BB:CC:DD:EE:03", started()?.getStringExtra("address"))
        assertNull("more than one start went out", rig.startedRequest())
    }

    @Test
    fun `a presence callback in a rebuilt process does not restart a camera the user switched off`() {
        val request = presenceAfterRebuild(1, cameraA, enabled = false)

        assertTrue("the request never ended", finished(request))
        assertFalse("the request ended by a cancellation, not by the stored decision", request.isCancelled)
        assertNull("a camera the user switched off was started by its old presence", rig.startedRequest())
        assertFalse(rig.logs().any { it.startsWith(STARTED_LOG) })
    }

    @Test
    fun `a presence callback in a rebuilt process still starts a camera the user left on`() {
        val request = presenceAfterRebuild(1, cameraA, enabled = true)

        assertTrue("the request never ended", finished(request))
        val started = rig.startedRequest()
        assertNotNull("a camera the user left on was not started by its presence", started)
        assertEquals(ComponentName(rig.app.packageName, LocationSenderService::class.java.name), started!!.component)
        assertEquals("AA:BB:CC:DD:EE:01", started.getStringExtra("address"))
        assertEquals("Presence", started.getStringExtra("connectionSource"))
        assertEquals(1, started.getIntExtra("connectionAssociationId", 0))
        assertNull("more than one start went out", rig.startedRequest())
    }

    @Test
    fun `presence events cancel only the departed association and a later appearance starts it again`() {
        associate(1, cameraA)
        associate(2, cameraB)
        event(1, DevicePresenceEvent.EVENT_BLE_APPEARED)
        val first = checkNotNull(service.presenceRequest(1))
        event(2, DevicePresenceEvent.EVENT_BLE_APPEARED)
        val second = checkNotNull(service.presenceRequest(2))
        assertTrue(rig.await { reachedTheWait.isCompleted })

        event(1, DevicePresenceEvent.EVENT_BT_DISCONNECTED)
        event(1, DevicePresenceEvent.EVENT_BT_CONNECTED)
        event(1, DevicePresenceEvent.EVENT_SELF_MANAGED_APPEARED)
        event(1, DevicePresenceEvent.EVENT_SELF_MANAGED_DISAPPEARED)
        event(1, -100)
        event(99, DevicePresenceEvent.EVENT_BLE_APPEARED)
        event(99, DevicePresenceEvent.EVENT_BLE_DISAPPEARED)
        assertSame(first, service.presenceRequest(1))
        assertSame(second, service.presenceRequest(2))

        event(1, DevicePresenceEvent.EVENT_BLE_DISAPPEARED)
        assertTrue(finished(first))
        assertTrue(first.isCancelled)
        assertSame(second, service.presenceRequest(2))
        event(1, DevicePresenceEvent.EVENT_BLE_APPEARED)
        val returned = checkNotNull(service.presenceRequest(1))
        assertNotSame(first, returned)
        preferencesLoaded.complete()
        assertTrue(finished(returned))
        assertTrue(finished(second))
        val starts = listOfNotNull(rig.startedRequest(), rig.startedRequest())
        assertEquals(
            mapOf(cameraA.uppercase() to 1, cameraB.uppercase() to 2),
            starts.associate { it.getStringExtra("address") to it.getIntExtra("connectionAssociationId", 0) },
        )
        assertTrue(starts.all { it.component == ComponentName(rig.app.packageName, LocationSenderService::class.java.name) })
        assertTrue(starts.all { it.getStringExtra("connectionSource") == "Presence" })
        assertNull(rig.startedRequest())
    }

    @Test
    fun `presence disappearance cancels a waiting request even after Bluetooth permission is revoked`() {
        associate(1, cameraA)
        event(1, DevicePresenceEvent.EVENT_BLE_APPEARED)
        val request = checkNotNull(service.presenceRequest(1))
        assertTrue(rig.await { reachedTheWait.isCompleted })
        rig.deny(BLUETOOTH_CONNECT)
        event(1, DevicePresenceEvent.EVENT_BLE_DISAPPEARED)
        assertTrue(finished(request))
        assertTrue(request.isCancelled)
        preferencesLoaded.complete()
        assertNull(rig.startedRequest())
    }

    @Test
    fun `presence disappearance is delivered for the matching association when sender is running`() {
        associate(1, cameraA)
        associate(2, cameraB)
        LocationSenderService.isRunning = true
        event(1, DevicePresenceEvent.EVENT_BT_DISCONNECTED)
        assertNull(rig.startedRequest())
        event(2, DevicePresenceEvent.EVENT_BLE_DISAPPEARED)
        val lost = checkNotNull(rig.startedRequest())
        assertEquals(ComponentName(rig.app.packageName, LocationSenderService::class.java.name), lost.component)
        assertEquals(cameraB.uppercase(), lost.getStringExtra("address"))
        assertEquals("PresenceLost", lost.getStringExtra("connectionSource"))
        assertEquals(2, lost.getIntExtra("connectionAssociationId", 0))
        assertNull(rig.startedRequest())
    }

    @Test
    fun `presence event respects persisted manual disconnect after process rebuild`() {
        val request = presenceAfterRebuild(1, cameraA, enabled = false, useEvent = true)
        assertTrue(finished(request))
        assertFalse(request.isCancelled)
        assertNull(rig.startedRequest())
    }

    /**
     * The end of one process and the start of the next, for the camera at [address] the user
     * switched off or left on in the first.
     *
     * In the first process the decision is written down the way the user's disconnect writes it,
     * through that process's own graph and database. The process then ends: its graph stops, and
     * its database is closed and forgotten. The next process has nothing of the first one in
     * memory: the service's callback reads the app's graph, built when the callback first asks for
     * it, and that graph opens the same database file again. The camera — still around, its
     * association and bond intact — is reported to the service, which belongs to that next process.
     *
     * What comes back is the request the report raised, for the caller to follow to its end.
     */
    private fun presenceAfterRebuild(id: Int, address: String, enabled: Boolean, useEvent: Boolean = false): Job {
        val camera = associate(id, address)
        val firstProcessDatabase = checkNotNull(rig.database()) { "the first process has no database" }
        val previousProcess = graph()
        val decision = checkNotNull(previousProcess.connectionRequests.request(address, DeviceConnectionSource.Disconnect, id)) {
            "the camera is not associated"
        }
        assertTrue(
            "the user's decision was not written down",
            runBlocking { previousProcess.connectionRequests.commitUserIntent(decision, enabled = enabled) },
        )

        // The first process ends: its graph stops, nothing of it may answer afterwards.
        rig.endProcess(previousProcess)
        val closedAnswer = runCatching { runBlocking { firstProcessDatabase.cameraDeviceDao().findDevice(address) } }
        assertTrue(
            "the first process's database still answers once the process has ended",
            closedAnswer.exceptionOrNull() is CancellationException,
        )

        // The next process reports the camera to the service; its callback builds the app's graph.
        preferencesLoaded.complete()
        if (useEvent) event(id, DevicePresenceEvent.EVENT_BLE_APPEARED) else service.onDeviceAppeared(camera)
        val request = checkNotNull(service.presenceRequest(id)) { "the callback raised no request" }

        val nextProcess = rig.app.services
        assertNotSame("the callback reused the first process's graph", previousProcess, nextProcess)
        val reopenedDatabase = checkNotNull(rig.database()) { "the next process did not open the database" }
        assertNotSame("the next process reused the first process's database instance", firstProcessDatabase, reopenedDatabase)
        assertSame(
            "the next process's graph does not read through the database that process opened",
            nextProcess.deviceDao,
            reopenedDatabase.cameraDeviceDao(),
        )
        val storedAfterReopen = runBlocking { reopenedDatabase.cameraDeviceDao().findDevice(address)?.deviceEnabled }
        assertEquals("the reopened file does not hold what the first process wrote", enabled, storedAfterReopen)
        assertEquals(
            "the next process's graph does not read through the database that process opened",
            storedAfterReopen,
            runBlocking { nextProcess.deviceDao.findDevice(address)?.deviceEnabled },
        )
        return request
    }

    /** The camera is reported to the service; what comes back is the request its callback raised. */
    private fun appeared(camera: AssociationInfo): Job {
        service.onDeviceAppeared(camera)
        return checkNotNull(service.presenceRequest(camera.id)) { "the callback raised no request" }
    }

    private fun event(id: Int, kind: Int) {
        service.onDevicePresenceEvent(DevicePresenceEvent(id, kind, null))
    }

    /** Runs the main thread until [request] has run to its end. */
    private fun finished(request: Job): Boolean = rig.await { request.isCompleted }

    /** The start handed to the system since the last one taken, without waiting for one. */
    private fun started(): Intent? = rig.startedRequest()

    /** A new app graph over this test's app, stopped when the test ends. */
    private fun graph(): AppServices = rig.ownGraph(AppServices(rig.app))

    /**
     * Registers the camera the way the system reports it to the app: associated under [id] with a
     * lower-case address, and bonded.
     */
    private fun associate(id: Int, address: String): AssociationInfo {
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
        )
        shadowOf(rig.app.getSystemService<CompanionDeviceManager>()).addAssociation(info)
        shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address.uppercase())).setBondState(BluetoothDevice.BOND_BONDED)
        return info
    }
}
