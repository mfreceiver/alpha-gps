package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryBaselineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
    private val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!

    private fun reset() {
        check(context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE).edit().clear().commit())
        context.noBackupFilesDir.resolve("wifi_download_history.db").delete()
    }

    @Test fun boundedWritesAndLargeDirectoryUseOneIndexQuery() = runBlocking {
        reset()
        var indexQueries = 0
        val history = AndroidDownloadHistory(context, onIndexQuery = { indexQueries++ }) { it }
        history.setEnabled(true)
        history.record(identity.copy(handle = -1), 1)
        val path = context.noBackupFilesDir.resolve("wifi_download_history.db").path
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.beginTransaction()
            try {
                repeat(9_999) { db.execSQL("INSERT INTO history(digest, media_id) VALUES (?, ?)", arrayOf<Any>("seed_$it", it)) }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        val start = System.nanoTime()
        repeat(100) { history.record(identity.copy(handle = it.toLong()), it.toLong()) }
        println("HISTORY_SQLITE_100_WRITES_MS=" + (System.nanoTime() - start) / 1_000_000)
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT COUNT(*), SUM(CASE WHEN digest = 'seed_98' THEN 1 ELSE 0 END), SUM(CASE WHEN digest = 'seed_99' THEN 1 ELSE 0 END) FROM history", null).use {
                check(it.moveToFirst())
                assertEquals(10_000, it.getInt(0))
                assertEquals(0, it.getInt(1))
                assertEquals(1, it.getInt(2))
            }
        }
        val identities = (0 until 100_000).mapTo(HashSet()) { identity.copy(handle = it.toLong()) }
        val queryStart = System.nanoTime()
        val found = history.existing(identities)
        println("HISTORY_100K_QUERY_MS=" + (System.nanoTime() - queryStart) / 1_000_000)
        assertEquals(1, indexQueries)
        assertEquals((0 until 100).mapTo(HashSet()) { identity.copy(handle = it.toLong()) }, found)
        assertFalse(identity.copy(handle = -1) in history.existing(setOf(identity.copy(handle = -1))))
    }

    @Test fun cancellationDuringMatchingStopsBeforeMediaQueryAndReleasesLock() = runBlocking {
        reset()
        var mediaQueries = 0
        val history = AndroidDownloadHistory(context) { mediaQueries++; it }
        history.setEnabled(true)
        history.record(identity, 1)
        mediaQueries = 0
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val candidates = object : AbstractSet<WifiDownloadHistoryIdentity>() {
            override val size = 100_000
            override fun iterator(): Iterator<WifiDownloadHistoryIdentity> = object : Iterator<WifiDownloadHistoryIdentity> {
                var i = 0
                override fun hasNext() = i < size
                override fun next(): WifiDownloadHistoryIdentity {
                    if (i == 64) { entered.countDown(); check(resume.await(10, TimeUnit.SECONDS)) }
                    return identity.copy(handle = i++.toLong())
                }
            }
        }
        val job = async { history.existing(candidates) }
        assertTrue(withContext(Dispatchers.IO) { entered.await(10, TimeUnit.SECONDS) })
        job.cancel()
        resume.countDown()
        job.cancelAndJoin()
        assertEquals(0, mediaQueries)
        history.clear()
        assertTrue(history.existing(setOf(identity)).isEmpty())
    }
}
