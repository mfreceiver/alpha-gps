package com.saschl.cameragps.ui.device

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device twin of the Robolectric `DeviceInfoMigrationTest`: a database written with the version 9
 * schema (the statements of `sharednew/schemas/…/LogDatabase/9.json`, quoted below because a schema
 * file is not packaged) is opened by the version 10 database on the bundled SQLite driver Android
 * runs, and the saved camera keeps its settings while gaining the identification columns.
 */
@RunWith(AndroidJUnit4::class)
class DeviceInfoMigrationRoomTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun upgradesVersionNineAndKeepsSavedCameras() = runBlocking<Unit> {
        val file = File(context.cacheDir, "devices-version-9.db")
        file.delete()
        val driver = BundledSQLiteDriver()
        driver.open(file.absolutePath).use { connection ->
            connection.execSQL(VERSION_9_CAMERA_DEVICES)
            connection.execSQL(VERSION_9_MASTER_TABLE)
            connection.execSQL(VERSION_9_IDENTITY)
            connection.execSQL("PRAGMA user_version = 9")
            connection.execSQL("INSERT INTO camera_devices VALUES ('AA:BB', 0, 1, 'My camera', 1, 1, 4, 'owner')")
        }

        val database = Room.databaseBuilder<LogDatabase>(context, file.absolutePath)
            .setDriver(driver)
            .build()
        val saved = CameraDevice(
            mac = "AA:BB",
            deviceEnabled = false,
            alwaysOnEnabled = true,
            deviceName = "My camera",
            deviceNameIsCustom = true,
            remoteControlEnabled = true,
            intentVersion = 4,
            pairingIntentOwner = "owner",
        )
        try {
            val dao = database.cameraDeviceDao()
            assertEquals(saved, dao.findDevice("aa:bb"))

            assertEquals(1, dao.setDeviceInfo(saved.mac, "ILCE-7M4", "1.32", 1_000L))
            assertEquals(saved.copy(model = "ILCE-7M4", firmware = "1.32", deviceInfoReadAtMillis = 1_000L), dao.findDevice(saved.mac))
        } finally {
            database.close()
        }
        driver.open(file.absolutePath).use { connection ->
            connection.prepare("PRAGMA user_version").use { row ->
                assertTrue(row.step())
                assertEquals(10L, row.getLong(0))
            }
        }
        file.delete()
    }

    private companion object {
        const val VERSION_9_CAMERA_DEVICES =
            "CREATE TABLE IF NOT EXISTS `camera_devices` (`mac` TEXT NOT NULL, " +
                "`deviceEnabled` INTEGER NOT NULL DEFAULT 1, `alwaysOnEnabled` INTEGER NOT NULL, " +
                "`deviceName` TEXT NOT NULL, `deviceNameIsCustom` INTEGER NOT NULL DEFAULT 0, " +
                "`remoteControlEnabled` INTEGER NOT NULL DEFAULT 0, `intentVersion` INTEGER NOT NULL DEFAULT 0, " +
                "`pairingIntentOwner` TEXT, PRIMARY KEY(`mac`))"
        const val VERSION_9_MASTER_TABLE =
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"
        const val VERSION_9_IDENTITY =
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'aaa85c67ccaba0c8f6ebdc1b3ac1584c')"
    }
}
