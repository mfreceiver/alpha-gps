package com.saschl.cameragps.ui.device

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sasch.cameragps.sharednew.database.LogDatabase
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.ui.pairing.PairingBondState
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceConnectionIntentRoomTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val address = "AA:BB:CC:DD:EE:11"

    @Test
    fun reassociationAndSameValueUserEnableWinAgainstOldPairingWithdrawal() = runBlocking {
        Room.inMemoryDatabaseBuilder<LogDatabase>(context)
            .setDriver(BundledSQLiteDriver())
            .build().useDatabase { database ->
                val dao = database.cameraDeviceDao()
                val committed = CompletableDeferred<Unit>()
                val returnToHandoff = CompletableDeferred<Unit>()
                val pausable = object : CameraDeviceDAO by dao {
                    override suspend fun enablePlaceholder(
                        deviceId: String, placeholderName: String, expectedVersion: Long, owner: String,
                    ): Int {
                        val changed = dao.enablePlaceholder(deviceId, placeholderName, expectedVersion, owner)
                        committed.complete(Unit)
                        returnToHandoff.await()
                        return changed
                    }
                }
                var associationId = 7
                val requests = DeviceConnectionRequests(
                    pausable, { mapOf(address to associationId) }, { PairingBondState.Bonded }, { true },
                )
                val handoff = AssociatedPairingHandoff(requests, { _, _ ->
                    error("A superseded association must not start observation")
                }, {})
                val oldPairing = async { handoff.finish(AssociatedPairingTarget(address, "Camera", 7)) }

                try {
                    committed.await()
                    val afterPairing = checkNotNull(dao.findDevice(address))
                    associationId = 8
                    val userConnect = checkNotNull(requests.request(address, DeviceConnectionSource.Connect, 8))
                    assertEquals(true, requests.commitUserIntent(userConnect, enabled = true))
                    val afterUserConnect = checkNotNull(dao.findDevice(address))

                    returnToHandoff.complete(Unit)
                    assertEquals(AssociatedPairingResult.AssociationChanged, oldPairing.await())
                    val afterWithdrawal = checkNotNull(dao.findDevice(address))
                    assertEquals(
                        listOf(true, true, true),
                        listOf(afterPairing.deviceEnabled, afterUserConnect.deviceEnabled, afterWithdrawal.deviceEnabled),
                    )
                    assertEquals(afterPairing.intentVersion + 1, afterUserConnect.intentVersion)
                    assertEquals(afterUserConnect, afterWithdrawal)
                    assertNull(afterWithdrawal.pairingIntentOwner)
                } finally {
                    returnToHandoff.complete(Unit)
                }
            }
    }

    @Test
    fun migrationAndDatabaseReopenPreserveIntentVersionAndExistingSettings() = runBlocking {
        val dir = createTempDirectory(context.cacheDir.toPath(), "intent-db-").toFile()
        val file = File(dir, "camera.db")
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL(
                    """CREATE TABLE camera_devices (
                        mac TEXT NOT NULL PRIMARY KEY, deviceEnabled INTEGER NOT NULL DEFAULT 1,
                        alwaysOnEnabled INTEGER NOT NULL, deviceName TEXT NOT NULL,
                        deviceNameIsCustom INTEGER NOT NULL DEFAULT 0,
                        remoteControlEnabled INTEGER NOT NULL DEFAULT 0
                    )""",
                )
                db.execSQL("INSERT INTO camera_devices VALUES (?, 1, 1, 'My camera', 1, 1)", arrayOf(address))
                db.execSQL("INSERT INTO camera_devices VALUES ('AA:BB:CC:DD:EE:22', 0, 0, 'Off', 0, 0)")
                db.version = 8
            }

            val oldSettings = CameraDevice(
                mac = address,
                deviceName = "My camera",
                deviceNameIsCustom = true,
                alwaysOnEnabled = true,
                remoteControlEnabled = true,
            )

            open(file).useDatabase { database ->
                val dao = database.cameraDeviceDao()
                assertEquals(oldSettings, dao.findDevice(address))
                assertFalse(checkNotNull(dao.findDevice("AA:BB:CC:DD:EE:22")).deviceEnabled)
                dao.setDeviceEnabled(address, true)
                assertEquals(0L, dao.findDevice(address)?.intentVersion)
                dao.setDeviceEnabled(address, false)
                dao.setDeviceEnabled(address, false)
                assertEquals(oldSettings.copy(deviceEnabled = false, intentVersion = 1), dao.findDevice(address))
            }

            open(file).useDatabase { database ->
                val dao = database.cameraDeviceDao()
                assertEquals(oldSettings.copy(deviceEnabled = false, intentVersion = 1), dao.findDevice(address))
                dao.setDeviceEnabled(address, true)
                dao.setDeviceEnabled(address, true)
                assertEquals(oldSettings.copy(intentVersion = 2), dao.findDevice(address))
            }
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }

    private inline fun <T> LogDatabase.useDatabase(test: (LogDatabase) -> T): T = try {
        test(this)
    } finally {
        close()
    }

    private fun open(file: File): LogDatabase =
        Room.databaseBuilder<LogDatabase>(context, file.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .build()
}
