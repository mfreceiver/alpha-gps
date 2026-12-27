package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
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
    private val prefs = context.getSharedPreferences("history-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
    private val photo = WifiCameraPhoto(42, "DSC0001.JPG", 1234, "image/jpeg", "2026-12-27T10:00:00")
    private val identity = downloadHistoryIdentity("camera", listOf(1), 1, photo, 100, 101, WifiPhotoDownloadFormat.Original)!!

    @Test fun disabledByDefaultPersistsOnlyDigestAndIdAndClearDoesNotDeletePhotos() = runBlocking {
        var queries = 0
        val history = AndroidDownloadHistory(prefs) { ids -> queries++; ids }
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
        val reopened = AndroidDownloadHistory(prefs) { it }
        assertTrue(reopened.enabled.value)
        assertEquals(setOf(identity), reopened.existing(setOf(identity)))
        val beforeClear = reopened.revision.value
        reopened.clear()
        assertEquals(beforeClear + 1, reopened.revision.value)
        assertTrue(reopened.existing(setOf(identity)).isEmpty())
    }

    @Test fun missingAndFailedLookupNeverMarksSavedAndDisablingClearsHistory() = runBlocking {
        var fail = false
        val history = AndroidDownloadHistory(prefs) { ids -> if (fail) error("query") else ids - 12L }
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
