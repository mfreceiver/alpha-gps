package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WifiRemoteControllerMetadataTest : WifiLoggingTest() {
    private class Connection : WifiRemoteConnection {
        override val cameraName = "Test camera"
        override var deviceInfo: PtpDeviceInfo? = null
        override val canCapture = false
        override val canTransferImages = true
        override val hasLiveViewStream = false
        var photos = listOf(
            WifiCameraPhoto(42, "ONE.JPG", 5_000_000, "image/jpeg", "20260101T120000", width = 6000, height = 4000),
            WifiCameraPhoto(43, "TWO.ARW", 25_000_000, "image/x-sony-arw", "20260101T120000"),
        )
        val heads = mutableListOf<Pair<Long, Int>>()
        var headGate: CompletableDeferred<Unit>? = null
        var battery: Int? = null
        var batteryReads = 0
        var previewGate: CompletableDeferred<Unit>? = null
        private val snapshot get() = CatalogSnapshot.of(groupCameraPhotos(photos))
        override suspend fun openCatalog() = snapshot.dates
        override suspend fun dayPhotos(dateKey: String) = snapshot.day(dateKey)
        override suspend fun photoPreview(handle: Long): ImageBitmap? {
            previewGate?.await()
            return null
        }
        override suspend fun photoMetadataHead(handle: Long, length: Int): ByteArray {
            heads += handle to length
            headGate?.await()
            return ExifTestData.jpeg(ExifTestData.sampleExif())
        }
        override suspend fun readBatteryPercent(): Int? {
            batteryReads++
            return battery
        }
        override val images: Flow<ImageBitmap> = emptyFlow()
        override val lost: Flow<Unit> = flow { awaitCancellation() }
        override suspend fun capture() = error("unused")
        override suspend fun close() {}
    }

    private fun kotlinx.coroutines.test.TestScope.open(
        connection: Connection,
        purpose: WifiSessionPurpose = WifiSessionPurpose.Browse,
        onDeviceInfoRead: (String, String?, String?) -> Unit = { _, _, _ -> },
    ): Pair<WifiRemoteController, CameraSessionRegistry> {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> connection }, {}, {},
            onDeviceInfoRead = onDeviceInfoRead,
        )
        controller.connect("camera", "127.0.0.1", purpose)
        runCurrent()
        if (purpose == WifiSessionPurpose.Browse) {
            controller.browseDates("camera")
            runCurrent()
            controller.browseDate("camera", "2026-01-01")
            runCurrent()
        }
        return controller to registry
    }

    @Test
    fun basicMetadataIsImmediateAndExtendedReadsAfterTheDebounce() = runTest {
        val connection = Connection()
        val (controller, _) = open(connection)
        controller.loadMetadata("camera", 42, extended = false)
        val basic = assertIs<PhotoMetadataState.Ready>(controller.metadata.value).metadata
        assertEquals("6000×4000", basic.resolutionText)
        assertTrue(connection.heads.isEmpty())
        controller.loadMetadata("camera", 42, extended = true)
        assertIs<PhotoMetadataState.Loading>(controller.metadata.value)
        advanceTimeBy(300); runCurrent()
        val ready = assertIs<PhotoMetadataState.Ready>(controller.metadata.value).metadata
        assertEquals("f/2.8", ready.exif!!.apertureText)
        assertEquals(listOf(42L to 65_536), connection.heads)
        controller.closeAndJoin()
    }

    @Test
    fun rawIsBasicOnlyAndUnknownHandlesAreCatalogChanged() = runTest {
        val connection = Connection()
        val (controller, _) = open(connection)
        controller.loadMetadata("camera", 43, extended = true)
        assertEquals(PhotoFormat.Raw, assertIs<PhotoMetadataState.Ready>(controller.metadata.value).metadata.format)
        controller.loadMetadata("camera", 999, extended = true)
        assertEquals(
            PhotoMetadataFailureReason.CatalogChanged,
            assertIs<PhotoMetadataState.Unavailable>(controller.metadata.value).reason
        )
        advanceTimeBy(1_000); runCurrent()
        assertTrue(connection.heads.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun cancelMetadataAndRequestsFromOtherOwnersAreHonouredCorrectly() = runTest {
        val connection = Connection()
        val (controller, _) = open(connection)
        controller.loadMetadata("other", 42, extended = true)
        assertEquals(PhotoMetadataState.Idle, controller.metadata.value)
        controller.loadMetadata("camera", 42, extended = true)
        controller.cancelMetadata("other")
        assertIs<PhotoMetadataState.Loading>(controller.metadata.value)
        controller.cancelMetadata("camera")
        assertEquals(PhotoMetadataState.Idle, controller.metadata.value)
        advanceTimeBy(1_000); runCurrent()
        assertTrue(connection.heads.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun theExifReadWaitsForAPreviewLoadInsteadOfCompetingWithIt() = runTest {
        val connection = Connection().apply { previewGate = CompletableDeferred() }
        val (controller, _) = open(connection)
        controller.showPhotoPreview("camera", 42L)
        runCurrent()
        controller.loadMetadata("camera", 42, extended = true)
        advanceTimeBy(5_000); runCurrent()
        assertTrue(connection.heads.isEmpty(), "metadata must not interleave with a running preview load")
        connection.previewGate!!.complete(Unit)
        advanceTimeBy(300); runCurrent()
        assertEquals(1, connection.heads.size)
        assertIs<PhotoMetadataState.Ready>(controller.metadata.value)
        controller.closeAndJoin()
    }

    @Test
    fun aDownloadOrBrowseInterruptsAPendingReadWithoutBreakingTheViewer() = runTest {
        val connection = Connection().apply { headGate = CompletableDeferred() }
        val (controller, _) = open(connection)
        controller.loadMetadata("camera", 42, extended = true)
        advanceTimeBy(300); runCurrent()
        assertEquals(1, connection.heads.size)
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2026-01-01")
        runCurrent()
        val state = controller.metadata.value
        assertTrue(state is PhotoMetadataState.Ready && !state.metadata.extendedRead, "$state")
        controller.closeAndJoin()
    }

    @Test
    fun endingTheSessionClearsMetadata() = runTest {
        val connection = Connection()
        val (controller, _) = open(connection)
        controller.loadMetadata("camera", 42, extended = true)
        advanceTimeBy(300); runCurrent()
        controller.closeAndJoin()
        assertEquals(PhotoMetadataState.Idle, controller.metadata.value)
    }

    @Test
    fun browseNeverReadsTheBattery() = runTest {
        val connection = Connection().apply { battery = 76 }
        val (controller, _) = open(connection)
        assertEquals(0, connection.batteryReads)
        controller.closeAndJoin()
    }

    @Test
    fun remoteControlKeepsOneDiagnosticBatteryReadPerSession() = runTest {
        val connection = Connection().apply { battery = 76 }
        val (controller, _) = open(connection, purpose = WifiSessionPurpose.RemoteControl)
        assertEquals(1, connection.batteryReads)
        controller.closeAndJoin()
        assertEquals(1, connection.batteryReads)
    }

    @Test
    fun deviceIdentificationIsReportedOnceForEachWifiSession() = runTest {
        val reads = mutableListOf<Triple<String, String?, String?>>()
        val connection = Connection().apply {
            deviceInfo = PtpDeviceInfo(emptySet(), model = "ILCE-7M4", firmware = "1.32")
        }
        val (controller, _) = open(connection) { id, model, firmware -> reads += Triple(id.uppercase(), model, firmware) }
        val firstRead = Triple<String, String?, String?>("CAMERA", "ILCE-7M4", "1.32")
        assertEquals(listOf(firstRead), reads)
        controller.closeAndJoin()

        connection.deviceInfo = PtpDeviceInfo(emptySet(), model = "ILCE-7M4")
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        assertEquals(listOf(firstRead, Triple("CAMERA", "ILCE-7M4", null)), reads)
        controller.closeAndJoin()
    }

    @Test
    fun noIdentificationIsReportedForMissingOrCapabilityOnlyDeviceInfo() = runTest {
        for (info in listOf(null, PtpDeviceInfo(emptySet()))) {
            val reads = mutableListOf<Triple<String, String?, String?>>()
            val (controller, _) = open(Connection().apply { deviceInfo = info }) { id, model, firmware ->
                reads += Triple(id, model, firmware)
            }
            assertTrue(reads.isEmpty())
            controller.closeAndJoin()
        }
    }
}
