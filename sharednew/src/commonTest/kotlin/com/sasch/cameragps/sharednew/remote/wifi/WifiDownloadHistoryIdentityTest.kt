package com.sasch.cameragps.sharednew.remote.wifi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class WifiDownloadHistoryIdentityTest {
    private val photo = WifiCameraPhoto(42, "DSC0001.ARW", 1234, "image/x-sony-arw", "2026-12-27T10:00:00")
    private val card = listOf(1.toByte(), 2.toByte())

    private fun identity(
        camera: String = "CAMERA",
        media: List<Byte> = card,
        slot: Int = 1,
        file: WifiCameraPhoto = photo,
        created: Long = 100,
        modified: Long = 101,
        format: WifiPhotoDownloadFormat = WifiPhotoDownloadFormat.Original,
    ) = downloadHistoryIdentity(camera, media, slot, file, created, modified, format)

    @Test fun catalogHistoryKeysUseCardEvidenceAndFileFormat() {
        val file = SonyContentFile(photo.copy(mimeType = "image/heif"), 100, 101)
        val identities = catalogDownloadIdentities("camera", card, 1, listOf(file))
        assertEquals(setOf(WifiPhotoDownload(42, WifiPhotoDownloadFormat.Original),
            WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg)), identities.keys)
        assertEquals(emptyMap(), catalogDownloadIdentities("camera", emptyList(), 1, listOf(file)))
        assertNotEquals(identities, catalogDownloadIdentities("camera", listOf(3), 1, listOf(file)))
    }

    @Test fun catalogSharesCardEvidenceAcrossAllFileIdentities() {
        val media = List(128) { 1.toByte() }
        val files = (1L..100000L).map { SonyContentFile(photo.copy(handle = it), 100, 101) }
        val identities = catalogDownloadIdentities("camera", media, 1, files).values.toList()
        assertEquals(100000, identities.size)
        identities.drop(1).forEach { assertSame(identities.first().media, it.media) }
    }

    @Test fun identityRequiresReliableEvidence() {
        assertNull(identity(camera = ""))
        assertNull(identity(media = emptyList()))
        assertNull(identity(media = listOf(0, 0)))
        assertNull(identity(slot = 0))
        assertNull(identity(file = photo.copy(filename = "")))
        assertNull(identity(file = photo.copy(size = 0)))
        assertNull(identity(file = photo.copy(capturedAt = "")))
        assertNull(identity(created = 0))
        assertNull(identity(modified = 0))
    }

    @Test fun differentCardCameraFileOrFormatCannotMatch() {
        val original = identity()
        assertEquals(original, identity(camera = "camera"))
        assertNotEquals(original, identity(camera = "OTHER"))
        assertNotEquals(original, identity(media = listOf(3)))
        assertNotEquals(original, identity(slot = 2))
        assertNotEquals(original, identity(file = photo.copy(filename = "DSC0002.ARW")))
        assertNotEquals(original, identity(file = photo.copy(size = 1235)))
        assertNotEquals(original, identity(file = photo.copy(capturedAt = "2026-12-28T10:00:00")))
        assertNotEquals(original, identity(created = 102))
        assertNotEquals(original, identity(modified = 102))
        assertNotEquals(original, identity(format = WifiPhotoDownloadFormat.Jpeg))
    }
}
