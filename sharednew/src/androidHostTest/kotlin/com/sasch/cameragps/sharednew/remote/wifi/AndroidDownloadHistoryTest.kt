package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidDownloadHistoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE).also { it.edit().clear().commit(); context.noBackupFilesDir.resolve("wifi_download_history.db").delete() }
    private val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
    private val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!

    @Test fun realMediaStoreLookupBatchesCandidatesOffMainThread() = runBlocking {
        val selections = mutableListOf<List<String>>()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri): String? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                assertTrue(Looper.myLooper() != Looper.getMainLooper())
                selections += requireNotNull(selectionArgs).toList()
                return MatrixCursor(arrayOf(MediaStore.MediaColumns._ID)).apply { addRow(arrayOf(12L)) }
            }
        }
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val history = AndroidDownloadHistory(context)
        history.setEnabled(false)
        history.setEnabled(true)
        val second = identity.copy(handle = 43)
        history.record(identity, 12)
        history.record(second, 13)
        assertEquals(setOf(identity), history.existing(setOf(identity, second)))
        assertEquals(setOf("12", "13"), selections.single().toSet())
        history.setEnabled(false)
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
        assertEquals(1, queries)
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
    @Test fun legacyRecordsMigrateOnceAndClearRemovesThem() = runBlocking {
        val history = AndroidDownloadHistory(context) { it }
        history.setEnabled(true)
        history.record(identity, 12)
        val path = context.noBackupFilesDir.resolve("wifi_download_history.db").path
        val digest = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT digest FROM history", null).use { check(it.moveToFirst()); it.getString(0) }
        }
        history.clear()
        check(prefs.edit().putString("h_$digest", "1:12").commit())
        val migrated = AndroidDownloadHistory(context) { it }
        assertEquals(setOf(identity), migrated.existing(setOf(identity)))
        assertFalse(prefs.contains("h_$digest"))
        migrated.clear()
        assertTrue(AndroidDownloadHistory(context) { it }.existing(setOf(identity)).isEmpty())
    }

}
