package com.saschl.cameragps.service

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.companion.AssociatedDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.net.MacAddress
import android.os.Handler
import android.os.Looper
import androidx.core.content.getSystemService
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.getDatabaseBuilder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext

/** What the closeDatabase seam saw when a rig closed a gated database. */
internal data class CloseObservation(
    val queryEntered: Boolean,
    val queryFinished: Boolean,
    val jobsCompleted: Boolean,
) {
    override fun toString(): String =
        "queryEntered=$queryEntered queryFinished=$queryFinished jobsCompleted=$jobsCompleted"
}

/**
 * Holds the first device-table read dispatched through a test-built Room database at a latch.
 * The latch is released only by [release] or by a Handler task whose clock advances with the
 * rig's await loop; an older rig that does not wait for the service does not advance that clock.
 */
internal class DeviceQueryGate {
    private val delegate = Dispatchers.IO
    private val armed = AtomicBoolean(false)
    private val gated = AtomicBoolean(false)
    private val releaseLatch = CountDownLatch(1)

    val queryEntered = CountDownLatch(1)
    val queryFinished = CountDownLatch(1)

    val dispatcher: CoroutineDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (!gateThisDispatch()) {
                delegate.dispatch(context, block)
                return
            }
            delegate.dispatch(context) {
                queryEntered.countDown()
                try {
                    checkedAwait(releaseLatch, 10, TimeUnit.SECONDS)
                    block.run()
                } finally {
                    queryFinished.countDown()
                }
            }
        }
    }

    fun arm() {
        armed.set(true)
    }

    /** Schedules the release when the main looper's clock has advanced by [delayMs]. */
    fun releaseAfter(delayMs: Long) {
        Handler(Looper.getMainLooper()).postDelayed({ release() }, delayMs)
    }

    /**
     * What the closeDatabase seam is to see for the gated database, with [jobs] the jobs
     * responsible for the held read. The read is over once those jobs have completed — it ends
     * before the coroutine can return to its caller — while [queryFinished] is this gate's own
     * bookkeeping, kept by the wrapper after it handed the read's continuation back; that trails
     * the jobs by a scheduler slice, so for completed jobs it is waited for briefly instead of
     * being read on the spot. For a job still running, or when no job was given, nothing is
     * waited for: the read may not be over.
     */
    fun observation(jobs: List<Job>): CloseObservation {
        val jobsCompleted = jobs.isNotEmpty() && jobs.all { it.isCompleted }
        val readFinished = queryFinished.count == 0L || (jobsCompleted && queryFinished.await(1, TimeUnit.SECONDS))
        return CloseObservation(
            queryEntered = queryEntered.count == 0L,
            queryFinished = readFinished,
            jobsCompleted = jobsCompleted,
        )
    }

    fun release() {
        releaseLatch.countDown()
    }

    /** Builds the test's gated database and installs it as the process-wide app database. */
    fun install(rig: HostAppRig): LogDatabase {
        val database = getDatabaseBuilder(rig.app)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(dispatcher)
            .build()
        databaseField.set(null, database)
        return database
    }

    private fun gateThisDispatch(): Boolean {
        if (!armed.get() || gated.get()) return false
        val isFindDevice = Thread.currentThread().stackTrace.any { frame ->
            frame.className.endsWith("CameraDeviceDAO_Impl") && frame.methodName == "findDevice"
        }
        return isFindDevice && gated.compareAndSet(false, true)
    }

    private fun checkedAwait(latch: CountDownLatch, timeout: Long, unit: TimeUnit) {
        check(latch.await(timeout, unit)) { "device query gate was not released within $timeout $unit" }
    }

    companion object {
        private val databaseField =
            LogDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
    }
}

/** Registers [address] as an associated and bonded camera under [id], as the system reports it. */
internal fun associateCamera(rig: HostAppRig, id: Int, address: String): AssociationInfo {
    // The compile-time stub only shows AssociationInfo's empty constructor; the full one is hidden.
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
    shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address.uppercase()))
        .setBondState(BluetoothDevice.BOND_BONDED)
    return info
}
