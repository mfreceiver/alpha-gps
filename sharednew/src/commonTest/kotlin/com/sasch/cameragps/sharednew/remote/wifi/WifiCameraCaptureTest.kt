package com.sasch.cameragps.sharednew.remote.wifi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WifiCameraCaptureTest {
    private fun photo(handle: Long, mime: String, captureId: String? = null) =
        WifiCameraPhoto(handle, "DSC00001.${if (mime == "image/x-sony-arw") "ARW" else "JPG"}",
            1024, mime, "2026-09-23T12:00:00", captureId = captureId)

    @Test
    fun previewIndexUsesFirstMatchAndOnlyItsPublishedPage() {
        val first = photo(42, "image/jpeg", "first")
        val second = photo(42, "image/jpeg", "second")
        val photos = listOf(first, second)
        val captures = groupCameraPhotos(photos)
        val index = PreviewCaptureIndex("CAMERA", 2, 3, "day", photos, captures)
        val browser = WifiPhotoBrowserState(browserGeneration = 2, pageRevision = 3,
            dateKey = "day", photos = photos)
        assertEquals(captures.first(), index.find(42))
        assertEquals(null, index.find(999))
        assertTrue(index.matches("CAMERA", browser))
        assertFalse(index.matches("OTHER", browser))
        assertFalse(index.matches("CAMERA", browser.copy(browserGeneration = 4)))
        assertFalse(index.matches("CAMERA", browser.copy(pageRevision = 4)))
        assertFalse(index.matches("CAMERA", browser.copy(dateKey = "other")))
        assertFalse(index.matches("CAMERA", browser.copy(photos = photos.toList())))
    }

    @Test
    fun groupsByCameraIdentityAndPrefersJpegOrHeifOverRawRegardlessOfFileOrder() {
        val heif = photo(1, "image/heif", "content:1:42")
        val raw = photo(2, "image/x-sony-arw", "content:1:42")
        val jpeg = photo(3, "image/jpeg", "content:1:43")
        val otherRaw = photo(4, "image/x-sony-arw", "content:1:43")
        val otherCard = photo(5, "image/jpeg", "content:2:42")
        val groups = groupCameraPhotos(listOf(heif, raw, jpeg, otherRaw, otherCard))
        assertEquals(3, groups.size)
        assertEquals(listOf(heif, raw), groups[0].files)
        assertEquals(heif, groups[0].preview)
        assertEquals(raw, groups[0].thumbnail)
        assertEquals(listOf(heif, raw), groups[0].previewCandidates)
        assertEquals(jpeg, groups[1].preview)
        assertEquals(otherRaw, groups[1].thumbnail)
        assertEquals(otherCard, groups[2].preview)
        assertEquals(otherCard, groups[2].thumbnail)
        assertEquals(heif, WifiCameraCapture("one", listOf(raw, heif)).preview)
        assertEquals(jpeg, WifiCameraCapture("two", listOf(otherRaw, jpeg)).preview)
        assertEquals(jpeg, WifiCameraCapture("all", listOf(raw, heif, jpeg)).preview)
    }

    @Test
    fun rawOnlyCaptureKeepsItsCameraPreview() {
        val raw = photo(1, "image/x-sony-arw", "raw-only")
        val capture = groupCameraPhotos(listOf(raw)).single()
        assertEquals(raw, capture.preview)
        assertEquals(raw, capture.thumbnail)
    }

    @Test
    fun matchingNamesWithoutCaptureIdentityStaySeparate() {
        assertEquals(2, groupCameraPhotos(listOf(photo(1, "image/jpeg"), photo(2, "image/x-sony-arw"))).size)
    }
}
