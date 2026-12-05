package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class VirtualPhotoLibraryTest {
    @Test
    fun virtualConnectorPreparesOverBleAndPublishesTheJoinPhasesInOrder() = runTest {
        var prepared: String? = null
        val delegate = realConnector()
        val connector = VirtualPhotoAutomaticConnector(delegate, {
            prepared = it
            CameraWifiCredentials("DIRECT-Test", "virtual-camera", null)
        }) { Library() }
        val phases = mutableListOf<Pair<WifiRemotePhase, Long>>()

        val connection = connector.open("VIRTUAL", backgroundScope) { phases += it to currentTime }

        assertEquals("VIRTUAL", prepared)
        assertEquals(
            listOf(
                WifiRemotePhase.PreparingCamera to 0L,
                WifiRemotePhase.AwaitingNetworkApproval to 20L,
                WifiRemotePhase.JoiningNetwork to 40L,
                WifiRemotePhase.OpeningSession to 60L,
            ),
            phases,
        )
        assertEquals(80L, currentTime)
        assertEquals("Test Camera", connection.cameraName)
        assertFalse(connection.canCapture)
        assertFalse(connection.hasLiveViewStream)
        assertFalse(connection.canConvertHeif)
        assertNull(withTimeoutOrNull(100) { connection.lost.first() })
        connection.close()
    }

    @Test
    fun delegatesRealCamerasAndRejectsOffOrShootingBeforePreparation() = runTest {
        val real = VirtualPhotoConnection(Library())
        val delegate = realConnector(real)
        val connector = VirtualPhotoAutomaticConnector(delegate, { error("Unexpected BLE preparation") }) {
            when (it) {
                "OFF" -> Library(emptyList())
                "VIRTUAL" -> Library()
                else -> null
            }
        }
        assertSame(delegate.phonePreconditions, connector.phonePreconditions)
        assertSame(real, connector.open("REAL", backgroundScope) {})
        assertFailsWith<WifiRemoteConnectException> { connector.open("OFF", backgroundScope) {} }
        assertFailsWith<WifiRemoteConnectException> {
            connector.open("VIRTUAL", backgroundScope, WifiSessionPurpose.RemoteControl) {}
        }
    }

    @Test
    fun onlyCoversAndDisplayedPhotosAreAddressableAndDownloadsAreDisabled() = runTest {
        val library = Library()
        val connection = VirtualPhotoConnection(library)
        assertNull(connection.photoThumbnail(1))
        assertEquals(listOf("2026-01-14", "2026-01-13"), connection.openCatalog().map { it.key })
        connection.photoThumbnail(1)
        assertNull(connection.photoPreview(1))
        val day = connection.dayPhotos("2026-01-13")
        assertEquals(listOf(2L, 3L), day.photos.map { it.handle })
        assertFalse(day.photos.any { it.downloadable })
        connection.photoPreview(3)
        connection.dayPhotos("2026-01-14")
        assertNull(connection.photoThumbnail(3))
        connection.closePhotoBrowser()
        assertNull(connection.photoThumbnail(1))
        assertEquals(listOf(1L to false, 3L to true), library.requests)
        assertEquals(
            WifiImageTransferStatus.Failed,
            connection.downloadPhoto(1, WifiPhotoDownloadFormat.Original) {}.status,
        )
    }

    private fun realConnector(connection: WifiRemoteConnection? = null) = object : WifiAutomaticConnector {
        override val phonePreconditions = object : WifiPreconditions {}
        override suspend fun open(
            identifier: String,
            scope: CoroutineScope,
            onPhase: (WifiRemotePhase) -> Unit,
        ) = checkNotNull(connection) { "Unexpected platform connection" }
    }

    private class Library(
        override val photos: List<WifiCameraPhoto> = listOf(
            photo(1, "2026-01-14"), photo(2, "2026-01-13"), photo(3, "2026-01-13"),
        ),
    ) : VirtualPhotoLibrary {
        override val cameraName = "Test Camera"
        override val phaseDelayMs = 20L
        val requests = mutableListOf<Pair<Long, Boolean>>()

        override suspend fun image(handle: Long, preview: Boolean): ImageBitmap? {
            requests += handle to preview
            return null
        }
    }

    private companion object {
        fun photo(handle: Long, date: String) = WifiCameraPhoto(
            handle, "$handle.jpg", 0, "image/jpeg", "${date}T12:00",
        )
    }
}
