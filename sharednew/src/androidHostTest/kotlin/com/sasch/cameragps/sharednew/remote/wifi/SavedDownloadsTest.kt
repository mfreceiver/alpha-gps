package com.sasch.cameragps.sharednew.remote.wifi

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SavedDownloadsTest {
    @Test
    fun snapshotsRemainUnchangedAndDeduplicateBothFormats() {
        var saved: Set<WifiPhotoDownload> = emptySet()
        val first = WifiPhotoDownload(42)
        saved = saved.withSavedDownload(first)
        val snapshot = saved
        repeat(5000) { saved = saved.withSavedDownload(WifiPhotoDownload(it.toLong())) }
        saved = saved.withSavedDownload(WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg))
        assertEquals(setOf(first), snapshot)
        assertEquals(5001, saved.size)
        assertSame(saved, saved.withSavedDownload(first))
        assertTrue(WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg) in saved)
        assertFalse(WifiPhotoDownload(-1) in saved)
        assertEquals(saved.toList().toSet(), saved)
    }

    @Test
    fun variedInsertOrderMatchesStandardSet() {
        val values = (0 until 4000).map { WifiPhotoDownload((it % 2000).toLong(),
            if (it < 2000) WifiPhotoDownloadFormat.Original else WifiPhotoDownloadFormat.Jpeg) }
            .shuffled(kotlin.random.Random(149))
        var saved: Set<WifiPhotoDownload> = emptySet()
        values.forEach { saved = saved.withSavedDownload(it) }
        assertEquals(values.toSet(), saved)
        assertEquals(values.toSet(), saved.toList().toSet())
    }

    @Test
    fun compareAllocatedBytesForSameSyntheticDownloads() {
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        bean.isThreadAllocatedMemoryEnabled = true
        val values = (0 until 5000).map { WifiPhotoDownload(it.toLong()) }
        fun measure(persistent: Boolean): Long {
            var saved: Set<WifiPhotoDownload> = emptySet()
            val before = bean.getThreadAllocatedBytes(Thread.currentThread().id)
            values.forEach { saved = if (persistent) saved.withSavedDownload(it) else saved + it }
            val bytes = bean.getThreadAllocatedBytes(Thread.currentThread().id) - before
            assertEquals(values.size, saved.size)
            return bytes
        }
        measure(true)
        measure(false)
        val old = measure(false)
        val updated = measure(true)
        println("saved downloads 5000: copy=$old bytes persistent=$updated bytes")
        assertTrue(updated < old, "persistent=$updated copy=$old")
    }
}
