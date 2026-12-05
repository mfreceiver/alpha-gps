package com.saschl.cameragps.service

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.CameraGpsApplication
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.getDatabaseBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
            val rig = HostAppRig(withDatabase = true)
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

    @Test
    fun `a database a rebuilt process opened is closed when the rig closes`() {
        forEverySharedDatabaseBefore { before ->
            val rig = HostAppRig(withDatabase = true)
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
        val rig = HostAppRig(withDatabase = true)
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
