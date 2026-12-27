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
class HistoryResolverTest {
    private class Gallery : ContentProvider() {
        val rows = mutableMapOf<Long, Pair<Boolean, Boolean>>()
        val chunks = mutableListOf<Int>()
        var failAt = Int.MAX_VALUE
        var version: String? = "version-1"
        val volumes = mutableMapOf<Long, String>()
        val versionCalls = mutableListOf<String>()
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
            return MatrixCursor(requireNotNull(projection)).apply {
                ids.filter { rows[it] == (false to false) }.forEach { addRow(arrayOf<Any>(it, volumes[it] ?: "external_primary", 1L, 1234L, "image/jpeg")) }
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    @Test fun rebuiltVolumeWithSameRowDoesNotMatchHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE).edit().clear().commit()
        context.noBackupFilesDir.resolve("wifi_download_history.db").delete()
        val gallery = Gallery()
        gallery.rows[12] = false to false
        ShadowContentResolver.registerProviderInternal("media", gallery)
        val history = AndroidDownloadHistory(context, setOf("external_primary", "1234-5678"))
        history.setEnabled(true)
        val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!
        history.record(identity, 12)
        assertEquals(setOf(identity), history.existing(setOf(identity)))
        gallery.version = "version-2"
        assertTrue(history.existing(setOf(identity)).isEmpty())
    }

    @Test fun missingOrFailedVersionNeverMatchesAndQueriesEachActualVolumeOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE).edit().clear().commit()
        context.noBackupFilesDir.resolve("wifi_download_history.db").delete()
        val gallery = Gallery()
        gallery.rows.putAll((1L..3L).associateWith { false to false })
        gallery.volumes[3] = "1234-5678"
        ShadowContentResolver.registerProviderInternal("media", gallery)
        val history = AndroidDownloadHistory(context, setOf("external_primary", "1234-5678"))
        history.setEnabled(true)
        val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!
        val identities = (1L..3L).map { identity.copy(handle = it) }
        identities.forEachIndexed { index, item -> history.record(item, index + 1L) }
        gallery.versionCalls.clear()
        assertEquals(identities.toSet(), history.existing(identities.toSet()))
        assertEquals(setOf("external_primary", "1234-5678"), gallery.versionCalls.toSet())
        assertEquals(4, gallery.versionCalls.size)
        gallery.version = null
        gallery.versionCalls.clear()
        assertTrue(history.existing(identities.toSet()).isEmpty())
        assertEquals(2, gallery.versionCalls.size)
        gallery.version = "version-1"
        gallery.failedVolume = "external_primary"
        assertEquals(setOf(identities[2]), history.existing(identities.toSet()))
    }

    @Test fun resolverChunksAndExcludesMissingPendingTrashedAndFailedQueries() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("wifi_download_history", Context.MODE_PRIVATE).edit().clear().commit()
        context.noBackupFilesDir.resolve("wifi_download_history.db").delete()
        val gallery = Gallery()
        ShadowContentResolver.registerProviderInternal("media", gallery)
        val history = AndroidDownloadHistory(context, setOf("external_primary", "1234-5678"))
        history.setEnabled(true)
        val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
        val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!
        val identities = (0 until 503).map { identity.copy(handle = it.toLong()) }
        identities.forEachIndexed { index, item -> gallery.rows[index.toLong()] = false to false; history.record(item, index.toLong()) }
        gallery.chunks.clear()
        gallery.rows.remove(0)
        gallery.rows[1] = true to false
        gallery.rows[2] = false to true
        assertEquals(identities.drop(3).toSet(), history.existing(identities.toSet()))
        assertEquals(listOf(500, 3), gallery.chunks)
        gallery.rows.remove(3)
        assertTrue(identities[3] !in history.existing(identities.toSet()))
        gallery.chunks.clear()
        gallery.failAt = 2
        assertTrue(history.existing(identities.toSet()).isEmpty())
    }
}
