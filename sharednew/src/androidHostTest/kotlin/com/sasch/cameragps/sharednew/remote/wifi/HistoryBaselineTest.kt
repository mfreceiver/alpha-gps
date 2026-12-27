package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlin.test.assertEquals
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryBaselineTest {
    @Test fun measure() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE)
        val edit = prefs.edit().clear().putBoolean("enabled", true)
        repeat(10_000) { edit.putString("h_$it", "$it:$it") }
        check(edit.commit())
        context.noBackupFilesDir.resolve("wifi_download_history.db").delete()
        val history = AndroidDownloadHistory(context) { it }
        val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!
        history.record(identity.copy(handle = -1), 1) // Includes the one-time migration outside the timed interval.
        val start = System.nanoTime()
        repeat(100) { history.record(identity.copy(handle = it.toLong()), it.toLong()) }
        println("HISTORY_SQLITE_100_WRITES_MS=" + (System.nanoTime() - start) / 1_000_000)
        SQLiteDatabase.openDatabase(context.noBackupFilesDir.resolve("wifi_download_history.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*), MIN(CASE WHEN digest = '101' THEN 1 ELSE 0 END) FROM history", null).use {
                check(it.moveToFirst())
                assertEquals(10_000, it.getInt(0))
            }
            db.rawQuery("SELECT digest FROM history WHERE digest IN ('100', '101')", null).use {
                check(it.moveToFirst())
                assertEquals("101", it.getString(0))
                assertEquals(false, it.moveToNext())
            }
        }
    }
}
