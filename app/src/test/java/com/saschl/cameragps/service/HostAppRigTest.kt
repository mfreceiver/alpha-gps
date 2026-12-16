package com.saschl.cameragps.service

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.DebugHooks
import com.saschl.cameragps.debug.RuntimeOverrides
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.getDatabaseBuilder
import com.sasch.cameragps.sharednew.remote.wifi.VirtualPhotoLibrary
import com.sasch.cameragps.sharednew.remote.wifi.WifiCameraPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Marks a value that a Handler task was to record and has not recorded yet. */
private object NotObserved

/**
 * What [HostAppRig] leaves behind when a test ends: nothing of its own. Whatever the app's
 * database accessor held before the rig came is put back, and every instance the rig let the app
 * use — its own, and one a rebuilt process opened after [HostAppRig.endProcess] — is closed. Also
 * when the test fails halfway, since the rig is closed from a `finally` there.
 *
 * A closed instance is recognised by what it does: it refuses a query with a cancellation, while
 * an open one answers it. (`RoomDatabase.isOpen` is not used: with the bundled driver it reports
 * `false` for an instance that still answers.)
 *
 * Every path is checked twice: with nothing shared before the rig came, and with another instance
 * in the accessor's place, which has to come out of it unharmed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CameraGpsApplication::class)
class HostAppRigTest {
    @Test
    fun `closing the rig puts the shared database back and closes the one it handed out`() {
        forEverySharedDatabaseBefore { before ->
            withClosedRig { rig ->
                val handedOut = checkNotNull(rig.database())
                assertNotSame("the rig handed out the database it found in place", before, handedOut)

                rig.close()

                assertSame(label(before), before, sharedDatabase())
                assertTrue(label(before) + "the database the rig handed out still answers", closed(handedOut))
                if (before != null) {
                    assertFalse(label(before) + "the database found in place was closed", closed(before))
                }
            }
        }
    }

    @Test
    fun `a database a rebuilt process opened is closed when the rig closes`() {
        forEverySharedDatabaseBefore { before ->
            withClosedRig { rig ->
                val firstProcess = checkNotNull(rig.database())
                rig.endProcess()
                assertNull("the accessor still knows a database after the process ended", sharedDatabase())
                assertTrue("the first process's database still answers", closed(firstProcess))

                val rebuilt = LogDatabase.getRoomDatabase(getDatabaseBuilder(rig.app))
                assertSame("the rebuilt process's database is not the one the app shares", rebuilt, rig.database())

                rig.close()

                assertSame(label(before), before, sharedDatabase())
                assertTrue(label(before) + "the rebuilt process's database still answers", closed(rebuilt))
            }
        }
    }

    @Test
    fun `a failing test gets the rebuilt database closed and the old one put back all the same`() {
        forEverySharedDatabaseBefore { before ->
            lateinit var rebuilt: LogDatabase
            val outcome = runCatching {
                val rig = HostAppRig(withDatabase = true)
                try {
                    rig.endProcess()
                    rebuilt = LogDatabase.getRoomDatabase(getDatabaseBuilder(rig.app))
                    throw AssertionError("a test that fails halfway")
                } finally {
                    rig.close()
                }
            }

            assertTrue("the test's own failure was lost", outcome.exceptionOrNull() is AssertionError)
            assertSame(label(before), before, sharedDatabase())
            assertTrue(label(before) + "the rebuilt process's database still answers", closed(rebuilt))
        }
    }

    @Test
    fun `the graphs the test built and the app's own are stopped when the rig closes`() {
        withClosedRig { rig ->
            val handedOut = checkNotNull(rig.database())
            val ownGraph = rig.ownGraph(AppServices(rig.app))
            val appGraph = rig.app.services
            val ownWork = ownGraph.scope.launch { awaitCancellation() }
            val appWork = appGraph.scope.launch { awaitCancellation() }
            assertNotSame("the test's graph is the app's own", ownGraph, appGraph)

            rig.close()

            assertTrue("the test's own graph still has work going on", ownWork.isCompleted)
            assertTrue("the app's own graph still has work going on", appWork.isCompleted)
            assertTrue("the database the rig handed out still answers", closed(handedOut))
        }
    }

    @Test
    fun `closing waits for a graph's cancellation cleanup before closing the database`() {
        withClosedRig(cancelTimeoutMs = 2_000) { rig ->
            val handedOut = checkNotNull(rig.database())
            val ownGraph = rig.ownGraph(AppServices(rig.app))
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val querySucceededInsideCleanup = AtomicBoolean(false)
            val cleanupFinished = CompletableDeferred<Unit>()
            val work = ownGraph.scope.launch(Dispatchers.Default) {
                try {
                    running.countDown()
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cleanupEntered.countDown()
                        // Hold cleanup open briefly so an unwaited close() would close the DB underneath it.
                        Thread.sleep(60)
                        handedOut.cameraDeviceDao().findDevice(ADDRESS)
                        querySucceededInsideCleanup.set(true)
                        cleanupFinished.complete(Unit)
                    }
                }
            }
            assertTrue("the coroutine never started before close", running.await(1, TimeUnit.SECONDS))

            rig.close()

            assertTrue("the graph's cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
            assertTrue("the graph's cleanup did not finish before close returned", cleanupFinished.isCompleted)
            assertTrue("the graph had not stopped before close returned", work.isCompleted)
            assertTrue("the database was closed before the graph's cancellation cleanup finished", querySucceededInsideCleanup.get())
            assertTrue("the database remained open after the graph stopped", closed(handedOut))
        }
    }

    @Test
    fun `closing waits for a service's lifecycle work before closing the database`() {
        val seam = GatedClose()
        val rig = HostAppRig(withDatabase = true, closeDatabase = seam)
        try {
            val gated = seam.install(rig)
            val querySucceeded = AtomicBoolean(false)
            LifecycleScopeWorkService.work = {
                withContext(NonCancellable) {
                    gated.cameraDeviceDao().findDevice(ADDRESS)
                    querySucceeded.set(true)
                }
            }
            seam.gate.arm()
            seam.gate.releaseAfter(250)
            seam.startService(rig)
            assertTrue("the service's query never started", seam.gate.queryEntered.await(2, TimeUnit.SECONDS))

            rig.close()

            val seen = checkNotNull(seam.observation) { "closeDatabase was never called for the gated database" }
            assertTrue("closeDatabase saw the database before the query started: $seen", seen.queryEntered)
            assertTrue("closeDatabase ran before the service query finished: $seen", seen.queryFinished)
            assertTrue("closeDatabase ran before the service job completed: $seen", seen.jobsCompleted)
            assertTrue("the service query did not succeed before the database closed", querySucceeded.get())
            assertTrue("the database remained open after the service stopped", closed(gated))
        } finally {
            seam.finish(rig)
        }
    }

    @Test
    fun `a service that outlives the cancel deadline finishes within the grace period before closing the database`() {
        val seam = GatedClose()
        val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 1, closeDatabase = seam)
        try {
            val gated = seam.install(rig)
            LifecycleScopeWorkService.work = {
                gated.cameraDeviceDao().findDevice(ADDRESS)
            }
            seam.gate.arm()
            seam.gate.releaseAfter(100)
            seam.startService(rig)
            assertTrue("the service's query never started", seam.gate.queryEntered.await(2, TimeUnit.SECONDS))

            // Read while close() is in its grace wait — the main thread's clock only moves then, and
            // the read is released at +100 ms — so that the shared slot has to be back to what it
            // was before that wait, not only once close() has returned.
            val sharedDuringGrace = AtomicReference<Any>(NotObserved)
            Handler(Looper.getMainLooper()).postDelayed({ sharedDuringGrace.set(sharedDatabase()) }, 75)

            val outcome = runCatching { rig.close() }

            val failure = outcome.exceptionOrNull()
            assertTrue("close did not report the cancel deadline failure: $failure", failure is IllegalStateException)
            assertEquals(
                "AppServices and service scopes did not finish cancelling within 1 ms",
                failure?.message,
            )
            val seen = checkNotNull(seam.observation) { "closeDatabase was never called for the gated database" }
            assertTrue("closeDatabase saw the database before the query started: $seen", seen.queryEntered)
            assertTrue("closeDatabase ran before the delayed service query finished: $seen", seen.queryFinished)
            assertTrue("closeDatabase ran before the delayed service job completed: $seen", seen.jobsCompleted)
            assertTrue("the database was not closed after the delayed service stopped", closed(gated))
            assertTrue(
                "the shared slot was not read during the grace wait",
                sharedDuringGrace.get() !== NotObserved,
            )
            assertSame(
                "the shared slot was not put back before the grace wait",
                rig.databaseSharedBefore(),
                sharedDuringGrace.get(),
            )
        } finally {
            seam.finish(rig)
        }
    }

    @Test
    fun `fallback cleanup does not close the database while a started service job has not reached its work`() {
        val seam = GatedClose()
        val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 0, serviceGraceMs = 0, closeDatabase = seam)
        val starting = CountDownLatch(1)
        val register = CountDownLatch(1)
        val gated = seam.install(rig)
        var released = false
        try {
            LifecycleScopeWorkService.work = {
                starting.countDown()
                register.await(5, TimeUnit.SECONDS)
                gated.cameraDeviceDao().findDevice(ADDRESS)
            }
            seam.gate.arm()
            seam.startService(rig)
            assertTrue("the service work body never started", starting.await(1, TimeUnit.SECONDS))

            seam.finish(rig)

            assertFalse("fallback cleanup closed the database under the started service job", closed(gated))

            // Let the service's work through and confirm the database closes normally afterwards.
            released = true
            register.countDown()
            assertTrue(
                "the service job did not finish after release",
                rig.await(2_000) { seam.work.isNotEmpty() && seam.work.all { it.isCompleted } },
            )
            runCatching { rig.close() }
            assertTrue("the database was not closed after the service stopped", closed(gated))
        } finally {
            if (!released) register.countDown()
            runCatching { rig.await(2_000) { seam.work.all { it.isCompleted } } }
            shadowOf(Looper.getMainLooper()).idle()
            LifecycleScopeWorkService.work = null
            runCatching { rig.close() }
        }
    }

    @Test
    fun `a service that outlives the grace period leaves its database open and names it in the failure`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 1)
            var rigClosed = false
            try {
                val handedOut = checkNotNull(rig.database())
                LifecycleScopeWorkService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(LifecycleScopeWorkService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))
                // Read while close() is in its grace wait — the main thread's clock only moves then —
                // so that the shared slot has to be back to what it was before that wait, not only
                // once close() has returned.
                val sharedDuringGrace = AtomicReference<Any>(NotObserved)
                Handler(Looper.getMainLooper()).postDelayed({ sharedDuringGrace.set(sharedDatabase()) }, 250)

                val outcome = runCatching { rig.close() }
                rigClosed = true

                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the grace period failure: $failure", failure is IllegalStateException)
                val message = failure?.message.orEmpty()
                assertTrue(
                    "the original cancel deadline failure is missing: $message",
                    message.startsWith("AppServices and service scopes did not finish cancelling within 1 ms"),
                )
                val databaseName = "LogDatabase@${Integer.toHexString(System.identityHashCode(handedOut))}"
                assertTrue("the failure did not say the database was left open: $message", message.contains("left 1 database instance(s) open"))
                assertTrue("the failure did not mention the grace period: $message", message.contains("did not finish within the 500 ms grace period"))
                assertTrue("the failure did not name the open database: $message", message.contains(databaseName))
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the database was closed although the service job was still running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
                assertTrue(
                    label(before) + "the shared slot was not read during the grace wait",
                    sharedDuringGrace.get() !== NotObserved,
                )
                assertSame(
                    label(before) + "the shared slot was not put back before the grace wait",
                    before,
                    sharedDuringGrace.get(),
                )
            } finally {
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                LifecycleScopeWorkService.work = null
                runCatching { rig.close() }
            }
        }
    }

    @Test
    fun `a grace wait that is cut short by a failing main task still leaves the database open and names it`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 1)
            var rigClosed = false
            val failingTask = object : Runnable {
                var ran = false
                override fun run() {
                    ran = true
                    throw IllegalStateException("injected main task failure")
                }
            }
            try {
                val handedOut = checkNotNull(rig.database())
                LifecycleScopeWorkService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(LifecycleScopeWorkService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))
                // Posted on the main thread's clock, which close() only moves while it waits: the
                // task runs in the grace wait, after the cancel deadline was missed.
                Handler(Looper.getMainLooper()).postDelayed(failingTask, 250)

                val outcome = runCatching { rig.close() }
                rigClosed = true

                assertTrue("the failing task never ran during close", failingTask.ran)
                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the grace period failure: $failure", failure is IllegalStateException)
                val message = failure?.message.orEmpty()
                assertTrue(
                    "the original cancel deadline failure is missing: $message",
                    message.startsWith("AppServices and service scopes did not finish cancelling within 1 ms"),
                )
                val databaseName = "LogDatabase@${Integer.toHexString(System.identityHashCode(handedOut))}"
                assertTrue("the failure did not say the database was left open: $message", message.contains("left 1 database instance(s) open"))
                assertTrue("the failure did not name the open database: $message", message.contains(databaseName))
                assertTrue("the failure did not say what ended the wait: $message", message.contains("injected main task failure"))
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the database was closed although the service job was still running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                Handler(Looper.getMainLooper()).removeCallbacks(failingTask)
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                LifecycleScopeWorkService.work = null
                runCatching { rig.close() }
            }
        }
    }

    @Test
    fun `a grace wait cut short by a failing main task does not run a second failing callback or lose the deadline`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 1)
            val handler = Handler(Looper.getMainLooper())
            var secondRan = false
            val second = object : Runnable {
                override fun run() {
                    secondRan = true
                    throw IllegalStateException("second main callback")
                }
            }
            val failingTask = object : Runnable {
                var ran = false
                override fun run() {
                    ran = true
                    handler.postAtFrontOfQueue(second)
                    throw IllegalStateException("injected main task failure")
                }
            }
            try {
                val handedOut = checkNotNull(rig.database())
                LifecycleScopeWorkService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(LifecycleScopeWorkService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))
                handler.postDelayed(failingTask, 250)

                val outcome = runCatching { rig.close() }

                assertTrue("the failing task never ran during close", failingTask.ran)
                assertFalse("the callback queued by the failing task ran during close", secondRan)
                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the grace period failure: $failure", failure is IllegalStateException)
                val message = failure?.message.orEmpty()
                assertTrue(
                    "the original cancel deadline failure is missing: $message",
                    message.startsWith("AppServices and service scopes did not finish cancelling within 1 ms"),
                )
                val databaseName = "LogDatabase@${Integer.toHexString(System.identityHashCode(handedOut))}"
                assertTrue("the failure did not say the database was left open: $message", message.contains("left 1 database instance(s) open"))
                assertTrue("the failure did not name the open database: $message", message.contains(databaseName))
                assertTrue("the failure did not say what ended the wait: $message", message.contains("injected main task failure"))
                assertFalse("the failure mentioned the callback that did not run: $message", message.contains("second main callback"))
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the database was closed although the service job was still running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                handler.removeCallbacks(failingTask)
                handler.removeCallbacks(second)
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                LifecycleScopeWorkService.work = null
                runCatching { rig.close() }
            }
        }
    }

    @Test
    fun `an interrupted close wait leaves a live service database open and reports the interruption`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 1)
            try {
                val handedOut = checkNotNull(rig.database())
                LifecycleScopeWorkService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(LifecycleScopeWorkService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))
                val outcome = runCatching {
                    Thread.currentThread().interrupt()
                    rig.close()
                }
                Thread.interrupted()

                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the interrupted wait: $failure", failure is IllegalStateException)
                val message = failure?.message.orEmpty()
                assertTrue("the failure did not report the interruption: $message", message.contains("InterruptedException"))
                assertTrue("the failure did not say the database was left open: $message", message.contains("left 1 database instance(s) open"))
                val databaseName = "LogDatabase@${Integer.toHexString(System.identityHashCode(handedOut))}"
                assertTrue("the failure did not name the open database: $message", message.contains(databaseName))
                assertTrue("the interruption was not the cause of the failure: ${failure?.cause}", failure?.cause is InterruptedException)
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the database was closed although the service job was still running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                Thread.interrupted()
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                LifecycleScopeWorkService.work = null
                runCatching { rig.close() }
            }
        }
    }

    @Test
    fun `a destroy failure followed by a failing cancel wait keeps a live service database open and preserves both causes`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true)
            val handler = Handler(Looper.getMainLooper())
            val failingTask = object : Runnable {
                var ran = false
                override fun run() {
                    ran = true
                    throw IllegalStateException("injected cancel wait failure")
                }
            }
            try {
                val handedOut = checkNotNull(rig.database())
                FailingDestroyLifecycleService.destroyed.set(0)
                FailingDestroyLifecycleService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(FailingDestroyLifecycleService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))
                handler.postDelayed(failingTask, 25)

                val outcome = runCatching { rig.close() }

                assertTrue("the cancel wait task never ran", failingTask.ran)
                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the destroy failure: $failure", failure is IllegalStateException)
                assertEquals("injected service destroy failure", failure?.message)
                val suppressed = failure?.suppressed?.toList().orEmpty()
                val reported = suppressed.filterIsInstance<IllegalStateException>()
                    .singleOrNull { it.message.orEmpty().contains("left 1 database instance(s) open") }
                assertTrue(
                    "the open-database diagnostic was not kept as a suppressed failure: ${suppressed.map { it.message }}",
                    reported != null,
                )
                assertFalse(
                    "the diagnostic misreported the grace period: ${reported?.message}",
                    reported?.message.orEmpty().contains("grace period"),
                )
                val reportedCause = reported?.cause
                assertTrue(
                    "the diagnostic lost the cancel wait failure as its cause: $reportedCause",
                    reportedCause is IllegalStateException && reportedCause.message == "injected cancel wait failure",
                )
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the database was closed although the service job was still running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                handler.removeCallbacks(failingTask)
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                FailingDestroyLifecycleService.work = null
                FailingDestroyLifecycleService.destroyed.set(0)
                runCatching { rig.close() }
            }
        }
    }

    /**
     * Exercises exit #15 (`else if (cancelStepFailure != null)` with `earlierFailure == null` and
     * `running.isEmpty()`): no service scopes are registered so `running` stays empty, a hanging
     * `ownGraph` cleanup keeps `await` inside its wait loop, and the default `cancelTimeoutMs`
     * (2,000 ms) guarantees `await` reaches `Thread.sleep(5)` and throws `InterruptedException`
     * directly from `cancelAndWait` before the deadline expires.
     */
    @Test
    fun `an interrupted close wait with no live service jobs closes the database and reports the interruption`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true)
            try {
                val handedOut = checkNotNull(rig.database())
                val ownGraph = rig.ownGraph(AppServices(rig.app))
                ownGraph.scope.launch(Dispatchers.Default) {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                assertTrue("the graph coroutine never started", running.await(1, TimeUnit.SECONDS))

                val outcome = runCatching {
                    Thread.currentThread().interrupt()
                    rig.close()
                }
                Thread.interrupted()

                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the interrupted cancel wait: $failure", failure is InterruptedException)
                assertTrue("the graph cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertTrue("the database was left open although no service job was running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                Thread.interrupted()
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                runCatching { rig.close() }
            }
        }
    }

    /**
     * Exercises exit #15 with an earlier failure (`earlierFailure.addSuppressed(cancelStepFailure)`
     * when `running.isEmpty()`): `FailingDestroyService` throws in `onDestroy()` without adding
     * a service scope (`running` stays empty), while a hanging `ownGraph` cleanup + default
     * `cancelTimeoutMs` (2,000 ms) + pre-interruption guarantees `cancelAndWait` throws
     * `InterruptedException` directly out of `await`'s `Thread.sleep(5)` before the deadline.
     */
    @Test
    fun `a destroy failure followed by an interrupted cancel wait with no live service jobs preserves the interruption as suppressed and closes the database`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            FailingDestroyService.destroyed.set(0)
            val rig = HostAppRig(withDatabase = true)
            try {
                val handedOut = checkNotNull(rig.database())
                rig.startService(FailingDestroyService::class.java, null)
                val ownGraph = rig.ownGraph(AppServices(rig.app))
                ownGraph.scope.launch(Dispatchers.Default) {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                assertTrue("the graph coroutine never started", running.await(1, TimeUnit.SECONDS))

                val outcome = runCatching {
                    Thread.currentThread().interrupt()
                    rig.close()
                }
                Thread.interrupted()

                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the destroy failure: $failure", failure is IllegalStateException)
                assertEquals("injected service destroy failure", failure?.message)
                assertEquals(1, FailingDestroyService.destroyed.get())
                val suppressed = failure?.suppressed?.toList().orEmpty()
                assertTrue(
                    "the interrupted cancel wait was not kept as a suppressed failure: $suppressed",
                    suppressed.any { it is InterruptedException },
                )
                assertTrue("the graph cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertTrue("the database was left open although no service job was running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                Thread.interrupted()
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                FailingDestroyService.destroyed.set(0)
                runCatching { rig.close() }
            }
        }
    }

    /**
     * Exercises `onServiceTimeout()` throwing inside `cancelAndWait`'s grace `runCatching`
     * (`CancelOutcome(failureMessage, waitFailure)`): `cancelTimeoutMs = 1` with a hanging
     * `LifecycleScopeWorkService` ensures the cancel deadline expires and enters the grace
     * `runCatching` after restoring `previousDatabase`, preserving both the original cancel
     * deadline prefix and the callback exception as `cause` while keeping the database open.
     */
    @Test
    fun `a failing service timeout callback keeps the cancel deadline, leaves the live service database open, and restores the shared slot`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            var sharedAtTimeout: Any? = NotObserved
            val rig = HostAppRig(
                withDatabase = true,
                cancelTimeoutMs = 1,
                onServiceTimeout = {
                    sharedAtTimeout = sharedDatabase()
                    throw IllegalStateException("injected service timeout failure")
                },
            )
            try {
                val handedOut = checkNotNull(rig.database())
                LifecycleScopeWorkService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(LifecycleScopeWorkService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))

                val outcome = runCatching { rig.close() }

                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the service timeout failure: $failure", failure is IllegalStateException)
                val message = failure?.message.orEmpty()
                assertTrue(
                    "the original cancel deadline failure is missing: $message",
                    message.startsWith("AppServices and service scopes did not finish cancelling within 1 ms"),
                )
                assertTrue("the failure did not say the database was left open: $message", message.contains("left 1 database instance(s) open"))
                val databaseName = "LogDatabase@${Integer.toHexString(System.identityHashCode(handedOut))}"
                assertTrue("the failure did not name the open database: $message", message.contains(databaseName))
                assertTrue("the failure did not say what ended the wait: $message", message.contains("injected service timeout failure"))
                assertFalse("the diagnostic misreported the grace period: $message", message.contains("grace period"))
                val cause = failure?.cause
                assertTrue(
                    "the service timeout failure was not kept as the cause: $cause",
                    cause is IllegalStateException && cause.message == "injected service timeout failure",
                )
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the database was closed although the service job was still running", closed(handedOut))
                assertTrue("onServiceTimeout was not invoked", sharedAtTimeout !== NotObserved)
                assertSame(label(before) + "the shared slot was not put back before onServiceTimeout", before, sharedAtTimeout)
                assertSame(label(before), before, sharedDatabase())
            } finally {
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                LifecycleScopeWorkService.work = null
                runCatching { rig.close() }
            }
        }
    }

    /**
     * Exercises `InterruptedException` thrown by `await` inside `cancelAndWait`'s grace
     * `runCatching` (`CancelOutcome(failureMessage, waitFailure)`): `cancelTimeoutMs = 1` expires
     * before the +250 ms main-thread task runs, so `interruptTask` interrupts the calling thread
     * inside the 500 ms `serviceGraceMs` wait, preserving the original 1 ms cancel deadline prefix
     * and `InterruptedException` as `cause` while keeping the live service database open.
     */
    @Test
    fun `an interruption during the grace wait keeps the cancel deadline, leaves the live service database open, and restores the shared slot`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 1)
            val handler = Handler(Looper.getMainLooper())
            val interruptTask = object : Runnable {
                var ran = false
                override fun run() {
                    ran = true
                    Thread.currentThread().interrupt()
                }
            }
            try {
                val handedOut = checkNotNull(rig.database())
                LifecycleScopeWorkService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(LifecycleScopeWorkService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))
                handler.postDelayed(interruptTask, 250)

                val outcome = runCatching { rig.close() }
                Thread.interrupted()

                assertTrue("the grace-wait interrupt task never ran during close", interruptTask.ran)
                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the interrupted grace wait: $failure", failure is IllegalStateException)
                val message = failure?.message.orEmpty()
                assertTrue(
                    "the original cancel deadline failure is missing: $message",
                    message.startsWith("AppServices and service scopes did not finish cancelling within 1 ms"),
                )
                assertTrue("the failure did not say the database was left open: $message", message.contains("left 1 database instance(s) open"))
                val databaseName = "LogDatabase@${Integer.toHexString(System.identityHashCode(handedOut))}"
                assertTrue("the failure did not name the open database: $message", message.contains(databaseName))
                assertTrue("the failure did not report the interruption: $message", message.contains("InterruptedException"))
                assertFalse("the diagnostic misreported the grace period: $message", message.contains("grace period"))
                assertTrue("the interruption was not the cause of the failure: ${failure?.cause}", failure?.cause is InterruptedException)
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the database was closed although the service job was still running", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                Thread.interrupted()
                handler.removeCallbacks(interruptTask)
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                LifecycleScopeWorkService.work = null
                runCatching { rig.close() }
            }
        }
    }

    /**
     * Exercises `cancelFailureMessage` formatting `skipped.size` and `names` across multiple
     * unclosed tracked database instances: failing `closeDatabase` during `endProcess()` leaves
     * the first instance out of `closedDatabases`, reopening creates a second tracked instance,
     * and a service hanging past the 500 ms grace period keeps both open and named in the error.
     */
    @Test
    fun `a service that outlives the grace period names all open tracked databases and reports the exact count`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val running = CountDownLatch(1)
            val cleanupEntered = CountDownLatch(1)
            val cleanupFinished = CountDownLatch(1)
            var failFirstClose = true
            val rig = HostAppRig(
                withDatabase = true,
                cancelTimeoutMs = 1,
                closeDatabase = { db ->
                    if (failFirstClose) {
                        throw IllegalStateException("injected database close failure")
                    }
                    db.close()
                },
            )
            try {
                val firstProcess = checkNotNull(rig.database())
                val endOutcome = runCatching { rig.endProcess() }
                assertTrue("endProcess swallowed the database close failure", endOutcome.exceptionOrNull() is IllegalStateException)
                assertFalse("firstProcess closed unexpectedly", closed(firstProcess))
                failFirstClose = false

                val secondProcess = LogDatabase.getRoomDatabase(getDatabaseBuilder(rig.app))
                assertNotSame("reopening after endProcess reused the first instance", firstProcess, secondProcess)
                assertSame(secondProcess, rig.database())

                LifecycleScopeWorkService.work = {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupEntered.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                            cleanupFinished.countDown()
                        }
                    }
                }
                rig.startService(LifecycleScopeWorkService::class.java, null)
                assertTrue("the service work never started", running.await(1, TimeUnit.SECONDS))

                val outcome = runCatching { rig.close() }

                val failure = outcome.exceptionOrNull()
                assertTrue("close did not report the grace period failure: $failure", failure is IllegalStateException)
                val message = failure?.message.orEmpty()
                assertTrue(
                    "the original cancel deadline failure is missing: $message",
                    message.startsWith("AppServices and service scopes did not finish cancelling within 1 ms"),
                )
                assertTrue("the failure did not report 2 open databases: $message", message.contains("left 2 database instance(s) open"))
                assertTrue("the failure did not mention the grace period: $message", message.contains("did not finish within the 500 ms grace period"))
                val firstName = "LogDatabase@${Integer.toHexString(System.identityHashCode(firstProcess))}"
                val secondName = "LogDatabase@${Integer.toHexString(System.identityHashCode(secondProcess))}"
                val listed = openDatabaseNames(message)
                assertEquals(
                    "the failure must name each open database instance exactly once: $message",
                    listOf(firstName, secondName).sorted(),
                    listed.sorted(),
                )
                assertTrue("the service cleanup never started", cleanupEntered.await(1, TimeUnit.SECONDS))
                assertFalse("the first database was closed although the service job was still running", closed(firstProcess))
                assertFalse("the second database was closed although the service job was still running", closed(secondProcess))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                failFirstClose = false
                releaseHang.countDown()
                cleanupFinished.await(2, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                LifecycleScopeWorkService.work = null
                runCatching { rig.close() }
            }
        }
    }

    @Test
    fun `endProcess waits for a graph's cancellation cleanup before closing the database`() {
        withClosedRig(cancelTimeoutMs = 2_000) { rig ->
            val firstProcess = checkNotNull(rig.database())
            val ownGraph = rig.ownGraph(AppServices(rig.app))
            val running = CountDownLatch(1)
            val querySucceededInsideCleanup = AtomicBoolean(false)
            val cleanupFinished = CompletableDeferred<Unit>()
            val work = ownGraph.scope.launch(Dispatchers.Default) {
                try {
                    running.countDown()
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        Thread.sleep(60)
                        firstProcess.cameraDeviceDao().findDevice(ADDRESS)
                        querySucceededInsideCleanup.set(true)
                        cleanupFinished.complete(Unit)
                    }
                }
            }
            assertTrue("the coroutine never started before endProcess", running.await(1, TimeUnit.SECONDS))

            rig.endProcess(ownGraph)

            assertTrue("the ending graph's cleanup did not finish before endProcess returned", cleanupFinished.isCompleted)
            assertTrue("the ending graph had not stopped before endProcess returned", work.isCompleted)
            assertTrue("the database was closed before the ending graph finished stopping", querySucceededInsideCleanup.get())
            assertTrue("the database remained open after endProcess", closed(firstProcess))
            assertNull("the database slot was not cleared by endProcess", rig.database())
        }
    }

    @Test
    fun `a graph that hangs past the deadline fails endProcess without closing or clearing the database`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 80)
            try {
                val firstProcess = checkNotNull(rig.database())
                val ownGraph = rig.ownGraph(AppServices(rig.app))
                val running = CountDownLatch(1)
                val enteredCleanup = CountDownLatch(1)
                ownGraph.scope.launch(Dispatchers.Default) {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            enteredCleanup.countDown()
                            releaseHang.await(5, TimeUnit.SECONDS)
                        }
                    }
                }
                assertTrue("the coroutine never started before endProcess", running.await(1, TimeUnit.SECONDS))

                val outcome = runCatching { rig.endProcess(ownGraph) }

                assertTrue("the hanging cleanup never started", enteredCleanup.await(1, TimeUnit.SECONDS))
                assertTrue("endProcess did not fail when the graph timed out", outcome.exceptionOrNull() is IllegalStateException)
                assertFalse("endProcess closed the database even though the graph had not stopped", closed(firstProcess))
                assertSame("endProcess cleared the database slot to simulate rebuild despite timeout", firstProcess, rig.database())
            } finally {
                releaseHang.countDown()
                rig.close()
            }
            assertSame(label(before), before, sharedDatabase())
        }
    }

    @Test
    fun `a graph that hangs past the deadline fails close while still closing the database and restoring the shared slot`() {
        forEverySharedDatabaseBefore { before ->
            val releaseHang = CountDownLatch(1)
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 80)
            lateinit var handedOut: LogDatabase
            try {
                handedOut = checkNotNull(rig.database())
                val ownGraph = rig.ownGraph(AppServices(rig.app))
                val running = CountDownLatch(1)
                ownGraph.scope.launch(Dispatchers.Default) {
                    try {
                        running.countDown()
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            releaseHang.await(5, TimeUnit.SECONDS)
                        }
                    }
                }
                assertTrue("the coroutine never started before close", running.await(1, TimeUnit.SECONDS))

                val outcome = runCatching { rig.close() }

                assertTrue("close did not fail when the graph timed out", outcome.exceptionOrNull() is IllegalStateException)
                assertTrue("the database was left open when close timed out", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                releaseHang.countDown()
                rig.close()
            }
            assertSame(label(before), before, sharedDatabase())
        }
    }

    @Test
    fun `a graph timeout does not dispatch main work posted during the final poll`() {
        val dispatchedBeforeReturn = ArrayList<Boolean>()
        for (endingProcess in listOf(false, true)) {
            val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = 0)
            val graph = rig.ownGraph(AppServices(rig.app))
            val scopeField = AppServices::class.java.getDeclaredField("scope").apply { isAccessible = true }
            val originalScope = graph.scope
            val originalJob = checkNotNull(originalScope.coroutineContext[Job])
            val handler = Handler(Looper.getMainLooper())
            var posted = false
            var dispatched = false
            val callback = Runnable { dispatched = true }
            val observingJob = object : Job by originalJob {
                override val isCompleted: Boolean
                    get() {
                        if (!posted) {
                            posted = true
                            handler.post(callback)
                            return false
                        }
                        return originalJob.isCompleted
                    }
            }
            val originalContext = originalScope.coroutineContext
            val observingScope = object : kotlinx.coroutines.CoroutineScope {
                override val coroutineContext: kotlin.coroutines.CoroutineContext =
                    object : kotlin.coroutines.CoroutineContext by originalContext {
                        @Suppress("UNCHECKED_CAST")
                        override fun <E : kotlin.coroutines.CoroutineContext.Element> get(key: kotlin.coroutines.CoroutineContext.Key<E>): E? {
                            if (key === Job) return observingJob as E
                            return originalContext[key]
                        }
                    }
            }
            try {
                scopeField.set(graph, observingScope)

                val failure = runCatching {
                    if (endingProcess) rig.endProcess(graph) else rig.close()
                }.exceptionOrNull()

                assertTrue(
                    "the probe did not post main work while polling the graph deadline (endProcess=$endingProcess)",
                    posted,
                )
                val wentOutBeforeReturn = dispatched
                dispatchedBeforeReturn += wentOutBeforeReturn
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue("the posted task did not run on an explicit idle (endProcess=$endingProcess)", dispatched)
                assertTrue(
                    "the graph timeout did not report its deadline (endProcess=$endingProcess): $failure",
                    failure is IllegalStateException,
                )
                assertEquals(
                    "AppServices scopes did not finish cancelling within 0 ms",
                    failure?.message,
                )
            } finally {
                handler.removeCallbacks(callback)
                scopeField.set(graph, originalScope)
                runCatching { rig.close() }
            }
        }
        assertEquals(
            "work posted during the final poll ran before the deadline call returned",
            listOf(false, false),
            dispatchedBeforeReturn,
        )
    }

    @Test
    fun `a resource cleanup failure still stops the rest, clears virtual overrides, restores the shared slot, and stays visible`() {
        forEverySharedDatabaseBefore { before ->
            HealthyTestService.destroyed.set(0)
            FailingDestroyService.destroyed.set(0)
            val rig = HostAppRig(withDatabase = true)
            val handedOut = checkNotNull(rig.database())
            val overrides = DebugHooks.overrides as RuntimeOverrides
            val cameras = ArrayList<String>()
            var cleanedByTest = false
            try {
                val ownGraph = rig.ownGraph(AppServices(rig.app))
                val work = ownGraph.scope.launch { awaitCancellation() }
                // Register a virtual camera and photo library on the singleton before starting the failing service.
                rig.app.services
                val mac = overrides.controller.add("Sony Alpha Test").mac
                overrides.setPhotoLibrary(
                    mac,
                    object : VirtualPhotoLibrary {
                        override val cameraName = "Sony Alpha Test"
                        override val photos = emptyList<WifiCameraPhoto>()
                        override val phaseDelayMs = 0L
                        override suspend fun image(handle: Long, preview: Boolean): ImageBitmap? = null
                    },
                )
                cameras += mac
                rig.startService(HealthyTestService::class.java, null)
                rig.startService(FailingDestroyService::class.java, null)

                val outcome = runCatching {
                    LocationSenderServiceLifecycleTest.closeRigAndClearOverrides(rig, cameras, overrides)
                }
                cleanedByTest = true

                assertTrue("the service destroy failure was swallowed", outcome.exceptionOrNull() is IllegalStateException)
                assertEquals(1, FailingDestroyService.destroyed.get())
                assertEquals("the earlier service was skipped after the later one threw", 1, HealthyTestService.destroyed.get())
                assertTrue("the graph was not stopped after service destroy failed", work.isCompleted)
                assertTrue("the database was not closed after service destroy failed", closed(handedOut))
                assertSame(label(before), before, sharedDatabase())
                assertNull("the virtual camera override was left behind", overrides.controller.find(mac))
                assertNull("the virtual photo library override was left behind", overrides.virtualPhotos(mac))
                assertTrue(cameras.isEmpty())
            } finally {
                if (!cleanedByTest) {
                    runCatching { LocationSenderServiceLifecycleTest.closeRigAndClearOverrides(rig, cameras, overrides) }
                }
            }
        }
    }

    @Test
    fun `a failing database close still closes the remaining database, restores the shared slot, and retries on a second close`() {
        forEverySharedDatabaseBefore { before ->
            var failNextClose = false
            var failedDb: LogDatabase? = null
            val rig = HostAppRig(
                withDatabase = true,
                closeDatabase = { db ->
                    if (failNextClose && failedDb == null) {
                        failedDb = db
                        throw IllegalStateException("injected database close failure")
                    }
                    db.close()
                },
            )
            var closeSucceeded = false
            try {
                val firstProcess = checkNotNull(rig.database())
                failNextClose = true
                val endOutcome = runCatching { rig.endProcess() }
                assertTrue("endProcess swallowed the database close failure", endOutcome.exceptionOrNull() is IllegalStateException)
                assertSame(firstProcess, failedDb)
                assertFalse("firstProcess closed unexpectedly", closed(firstProcess))
                assertNull("endProcess failed to clear the accessor slot", rig.database())

                val rebuilt = LogDatabase.getRoomDatabase(getDatabaseBuilder(rig.app))
                failedDb = null
                val closeOutcome = runCatching { rig.close() }
                val deferredDb = checkNotNull(failedDb)
                val otherDb = if (deferredDb === firstProcess) rebuilt else firstProcess
                assertTrue("close swallowed the database close failure", closeOutcome.exceptionOrNull() is IllegalStateException)
                assertTrue("the remaining database was skipped after the first failed to close", closed(otherDb))
                assertFalse("the failing database closed unexpectedly", closed(deferredDb))
                assertSame(label(before), before, sharedDatabase())

                failNextClose = false
                rig.close()
                closeSucceeded = true
                assertTrue("retrying close did not close the database whose earlier close threw", closed(deferredDb))
                assertSame(label(before), before, sharedDatabase())
            } finally {
                failNextClose = false
                if (!closeSucceeded) runCatching { rig.close() }
            }
        }
    }

    @Test
    fun `closing after endProcess without reopening lets a fresh rig start cleanly`() {
        forEverySharedDatabaseBefore { before ->
            withClosedRig { rig ->
                val firstProcess = checkNotNull(rig.database())
                rig.endProcess()
                assertNull(rig.database())
                assertTrue(closed(firstProcess))

                rig.close()
                assertSame(label(before), before, sharedDatabase())
            }

            withClosedRig { next ->
                val fresh = checkNotNull(next.database())
                assertNotSame(before, fresh)
                next.close()
                assertSame(label(before), before, sharedDatabase())
            }
        }
    }

    private fun withClosedRig(
        cancelTimeoutMs: Long = 2_000,
        block: (HostAppRig) -> Unit,
    ) {
        val rig = HostAppRig(withDatabase = true, cancelTimeoutMs = cancelTimeoutMs)
        try {
            block(rig)
        } finally {
            rig.close()
        }
    }

    /**
     * The closeDatabase seam of the tests that hold a service's device read at [DeviceQueryGate]:
     * it records what it saw for the gated database, with [work] the jobs responsible for the
     * held read, and closes that database only behind finished work. Other instances it closes.
     */
    private class GatedClose : (LogDatabase) -> Unit {
        val gate = DeviceQueryGate()
        val work = ArrayList<Job>()
        lateinit var gated: LogDatabase
        var observation: CloseObservation? = null
            private set
        var closed = false
            private set

        var serviceStarted = false
            private set

        /** Builds the gated database and installs it as the process-wide app database. */
        fun install(rig: HostAppRig): LogDatabase = gate.install(rig).also { gated = it }

        /**
         * Starts the work service and registers its lifecycle job on the calling (main) thread
         * before any of the service's work has run.
         */
        fun startService(rig: HostAppRig) {
            val service = rig.startService(LifecycleScopeWorkService::class.java, null)
            serviceStarted = true
            work += checkNotNull(service.lifecycleScope.coroutineContext[Job]) {
                "the started service has no lifecycle job"
            }
        }

        override fun invoke(db: LogDatabase) {
            if (db !== gated) {
                db.close()
                return
            }
            val seen = gate.observation(work)
            observation = seen
            if (seen.queryFinished && seen.jobsCompleted) {
                db.close()
                closed = true
            }
        }

        /**
         * What the `finally` of such a test does: the gate is released and the rig closed if it
         * is still open; the released read is given time to return to the main thread, so that
         * its job can end; the gated database is closed only once no job is held on it any more,
         * because closing it underneath a read is what these tests are about. A started service
         * whose job list is still empty counts as not finished: an empty list must not let the
         * database close underneath work that is in flight before it has registered.
         */
        fun finish(rig: HostAppRig) {
            try {
                gate.release()
                runCatching { rig.close() }
                val workEnded = if (!serviceStarted) {
                    true
                } else {
                    work.isNotEmpty() && (
                        work.all { it.isCompleted } ||
                            runCatching { rig.await(2_000) { work.all { it.isCompleted } } }.getOrDefault(false)
                        )
                }
                if (workEnded && !closed && ::gated.isInitialized) runCatching { gated.close() }
            } finally {
                LifecycleScopeWorkService.work = null
            }
        }
    }

    private class LifecycleScopeWorkService : LifecycleService() {
        override fun onCreate() {
            super.onCreate()
            val work = checkNotNull(work)
            lifecycleScope.launch(Dispatchers.Default) { work() }
        }

        companion object {
            var work: (suspend () -> Unit)? = null
        }
    }

    private class FailingDestroyLifecycleService : LifecycleService() {
        override fun onCreate() {
            super.onCreate()
            val work = checkNotNull(work)
            lifecycleScope.launch(Dispatchers.Default) { work() }
        }

        override fun onDestroy() {
            super.onDestroy()
            destroyed.incrementAndGet()
            throw IllegalStateException("injected service destroy failure")
        }

        companion object {
            val destroyed = AtomicInteger(0)
            var work: (suspend () -> Unit)? = null
        }
    }

    private class HealthyTestService : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
        override fun onDestroy() {
            destroyed.incrementAndGet()
        }

        companion object {
            val destroyed = AtomicInteger(0)
        }
    }

    private class FailingDestroyService : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
        override fun onDestroy() {
            destroyed.incrementAndGet()
            throw IllegalStateException("injected service destroy failure")
        }

        companion object {
            val destroyed = AtomicInteger(0)
        }
    }

    /**
     * Runs [block] with nothing in the accessor's place and then with an instance of the test's own
     * there, which is taken out and closed afterwards; whatever the accessor held before is put
     * back at the very end.
     */
    private fun forEverySharedDatabaseBefore(block: (LogDatabase?) -> Unit) {
        val heldBefore = sharedDatabase()
        try {
            setSharedDatabase(null)
            block(null)
            val foundInPlace = build()
            try {
                setSharedDatabase(foundInPlace)
                block(foundInPlace)
            } finally {
                setSharedDatabase(null)
                foundInPlace.close()
            }
        } finally {
            setSharedDatabase(heldBefore)
        }
    }

    private fun label(before: LogDatabase?): String =
        if (before == null) "(nothing shared before) " else "(a database shared before) "

    /**
     * The database instances `cancelFailureMessage` names after `open because service jobs`, in the
     * order printed and with repeats kept, so a caller can require each of them exactly once.
     */
    private fun openDatabaseNames(message: String): List<String> =
        message.substringAfter(" open because service jobs ")
            .let { Regex("LogDatabase@[0-9a-f]+").findAll(it).map(MatchResult::value).toList() }

    /** Whether [instance] refuses a query the way a closed one does. */
    private fun closed(instance: LogDatabase): Boolean =
        runCatching { runBlocking { instance.cameraDeviceDao().findDevice(ADDRESS) } }
            .exceptionOrNull() is CancellationException

    private fun build(): LogDatabase =
        getDatabaseBuilder(ApplicationProvider.getApplicationContext<CameraGpsApplication>())
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()

    private fun sharedDatabase(): LogDatabase? = sharedField.get(null) as LogDatabase?

    private fun setSharedDatabase(instance: LogDatabase?) = sharedField.set(null, instance)

    private companion object {
        const val ADDRESS = "aa:bb:cc:dd:ee:01"

        /** The app's process-wide accessor, the same field the rig stands in for. */
        val sharedField = LogDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
    }
}
