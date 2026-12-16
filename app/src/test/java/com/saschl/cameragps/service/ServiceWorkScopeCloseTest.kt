package com.saschl.cameragps.service

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.lifecycleScope
import com.saschl.cameragps.CameraGpsApplication
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Drives the two real service entries that read the device table — a Connect command to
 * [LocationSenderService] and a presence callback on [CameraDeviceCompanionService] — and holds
 * their first device read at [DeviceQueryGate]. The closeDatabase seam records whether the read
 * and the responsible service job had finished before the rig closed the gated database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CameraGpsApplication::class, shadows = [LocationForegroundServiceTypeShadow::class])
class ServiceWorkScopeCloseTest {
    private val camera = "aa:bb:cc:dd:ee:01"

    @Test
    fun `closing waits for a real sender connect query before closing the database`() {
        val gate = DeviceQueryGate()
        lateinit var gated: LogDatabase
        var observation: CloseObservation? = null
        var closedGated = false
        var serviceJob: Job? = null
        var serviceStarted = false
        val rig = HostAppRig(
            withDatabase = true,
            closeDatabase = { db ->
                if (db === gated) {
                    val seen = gate.observation(listOfNotNull(serviceJob))
                    observation = seen
                    if (seen.queryFinished && seen.jobsCompleted) {
                        db.close()
                        closedGated = true
                    }
                } else {
                    db.close()
                }
            },
        )
        try {
            rig.grant(
                ACCESS_FINE_LOCATION,
                ACCESS_COARSE_LOCATION,
                POST_NOTIFICATIONS,
                BLUETOOTH_CONNECT,
                BLUETOOTH_SCAN,
            )
            shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
            associateCamera(rig, 1, camera)
            gated = gate.install(rig)
            runBlocking {
                gated.cameraDeviceDao().insertDevice(CameraDevice(mac = camera.uppercase(), deviceEnabled = false))
            }
            gate.arm()
            gate.releaseAfter(250)

            val service = rig.startService(LocationSenderService::class.java, null)
            serviceStarted = true
            serviceJob = service.lifecycleScope.coroutineContext[Job]
            val intent = Intent(rig.app, LocationSenderService::class.java)
                .putExtra("address", camera.uppercase())
            assertEquals(
                Service.START_REDELIVER_INTENT,
                service.onStartCommand(intent, 0, 1),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the sender did not reach the device read", gate.queryEntered.await(2, TimeUnit.SECONDS))

            rig.close()

            val seen = checkNotNull(observation) { "closeDatabase was never called for the gated database" }
            assertTrue("closeDatabase saw the database before the sender query started: $seen", seen.queryEntered)
            assertTrue("closeDatabase ran before the sender's device query finished: $seen", seen.queryFinished)
            assertTrue("closeDatabase ran before the sender's lifecycle job completed: $seen", seen.jobsCompleted)
            assertTrue("the database was not closed after the sender stopped", closed(gated))
        } finally {
            closeAfterReleasing(rig, gate, { gated }, { closedGated }, listOfNotNull(serviceJob), serviceStarted)
        }
    }

    @Test
    fun `closing waits for a real companion presence query before closing the database`() {
        val gate = DeviceQueryGate()
        lateinit var gated: LogDatabase
        var observation: CloseObservation? = null
        var closedGated = false
        var scopeJob: Job? = null
        var requestJob: Job? = null
        var serviceStarted = false
        val rig = HostAppRig(
            withDatabase = true,
            closeDatabase = { db ->
                if (db === gated) {
                    val seen = gate.observation(listOfNotNull(scopeJob, requestJob))
                    observation = seen
                    if (seen.queryFinished && seen.jobsCompleted) {
                        db.close()
                        closedGated = true
                    }
                } else {
                    db.close()
                }
            },
        )
        try {
            rig.grant(BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
            shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
            val association = associateCamera(rig, 1, camera)
            gated = gate.install(rig)
            runBlocking {
                gated.cameraDeviceDao().insertDevice(CameraDevice(mac = camera.uppercase(), deviceEnabled = false))
            }
            val service = rig.startService(CameraDeviceCompanionService::class.java, null)
            serviceStarted = true
            service.awaitPreferencesLoaded = {}
            scopeJob = service.serviceScope().coroutineContext[Job]
            gate.arm()
            gate.releaseAfter(250)

            service.onDeviceAppeared(association)
            requestJob = service.presenceRequest(association.id)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the companion did not reach the device read", gate.queryEntered.await(2, TimeUnit.SECONDS))

            rig.close()

            val seen = checkNotNull(observation) { "closeDatabase was never called for the gated database" }
            assertTrue("closeDatabase saw the database before the companion query started: $seen", seen.queryEntered)
            assertTrue("closeDatabase ran before the companion's device query finished: $seen", seen.queryFinished)
            assertTrue("closeDatabase ran before the companion's presence work completed: $seen", seen.jobsCompleted)
            assertTrue("the database was not closed after the companion stopped", closed(gated))
        } finally {
            closeAfterReleasing(rig, gate, { gated }, { closedGated }, listOfNotNull(scopeJob, requestJob), serviceStarted)
        }
    }

    @Test
    fun `an observation for completed jobs waits briefly for the gate's own bookkeeping`() {
        val gate = DeviceQueryGate()
        val completed = Job().apply { complete() }
        // The wrapper counts the read down after the job has completed, a scheduler slice later.
        val bookkeeper = thread(isDaemon = true) {
            Thread.sleep(50)
            gate.queryFinished.countDown()
        }

        val seen = gate.observation(listOf(completed))

        bookkeeper.join(2_000)
        assertTrue("a completed job's read was not waited for: $seen", seen.queryFinished)
        assertTrue(seen.jobsCompleted)
    }

    @Test
    fun `an observation for a running job, or without any job, does not wait`() {
        val gate = DeviceQueryGate()
        val started = System.nanoTime()
        val running = gate.observation(listOf(Job()))
        val waitedForRunning = System.nanoTime() - started
        assertFalse("a running job was reported completed", running.jobsCompleted)
        assertFalse("a running job's read was reported finished", running.queryFinished)
        assertTrue(
            "the observation waited for a running job: ${waitedForRunning / 1_000_000} ms",
            waitedForRunning < 500 * 1_000_000L,
        )

        val none = gate.observation(emptyList())
        assertFalse("without a job the read was reported finished", none.queryFinished)
        assertFalse("without a job the jobs were reported completed", none.jobsCompleted)
    }

    /**
     * What a test's `finally` does with a gated database: the gate is released and the rig is
     * closed if it is still open; the read is given time to return to the main thread; and the
     * database is closed only once no job is held on it any more — closing it underneath a read
     * is what these tests are about. A started service whose job list is still empty counts as
     * not finished, so an empty list cannot let the database close underneath in-flight work.
     */
    private fun closeAfterReleasing(
        rig: HostAppRig,
        gate: DeviceQueryGate,
        database: () -> LogDatabase,
        closed: () -> Boolean,
        jobs: List<Job>,
        serviceStarted: Boolean,
    ) {
        try {
            gate.release()
            runCatching { rig.close() }
            val workEnded = if (!serviceStarted) {
                true
            } else {
                jobs.isNotEmpty() && (
                    jobs.all { it.isCompleted } ||
                        runCatching { rig.await(2_000) { jobs.all { it.isCompleted } } }.getOrDefault(false)
                    )
            }
            if (workEnded && !closed()) runCatching { database().close() }
        } finally {
            gate.release()
        }
    }

    private fun closed(instance: LogDatabase): Boolean =
        runCatching { runBlocking { instance.cameraDeviceDao().findDevice(camera.uppercase()) } }
            .exceptionOrNull() is CancellationException
}
