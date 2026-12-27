package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaVolumeVersionRaceTest {
    private class Gallery : ContentProvider() {
        val rows = mutableMapOf<Long, Pair<Boolean, Boolean>>()
        val chunks = mutableListOf<Int>()
        var failAt = Int.MAX_VALUE
        var version: String? = "version-1"
        val volumes = mutableMapOf<Long, String>()
        val versionCalls = mutableListOf<String>()
        var afterRowRead: () -> Unit = {}
        var failedVolume: String? = null
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method != "get_version") return super.call(method, arg, extras)
            val volume = requireNotNull(extras?.getString(Intent.EXTRA_TEXT))
            versionCalls.add(volume)
            if (volume == failedVolume) error("volume unavailable")
            return Bundle().apply { putString(Intent.EXTRA_TEXT, version) }
        }
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val ids = checkNotNull(selectionArgs).map(String::toLong)
            chunks.add(ids.size)
            if (chunks.size == failAt) error("query failed")
            check(selection!!.contains("${MediaStore.MediaColumns.IS_PENDING} = 0"))
            check(selection.contains("${MediaStore.MediaColumns.IS_TRASHED} = 0"))
            val cursor = MatrixCursor(requireNotNull(projection)).apply {
                ids.filter { rows[it] == (false to false) }.forEach { addRow(arrayOf<Any>(it, volumes[it] ?: "external_primary", 1L, 1234L, "image/jpeg")) }
            }
            afterRowRead()
            return cursor
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }


    @Test fun rebuildBetweenRowAndVersionReadsCannotCreateARecordForTheReplacement() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE).edit().clear().commit()
        context.noBackupFilesDir.resolve("wifi_download_history.db").delete()
        val gallery = Gallery()
        gallery.rows[12] = false to false
        ShadowContentResolver.registerProviderInternal("media", gallery)
        val history = AndroidDownloadHistory(context, setOf("external_primary"))
        history.setEnabled(true)
        val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!
        gallery.afterRowRead = {
            gallery.rows.remove(12)
            gallery.version = "version-2"
            gallery.rows[12] = false to false
        }
        history.record(identity, 12)
        gallery.afterRowRead = {}
        assertTrue(history.existing(setOf(identity)).isEmpty(), "old media row was recorded with the new database version")
    }
}
