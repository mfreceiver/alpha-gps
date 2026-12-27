package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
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
