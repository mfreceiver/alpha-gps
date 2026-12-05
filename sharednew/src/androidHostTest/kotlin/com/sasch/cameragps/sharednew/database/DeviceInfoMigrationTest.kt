package com.sasch.cameragps.sharednew.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeviceInfoMigrationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun upgradesVersionNineAndPreservesSavedCameraSettings() = runBlocking {
        val file = temporaryFolder.newFile("devices.db")
        val driver = BundledSQLiteDriver()
        val schema = checkNotNull(javaClass.getResourceAsStream("/${LogDatabase::class.qualifiedName}/9.json"))
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val entity = schema.getJSONArray("entities").getJSONObject(0)
        driver.open(file.absolutePath).use { connection ->
            connection.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
            val setup = schema.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) connection.execSQL(setup.getString(index))
            connection.execSQL("PRAGMA user_version = ${schema.getInt("version")}")
            connection.execSQL("INSERT INTO camera_devices VALUES ('AA:BB', 0, 1, 'My camera', 1, 1, 4, 'owner')")
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.databaseBuilder<LogDatabase>(context, file.absolutePath)
            .setDriver(driver)
            .build()
        try {
            val camera = checkNotNull(database.cameraDeviceDao().findDevice("aa:bb"))
            assertEquals(
                CameraDevice(
                    mac = "AA:BB",
                    deviceEnabled = false,
                    alwaysOnEnabled = true,
                    deviceName = "My camera",
                    deviceNameIsCustom = true,
                    remoteControlEnabled = true,
                    intentVersion = 4,
                    pairingIntentOwner = "owner",
                ),
                camera,
            )
        } finally {
            database.close()
        }
        driver.open(file.absolutePath).use { connection ->
            connection.prepare("PRAGMA user_version").use { row ->
                assertTrue(row.step())
                assertEquals(10L, row.getLong(0))
            }
        }
    }

    @Test
    fun versionEightFileKeepsSettingsAndIntentFieldsAcrossMigrateAndReopen() = runBlocking {
        val file = temporaryFolder.newFile("devices-v8.db")
        val driver = BundledSQLiteDriver()
        val schema = checkNotNull(javaClass.getResourceAsStream("/${LogDatabase::class.qualifiedName}/8.json"))
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val entity = schema.getJSONArray("entities").getJSONObject(0)
        driver.open(file.absolutePath).use { connection ->
            connection.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")))
            val setup = schema.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) connection.execSQL(setup.getString(index))
            connection.execSQL("PRAGMA user_version = ${schema.getInt("version")}")
            connection.execSQL("INSERT INTO camera_devices VALUES ('AA:BB:CC:DD:EE:11', 1, 1, 'My camera', 1, 1)")
            connection.execSQL("INSERT INTO camera_devices VALUES ('AA:BB:CC:DD:EE:22', 0, 0, 'Other camera', 0, 0)")
        }

        val saved = CameraDevice(
            mac = "AA:BB:CC:DD:EE:11",
            deviceName = "My camera",
            deviceNameIsCustom = true,
            alwaysOnEnabled = true,
            remoteControlEnabled = true,
        )
        val other = CameraDevice(mac = "AA:BB:CC:DD:EE:22", deviceEnabled = false, deviceName = "Other camera")
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun open() = Room.databaseBuilder<LogDatabase>(context, file.absolutePath)
            .setDriver(driver)
            .build()

        val migrated = open()
        try {
            val dao = migrated.cameraDeviceDao()
            assertEquals(saved, dao.findDevice("aa:bb:cc:dd:ee:11"))
            assertEquals(other, dao.findDevice("aa:bb:cc:dd:ee:22"))
            dao.setDeviceEnabled("aa:bb:cc:dd:ee:11", false)
            assertEquals(1, dao.setDeviceInfo("aa:bb:cc:dd:ee:11", "ILCE-7M4", "1.32", 1_700_000_000_000L))
        } finally {
            migrated.close()
        }

        val reopened = open()
        try {
            val dao = reopened.cameraDeviceDao()
            assertEquals(
                saved.copy(
                    deviceEnabled = false,
                    intentVersion = 1,
                    model = "ILCE-7M4",
                    firmware = "1.32",
                    deviceInfoReadAtMillis = 1_700_000_000_000L,
                ),
                dao.findDevice("aa:bb:cc:dd:ee:11"),
            )
            assertEquals(other, dao.findDevice("aa:bb:cc:dd:ee:22"))
        } finally {
            reopened.close()
        }
        driver.open(file.absolutePath).use { connection ->
            connection.prepare("PRAGMA user_version").use { row ->
                assertTrue(row.step())
                assertEquals(10L, row.getLong(0))
            }
        }
    }

    @Test
    fun updatesOnlyChangedIdentificationOnExistingCameras() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder<LogDatabase>(context)
            .setDriver(BundledSQLiteDriver())
            .build()
        try {
            val dao = database.cameraDeviceDao()
            val camera = CameraDevice(mac = "AA:BB", deviceName = "My camera", deviceNameIsCustom = true)
            dao.insertDevice(camera)

            assertEquals(0, dao.setDeviceInfo("aa:bb", null, null, 100))
            assertEquals(camera, dao.findDevice(camera.mac))
            assertEquals(1, dao.setDeviceInfo("aa:bb", "ILCE-7M4", null, 200))
            assertEquals(0, dao.setDeviceInfo(camera.mac, "ILCE-7M4", null, 300))
            val modelOnly = camera.copy(model = "ILCE-7M4", deviceInfoReadAtMillis = 200)
            assertEquals(modelOnly, dao.findDevice(camera.mac))
            assertEquals(1, dao.setDeviceInfo(camera.mac, "ILCE-7M4", "1.32", 400))
            assertEquals(modelOnly.copy(firmware = "1.32", deviceInfoReadAtMillis = 400), dao.findDevice(camera.mac))
            assertEquals(1, dao.setDeviceInfo(camera.mac, null, "1.32", 500))
            assertEquals(camera.copy(firmware = "1.32", deviceInfoReadAtMillis = 500), dao.findDevice(camera.mac))
            assertEquals(0, dao.setDeviceInfo("CC:DD", "ILCE-7M4", "1.32", 600))
            assertNull(dao.findDevice("CC:DD"))
        } finally {
            database.close()
        }
    }
}
