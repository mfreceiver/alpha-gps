package com.sasch.cameragps.sharednew.remote.wifi

import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SonyWifiSessionTest : WifiLoggingTest() {
    private fun number(n: Long, size: Int) = ByteArray(size) { (n ushr (it * 8)).toByte() }
    private fun string(s: String) = byteArrayOf((s.length + 1).toByte()) +
            s.flatMap { number(it.code.toLong(), 2).toList() }.toByteArray() + byteArrayOf(0, 0)

    private inner class Camera : PtpIpConnectionFactory {
        var version = "3.00"
        var mediaServer = "Enable"
        var vendorOpen = true
        var initialTransfer = false
        var mtpMetadata = false
        var rejectOpenSession = 0
        var blockOpenSession = 0
        var rejectExit = false
        var releaseCount = 0
        var operationDelayMs = 0L
        var previewOpened = 0
        var previewClosed = 0
        val channels = mutableListOf<Peer>()
        val operations = mutableListOf<Triple<Int, Int, List<Long>>>()
        val saved = mutableListOf<Byte>()
        var committed = false
        var eventCloseGate: CompletableDeferred<Unit>? = null
        var blockCloseResponse = false

        inner class Peer(val session: Int, val event: Boolean) : PtpIpPacketConnection {
            val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
            var closeCount = 0
            val closed get() = closeCount > 0
            var endOfStream = false
            private var mode: Long? = null
            override suspend fun receive(): PtpIpPacket {
                if (endOfStream) throw CameraByteStreamClosed()
                return replies.receive()
            }

            override suspend fun close() {
                closeCount++
                if (event && session == 1) eventCloseGate?.let { gate ->
                    withContext(NonCancellable) { gate.await() }
                }
                replies.close()
            }

            override suspend fun send(packet: PtpIpPacket) {
                if (packet.type == 1) {
                    replies.send(
                        PtpIpPacket(
                            2, number(session.toLong(), 4) + ByteArray(16) +
                                    byteArrayOf(67, 0, 0, 0) + number(0x10000, 4)
                        )
                    )
                    return
                }
                if (packet.type == 3) {
                    replies.send(PtpIpPacket(4, byteArrayOf())); return
                }
                if (packet.type != 6 || endOfStream) return
                delay(operationDelayMs)
                fun read(at: Int, size: Int) = (0 until size).fold(0L) { n, i ->
                    n or ((packet.body[at + i].toLong() and 255) shl (8 * i))
                }

                val code = read(4, 2).toInt()
                val id = read(6, 4).toInt()
                val params = (10 until packet.body.size step 4).map { read(it, 4) }
                operations += Triple(session, code, params)
                if (code == 0x1003 && session == 1 && blockCloseResponse) return
                if (code == 0x9210 && session == blockOpenSession) return
                val rejected = (code == 0x9210 && session == rejectOpenSession) ||
                        (code == 0x9212 && params[1] == 0L && rejectExit)
                if (code == 0x9210 && !rejected) mode = params[1]
                val data: ByteArray? = when (code) {
                    0x1001 -> {
                        val ops =
                            listOf(0x1001, 0x1002, 0x1003, 0x9201, 0x9202, 0x9207, 0x9209, 0x923a) +
                                    (if (vendorOpen) listOf(0x9210) else emptyList()) +
                                    (if (initialTransfer || mode == 1L) listOf(
                                        0x1004, 0x1007, 0x9211, 0x9212,
                                        if (mtpMetadata) 0x9805 else 0x1008
                                    ) else emptyList())
                        val capabilities = byteArrayOf(100, 0, 6, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0) +
                                number(ops.size.toLong(), 4) + ops.flatMap {
                            number(
                                it.toLong(),
                                2
                            ).toList()
                        }.toByteArray()
                        if (mode == null) {
                            capabilities + ByteArray(16) + string("Sony") + string("ILCE-7M4") + string("1.32")
                        } else capabilities
                    }

                    0x923a -> if (params.single() == 1L) {
                        "<X_ScalarWebAPI_LiveView_URL>http://192.168.1.1/live</X_ScalarWebAPI_LiveView_URL>".encodeToByteArray()
                    } else {
                        ("<Device><X_ServerVersion>$version</X_ServerVersion>" +
                                "<X_PTP_MediaServerSupport>$mediaServer</X_PTP_MediaServerSupport></Device>").encodeToByteArray()
                    }

                    0x9201 -> ByteArray(8)
                    0x9202 -> number(300, 2) + number(1, 4) + number(0xd295, 2) +
                            number(2, 4) + number(0xd2c1, 2) + number(0xd2c2, 2)

                    0x9209 -> number(1, 8) + number(0xd295, 2) + number(4, 2) +
                            byteArrayOf(0, 1) + number(0, 2) + number(1, 2) + byteArrayOf(0)

                    0x1004 -> number(1, 4) + number(1, 4)
                    0x1007 -> number(1, 4) + number(7, 4)
                    0x1008 -> number(1, 4) + number(0x3801, 2) + number(0, 2) + number(3, 4) +
                            ByteArray(40) + string("DSC0007.JPG") + byteArrayOf(0, 0, 0)

                    0x9805 -> {
                        fun prop(code: Long, kind: Long, value: ByteArray) =
                            number(7, 4) + number(code, 2) + number(kind, 2) + value
                        number(3, 4) + prop(0xdc02, 4, number(0x3801, 2)) +
                                prop(0xdc04, 8, number(3, 8)) + prop(
                            0xdc07,
                            0xffff,
                            string("DSC0007.JPG")
                        )
                    }

                    0x9211 -> byteArrayOf(1, 2, 3)
                    else -> null
                }
                if (data != null && !rejected) {
                    replies.send(PtpIpOperations.startData(id, data.size))
                    replies.send(PtpIpOperations.endData(id, data))
                }
                replies.send(
                    PtpIpPacket(
                        7,
                        number(if (rejected) 0x2019 else 0x2001, 2) + number(id.toLong(), 4)
                    )
                )
            }
        }

        override suspend fun connect(): PtpIpPacketConnection {
            if (channels.size % 2 == 0) assertTrue(
                channels.all { it.closed },
                "Old sockets must close before reconnect"
            )
            return Peer(channels.size / 2 + 1, channels.size % 2 == 1).also { channels += it }
        }

        suspend fun open(scope: CoroutineScope, browseOnly: Boolean = false, networkLost: Flow<Unit> = emptyFlow()): WifiRemoteConnection =
            openSonyWifiSession(
                this, scope, "192.168.1.1", {
                    previewOpened++
                    object : SonyLiveViewByteStream {
                        override suspend fun read(): ByteArray? = awaitCancellation()
                        override suspend fun close() {
                            previewClosed++
                        }
                    }
                }, {
                    object : CameraImageDestination {
                        override suspend fun write(bytes: ByteArray) {
                            saved += bytes.toList()
                        }

                        override suspend fun commit() {
                            committed = true
                        }

                        override suspend fun abort() {}
                    }
                }, { null }, { _, _ -> null }, networkLost = networkLost, releaseNetwork = { releaseCount++ }, browseOnly = browseOnly
            )

        fun openModes() = operations.filter { it.second == 0x9210 }.map { it.third }
    }

    @Test
    fun switchesBothChannelsDownloadsAndReturnsToRemoteWithoutReleasingNetwork() = runTest {
        for (mtp in listOf(false, true)) {
            val camera = Camera().apply { mtpMetadata = mtp }
            val connection = camera.open(backgroundScope)
            var lost = false
            val watch = backgroundScope.launch { connection.lost.first(); lost = true }
            try {
                assertTrue(
                    connection.canTransferImages,
                    "Remote session need not advertise transfer operations"
                )
                assertTrue(connection.canCapture)
                val dates = connection.openCatalog()
                val page = connection.dayPhotos(dates.single().key)
                assertEquals("DSC0007.JPG", page.photos.single().filename)
                assertFalse(connection.canCapture)
                assertEquals(
                    WifiImageTransferStatus.Saved,
                    connection.downloadPhoto(7, WifiPhotoDownloadFormat.Original) {}.status
                )
                assertEquals(listOf<Byte>(1, 2, 3), camera.saved)
                assertTrue(camera.committed)
                connection.openCatalog() // Refresh reuses transfer session.
                assertEquals(4, camera.channels.size)
                connection.closePhotoBrowser()
                assertTrue(connection.canCapture)
                assertEquals(
                    listOf(listOf(1L, 0L), listOf(1L, 1L), listOf(1L, 0L)),
                    camera.openModes()
                )
                assertEquals(0, camera.releaseCount)
                runCurrent()
                assertFalse(lost)
                assertEquals(
                    listOf(2L, 0L, 0L),
                    camera.operations.last { it.second == 0x9212 }.third
                )
            } finally {
                watch.cancel(); connection.close()
            }
            connection.close()
            assertTrue(camera.channels.all { it.closed })
            assertEquals(1, camera.releaseCount)
        }
    }

    @Test
    fun browseOnlyOpensTransferSessionDirectlyAndNeverReturnsToShooting() = runTest {
        val camera = Camera()
        val connection = camera.open(backgroundScope, browseOnly = true)
        // The controller always collects `images`; in browse-only the flow must
        // simply complete instead of failing or starting the live-view stream.
        val liveView = backgroundScope.launch { connection.images.collect { } }
        try {
            liveView.join()
            assertFalse(connection.canCapture)
            assertTrue(connection.canTransferImages)
            assertEquals("ILCE-7M4", connection.deviceInfo?.model)
            assertEquals("1.32", connection.deviceInfo?.firmware)
            assertFalse(connection.hasLiveViewStream, "Browse-only must not advertise a live-view stream")
            assertEquals(listOf(listOf(1L, 1L)), camera.openModes())
            val dates = connection.openCatalog()
            assertEquals("DSC0007.JPG", connection.dayPhotos(dates.single().key).photos.single().filename)
            assertEquals(
                listOf(listOf(1L, 1L)),
                camera.openModes(),
                "Opening the browser must not re-open the session"
            )
            assertEquals(
                WifiImageTransferStatus.Saved,
                connection.downloadPhoto(7, WifiPhotoDownloadFormat.Original) {}.status
            )
            connection.closePhotoBrowser()
            assertFalse(
                connection.canCapture,
                "Browse-only must never switch back to remote shooting"
            )
            assertEquals(listOf(listOf(1L, 1L)), camera.openModes())
            assertEquals(0, camera.previewOpened, "Live view must never start in browse-only")
        } finally {
            liveView.cancel(); connection.close()
        }
        assertEquals(1, camera.releaseCount)
    }

    @Test
    fun versionFourBrowseOnlyUsesCombinedSessionWithoutLiveView() = runTest {
        // v4 combined sessions (mode 2) speak the transfer operations themselves, so a
        // browse-only v4 connection must open through them instead of being rejected
        // for lacking a separate transfer session.
        val camera = Camera().apply {
            version = "4.00"; mediaServer = "Enable"; initialTransfer = true
        }
        val connection = camera.open(backgroundScope, browseOnly = true)
        val liveView = backgroundScope.launch { connection.images.collect { } }
        try {
            liveView.join()
            assertFalse(connection.canCapture)
            assertTrue(connection.canTransferImages)
            // One combined session, opened as mode 2 — no dedicated transfer session.
            assertEquals(listOf(listOf(1L, 2L)), camera.openModes())
            assertEquals(2, camera.channels.size, "No second session may be opened")
            val dates = connection.openCatalog()
            assertEquals("DSC0007.JPG", connection.dayPhotos(dates.single().key).photos.single().filename)
            assertEquals(
                listOf(listOf(1L, 2L)),
                camera.openModes(),
                "Opening the browser must not re-open the session"
            )
            assertEquals(
                WifiImageTransferStatus.Saved,
                connection.downloadPhoto(7, WifiPhotoDownloadFormat.Original) {}.status
            )
            connection.closePhotoBrowser()
            assertEquals(
                listOf(listOf(1L, 2L)),
                camera.openModes(),
                "Browse-only must not switch back to remote shooting"
            )
            assertEquals(0, camera.previewOpened, "Live view must never start in browse-only")
        } finally {
            liveView.cancel(); connection.close()
        }
        assertEquals(1, camera.releaseCount)
    }

    @Test
    fun versionFourKeepsCombinedSessionAndLegacyWithoutMediaServerKeepsStandardSession() = runTest {
        for ((version, media) in listOf(
            "4.00" to "Enable",
            "4.00" to "Disable",
            "2.00" to "Enable",
            "3.00" to "Disable"
        )) {
            val camera = Camera().apply {
                this.version = version; mediaServer = media; initialTransfer = true
            }
            val connection = camera.open(backgroundScope)
            try {
                connection.openCatalog()
                connection.closePhotoBrowser()
                assertEquals(2, camera.channels.size)
                assertEquals(
                    if (version == "4.00") listOf(listOf(1L, 2L)) else emptyList(),
                    camera.openModes()
                )
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun separateTransferRequiresMediaServerAndVendorSessionCapabilities() = runTest {
        for ((media, vendor) in listOf(
            "Disable" to true,
            "Unknown" to true,
            "" to true,
            "Enable" to false
        )) {
            val camera = Camera().apply { mediaServer = media; vendorOpen = vendor }
            val connection = camera.open(backgroundScope)
            try {
                assertFalse(connection.canTransferImages); assertTrue(camera.openModes().isEmpty())
            } finally {
                connection.close()
            }
        }
    }

    @Test
    fun rejectedTransferSessionCanReturnToShootingAndRetry() = runTest {
        val camera = Camera().apply { rejectOpenSession = 2 }
        val connection = camera.open(backgroundScope)
        try {
            assertFailsWith<WifiRemoteConnectException> { connection.openCatalog() }
            assertTrue(camera.channels.all { it.closed })
            assertFalse(connection.canCapture)
            connection.closePhotoBrowser()
            assertTrue(connection.canCapture)
            connection.openCatalog()
            assertEquals(listOf(1L, 1L), camera.openModes().last())
        } finally {
            connection.close()
        }
        assertEquals(1, camera.releaseCount)
    }

    @Test
    fun failedExitDoesNotRestartShootingAndCanBeRetried() = runTest {
        val camera = Camera()
        val connection = camera.open(backgroundScope)
        try {
            connection.openCatalog()
            camera.rejectExit = true
            assertFailsWith<IllegalStateException> { connection.closePhotoBrowser() }
            assertFalse(connection.canCapture)
            assertEquals(4, camera.channels.size)
            camera.rejectExit = false
            connection.closePhotoBrowser()
            assertTrue(connection.canCapture)
        } finally {
            connection.close()
        }
    }

    @Test
    fun cancelledTransferOpenClosesPartialSessionAndAllowsReturn() = runTest {
        val camera = Camera().apply { blockOpenSession = 2 }
        val connection = camera.open(backgroundScope)
        try {
            val browse = launch { connection.openCatalog() }
            runCurrent()
            assertEquals(listOf(1L, 1L), camera.openModes().last())
            browse.cancelAndJoin()
            assertTrue(camera.channels.all { it.closed })
            assertEquals(0, camera.releaseCount)
            connection.closePhotoBrowser()
            assertTrue(connection.canCapture)
        } finally {
            connection.close()
        }
    }

    @Test
    fun rejectedReturnLeavesBrowserRecoverableWithoutStaleRemoteControls() = runTest {
        val camera = Camera().apply { rejectOpenSession = 3 }
        val connection = camera.open(backgroundScope)
        try {
            connection.openCatalog()
            assertFailsWith<WifiRemoteConnectException> { connection.closePhotoBrowser() }
            assertFalse(connection.canCapture)
            assertTrue(camera.channels.all { it.closed })
            connection.closePhotoBrowser()
            assertTrue(connection.canCapture)
            assertEquals(listOf(1L, 0L), camera.openModes().last())
        } finally {
            connection.close()
        }
    }

    @Test
    fun timedOutTransferOpenClosesSocketsAndDoesNotReleaseNetworkUntilDisconnect() = runTest {
        val camera = Camera().apply { blockOpenSession = 2 }
        val connection = camera.open(backgroundScope)
        try {
            assertFailsWith<WifiRemoteConnectException> { connection.openCatalog() }
            assertTrue(camera.channels.all { it.closed })
            assertEquals(0, camera.releaseCount)
            connection.prepareToDisconnect()
            assertEquals(4, camera.channels.size)
        } finally {
            connection.close()
        }
        assertEquals(1, camera.releaseCount)
    }

    @Test
    fun failedInitialSessionReleasesNetworkExactlyOnce() = runTest {
        val camera = Camera().apply { rejectOpenSession = 1 }
        assertFailsWith<WifiRemoteConnectException> { camera.open(backgroundScope) }
        assertTrue(camera.channels.all { it.closed })
        assertEquals(1, camera.releaseCount)
    }

    @Test
    fun initializationBudgetFailsExplicitlyButUserCancellationAt44SecondsStaysIdle() = runTest {
        for (cancel in listOf(false, true)) {
            val camera = Camera().apply { operationDelayMs = 12_000 }
            val registry = CameraSessionRegistry()
            val controller = WifiRemoteController(backgroundScope, registry, { _, scope -> camera.open(scope) }, {}, {})
            try {
                controller.connect("camera", "192.168.1.1")
                advanceTimeBy(44_000)
                runCurrent()
                assertEquals(WifiRemotePhase.OpeningSession, registry.get("camera")!!.wifiRemote.phase)
                if (cancel) controller.disconnect("camera")
                else advanceTimeBy(1_000)
                runCurrent()
                val state = registry.get("camera")?.wifiRemote ?: WifiRemoteState()
                assertEquals(if (cancel) WifiRemotePhase.Idle else WifiRemotePhase.Failed, state.phase)
                assertEquals(if (cancel) null else WifiRemoteFailure.InitializationTimeout, state.failure)
                assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
                assertEquals(1, camera.releaseCount)
            } finally {
                controller.closeAndJoin()
            }
        }
    }

    @Test
    fun networkLossWithoutPtpEofAllowsReconnectDuringBlockedClose() = runTest {
        val gate = CompletableDeferred<Unit>()
        val camera = Camera().apply { eventCloseGate = gate; blockCloseResponse = true }
        val lost = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, scope -> camera.open(scope, networkLost = lost) }, {}, {})
        try {
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            assertTrue(lost.tryEmit(Unit))
            advanceTimeBy(20_000)
            runCurrent()
            assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
            assertEquals(0, camera.operations.count { it.first == 1 && it.second == 0x1003 })
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(4, camera.channels.size)
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf(1, 1, 0, 0), camera.channels.map { it.closeCount })
        } finally { gate.complete(Unit); controller.closeAndJoin() }
    }

    @Test
    fun blockedOldEventCloseDoesNotPreventControllerReconnect() = runTest {
        val gate = CompletableDeferred<Unit>()
        val camera = Camera().apply { eventCloseGate = gate }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, scope -> camera.open(scope) }, {}, {})
        try {
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            camera.channels[1].replies.close()
            runCurrent()
            assertEquals(1, camera.channels[0].closeCount)
            advanceTimeBy(1_001)
            runCurrent()
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            assertEquals(4, camera.channels.size)
            gate.complete(Unit)
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            assertEquals(listOf(1, 1, 0, 0), camera.channels.map { it.closeCount })
        } finally {
            gate.complete(Unit)
            controller.closeAndJoin()
        }
    }

    @Test
    fun commandStreamEofWithoutEventLossRetiresConnectionAndAllowsFreshSession() = runTest {
        val camera = Camera()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, scope -> camera.open(scope) }, {}, {})
        try {
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            val (command, event) = camera.channels
            command.endOfStream = true
            assertFalse(event.closed)
            controller.refreshProperties("camera")
            runCurrent()
            assertEquals(WifiRemotePhase.Failed, registry.get("camera")!!.wifiRemote.phase)
            assertEquals(WifiRemoteFailure.NetworkLost, registry.get("camera")!!.wifiRemote.failure)
            assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
            assertEquals(1, camera.releaseCount)

            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            assertEquals(4, camera.channels.size)
        } finally {
            controller.closeAndJoin()
        }
        assertEquals(2, camera.releaseCount)
    }

    @Test
    fun realLossInTransferSessionIsReported() = runTest {
        val camera = Camera()
        val connection = camera.open(backgroundScope)
        try {
            assertTrue(connection.hasLiveViewStream, "A shooting session must advertise the live-view stream")
            connection.openCatalog()
            val loss = async { connection.lost.first() }
            camera.channels.last().replies.close()
            loss.await()
        } finally {
            connection.close()
        }
        assertTrue(camera.channels.all { it.closed })
    }

    @Test
    fun controllerStopsPreviewRestartsAfterReturnAndDoesNotReconnectDuringDisconnect() = runTest {
        val camera = Camera()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(
            backgroundScope, registry,
            { _, scope -> camera.open(scope) }, {}, {})
        try {
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(1, camera.previewOpened)
            controller.browseDates("camera")
            runCurrent()
            val dateKey = registry.get("camera")!!.wifiRemote.photoBrowser.dates.single().key
            controller.browseDate("camera", dateKey)
            runCurrent()
            assertEquals(1, camera.previewClosed)
            assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
            controller.downloadPhoto("camera", 7)
            runCurrent()
            assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isNotEmpty())
            controller.leavePhotoBrowser("camera")
            runCurrent()
            assertEquals(2, camera.previewOpened)
            assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
            assertTrue(
                registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty(),
                "Saved markers must not apply to reused handles in another MTP session"
            )
            controller.browseDates("camera")
            runCurrent()
            assertEquals(8, camera.channels.size)
        } finally {
            controller.closeAndJoin()
        }
        assertEquals(8, camera.channels.size, "Disconnect must not reopen remote mode")
        assertTrue(camera.channels.all { it.closed })
        assertEquals(1, camera.releaseCount)
    }
}
