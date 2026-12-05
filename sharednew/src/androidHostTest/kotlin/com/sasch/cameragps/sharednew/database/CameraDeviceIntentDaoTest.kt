package com.sasch.cameragps.sharednew.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs the connection-intent SQL of [CameraDeviceDAO] against a real in-memory Room
 * database instead of a hand-written fake. Every call uses the lowercase spelling of
 * the stored address, a second camera with no column left at its default sits next to
 * the target, and each step compares the whole table, so a dropped WHERE term, a lost
 * version check or an update that leaks to the neighbour shows up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CameraDeviceIntentDaoTest {
    @Test
    fun repeatUserIntent() = withDatabase { dao ->
        dao.insertDevice(userCamera(enabled = true, version = 0))
        dao.insertDevice(NEIGHBOUR)

        dao.setDeviceEnabled(ADDRESS, true)
        assertTable(dao, "same value as the committed intent", userCamera(enabled = true, version = 0), NEIGHBOUR)
        dao.setDeviceEnabled(ADDRESS, false)
        assertTable(dao, "value changes to disabled", userCamera(enabled = false, version = 1), NEIGHBOUR)
        dao.setDeviceEnabled(ADDRESS, false)
        assertTable(dao, "same value repeated", userCamera(enabled = false, version = 1), NEIGHBOUR)
        dao.setDeviceEnabled(ADDRESS, true)
        assertTable(dao, "value changes back to enabled", userCamera(enabled = true, version = 2), NEIGHBOUR)
        dao.setDeviceEnabled(ADDRESS, true)
        assertTable(dao, "same value once more", userCamera(enabled = true, version = 2), NEIGHBOUR)
    }

    @Test
    fun pairedTakeover() = withDatabase { dao ->
        val owned = placeholder(version = 5).copy(deviceEnabled = true)
        dao.insertDevice(owned)
        dao.insertDevice(NEIGHBOUR)

        dao.setDeviceEnabled(ADDRESS, true)
        val takenOver = owned.copy(intentVersion = 6, pairingIntentOwner = null)
        assertTable(dao, "user commits the value the pairing already set", takenOver, NEIGHBOUR)

        assertEquals(0, dao.withdrawPlaceholder(ADDRESS, 5, OWNER), "old pairing withdraws with the version it knew")
        assertTable(dao, "old pairing withdraws with the version it knew", takenOver, NEIGHBOUR)
        assertEquals(0, dao.withdrawPlaceholder(ADDRESS, 6, OWNER), "old pairing withdraws with the current version")
        assertTable(dao, "old pairing withdraws with the current version", takenOver, NEIGHBOUR)
    }

    @Test
    fun staleVersion() = withDatabase { dao ->
        val written = placeholder(version = 4)
        dao.insertDevice(written)
        dao.insertDevice(NEIGHBOUR)

        assertEquals(0, dao.enablePlaceholder(ADDRESS, PLACEHOLDER_NAME, 3, OWNER), "version below the stored one")
        assertTable(dao, "version below the stored one", written, NEIGHBOUR)
        assertEquals(0, dao.enablePlaceholder(ADDRESS, PLACEHOLDER_NAME, 5, OWNER), "version above the stored one")
        assertTable(dao, "version above the stored one", written, NEIGHBOUR)
        assertEquals(0, dao.enablePlaceholder(ADDRESS, PLACEHOLDER_NAME, 4, "pairing-B"), "other owner")
        assertTable(dao, "other owner", written, NEIGHBOUR)
        assertEquals(0, dao.enablePlaceholder(ADDRESS, "Other placeholder", 4, OWNER), "other placeholder name")
        assertTable(dao, "other placeholder name", written, NEIGHBOUR)

        assertEquals(1, dao.enablePlaceholder(ADDRESS, PLACEHOLDER_NAME, 4, OWNER), "matching owner, name and version")
        val enabled = written.copy(deviceEnabled = true, intentVersion = 5)
        assertTable(dao, "matching owner, name and version", enabled, NEIGHBOUR)
        assertEquals(0, dao.enablePlaceholder(ADDRESS, PLACEHOLDER_NAME, 4, OWNER), "version 4 committed a second time")
        assertTable(dao, "version 4 committed a second time", enabled, NEIGHBOUR)
    }

    @Test
    fun withdraw() = withDatabase { dao ->
        val enabled = placeholder(version = 7).copy(deviceEnabled = true)
        dao.insertDevice(enabled)
        dao.insertDevice(NEIGHBOUR)

        assertEquals(0, dao.withdrawPlaceholder(ADDRESS, 7, "pairing-B"), "other owner")
        assertTable(dao, "other owner", enabled, NEIGHBOUR)
        assertEquals(0, dao.withdrawPlaceholder(ADDRESS, 6, OWNER), "version below the stored one")
        assertTable(dao, "version below the stored one", enabled, NEIGHBOUR)
        assertEquals(0, dao.withdrawPlaceholder(ADDRESS, 8, OWNER), "version above the stored one")
        assertTable(dao, "version above the stored one", enabled, NEIGHBOUR)

        assertEquals(1, dao.withdrawPlaceholder(ADDRESS, 7, OWNER), "matching owner and version")
        assertTable(dao, "matching owner and version", placeholder(version = 8, owner = null), NEIGHBOUR)
    }

    @Test
    fun clear() {
        withDatabase { dao ->
            val written = placeholder(version = 2)
            dao.insertDevice(written)
            dao.insertDevice(NEIGHBOUR)

            assertEquals(0, dao.clearDisabledPlaceholder(ADDRESS, "pairing-B"), "other owner")
            assertTable(dao, "other owner", written, NEIGHBOUR)
        }
        withDatabase { dao ->
            val enabled = placeholder(version = 2).copy(deviceEnabled = true)
            dao.insertDevice(enabled)
            dao.insertDevice(NEIGHBOUR)

            assertEquals(0, dao.clearDisabledPlaceholder(ADDRESS, OWNER), "placeholder that got enabled")
            assertTable(dao, "placeholder that got enabled", enabled, NEIGHBOUR)
        }
        withDatabase { dao ->
            dao.insertDevice(placeholder(version = 2))
            dao.insertDevice(NEIGHBOUR)

            assertEquals(1, dao.clearDisabledPlaceholder(ADDRESS, OWNER), "disabled placeholder")
            assertTable(
                dao,
                "disabled placeholder",
                placeholder(version = 2, owner = null),
                NEIGHBOUR,
            )
        }
    }

    @Test
    fun intentRowGuards() {
        val guarded = listOf(
            "placeholder already enabled" to placeholder(version = 4).copy(deviceEnabled = true),
            "placeholder renamed by the user" to placeholder(version = 4).copy(deviceNameIsCustom = true),
            "placeholder marked always on" to placeholder(version = 4).copy(alwaysOnEnabled = true),
        )
        for ((label, row) in guarded) {
            withDatabase { dao ->
                dao.insertDevice(row)
                dao.insertDevice(NEIGHBOUR)

                assertEquals(0, dao.enablePlaceholder(ADDRESS, PLACEHOLDER_NAME, 4, OWNER), label)
                assertTable(dao, label, row, NEIGHBOUR)
            }
        }
        withDatabase { dao ->
            dao.insertDevice(placeholder(version = 4))
            dao.insertDevice(NEIGHBOUR)

            assertEquals(0, dao.withdrawPlaceholder(ADDRESS, 4, OWNER), "placeholder that was never enabled")
            assertTable(dao, "placeholder that was never enabled", placeholder(version = 4), NEIGHBOUR)
        }
    }

    private fun withDatabase(test: suspend (CameraDeviceDAO) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder<LogDatabase>(context)
            .setDriver(BundledSQLiteDriver())
            .build()
        try {
            runBlocking { test(database.cameraDeviceDao()) }
        } finally {
            database.close()
        }
    }

    private suspend fun assertTable(dao: CameraDeviceDAO, label: String, vararg expected: CameraDevice) {
        val wanted = expected.toSet()
        val actual = dao.getAllCameraDevices().toSet()
        assertTrue(
            actual == wanted,
            "$label: whole camera_devices table; missing=${wanted - actual}, unexpected=${actual - wanted}",
        )
    }

    private companion object {
        const val TARGET = "AA:BB:CC:DD:EE:11"

        /** Every call under test uses this lowercase spelling of [TARGET]. */
        const val ADDRESS = "aa:bb:cc:dd:ee:11"

        const val OWNER = "pairing-A"
        const val PLACEHOLDER_NAME = "AlphaGPS placeholder"

        /** Column values for the target row that no call under test is expected to touch. */
        const val FIXTURE_MODEL = "ILCE-7M4"
        const val FIXTURE_FIRMWARE = "1.00"
        const val FIXTURE_READ_AT = 1_700_000_000_000L

        /**
         * A saved camera whose enabled bit carries the user intent. The columns no call under test
         * touches hold fixture values rather than entity defaults, so a call that rewrote them
         * would change the expected rows too. `deviceNameIsCustom` and `alwaysOnEnabled` stay off:
         * the row guards set them to mark a protected row.
         */
        fun userCamera(enabled: Boolean, version: Long) = CameraDevice(
            mac = TARGET,
            deviceEnabled = enabled,
            remoteControlEnabled = true,
            intentVersion = version,
            model = FIXTURE_MODEL,
            firmware = FIXTURE_FIRMWARE,
            deviceInfoReadAtMillis = FIXTURE_READ_AT,
        )

        /** The row a pairing writes before it conditionally enables it. */
        fun placeholder(version: Long, owner: String? = OWNER) = CameraDevice(
            mac = TARGET,
            deviceEnabled = false,
            deviceName = PLACEHOLDER_NAME,
            remoteControlEnabled = true,
            intentVersion = version,
            pairingIntentOwner = owner,
            model = FIXTURE_MODEL,
            firmware = FIXTURE_FIRMWARE,
            deviceInfoReadAtMillis = FIXTURE_READ_AT,
        )

        /** Second camera with no column left at its default; it must never change. */
        val NEIGHBOUR = CameraDevice(
            mac = "AA:BB:CC:DD:EE:22",
            deviceEnabled = false,
            alwaysOnEnabled = true,
            deviceName = "Neighbour camera",
            deviceNameIsCustom = true,
            remoteControlEnabled = true,
            intentVersion = 9,
            pairingIntentOwner = "pairing-B",
            model = "ILCE-7M4",
            firmware = "1.32",
            deviceInfoReadAtMillis = 1_700_000_000_000L,
        )
    }
}
