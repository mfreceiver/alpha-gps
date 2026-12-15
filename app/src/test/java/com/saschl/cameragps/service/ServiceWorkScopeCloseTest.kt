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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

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
        lateinit var serviceJob: Job
        var rigClosed = false
        val rig = HostAppRig(
            withDatabase = true,
            closeDatabase = { db ->
                if (db === gated) {
                    val seen = CloseObservation(
                        queryEntered = gate.queryEntered.count == 0L,
                        queryFinished = gate.queryFinished.count == 0L,
                        jobsCompleted = serviceJob.isCompleted,
                    )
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
            serviceJob = checkNotNull(service.lifecycleScope.coroutineContext[Job])
            val intent = Intent(rig.app, LocationSenderService::class.java)
                .putExtra("address", camera.uppercase())
            assertEquals(
                Service.START_REDELIVER_INTENT,
                service.onStartCommand(intent, 0, 1),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the sender did not reach the device read", gate.queryEntered.await(2, TimeUnit.SECONDS))

            rig.close()
            rigClosed = true

            val seen = checkNotNull(observation) { "closeDatabase was never called for the gated database" }
            assertTrue("closeDatabase saw the database before the sender query started: $seen", seen.queryEntered)
            assertTrue("closeDatabase ran before the sender's device query finished: $seen", seen.queryFinished)
            assertTrue("closeDatabase ran before the sender's lifecycle job completed: $seen", seen.jobsCompleted)
            assertTrue("the database was not closed after the sender stopped", closed(gated))
        } finally {
            gate.release()
            gate.queryFinished.await(2, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            if (!rigClosed) runCatching { rig.close() }
            if (!closedGated) runCatching { gated.close() }
        }
    }

    @Test
    fun `closing waits for a real companion presence query before closing the database`() {
        val gate = DeviceQueryGate()
        lateinit var gated: LogDatabase
        var observation: CloseObservation? = null
        var closedGated = false
        lateinit var scopeJob: Job
        lateinit var requestJob: Job
        var rigClosed = false
        val rig = HostAppRig(
            withDatabase = true,
            closeDatabase = { db ->
                if (db === gated) {
                    val seen = CloseObservation(
                        queryEntered = gate.queryEntered.count == 0L,
                        queryFinished = gate.queryFinished.count == 0L,
                        jobsCompleted = scopeJob.isCompleted && requestJob.isCompleted,
                    )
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
            service.awaitPreferencesLoaded = {}
            scopeJob = checkNotNull(service.serviceScope().coroutineContext[Job])
            gate.arm()
            gate.releaseAfter(250)

            service.onDeviceAppeared(association)
            requestJob = checkNotNull(service.presenceRequest(association.id)) { "the callback raised no request" }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the companion did not reach the device read", gate.queryEntered.await(2, TimeUnit.SECONDS))

            rig.close()
            rigClosed = true

            val seen = checkNotNull(observation) { "closeDatabase was never called for the gated database" }
            assertTrue("closeDatabase saw the database before the companion query started: $seen", seen.queryEntered)
            assertTrue("closeDatabase ran before the companion's device query finished: $seen", seen.queryFinished)
            assertTrue("closeDatabase ran before the companion's presence work completed: $seen", seen.jobsCompleted)
            assertTrue("the database was not closed after the companion stopped", closed(gated))
        } finally {
            gate.release()
            gate.queryFinished.await(2, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            if (!rigClosed) runCatching { rig.close() }
            if (!closedGated) runCatching { gated.close() }
        }
    }

    private fun closed(instance: LogDatabase): Boolean =
        runCatching { runBlocking { instance.cameraDeviceDao().findDevice(camera.uppercase()) } }
            .exceptionOrNull() is CancellationException
}
