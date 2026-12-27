package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import android.os.Looper
import org.robolectric.shadows.ShadowContentResolver
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import org.robolectric.Shadows.shadowOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidDownloadHistoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE).also { it.edit().clear().commit(); context.noBackupFilesDir.resolve("wifi_download_history.db").delete() }
    private val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
    private val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!

    @Test fun mediaObserverReportsVolumeChangesAndUnregistersOnCancellation() = runBlocking {
        val history = AndroidDownloadHistory(context)
        val events = Channel<Long?>(Channel.UNLIMITED)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { history.mediaChanges.collect { events.send(it) } }
        withTimeout(2_000) { events.receive() }
        context.contentResolver.notifyChange(Uri.parse("content://media/external_primary/images/media/12"), null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(12L, withTimeout(2_000) { events.receive() })
        job.cancelAndJoin()
        context.contentResolver.notifyChange(Uri.parse("content://media/external_primary/images/media/12"), null)
        shadowOf(Looper.getMainLooper()).idle()
        yield()
        assertTrue(events.tryReceive().isFailure)
    }

    @Test fun observerBurstFallsBackToUnknownChange() = runBlocking {
        val history = AndroidDownloadHistory(context)
        val events = Channel<Long?>(Channel.UNLIMITED)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { history.mediaChanges.collect { events.send(it) } }
        withTimeout(2_000) { events.receive() }
        repeat(300) { id ->
            context.contentResolver.notifyChange(Uri.parse("content://media/external_primary/images/media/$id"), null)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(null, withTimeout(2_000) { events.receive() })
        job.cancelAndJoin()
    }

    @Test fun blockedMediaLookupDoesNotHoldHistoryLockAcrossClear() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        var block = false
        val history = AndroidDownloadHistory(context) { ids ->
            if (block) { started.countDown(); release.await(5, TimeUnit.SECONDS) }
            ids
        }
        history.setEnabled(true)
        history.record(identity, 12)
        block = true
        val lookup = async(Dispatchers.IO) { history.snapshot(setOf(identity)) }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            withTimeout(500) { history.clear() }
        } finally {
            release.countDown()
            lookup.await()
        }
        assertTrue(history.existing(setOf(identity)).isEmpty())
    }

    @Test fun cancelledBlockedRecordDoesNotBlockClearOrWriteBackLate() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val history = AndroidDownloadHistory(context) { ids ->
            calls.incrementAndGet()
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            ids
        }
        history.setEnabled(true)
        val record = launch(Dispatchers.IO) { history.record(identity, 12) }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            withTimeout(1_000) { record.cancelAndJoin(); history.clear() }
            withTimeout(1_000) { history.record(identity.copy(handle = 43), 13) }
            assertEquals(1, calls.get())
        } finally { release.countDown() }
        assertTrue(history.existing(setOf(identity)).isEmpty())
    }

    @Test fun revalidationWaitsForBusyQueryWithoutDiscardingValidMarkers() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        var block = false
        val history = AndroidDownloadHistory(context) { ids ->
            if (block) { started.countDown(); release.await(5, TimeUnit.SECONDS) }
            ids
        }
        history.setEnabled(true)
        history.record(identity, 12)
        val records = history.snapshot(setOf(identity))
        block = true
        val first = async(Dispatchers.IO) { history.snapshot(setOf(identity)) }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val second = async(Dispatchers.IO) { history.revalidate(records) }
            kotlinx.coroutines.delay(350)
            assertFalse(second.isCompleted)
            release.countDown()
            assertEquals(setOf(identity), withTimeout(2_000) { second.await() })
            first.await()
        } finally { release.countDown() }
        Unit
    }

    @Test fun revalidationUsesVerifiedIdsWithoutScanningHistory() = runBlocking {
        var scans = 0
        val lookups = mutableListOf<Set<Long>>()
        val present = mutableSetOf(12L, 13L)
        val history = AndroidDownloadHistory(context, { scans++ }) { ids ->
            lookups += ids
            ids intersect present
        }
        history.setEnabled(false)
        history.setEnabled(true)
        val second = identity.copy(handle = 43)
        history.record(identity, 12)
        history.record(second, 13)
        val snapshot = history.snapshot(setOf(identity, second))
        assertEquals(1, scans)
        lookups.clear()
        present.remove(12)
        assertTrue(history.revalidate(snapshot.filterKeys { it == identity }).isEmpty())
        assertEquals(listOf(setOf(12L)), lookups)
        assertEquals(1, scans)
        history.setEnabled(false)
    }

    @Test fun realMediaStoreLookupBatchesCandidatesOffMainThread() = runBlocking {
        val selections = mutableListOf<List<String>>()
        val present = mutableSetOf(12L, 13L)
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
                if (method == "get_version") Bundle().apply { putString(Intent.EXTRA_TEXT, "test-version") }
                else super.call(method, arg, extras)
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                assertTrue(Looper.myLooper() != Looper.getMainLooper())
                selections += requireNotNull(selectionArgs).toList()
                return MatrixCursor(requireNotNull(projection)).apply {
                    requireNotNull(selectionArgs).map(String::toLong).filter { it in present }.forEach { id ->
                        addRow(arrayOf<Any>(id, "external_primary", 1L, 1234L, "image/jpeg"))
                    }
                }
            }
        }
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val history = AndroidDownloadHistory(context)
        history.setEnabled(false)
        history.setEnabled(true)
        val second = identity.copy(handle = 43)
        history.record(identity, 12)
        history.record(second, 13)
        present.remove(13L)
        selections.clear()
        assertEquals(setOf(identity), history.existing(setOf(identity, second)))
        assertEquals(setOf("12", "13"), selections.single().toSet())
        history.setEnabled(false)
    }

    @Test fun reusedMediaIdMustNotRestoreOldHistory() = runBlocking {
        var generation = 10L
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
                if (method == "get_version") Bundle().apply { putString(Intent.EXTRA_TEXT, "test-version") }
                else super.call(method, arg, extras)
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                val columns = requireNotNull(projection)
                return MatrixCursor(columns).apply {
                    addRow(columns.map<String, Any?> { column -> when (column) {
                        MediaStore.MediaColumns._ID -> 12L
                        MediaStore.MediaColumns.GENERATION_ADDED -> generation
                        MediaStore.MediaColumns.VOLUME_NAME -> "external_primary"
                        MediaStore.MediaColumns.SIZE -> 1234L
                        MediaStore.MediaColumns.MIME_TYPE -> "image/jpeg"
                        else -> null
                    } }.toTypedArray())
                }
            }
        }
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val history = AndroidDownloadHistory(context)
        history.setEnabled(true)
        history.record(identity, 12)
        assertEquals(setOf(identity), history.existing(setOf(identity)))
        generation++
        assertTrue(history.existing(setOf(identity)).isEmpty())
    }

    @Test fun disabledByDefaultPersistsOnlyDigestAndIdAndClearDoesNotDeletePhotos() = runBlocking {
        var queries = 0
        val history = AndroidDownloadHistory(context) { ids -> queries++; ids }
        assertFalse(history.enabled.value)
        history.record(identity, 12)
        assertTrue(history.existing(setOf(identity)).isEmpty())
        history.setEnabled(true)
        history.record(identity, 12)
        assertEquals(setOf(identity), history.existing(setOf(identity)))
        assertEquals(2, queries)
        val dbFile = context.noBackupFilesDir.resolve("wifi_download_history.db")
        assertTrue(dbFile.isFile)
        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT digest, media_id FROM history", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.getString(0).matches(Regex("[0-9a-f]{64}")))
                assertEquals(12L, cursor.getLong(1))
                assertFalse(cursor.moveToNext())
            }
        }
        val contents = prefs.all.toString()
        assertFalse(contents.contains("DSC0001"))
        assertFalse(contents.contains("CAMERA"))
        val reopened = AndroidDownloadHistory(context) { it }
        assertTrue(reopened.enabled.value)
        assertEquals(setOf(identity), reopened.existing(setOf(identity)))
        val beforeClear = reopened.revision.value
        reopened.clear()
        assertEquals(beforeClear + 1, reopened.revision.value)
        assertTrue(reopened.existing(setOf(identity)).isEmpty())
    }

    @Test fun staleDownloadCannotRestoreHistoryAfterClearOrDisable() = runBlocking {
        val history = AndroidDownloadHistory(context) { it }
        history.setEnabled(true)
        val beforeClear = history.revision.value
        history.clear()
        history.record(identity, 12, beforeClear)
        assertTrue(history.existing(setOf(identity)).isEmpty())
        val beforeDisable = history.revision.value
        history.setEnabled(false)
        history.setEnabled(true)
        history.record(identity, 12, beforeDisable)
        assertTrue(history.existing(setOf(identity)).isEmpty())
        history.record(identity, 12, history.revision.value)
        assertEquals(setOf(identity), history.existing(setOf(identity)))
    }

    @Test fun failedPreferenceCommitStillInvalidatesRecordsAlreadyDeleted() = runBlocking {
        val original = AndroidDownloadHistory(context) { it }
        original.setEnabled(true)
        original.record(identity, 12)
        val failingContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val actual = super.getSharedPreferences(name, mode)
                return object : SharedPreferences by actual {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = actual.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                                editor.putBoolean(key, value)
                                return this
                            }
                            override fun commit(): Boolean { editor.commit(); return false }
                        }
                    }
                }
            }
        }
        val history = AndroidDownloadHistory(failingContext) { it }
        val before = history.revision.value
        assertFailsWith<IllegalStateException> { history.setEnabled(false) }
        assertEquals(before + 1, history.revision.value)
        assertTrue(history.existing(setOf(identity)).isEmpty())
    }

    @Test fun missingAndFailedLookupNeverMarksSavedAndDisablingClearsHistory() = runBlocking {
        var fail = false
        val history = AndroidDownloadHistory(context) { ids -> if (fail) error("query") else ids - 12L }
        history.setEnabled(true)
        history.record(identity, 12)
        assertTrue(history.existing(setOf(identity)).isEmpty())
        fail = true
        assertTrue(history.existing(setOf(identity)).isEmpty())
        val beforeDisable = history.revision.value
        history.setEnabled(false)
        assertEquals(beforeDisable + 1, history.revision.value)
        history.setEnabled(true)
        assertTrue(history.existing(setOf(identity)).isEmpty())
    }
}
