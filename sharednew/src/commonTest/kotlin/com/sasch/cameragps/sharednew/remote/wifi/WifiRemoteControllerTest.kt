package com.sasch.cameragps.sharednew.remote.wifi

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.lifecycle.ViewModelStore
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class WifiRemoteControllerTest : WifiLoggingTest() {
    private class PreviewBitmap(override val width: Int = 1600, override val height: Int = 800) :
        ImageBitmap {
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha = false
        override val config = ImageBitmapConfig.Argb8888
        override fun prepareToDraw() = Unit
        override fun readPixels(
            buffer: IntArray, startX: Int, startY: Int, width: Int,
            height: Int, bufferOffset: Int, stride: Int
        ) = Unit
    }

    private class Connection : WifiRemoteConnection {
        var probe: suspend () -> PropertyProbeStatus = { PropertyProbeStatus.Unsupported }
        override suspend fun probeProperties() = probe()
        override val cameraName = "Test camera"
        override val canCapture = true
        override val canTransferImages = true
        override var canConvertHeif = true
        var browsing = false
        var downloads = 0
        var failDownloadWith: Exception? = null
        var photos = listOf(WifiCameraPhoto(42L, "DSC.JPG", 100L, "image/jpeg", ""))
        val thumbnailRequests = mutableListOf<Long>()
        var thumbnailImage: ImageBitmap? = null
        /** Runs after the request is recorded; lets a test stall or observe a specific request. */
        var thumbnailHook: (suspend (Long) -> Unit)? = null
        val throwingThumbnails = mutableSetOf<Long>()
        val missingThumbnails = mutableSetOf<Long>()
        val screenPreviewRequests = mutableListOf<Long>()
        var screenPreviewGate: CompletableDeferred<Unit>? = null
        var screenPreviewImage: ImageBitmap? = PreviewBitmap()
        var ignorePreviewCancellation = false
        var failScreenPreview = false
        val unavailablePreviews = mutableSetOf<Long>()
        val failingPreviews = mutableSetOf<Long>()
        var dayGate: CompletableDeferred<Unit>? = null
        var failDay = false
        val downloadedHandles = mutableListOf<Long>()
        val downloadedFormats = mutableListOf<WifiPhotoDownloadFormat>()
        var failBrowserExit = false
        val downloadResult = CompletableDeferred<WifiImageTransferState>()
        var downloadResults: Channel<WifiImageTransferState>? = null
        var afterDownload: (() -> Unit)? = null
        var catalogOpens = 0
        val dayRequests = mutableListOf<String>()
        var failCatalog = false
        override suspend fun openCatalog(): List<DateGroup> {
            catalogOpens++
            check(!failCatalog)
            browsing = true
            cleanup += "browse"
            return CatalogSnapshot.of(groupCameraPhotos(photos)).dates
        }

        override suspend fun dayPhotos(dateKey: String): CameraPhotoPage {
            dayRequests += dateKey
            dayGate?.await()
            check(!failDay)
            return CatalogSnapshot.of(groupCameraPhotos(photos)).day(dateKey)
        }

        override suspend fun photoThumbnail(handle: Long, stats: ThumbnailStatsSink?): ImageBitmap? {
            thumbnailRequests += handle
            thumbnailHook?.invoke(handle)
            check(handle !in throwingThumbnails) { "thumbnail $handle failed" }
            if (handle in missingThumbnails) return null
            return thumbnailImage
        }

        override suspend fun photoPreview(handle: Long): ImageBitmap? {
            screenPreviewRequests += handle
            val gate = screenPreviewGate
            if (ignorePreviewCancellation) withContext(NonCancellable) { gate?.await() }
            else gate?.await()
            check(!failScreenPreview && handle !in failingPreviews)
            return screenPreviewImage.takeUnless { handle in unavailablePreviews }
        }

        override suspend fun downloadPhoto(
            handle: Long,
            format: WifiPhotoDownloadFormat,
            onProgress: (WifiImageTransferState) -> Unit
        ): WifiImageTransferState {
            downloads++
            failDownloadWith?.let { throw it }
            downloadedHandles += handle
            downloadedFormats += format
            return try {
                val filename = photos.first { it.handle == handle }.filename
                onProgress(
                    WifiImageTransferState(
                        if (format == WifiPhotoDownloadFormat.Jpeg) WifiImageTransferStatus.Converting
                        else WifiImageTransferStatus.Downloading,
                        filename, bytesReceived = 20, totalBytes = 100
                    )
                )
                (downloadResults?.receive() ?: downloadResult.await()).copy(filename = filename)
                    .also { afterDownload?.invoke() }
            } finally {
                cleanup += "download"
            }
        }

        override suspend fun closePhotoBrowser() {
            if (!browsing) return
            check(!failBrowserExit)
            cleanup += "browse-close"
            browsing = false
        }
        val cleanup = mutableListOf<String>()
        val losses = Channel<Unit>(Channel.CONFLATED)
        var result = CompletableDeferred<WifiCaptureStatus>()
        var captures = 0
        var shutdownEnabled = false
        var previewStarts = 0
        override var hasLiveViewStream: Boolean = true
        override val images: Flow<ImageBitmap> = flow {
            previewStarts++
            try { awaitCancellation() } finally { cleanup += "preview" }
        }
        override val lost = losses.receiveAsFlow()
        override suspend fun capture(): WifiCaptureStatus {
            captures++
            return try { result.await() } finally { cleanup += "capture" }
        }
        var closeGate: CompletableDeferred<Unit>? = null
        override suspend fun close() {
            cleanup += "connection"
            closeGate?.await()
        }
        override suspend fun turnOffWifi(): WifiShutdownStatus {
            if (!shutdownEnabled) return WifiShutdownStatus.NotRequested
            cleanup += "wifi-off"
            return WifiShutdownStatus.Requested
        }
    }

    private data class BackgroundFixture(
        val controller: WifiRemoteController,
        val registry: CameraSessionRegistry,
        val connection: Connection,
    )

    private fun TestScope.backgroundFixture(
        connection: Connection = batchConnection(),
        timeoutMs: Long = 30 * 60 * 1_000L,
    ): BackgroundFixture {
        val registry = CameraSessionRegistry().apply {
            upsert("camera") { it.copy(phase = BleSessionPhase.Transmitting) }
            upsert("other") { it.copy(phase = BleSessionPhase.Transmitting) }
        }
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> connection }, {}, {},
            backgroundDownloadTimeoutMs = timeoutMs,
        )
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        return BackgroundFixture(controller, registry, connection)
    }

    /** Network-request double for the automatic connector: a channel the test feeds by hand. */
    private class NetworkRequest : CameraNetworkRequest<String> {
        val channel = Channel<CameraNetworkEvent<String>>(Channel.UNLIMITED)
        override val events = channel.receiveAsFlow()
        override fun close() {}
    }

    @Test
    fun aDisabledPhoneWifiFailsTheAutomaticConnectBeforeAnyPhaseClaimOrBleWakeUp() = runTest {
        val registry = CameraSessionRegistry()
        val phases = mutableListOf<WifiRemotePhase>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            registry.sessions.collect { sessions ->
                sessions.forEach { (_, session) -> phases += session.wifiRemote.phase }
            }
        }
        var claims = 0
        var releases = 0
        var prepared = 0
        val radio = object : WifiPreconditions {
            override suspend fun isWifiEnabled() = false
        }
        val automatic = AutomaticWifiRemoteConnector<String>(
            { prepared++; CameraWifiCredentials("DIRECT-x", "y", null) },
            { error("no network request may be built") },
            { _, _, _ -> error("no camera session may open") },
            preconditions = radio,
        )
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> error("manual connector unused") },
            { claims++ }, { releases++ },
            automaticConnector = automatic,
        )
        controller.connectAutomatically("camera")
        runCurrent()
        assertEquals(WifiRemotePhase.Failed, registry.get("camera")!!.wifiRemote.phase)
        assertEquals(WifiRemoteFailure.WifiDisabled, registry.get("camera")!!.wifiRemote.failure)
        assertFalse(WifiRemotePhase.PreparingCamera in phases, "phases seen: $phases")
        assertEquals(0, claims)
        assertEquals(0, releases)
        assertEquals(0, prepared, "the camera's Wi-Fi is never woken")
        assertNull(controller.owner.value)
    }

    @Test
    fun aDisabledLocationServiceFailsTheAutomaticConnectWithoutBleSideEffects() = runTest {
        val registry = CameraSessionRegistry()
        var claims = 0
        val automatic = AutomaticWifiRemoteConnector<String>(
            { CameraWifiCredentials("DIRECT-x", "y", null) },
            { error("no network request may be built") },
            { _, _, _ -> error("no camera session may open") },
            preconditions = object : WifiPreconditions {
                override suspend fun isLocationEnabled() = false
            },
        )
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> error("manual connector unused") },
            { claims++ }, {},
            automaticConnector = automatic,
        )
        controller.connectAutomatically("camera")
        runCurrent()
        assertEquals(WifiRemotePhase.Failed, registry.get("camera")!!.wifiRemote.phase)
        assertEquals(WifiRemoteFailure.LocationServicesRequired, registry.get("camera")!!.wifiRemote.failure)
        assertEquals(0, claims)
        assertNull(controller.owner.value)
    }

    @Test
    fun aSatisfiedPreconditionSetLeavesTheAutomaticConnectUnchanged() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val request = NetworkRequest()
        val automatic = AutomaticWifiRemoteConnector<String>(
            { CameraWifiCredentials("DIRECT-x", "y", null) },
            { request },
            { _, _, _ -> connection },
            preconditions = object : WifiPreconditions {},
        )
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> connection }, {}, {},
            automaticConnector = automatic,
        )
        controller.connectAutomatically("camera")
        runCurrent()
        // Regression: a satisfied radio set behaves exactly as before — the session starts and
        // walks the automatic path (open() may already have advanced past PreparingCamera).
        val phase = registry.get("camera")!!.wifiRemote.phase
        assertTrue(
            phase == WifiRemotePhase.PreparingCamera || phase == WifiRemotePhase.AwaitingNetworkApproval,
            "regression: unchanged flow, saw $phase",
        )
        request.channel.send(CameraNetworkEvent.Available("network"))
        runCurrent()
        assertEquals(WifiRemotePhase.JoiningNetwork, registry.get("camera")!!.wifiRemote.phase)
        assertEquals("CAMERA", controller.owner.value)
    }

    /** Phone radio double whose Wi-Fi check is scripted per call (1-based) and may suspend. */
    private class ScriptedRadio(
        private val locationEnabled: Boolean = true,
        private val wifi: suspend (call: Int) -> Boolean,
    ) : WifiPreconditions {
        var calls = 0
        override suspend fun isWifiEnabled(): Boolean = wifi(++calls)
        override suspend fun isLocationEnabled(): Boolean = locationEnabled
    }

    private class PreflightFixture(
        val registry: CameraSessionRegistry, val radio: ScriptedRadio,
        val controller: WifiRemoteController, val phases: MutableList<WifiRemotePhase>,
    ) {
        var claims = 0
        var releases = 0
        var opens = 0
        val openedHosts = mutableListOf<String>()
    }

    private fun TestScope.preflightFixture(radio: ScriptedRadio): PreflightFixture {
        val registry = CameraSessionRegistry()
        val phases = mutableListOf<WifiRemotePhase>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            registry.sessions.collect { sessions ->
                sessions.forEach { (_, session) -> phases += session.wifiRemote.phase }
            }
        }
        lateinit var fixture: PreflightFixture
        val connection = Connection()
        val controller = WifiRemoteController(
            backgroundScope, registry, { host, _ ->
                fixture.opens++
                fixture.openedHosts += host
                connection
            },
            { fixture.claims++ }, { fixture.releases++ },
            automaticConnector = testAutomaticConnector(radio) { _, _, _ -> fixture.opens++; connection },
        )
        fixture = PreflightFixture(registry, radio, controller, phases)
        return fixture
    }

    @Test
    fun addressConnectUsesTheSamePreflightFailuresAsAutomaticConnectBeforeClaimingBle() = runTest {
        val failures = listOf(
            WifiRemoteFailure.WifiDisabled to ScriptedRadio { false },
            WifiRemoteFailure.LocationServicesRequired to ScriptedRadio(locationEnabled = false) { true },
        )
        for ((failure, radio) in failures) {
            val f = preflightFixture(radio)
            f.controller.connectAutomatically("camera")
            runCurrent()
            assertEquals(failure, f.registry.get("camera")!!.wifiRemote.failure)

            f.phases.clear()
            f.controller.connect("camera", "127.0.0.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Failed, f.registry.get("camera")!!.wifiRemote.phase)
            assertEquals(failure, f.registry.get("camera")!!.wifiRemote.failure)
            assertEquals(2, radio.calls)
            assertTrue(f.phases.all { it == WifiRemotePhase.Failed })
            assertEquals(0, f.claims)
            assertEquals(0, f.releases)
            assertEquals(0, f.opens)
            assertNull(f.controller.owner.value)
        }
    }

    @Test
    fun addressConnectClaimsAndOpensTheTrimmedHostWhenPreflightPasses() = runTest {
        val f = preflightFixture(ScriptedRadio { true })

        f.controller.connect("camera", " 127.0.0.1 ")
        runCurrent()

        assertEquals(1, f.radio.calls)
        assertEquals(1, f.claims)
        assertEquals(listOf("127.0.0.1"), f.openedHosts)
        assertTrue(WifiRemotePhase.OpeningSession in f.phases)
        assertEquals(WifiRemotePhase.Ready, f.registry.get("camera")!!.wifiRemote.phase)
        f.controller.closeAndJoin()
    }

    @Test
    fun cancelledPreflightThatStillReturnsCannotClaimOrOpenAndAllowsReconnect() = runTest {
        val gate = CompletableDeferred<Boolean>()
        var firstCheckReturned = false
        val f = preflightFixture(ScriptedRadio { call ->
            if (call == 1) withContext(NonCancellable) {
                gate.await().also { firstCheckReturned = true }
            } else true
        })
        f.controller.connectAutomatically("camera")
        runCurrent()
        assertEquals(1, f.radio.calls)
        f.controller.disconnect("camera")
        runCurrent()
        assertFalse(firstCheckReturned)
        assertEquals(0, f.claims)
        assertEquals(0, f.opens)

        gate.complete(true)
        runCurrent()
        assertTrue(firstCheckReturned)
        assertEquals(0, f.claims)
        assertEquals(0, f.releases)
        assertEquals(0, f.opens)
        assertTrue(f.phases.all { it == WifiRemotePhase.Idle }, "phases seen: ${f.phases}")
        assertNull(f.controller.owner.value)

        f.controller.connectAutomatically("camera")
        runCurrent()
        assertEquals(2, f.radio.calls)
        assertEquals(1, f.claims)
        assertEquals(1, f.opens)
        assertEquals(WifiRemotePhase.Ready, f.registry.get("camera")!!.wifiRemote.phase)
        f.controller.closeAndJoin()
    }

    @Test
    fun backDuringASuspendedPreflightCancelsItAndALateResultStartsNothingAndPublishesNothing() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val f = preflightFixture(ScriptedRadio { gate.await() })
        f.controller.connectAutomatically("camera")
        runCurrent()
        assertEquals(1, f.radio.calls)
        f.controller.disconnect("camera")
        runCurrent()
        assertNull(f.controller.owner.value, "the cancelled attempt gives up the gate")
        gate.complete(true) // the check "recovers" after Back: it must not start a connection
        runCurrent()
        assertEquals(0, f.claims)
        assertEquals(0, f.releases)
        assertEquals(0, f.opens)
        assertEquals(WifiRemotePhase.Idle, f.registry.get("camera")?.wifiRemote?.phase ?: WifiRemotePhase.Idle)
        assertTrue(f.phases.all { it == WifiRemotePhase.Idle }, "phases seen: ${f.phases}")
        assertNull(f.controller.owner.value)
    }

    @Test
    fun aLateFailedPreflightOfACancelledAttemptNeverOverwritesTheNewSessionsReady() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val f = preflightFixture(ScriptedRadio { call -> if (call == 1) gate.await() else true })
        f.controller.connectAutomatically("camera")
        runCurrent()
        f.controller.closeAndJoin("camera") // Back while the first check is still pending
        f.controller.connectAutomatically("camera") // the user starts again from the device page
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, f.registry.get("camera")!!.wifiRemote.phase)
        assertEquals(1, f.claims)
        gate.complete(false) // the first attempt's late "Wi-Fi is off"
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, f.registry.get("camera")!!.wifiRemote.phase)
        assertNull(f.registry.get("camera")!!.wifiRemote.failure)
        assertEquals("CAMERA", f.controller.owner.value)
        assertEquals(1, f.opens)
        assertEquals(0, f.releases)
    }

    @Test
    fun repeatedConnectDuringAPendingPreflightDoesNotStartASecondAttempt() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val f = preflightFixture(ScriptedRadio { gate.await() })
        f.controller.connectAutomatically("camera")
        assertEquals(WifiEntryResult.Reused, f.controller.switchPurpose("camera", WifiSessionPurpose.Browse))
        f.controller.connectAutomatically("camera")
        f.controller.connectAutomatically("other")
        runCurrent()
        assertEquals(1, f.radio.calls, "one managed attempt, one check")
        gate.complete(true)
        runCurrent()
        assertEquals(1, f.claims)
        assertEquals(1, f.opens)
        assertEquals(WifiRemotePhase.Ready, f.registry.get("camera")!!.wifiRemote.phase)
        f.controller.connectAutomatically("camera") // already running: still gated
        runCurrent()
        assertEquals(1, f.radio.calls)
        assertEquals(1, f.claims)
        assertNull(f.registry.get("other")?.wifiRemote?.takeIf { it.phase != WifiRemotePhase.Idle })
    }

    @Test
    fun backgroundingDuringAPendingPreflightCancelsItWithoutAnyClaim() = runTest {
        val gate = CompletableDeferred<Boolean>()
        val f = preflightFixture(ScriptedRadio { gate.await() })
        f.controller.connectAutomatically("camera")
        runCurrent()
        f.controller.onAppVisibilityChanged(false)
        runCurrent()
        gate.complete(true)
        runCurrent()
        assertNull(f.controller.owner.value)
        assertEquals(0, f.claims)
        assertEquals(0, f.opens)
        assertEquals(WifiRemotePhase.Idle, f.registry.get("camera")?.wifiRemote?.phase ?: WifiRemotePhase.Idle)
    }

    @Test
    fun aPreflightThatThrowsMapsToTheOldErrorsWithoutPhaseClaimOrOwnerAndAllowsARetry() = runTest {
        val thrown = listOf<Throwable>(
            WifiRemoteConnectException(WifiRemoteFailure.NetworkPermissionDenied),
            IllegalStateException("radio service died"),
        )
        val expected = listOf(WifiRemoteFailure.NetworkPermissionDenied, WifiRemoteFailure.ProtocolError)
        for ((index, error) in thrown.withIndex()) {
            val f = preflightFixture(ScriptedRadio { if (it == 1) throw error else true })
            f.controller.connectAutomatically("camera")
            runCurrent()
            val state = f.registry.get("camera")!!.wifiRemote
            assertEquals(WifiRemotePhase.Failed, state.phase, "$error")
            assertEquals(expected[index], state.failure, "$error")
            assertFalse(WifiRemotePhase.PreparingCamera in f.phases, "phases seen: ${f.phases}")
            assertEquals(0, f.claims)
            assertEquals(0, f.releases)
            assertEquals(0, f.opens)
            assertNull(f.controller.owner.value)
            // The failed attempt released the gate: the next try runs (and now passes).
            f.controller.connectAutomatically("camera")
            runCurrent()
            assertEquals(2, f.radio.calls)
            assertEquals(WifiRemotePhase.Ready, f.registry.get("camera")!!.wifiRemote.phase)
        }
    }

    @Test
    fun aPassingPreflightStillClaimsAndReachesReadyWithPreparingCameraPublishedFirst() = runTest {
        val f = preflightFixture(ScriptedRadio { true })
        f.controller.connectAutomatically("camera")
        runCurrent()
        assertEquals(1, f.claims)
        assertEquals(1, f.opens)
        assertEquals(WifiRemotePhase.Ready, f.registry.get("camera")!!.wifiRemote.phase)
        assertTrue(WifiRemotePhase.PreparingCamera in f.phases, "phases seen: ${f.phases}")
        assertEquals("CAMERA", f.controller.owner.value)
    }

    @Test
    fun pageDisposalAndViewModelClearCannotCloseANewSamePurposeVisit() = runTest {
        for (disposeFirst in listOf(true, false)) {
            val connections = mutableListOf<Connection>()
            var releases = 0
            var claims = 0
            val controller = WifiRemoteController(
                backgroundScope, CameraSessionRegistry(),
                { _, _ -> Connection().also(connections::add) },
                { claims++ }, { releases++ },
            )
            val model = WifiRemoteViewModel("camera", controller)
            val store = ViewModelStore().apply { put("old", model) }
            assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
            runCurrent()
            if (disposeFirst) controller.onRemoteScreenDisposed(model.visit)
            else model.disconnectAndExit {}
            val next = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
            assertEquals(WifiEntryResult.Started, controller.switchPurpose(next, "127.0.0.1"))
            runCurrent()
            store.clear()
            controller.onRemoteScreenDisposed(model.visit)
            controller.exitVisit(model.visit, userCancelledConnection = true)
            runCurrent()
            assertTrue(controller.ownsVisit(next))
            assertEquals(2, claims)
            assertEquals(1, releases)
            assertEquals(1, connections.first().cleanup.count { it == "connection" })
            assertFalse("connection" in connections.last().cleanup)
            controller.exitVisit(next)
            runCurrent()
            assertEquals(2, releases)
            assertEquals(1, connections.last().cleanup.count { it == "connection" })
        }
    }

    @Test
    fun reusingTheAttemptTransfersDisposalOwnershipToTheLatestVisit() = runTest {
        val connection = Connection()
        var releases = 0
        val controller = WifiRemoteController(
            backgroundScope, CameraSessionRegistry(), { _, _ -> connection }, {}, { releases++ },
        )
        val old = WifiRemoteVisit("camera", WifiSessionPurpose.RemoteControl)
        val current = WifiRemoteVisit("camera", WifiSessionPurpose.RemoteControl)
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(old, "127.0.0.1"))
        runCurrent()
        assertEquals(WifiEntryResult.Reused, controller.switchPurpose(current, "127.0.0.1"))
        controller.onRemoteScreenDisposed(old)
        controller.exitVisit(old)
        runCurrent()
        assertEquals(0, releases)
        assertTrue(controller.ownsVisit(current))
        controller.onRemoteScreenDisposed(current)
        controller.exitVisit(current)
        runCurrent()
        assertEquals(1, releases)
        assertEquals(1, connection.cleanup.count { it == "connection" })
    }

    @Test
    fun entryRefusalsPreserveTheOwnerAndAllowAnExplicitRetryForBothPurposes() = runTest {
        for (purpose in WifiSessionPurpose.entries) {
            val (controller, registry, connection) = backgroundFixture()
            val same = WifiRemoteVisit("camera", purpose)
            val other = WifiRemoteVisit("other", purpose)
            assertEquals(WifiEntryResult.OtherCamera, controller.switchPurpose(other, "127.0.0.1"))
            controller.downloadPhoto("camera", 42)
            // Refuse even before the accepted download publishes progress.
            assertEquals(WifiEntryResult.DownloadBusy, controller.switchPurpose(same, "127.0.0.1"))
            controller.onAppVisibilityChanged(false)
            assertEquals(WifiEntryResult.Interrupted, controller.switchPurpose(same, "127.0.0.1"))
            runCurrent()
            assertEquals("CAMERA", controller.owner.value)
            assertFalse("connection" in connection.cleanup)
            controller.onAppVisibilityChanged(true)
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
            assertEquals(WifiSessionPurpose.Browse, registry.get("camera")!!.wifiRemote.purpose)
            val result = controller.switchPurpose(same)
            if (purpose == WifiSessionPurpose.Browse) {
                assertEquals(WifiEntryResult.Reused, result)
            } else {
                assertEquals(WifiEntryResult.SetupUnavailable, result)
                assertFalse("connection" in connection.cleanup)
                assertEquals(WifiEntryResult.Started, controller.switchPurpose(same, "127.0.0.1"))
                runCurrent()
            }
            assertTrue(controller.ownsVisit(same))
            controller.closeAndJoin()
        }
    }

    @Test
    fun switchRevalidatesAfterJoiningAndDoesNotPreemptAConcurrentWinner() = runTest {
        for (interrupted in listOf(false, true)) {
            val gate = CompletableDeferred<Unit>()
            var opens = 0
            val controller = WifiRemoteController(
                backgroundScope, CameraSessionRegistry(),
                { _, _ -> Connection().also { if (++opens == 1) it.closeGate = gate } },
                {}, {},
            )
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            val next = WifiRemoteVisit("camera", WifiSessionPurpose.RemoteControl)
            val first = async { controller.switchPurpose(next, "127.0.0.1") }
            runCurrent()
            val concurrent = async { controller.switchPurpose(WifiRemoteVisit("camera", WifiSessionPurpose.Browse), "127.0.0.1") }
            runCurrent()
            assertFalse(first.isCompleted)
            assertFalse(concurrent.isCompleted)
            if (interrupted) {
                controller.onAppVisibilityChanged(false)
                controller.onAppVisibilityChanged(true)
            }
            gate.complete(Unit)
            runCurrent()
            if (interrupted) {
                assertEquals(WifiEntryResult.Interrupted, first.await())
                assertEquals(WifiEntryResult.Interrupted, concurrent.await())
                assertEquals(1, opens)
                assertNull(controller.owner.value)
            } else {
                assertEquals(WifiEntryResult.Started, first.await())
                assertEquals(WifiEntryResult.SessionChanged, concurrent.await())
                assertEquals(2, opens)
                assertTrue(controller.ownsVisit(next))
            }
            controller.closeAndJoin()
        }
    }

    @Test
    fun delayedContinueAndExitCannotAffectTheOtherPurpose() = runTest {
        for (purpose in WifiSessionPurpose.entries) {
            val registry = CameraSessionRegistry()
            var opens = 0
            val setup = object : WifiManualSetupConnector {
                override suspend fun prepare(identifier: String) = CameraWifiCredentials("camera", "password", null)
                override suspend fun open(credentials: CameraWifiCredentials, scope: CoroutineScope): WifiRemoteConnection =
                    Connection().also { opens++ }
            }
            val controller = WifiRemoteController(
                backgroundScope, registry, { _, _ -> error("manual setup expected") }, {}, {},
                manualSetupConnector = setup,
            )
            val old = WifiRemoteVisit("camera", purpose)
            val next = WifiRemoteVisit("camera", WifiSessionPurpose.entries.first { it != purpose })
            assertEquals(WifiEntryResult.Started, controller.switchPurpose(old))
            runCurrent()
            assertEquals(WifiEntryResult.Started, controller.switchPurpose(next))
            runCurrent()
            controller.continueManualConnection(old)
            controller.onRemoteScreenDisposed(old)
            controller.exitVisit(old)
            runCurrent()
            assertEquals(0, opens)
            assertEquals(WifiRemotePhase.AwaitingManualNetwork, registry.get("camera")!!.wifiRemote.phase)
            controller.continueManualConnection(next)
            runCurrent()
            assertEquals(1, opens)
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            controller.exitVisit(next)
            runCurrent()
        }
    }

    @Test
    fun homeWithoutDownloadClosesOnlyWifiOwnerAndNeverEitherCamerasGps() = runTest {
        val (controller, registry, connection) = backgroundFixture()
        controller.onAppVisibilityChanged(false)
        runCurrent()
        assertNull(controller.owner.value)
        assertTrue("connection" in connection.cleanup)
        assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
        assertEquals(WifiRemotePhase.Idle, registry.get("other")!!.wifiRemote.phase)
        controller.onAppVisibilityChanged(true)
        runCurrent()
        assertNull(controller.owner.value, "Foreground does not automatically reopen photo transfer")
    }

    @Test
    fun homeDuringBatchRetainsWholeBatchThenClosesAfterFinalSave() = runTest {
        val (controller, registry, connection) = backgroundFixture()
        val visit = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        assertTrue(controller.reuseVisit(visit))
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(42), WifiPhotoDownload(43)))
        runCurrent()
        controller.onAppVisibilityChanged(false)
        controller.onRemoteScreenDisposed(visit)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        assertFalse("connection" in connection.cleanup)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals("CAMERA", controller.owner.value, "First file does not end a multi-file exception")
        assertEquals(listOf(42L, 43L), connection.downloadedHandles)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertNull(controller.owner.value)
        assertTrue("connection" in connection.cleanup)
        assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
    }

    @Test
    fun clearingBrowserViewModelCannotCancelBackgroundDownloadButForegroundDisposalStillCloses() = runTest {
        for (background in listOf(true, false)) {
            val (controller, registry, connection) = backgroundFixture()
            val store = ViewModelStore()
            val model = WifiRemoteViewModel("camera", controller)
            assertTrue(controller.reuseVisit(model.visit))
            store.put("remote", model)
            controller.downloadPhoto("camera", 42)
            runCurrent()
            if (background) controller.onAppVisibilityChanged(false)
            store.clear()
            runCurrent()
            if (background) {
                assertEquals("CAMERA", controller.owner.value, "ViewModel lifetime does not own downloads")
                assertFalse("download" in connection.cleanup)
                connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
                runCurrent()
            }
            assertNull(controller.owner.value)
            assertTrue("connection" in connection.cleanup)
            assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
        }
    }

    @Test
    fun singleDownloadAlreadyAcceptedButNotYetScheduledAlsoSurvivesHome() = runTest {
        val (controller, _, connection) = backgroundFixture()
        controller.downloadPhoto("camera", 42)
        controller.onAppVisibilityChanged(false)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertNull(controller.owner.value)
        assertEquals(listOf(42L), connection.downloadedHandles)
    }

    @Test
    fun returningForegroundDuringDownloadCancelsPendingCloseAndItsDeadline() = runTest {
        val (controller, _, connection) = backgroundFixture(timeoutMs = 1_000)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        advanceTimeBy(500)
        controller.onAppVisibilityChanged(true)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals("CAMERA", controller.owner.value, "Finishing in foreground must not close")
        controller.onAppVisibilityChanged(false)
        runCurrent()
        assertNull(controller.owner.value)
    }

    @Test
    fun downloadFailureAndUserCancellationBothEndBackgroundException() = runTest {
        for (cancel in listOf(false, true)) {
            val (controller, registry, connection) = backgroundFixture()
            controller.downloadPhoto("camera", 42)
            runCurrent()
            controller.onAppVisibilityChanged(false)
            if (cancel) controller.cancelPhotoOperation("camera")
            else connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
            runCurrent()
            assertNull(controller.owner.value, "cancel=$cancel")
            assertTrue("download" in connection.cleanup)
            assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
        }
    }

    @Test
    fun taskRemovalOrRootBackCancelsDownloadImmediatelyWithoutChangingBleGps() = runTest {
        val (controller, registry, connection) = backgroundFixture()
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(42), WifiPhotoDownload(43)))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        controller.onAppVisibilityChanged(false)
        assertEquals("CAMERA", controller.owner.value)
        // Both Android explicit exits enter AppExitCoordinator.closeWifi -> closeAndJoin.
        controller.closeAndJoin()
        assertNull(controller.owner.value)
        assertTrue("download" in connection.cleanup)
        assertTrue("connection" in connection.cleanup)
        assertEquals(listOf(42L, 43L), connection.downloadedHandles)
        assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
    }

    @Test
    fun thumbnailLoadingIsNotAUserDownloadException() = runTest {
        val (controller, _, connection) = backgroundFixture(Connection().apply {
            thumbnailHook = { awaitCancellation() }
        })
        val rev = controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, listOf("file:42"), emptyList())
        runCurrent()
        assertEquals(listOf(42L), connection.thumbnailRequests)
        controller.onAppVisibilityChanged(false)
        runCurrent()
        assertNull(controller.owner.value)
        assertEquals(0, connection.downloads)
    }

    @Test
    fun previewLoadingIsNotAUserDownloadException() = runTest {
        val (controller, _, connection) = backgroundFixture(Connection())
        connection.screenPreviewGate = CompletableDeferred()
        controller.showPhotoPreview("camera", 42)
        runCurrent()
        assertEquals(listOf(42L), connection.screenPreviewRequests)
        controller.onAppVisibilityChanged(false)
        runCurrent()
        assertNull(controller.owner.value)
        assertEquals(0, connection.downloads)
    }

    @Test
    fun backgroundDeadlineIsBoundedAndRepeatedStopOrDisposeCannotExtendIt() = runTest {
        val (controller, registry, connection) = backgroundFixture(timeoutMs = 1_000)
        val visit = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        assertTrue(controller.reuseVisit(visit))
        controller.downloadPhoto("camera", 42)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        runCurrent()
        advanceTimeBy(600)
        controller.onAppVisibilityChanged(false)
        controller.onRemoteScreenDisposed(visit)
        advanceTimeBy(400)
        runCurrent()
        assertNull(controller.owner.value)
        assertTrue("download" in connection.cleanup)
        assertTrue("connection" in connection.cleanup)
        assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
    }

    @Test
    fun retiredBackgroundTimerCannotKillNewSameCameraSession() = runTest {
        val (controller, _, connection) = backgroundFixture(timeoutMs = 1_000)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        advanceTimeBy(500)
        controller.closeAndJoin()
        controller.onAppVisibilityChanged(true)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 43)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value, "Old attempt deadline cannot close replacement")
        assertEquals(listOf(42L, 43L), connection.downloadedHandles)
        advanceTimeBy(500)
        runCurrent()
        assertNull(controller.owner.value, "Replacement has its own bounded deadline")
    }

    @Test
    fun backgroundRejectsLateConnectAndDoesNotCloseADifferentDevicesSession() = runTest {
        val (controller, registry, _) = backgroundFixture()
        controller.onRemoteScreenDisposed(WifiRemoteVisit("other", WifiSessionPurpose.Browse))
        assertEquals("CAMERA", controller.owner.value)
        controller.onAppVisibilityChanged(false)
        runCurrent()
        controller.connect("other", "127.0.0.1")
        runCurrent()
        assertEquals(WifiRemoteFailure.EntryInterrupted, registry.get("other")?.wifiRemote?.failure)
        assertNull(controller.owner.value)
        assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
    }

    @Test
    fun automaticNetworkRequestStaysRegisteredUntilBackgroundDownloadFinishes() = runTest {
        val connection = Connection()
        var releases = 0
        val request = object : CameraNetworkRequest<String> {
            override val events = flow {
                emit(CameraNetworkEvent.Ready("camera-network", "192.168.122.1"))
                awaitCancellation()
            }
            override fun close() { releases++ }
        }
        val automatic = AutomaticWifiRemoteConnector<String>(
            { CameraWifiCredentials("DIRECT-camera", "secret-pass", null) }, { request },
            { _, _, _ -> connection },
        )
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> error("Manual not expected") }, {}, {},
            automaticConnector = automatic,
        )
        controller.connectAutomatically("camera")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        runCurrent()
        assertEquals(0, releases)
        assertEquals("CAMERA", controller.owner.value)
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertNull(controller.owner.value)
        assertEquals(1, releases)
    }

    private val pageSize = 60

    private fun kotlinx.coroutines.test.TestScope.openFirstDay(
        controller: WifiRemoteController,
        id: String = "camera",
    ) {
        controller.browseDates(id)
        runCurrent()
        val dateKey = controller.sessions.value[id.uppercase()]?.wifiRemote?.photoBrowser?.dates?.firstOrNull()?.key
        if (dateKey != null) {
            controller.browseDate(id, dateKey)
            runCurrent()
        }
    }

    private fun pagedConnection() = Connection().apply {
        photos = (0 until pageSize + 2).flatMap { index ->
            listOf(
                WifiCameraPhoto(
                    index * 2L,
                    "$index.JPG",
                    100,
                    "image/jpeg",
                    "",
                    captureId = "photo:$index"
                ),
                WifiCameraPhoto(
                    index * 2L + 1,
                    "$index.ARW",
                    100,
                    "image/x-sony-arw",
                    "",
                    captureId = "photo:$index"
                ),
            )
        }
    }

    private fun datedConnection() = Connection().apply {
        photos = listOf(
            WifiCameraPhoto(1L, "A.JPG", 100, "image/jpeg", "20240501T100000", captureId = "a"),
            WifiCameraPhoto(2L, "A.ARW", 100, "image/x-sony-arw", "20240501T100000", captureId = "a"),
            WifiCameraPhoto(3L, "B.JPG", 100, "image/jpeg", "20240502T100000", captureId = "b"),
        )
    }

    @Test
    fun dateBrowsingKeepsOneGenerationAndNeverReEnumeratesTheCard() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        var browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.open)
        assertFalse(browser.loading)
        assertEquals(listOf(DateGroup("2024-05-02", 1, 3L), DateGroup("2024-05-01", 1, 2L)), browser.dates)
        assertEquals(2, browser.totalObjects)
        assertNull(browser.dateKey)
        assertTrue(browser.photos.isEmpty())
        assertTrue(connection.thumbnailRequests.isEmpty(), "The day list starts no thumbnails")
        val generation = browser.browserGeneration
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals("2024-05-01", browser.dateKey)
        assertEquals(listOf(1L, 2L), browser.photos.map { it.handle })
        assertEquals(1, browser.totalObjects)
        assertEquals(generation, browser.browserGeneration)
        assertTrue(connection.thumbnailRequests.isEmpty(), "A day page waits for the viewport")
        controller.requestThumbnails("camera", browser.pageRevision, listOf("a"), emptyList())
        runCurrent()
        assertEquals(listOf(2L), connection.thumbnailRequests, "The RAW file is the capture's thumbnail")
        // The saved marker and the handle index outlive switching days (cross-date selection/download).
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        controller.downloadPhoto("camera", 1L)
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        controller.showDates("camera")
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertNull(browser.dateKey)
        assertTrue(browser.photos.isEmpty())
        assertEquals(generation, browser.browserGeneration)
        assertEquals(setOf(WifiPhotoDownload(1L)), browser.savedDownloads)
        controller.downloadPhoto("camera", 3L)
        runCurrent()
        assertEquals(listOf(1L, 3L), connection.downloadedHandles)
        controller.browseDate("camera", "2023-01-01")
        runCurrent()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey, "Unknown days are ignored")
        assertEquals(1, connection.catalogOpens)
        assertEquals(
            listOf("2024-05-01", "2024-05-02"), connection.dayRequests
        )
        // An explicit refresh is the only thing that opens a new generation and re-reads the card.
        controller.browseDates("camera")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.browserGeneration > generation)
        assertTrue(browser.savedDownloads.isEmpty())
        assertEquals(2, connection.catalogOpens)
        controller.closeAndJoin()
    }

    @Test
    fun failedDayListCanBeRetriedAndFlatBrowsingLeavesGroupedMode() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection().apply { failCatalog = true }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        var browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.failed)
        assertFalse(browser.loading)
        assertTrue(browser.dates.isEmpty())
        connection.failCatalog = false
        controller.browseDates("camera")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertFalse(browser.failed)
        assertEquals(2, browser.dates.size)
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals("2024-05-02", browser.dateKey)
        assertEquals(1, browser.photos.size)
        controller.closeAndJoin()
    }

    @Test
    fun blankAddressUsesManualConnectorWithoutBluetoothSetup() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        var receivedHost: String? = null
        val connector = object : WifiRemoteConnector {
            override val supportsAddressDiscovery = true
            override suspend fun open(host: String, scope: CoroutineScope): WifiRemoteConnection {
                receivedHost = host
                return connection
            }
        }
        val controller = WifiRemoteController(
            backgroundScope, registry, connector, {}, {},
            automaticConnector = testAutomaticConnector { _, _, _ -> error("Unexpected Bluetooth setup") },
        )
        assertTrue(controller.supportsAddressDiscovery)
        controller.connect("camera", "  ")
        runCurrent()
        assertEquals("", receivedHost)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        controller.closeAndJoin()
    }

    @Test
    fun viewerLoadsPairedJpegScreenPreviewOnDemandWithoutReplacingGridThumbnails() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 80)
        val controller = WifiRemoteController(
            backgroundScope,
            CameraSessionRegistry(),
            { _, _ -> connection },
            {},
            {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, listOf("photo:${pageSize - 2}"), emptyList())
        runCurrent()
        assertTrue(connection.screenPreviewRequests.isEmpty())
        val thumbnails = controller.thumbnails.value
        assertEquals(160, thumbnails.getValue((pageSize - 2) * 2L + 1).width)
        connection.screenPreviewGate = CompletableDeferred()
        model.openPhoto("photo:${pageSize - 2}")
        runCurrent()
        assertEquals(listOf((pageSize - 2) * 2L), connection.screenPreviewRequests)
        assertTrue(controller.photoPreview.value!!.loading)
        assertNull(controller.photoPreview.value!!.image)
        connection.screenPreviewGate!!.complete(Unit)
        runCurrent()
        assertEquals(1600, controller.photoPreview.value!!.image!!.width)
        assertFalse(controller.photoPreview.value!!.loading)
        assertEquals(thumbnails, controller.thumbnails.value)
        model.viewPhotoAt(pageSize - 2)
        runCurrent()
        assertEquals(listOf((pageSize - 2) * 2L), connection.screenPreviewRequests)
        model.closePhoto()
        assertNull(controller.photoPreview.value)
        controller.closeAndJoin()
    }

    @Test
    fun swipingDiscardsLatePreviewAndFailureKeepsBrowserUsable() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        connection.unavailablePreviews += 0L
        val delayed = CompletableDeferred<Unit>()
        connection.screenPreviewGate = delayed
        connection.ignorePreviewCancellation = true
        model.openPhoto("photo:0")
        runCurrent()
        connection.screenPreviewGate = null
        model.viewPhotoAt(1)
        runCurrent()
        assertEquals(2L, controller.photoPreview.value!!.handle)
        delayed.complete(Unit)
        runCurrent()
        assertEquals(2L, controller.photoPreview.value!!.handle)
        connection.failScreenPreview = true
        model.viewPhotoAt(2)
        runCurrent()
        assertNull(controller.photoPreview.value!!.image)
        assertFalse(controller.photoPreview.value!!.loading)
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.failed)
        model.viewPhotoAt(2)
        runCurrent()
        assertEquals(listOf(0L, 2L, 4L, 5L), connection.screenPreviewRequests)
        controller.closeAndJoin()
        assertNull(controller.photoPreview.value)
    }

    @Test
    fun downloadCancelsPendingPreviewAndDayChangeClearsIt() = runTest {
        val connection = twoDayConnection()
        val controller = WifiRemoteController(
            backgroundScope,
            CameraSessionRegistry(),
            { _, _ -> connection },
            {},
            {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        connection.screenPreviewGate = CompletableDeferred()
        model.openPhoto("photo:0")
        runCurrent()
        controller.downloadPhoto("camera", 1L)
        runCurrent()
        assertNull(controller.photoPreview.value)
        model.viewPhotoAt(1)
        runCurrent()
        assertEquals(listOf(0L), connection.screenPreviewRequests)
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        connection.screenPreviewGate = null
        runCurrent()
        model.viewPhotoAt(1)
        runCurrent()
        assertEquals(2L, controller.photoPreview.value!!.handle)
        model.closePhoto()
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        assertNull(controller.photoPreview.value)
        model.openPhoto("photo:2")
        runCurrent()
        assertEquals(4L, controller.photoPreview.value!!.handle)
        controller.closeAndJoin()
    }

    @Test
    fun photoViewerCrossesPageBoundariesInBothDirectionsAndBackReturnsToGrid() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.openPhoto("photo:${pageSize - 2}")
        assertEquals(pageSize - 2, model.viewedPhotoIndex)
        model.viewPhotoAt(pageSize - 1)
        assertEquals(pageSize - 1, model.viewedPhotoIndex)
        model.viewPhotoAt(pageSize)
        runCurrent()
        assertEquals(pageSize, model.viewedPhotoIndex)
        assertEquals(listOf(UNKNOWN_DATE_KEY), connection.dayRequests, "Viewing within a day makes no extra catalog request")
        val lastIndex = groupCameraPhotos(registry.get("camera")!!.wifiRemote.photoBrowser.photos).lastIndex
        model.viewPhotoAt(lastIndex)
        model.viewPhotoAt(lastIndex + 1)
        assertEquals(lastIndex, model.viewedPhotoIndex, "Stop at the end of the day")
        model.viewPhotoAt(0)
        model.viewPhotoAt(-1)
        assertEquals(0, model.viewedPhotoIndex, "Stop at the start of the day")
        model.navigateBack { error("Viewer must return to grid") }
        assertNull(model.viewedPhotoIndex)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(UNKNOWN_DATE_KEY, registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertEquals(1, connection.previewStarts)
        model.navigateBack { error("Grid must return to day list") }
        runCurrent()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { error("Day list must return to live view") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(2, connection.previewStarts)
        controller.closeAndJoin()
    }

    @Test
    fun failedDayLoadCanBeRetriedAndKeepsDayList() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        connection.failDay = true
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val failed = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(failed.failed)
        assertFalse(failed.loading)
        assertNull(failed.dateKey)
        connection.failDay = false
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val recovered = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals("2024-05-02", recovered.dateKey)
        assertFalse(recovered.failed)
        assertEquals(listOf("2024-05-02", "2024-05-02"), connection.dayRequests)
        controller.closeAndJoin()
    }

    @Test
    fun viewerNavigatesDuringDownloadAndSelectionTapsDoNotOpenIt() = runTest {
        val registry = CameraSessionRegistry()
        val connection = datedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        model.togglePhotoSelection("b")
        model.openPhoto("b")
        assertNull(model.viewedPhotoIndex)
        model.clearPhotoSelection()
        model.openPhoto("b")
        model.viewPhotoAt(-1)
        assertEquals(0, model.viewedPhotoIndex)
        controller.downloadPhoto("camera", 3)
        runCurrent()
        model.viewPhotoAt(0)
        assertEquals(0, model.viewedPhotoIndex, "Viewing loaded photos remains available during download")
        model.viewPhotoAt(1)
        assertEquals(0, model.viewedPhotoIndex, "Stops at the end of the day")
        controller.cancelPhotoOperation("camera")
        runCurrent()
        model.closePhoto()
        controller.showDates("camera")
        runCurrent()
        connection.dayGate = CompletableDeferred()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        model.previewPhoto("a")
        assertNull(model.viewedPhotoIndex, "previewPhoto must be refused while a day loads")
        connection.dayGate!!.complete(Unit)
        runCurrent()
        assertNull(model.viewedPhotoIndex, "Completing a day load must not reopen the viewer")
        assertEquals("2024-05-01", registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        controller.closeAndJoin()
    }

    private fun twoDayConnection() = Connection().apply {
        photos = listOf(
            WifiCameraPhoto(0L, "0.JPG", 100, "image/jpeg", "20240502T100000", captureId = "photo:0"),
            WifiCameraPhoto(1L, "0.ARW", 100, "image/x-sony-arw", "20240502T100000", captureId = "photo:0"),
            WifiCameraPhoto(2L, "1.JPG", 100, "image/jpeg", "20240502T090000", captureId = "photo:1"),
            WifiCameraPhoto(3L, "1.ARW", 100, "image/x-sony-arw", "20240502T090000", captureId = "photo:1"),
            WifiCameraPhoto(4L, "2.JPG", 100, "image/jpeg", "20240501T100000", captureId = "photo:2"),
            WifiCameraPhoto(5L, "2.ARW", 100, "image/x-sony-arw", "20240501T100000", captureId = "photo:2"),
            WifiCameraPhoto(6L, "3.JPG", 100, "image/jpeg", "20240501T090000", captureId = "photo:3"),
            WifiCameraPhoto(7L, "3.ARW", 100, "image/x-sony-arw", "20240501T090000", captureId = "photo:3"),
        )
    }

    @Test
    fun previewKeepsSelectionAndModeAcrossDaysAndViewerCanToggleThePhoto() = runTest {
        val registry = CameraSessionRegistry()
        val connection = twoDayConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        // Cross-day selection: one capture on 2024-05-02, one on 2024-05-01.
        model.togglePhotoSelection("photo:0")
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        model.reconcilePhotoSelection()
        model.togglePhotoSelection("photo:2")
        val selection = model.selectedPhotoIds.toList()
        assertEquals(listOf("photo:0", "photo:2"), selection)

        // Tap-to-open stays guarded by selection mode; the magnifier entry is not.
        model.openPhoto("photo:3")
        assertNull(model.viewedPhotoIndex)
        model.previewPhoto("photo:3")
        assertEquals(1, model.viewedPhotoIndex)
        assertEquals(selection, model.selectedPhotoIds.toList(), "Opening a preview must not touch the selection")

        // The viewer toggles the photo it shows; the selection mode survives either way.
        model.togglePhotoSelection("photo:3")
        assertEquals(selection + "photo:3", model.selectedPhotoIds.toList())
        model.togglePhotoSelection("photo:3")
        assertEquals(selection, model.selectedPhotoIds.toList())
        model.togglePhotoSelection("photo:2") // deselect the first 2024-05-01 capture
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        // Swiping to a neighbour on the same day is unchanged and keeps the selection.
        model.viewPhotoAt(0)
        assertEquals(0, model.viewedPhotoIndex)
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())

        // Closing returns to the grid with selection (and thereby selection mode) intact.
        model.closePhoto()
        assertNull(model.viewedPhotoIndex)
        model.reconcilePhotoSelection()
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        assertTrue(model.selectedPhotoIds.isNotEmpty())

        // Unknown captures (not on this page) cannot be previewed.
        model.previewPhoto("photo:0")
        assertNull(model.viewedPhotoIndex, "photo:0 is on page 1, not the current page")
        model.previewPhoto("missing")
        assertNull(model.viewedPhotoIndex)

        // A refresh still invalidates the selection even if a preview happened in between.
        model.previewPhoto("photo:$pageSize")
        model.closePhoto()
        openFirstDay(controller)
        model.reconcilePhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun batchSummaryIsClearedWhenTheSelectionChanges() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val summary = WifiBatchSummary(3, mapOf(WifiSkipReason.NoJpeg to 1))
        model.togglePhotoSelection("photo:0")
        model.recordBatchSummary(summary)
        assertEquals(summary, model.batchSummary)
        model.togglePhotoSelection("photo:1")
        assertNull(model.batchSummary)
        model.recordBatchSummary(summary)
        model.clearPhotoSelection()
        assertNull(model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun batchSummarySettlesOnceCompleteAndSurvivesPreviewRoundTrips() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        // Real batch flow: record the plan's summary, then actually download it.
        model.recordBatchSummary(WifiBatchSummary(2, emptyMap()))
        assertFalse(model.batchSummarySettled(), "a pending batch must not show the summary yet")
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0), WifiPhotoDownload(2)))
        runCurrent()
        assertFalse(model.batchSummarySettled(), "an in-flight batch must not show the summary")
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Saved, transfer.status)
        assertTrue(model.batchSummarySettled(), "a finished batch must be settled")
        // Preview round-trip: the viewer clears the transfer result, but the VM keeps the
        // settled state and the selection.
        model.previewPhoto("photo:0")
        assertEquals(0, model.viewedPhotoIndex)
        assertTrue(model.batchSummarySettled(), "opening the viewer must keep the settled summary")
        model.closePhoto()
        assertNull(model.viewedPhotoIndex)
        assertTrue(model.batchSummarySettled(), "returning to the grid must keep the settled summary")
        assertEquals(
            listOf("photo:0", "photo:1"), model.selectedPhotoIds.toList(),
            "a preview round-trip must not touch the selection"
        )
        controller.closeAndJoin()
    }

    @Test
    fun batchSummarySettlementResetsForNewBatchesFailuresAndSelectionChanges() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        // Batch A (one file) runs to completion and latches.
        model.togglePhotoSelection("photo:0")
        model.recordBatchSummary(WifiBatchSummary(1, emptyMap()))
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0)))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertTrue(model.batchSummarySettled(), "the finished batch must be settled")
        // Preview round-trip: the transfer result is cleared back to Idle, the latch stays.
        model.previewPhoto("photo:0")
        model.closePhoto()
        assertEquals(
            WifiImageTransferStatus.Idle,
            registry.get("camera")!!.wifiRemote.imageTransfer.status,
            "the preview round-trip must clear the transfer result",
        )
        assertTrue(model.batchSummarySettled(), "the latch must survive the preview round-trip")
        // Batch B: equal value, different instance — recording it must reset the settled state.
        model.togglePhotoSelection("photo:1")
        model.recordBatchSummary(WifiBatchSummary(1, emptyMap()))
        assertFalse(model.batchSummarySettled(), "a new batch must reset the settled state")
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(2)))
        runCurrent()
        assertFalse(model.batchSummarySettled(), "an in-flight batch must not settle")
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
        runCurrent()
        assertFalse(model.batchSummarySettled(), "a failed batch must not settle")
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(2)))
        runCurrent()
        assertFalse(model.batchSummarySettled(), "a retried batch must not settle while in flight")
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Cancelled))
        runCurrent()
        assertFalse(model.batchSummarySettled(), "a cancelled batch must not settle")
        // Batch C truly succeeds: another preview round-trip must latch the NEW summary —
        // impossible if recording it never cleared the old settled instance.
        model.togglePhotoSelection("photo:2")
        model.recordBatchSummary(WifiBatchSummary(1, emptyMap()))
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(4)))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertTrue(model.batchSummarySettled(), "the finished retry must settle again")
        model.previewPhoto("photo:2")
        model.closePhoto()
        assertEquals(
            WifiImageTransferStatus.Idle,
            registry.get("camera")!!.wifiRemote.imageTransfer.status,
        )
        assertTrue(
            model.batchSummarySettled(),
            "a settled new batch must survive a preview round-trip (old latch must not block re-latching)",
        )
        // Changing the selection clears the summary entirely.
        model.togglePhotoSelection("photo:3")
        assertNull(model.batchSummary)
        assertFalse(model.batchSummarySettled())
        controller.closeAndJoin()
    }

    @Test
    fun singlePhotoDownloadDropsAFailedOneFileBatchSummary() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        // A one-file batch for photo:0 fails.
        model.togglePhotoSelection("photo:0")
        model.recordBatchSummary(WifiBatchSummary(1, emptyMap()))
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0)))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
        runCurrent()
        assertFalse(model.batchSummarySettled())
        // Magnifier preview of another capture, then a single download from the viewer.
        model.previewPhoto("photo:1")
        assertEquals(1, model.viewedPhotoIndex)
        model.downloadSingleCapture(listOf(WifiPhotoDownload(2))) { controller.downloadPhotos("camera", it) }
        assertNull(model.batchSummary, "a single download must drop the batch summary")
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        model.closePhoto()
        assertNull(model.batchSummary, "closing the viewer must not resurrect the batch summary")
        assertFalse(
            model.batchSummarySettled(),
            "the failed one-file batch must not settle off a single save elsewhere",
        )
        val saved = registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
        assertTrue(WifiPhotoDownload(0) !in saved, "photo:0 must remain unsaved")
        assertTrue("photo:0" in model.selectedPhotoIds, "photo:0 must stay selected")
        controller.closeAndJoin()
    }

    @Test
    fun singlePhotoDownloadClearsASettledBatchSummaryWhileBusy() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        // Batch A completes and latches.
        model.togglePhotoSelection("photo:0")
        model.recordBatchSummary(WifiBatchSummary(1, emptyMap()))
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0)))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertTrue(model.batchSummarySettled())
        model.previewPhoto("photo:0")
        assertTrue(model.batchSummarySettled(), "opening the viewer must keep the settled summary")
        // From the viewer: a single download that blocks busy.
        model.downloadSingleCapture(listOf(WifiPhotoDownload(2))) { controller.downloadPhotos("camera", it) }
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        assertFalse(model.batchSummarySettled(), "a busy single download must hide the settled summary")
        model.closePhoto()
        assertNull(model.batchSummary, "returning to the grid must not resurrect the batch summary")
        assertFalse(model.batchSummarySettled())
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchReplacesASettledJpegOnlyBatchSummaryLatchedAcrossAPreview() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        // JpegOnly batch A (two JPGs) runs to completion and latches.
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state(), download)
        runCurrent()
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        val summaryA = model.batchSummary
        assertEquals(WifiBatchSummary(2, emptyMap()), summaryA)
        // A preview round-trip clears the transfer result; the summary stays latched.
        model.previewPhoto("photo:0")
        runCurrent()
        model.closePhoto()
        runCurrent()
        assertEquals(WifiImageTransferStatus.Idle, state().imageTransfer.status)
        assertTrue(model.batchSummarySettled(), "batch A is latched across the preview")
        // Original batch B, same selection: only the RAW files are still missing.
        val summaryB = model.batchPlan(WifiFormatPolicy.Original, state()).toSummary()
        var submitted: List<WifiPhotoDownload>? = null
        model.requestBatchDownload(WifiFormatPolicy.Original, state()) { downloads ->
            // The new batch's own summary is recorded before it is submitted, so the latched
            // summary of A can neither show nor settle off B's result.
            assertEquals(summaryB, model.batchSummary)
            assertFalse(model.batchSummarySettled(), "the latched summary of A must be dropped")
            submitted = downloads
            download(downloads)
        }
        assertEquals(listOf(WifiPhotoDownload(1), WifiPhotoDownload(3)), submitted)
        runCurrent()
        assertFalse(shouldShowBatchSummary(model.batchSummarySettled(), state().imageTransfer))
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        assertEquals(summaryB, model.batchSummary)
        assertTrue(shouldShowBatchSummary(model.batchSummarySettled(), state().imageTransfer))
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchMustNotSettleAFailedJpegOnlySummary() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        fun state() = registry.get("camera")!!.wifiRemote
        val download: (List<WifiPhotoDownload>) -> Unit = { controller.downloadPhotos("camera", it) }
        // A one-file JpegOnly batch A fails.
        model.togglePhotoSelection("photo:0")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state(), download)
        runCurrent()
        val summaryA = model.batchSummary
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Failed))
        runCurrent()
        assertFalse(model.batchSummarySettled(), "the failed batch A must not settle")
        // Original batch B of the same selection (JPG + RAW) succeeds: only B's own summary settles.
        model.requestBatchDownload(WifiFormatPolicy.Original, state(), download)
        runCurrent()
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        val transfer = state().imageTransfer
        assertEquals(WifiImageTransferStatus.Saved, transfer.status)
        assertTrue(model.batchSummary != summaryA, "batch A's summary was replaced by B's")
        assertEquals(WifiBatchSummary(2, emptyMap()), model.batchSummary)
        assertTrue(shouldShowBatchSummary(model.batchSummarySettled(), transfer))
        controller.closeAndJoin()
    }

    @Test
    fun previewIsRefusedWhileATransferIsBusyAndKeepsBatchSummaryAndSelection() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        // Park the download so the transfer stays busy (Downloading) until the gate opens.
        connection.downloadResults = Channel()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        val summary = WifiBatchSummary(3, mapOf(WifiSkipReason.NoJpeg to 1))
        model.recordBatchSummary(summary)
        controller.downloadPhoto("camera", connection.photos.first().handle)
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        // The magnifier entry must not open the viewer mid-transfer, must not clear the
        // pending batch summary, and must not touch the selection.
        model.previewPhoto("photo:0")
        assertNull(model.viewedPhotoIndex, "previewPhoto must be refused while the transfer is busy")
        assertEquals(summary, model.batchSummary)
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        controller.cancelPhotoOperation("camera")
        runCurrent()
        // Once idle again, preview works and still keeps summary and selection.
        model.previewPhoto("photo:0")
        assertEquals(0, model.viewedPhotoIndex)
        assertEquals(summary, model.batchSummary)
        assertEquals(listOf("photo:0"), model.selectedPhotoIds.toList())
        model.closePhoto()
        assertNull(model.viewedPhotoIndex)
        assertEquals(summary, model.batchSummary, "closing the preview must keep the batch summary")
        controller.closeAndJoin()
    }

    @Test
    fun previewIsRefusedWhileADayLoadIsInFlight() = runTest {
        val registry = CameraSessionRegistry()
        val connection = twoDayConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        connection.dayGate = CompletableDeferred()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
        model.previewPhoto("photo:2")
        assertNull(model.viewedPhotoIndex, "previewPhoto must be refused while the day loads")
        connection.dayGate!!.complete(Unit)
        runCurrent()
        model.previewPhoto("photo:2")
        assertEquals(0, model.viewedPhotoIndex)
        controller.closeAndJoin()
    }

    private class ManualSetup(private val connection: Connection) : WifiManualSetupConnector {
        val credentials = CameraWifiCredentials("DIRECT-camera", "secret-pass", null)
        var preparations = 0
        var opens = 0
        var prepareGate: CompletableDeferred<Unit>? = null
        var openGate: CompletableDeferred<Unit>? = null
        var missingCredentials = false
        var openFailure: WifiRemoteFailure? = null
        override suspend fun prepare(identifier: String): CameraWifiCredentials? {
            preparations++
            prepareGate?.await()
            return credentials.takeUnless { missingCredentials }
        }

        override suspend fun open(
            credentials: CameraWifiCredentials,
            scope: kotlinx.coroutines.CoroutineScope
        ): WifiRemoteConnection {
            assertTrue(credentials === this.credentials)
            opens++
            openGate?.await()
            openFailure?.let { throw WifiRemoteConnectException(it) }
            return connection
        }
    }

    @Test
    fun manualSetupSurvivesWifiSettingsAndWaitsForExplicitConfirmation() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val setup = ManualSetup(connection)
        val controls = mutableListOf<String>()
        val controller = WifiRemoteController(
            backgroundScope,
            registry,
            { _, _ -> error("Must detect the camera network") },
            { controls += "claim" },
            { controls += "release" },
            manualSetupConnector = setup
        )
        assertFalse(controller.supportsAutomaticConnection)
        assertTrue(controller.supportsManualSetup)
        controller.continueManualConnection("camera")
        controller.prepareManualConnection("camera")
        runCurrent()
        val waiting = registry.get("camera")!!.wifiRemote
        assertEquals(WifiRemotePhase.AwaitingManualNetwork, waiting.phase)
        assertEquals("DIRECT-camera", waiting.manualNetwork?.ssid)
        assertEquals("secret-pass", waiting.manualNetwork?.password)
        assertFalse(waiting.toString().contains("secret-pass"))
        assertFalse(waiting.toString().contains("DIRECT-camera"))
        controller.prepareManualConnection("camera")
        controller.continueManualConnection("other-camera")
        advanceTimeBy(30.seconds)
        runCurrent()
        assertEquals(1, setup.preparations)
        assertEquals(0, setup.opens)
        assertEquals(listOf("claim"), controls)
        assertEquals("CAMERA", controller.owner.value)

        controller.continueManualConnection("camera")
        assertEquals(WifiRemotePhase.OpeningSession, registry.get("camera")!!.wifiRemote.phase)
        controller.continueManualConnection("camera")
        runCurrent()
        assertEquals(1, setup.opens)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertNull(registry.get("camera")!!.wifiRemote.manualNetwork)
        controller.closeAndJoin()
        assertNull(controller.owner.value)
        assertEquals(listOf("claim", "release"), controls)
        assertTrue("connection" in connection.cleanup)
    }

    @Test
    fun closingManualSetupClearsCredentialsAndReleasesControlsWithoutOpeningSockets() = runTest {
        val registry = CameraSessionRegistry()
        val setup = ManualSetup(Connection())
        var releases = 0
        val controller = WifiRemoteController(
            backgroundScope,
            registry,
            { _, _ -> error("Not manual IP entry") },
            {},
            { releases++ },
            manualSetupConnector = setup
        )
        controller.prepareManualConnection("camera")
        runCurrent()
        controller.closeAndJoin("camera")
        assertEquals(0, setup.opens)
        assertEquals(1, releases)
        assertNull(controller.owner.value)
        assertNull(registry.get("camera")?.wifiRemote?.manualNetwork)
        controller.continueManualConnection("camera")
        runCurrent()
        assertEquals(0, setup.opens)
    }

    @Test
    fun failedManualJoinClearsCredentialsAndAllowsAnotherPreparation() = runTest {
        val registry = CameraSessionRegistry()
        val setup =
            ManualSetup(Connection()).apply { openFailure = WifiRemoteFailure.JoinCameraWifi }
        val controller = WifiRemoteController(
            backgroundScope,
            registry,
            { _, _ -> error("Not manual IP entry") },
            {},
            {},
            manualSetupConnector = setup
        )
        controller.prepareManualConnection("camera")
        runCurrent()
        controller.continueManualConnection("camera")
        runCurrent()
        assertEquals(WifiRemoteFailure.JoinCameraWifi, registry.get("camera")!!.wifiRemote.failure)
        assertNull(registry.get("camera")!!.wifiRemote.manualNetwork)
        assertNull(controller.owner.value)
        controller.prepareManualConnection("camera")
        runCurrent()
        assertEquals(2, setup.preparations)
        assertEquals(
            WifiRemotePhase.AwaitingManualNetwork,
            registry.get("camera")!!.wifiRemote.phase
        )
        controller.closeAndJoin()
    }

    @Test
    fun unsuccessfulBluetoothPreparationDoesNotOfferManualJoin() = runTest {
        val registry = CameraSessionRegistry()
        val setup = ManualSetup(Connection()).apply { missingCredentials = true }
        var releases = 0
        val controller = WifiRemoteController(
            backgroundScope,
            registry,
            { _, _ -> error("Not manual IP entry") },
            {},
            { releases++ },
            manualSetupConnector = setup
        )
        controller.prepareManualConnection("camera")
        runCurrent()
        assertEquals(
            WifiRemoteFailure.CameraSetupFailed,
            registry.get("camera")!!.wifiRemote.failure
        )
        assertNull(registry.get("camera")!!.wifiRemote.manualNetwork)
        assertEquals(0, setup.opens)
        assertEquals(1, releases)
        assertNull(controller.owner.value)
    }

    @Test
    fun preparationAndSessionOpeningWaitUntilExplicitlyCancelled() = runTest {
        val registry = CameraSessionRegistry()
        val setup = ManualSetup(Connection()).apply { prepareGate = CompletableDeferred() }
        val controller = WifiRemoteController(
            backgroundScope,
            registry,
            { _, _ -> error("Not manual IP entry") },
            {},
            {},
            manualSetupConnector = setup
        )
        controller.prepareManualConnection("camera")
        runCurrent()
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        controller.closeAndJoin()
        assertNull(controller.owner.value)
        setup.prepareGate = null
        setup.openGate = CompletableDeferred()
        controller.prepareManualConnection("camera")
        runCurrent()
        controller.continueManualConnection("camera")
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        controller.closeAndJoin()
        assertEquals(1, setup.opens)
        assertNull(controller.owner.value)
        assertNull(registry.get("camera")?.wifiRemote?.manualNetwork)
    }

    @Test
    fun sessionStaysOpenUntilExplicitlyDisconnected() = runTest {
        val connection = Connection().apply { shutdownEnabled = true }
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        advanceTimeBy(60.seconds)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertEquals(1, connection.previewStarts)
        assertTrue(connection.cleanup.isEmpty())
        controller.closeAndJoin()
        assertNull(controller.owner.value)
        assertEquals(listOf("preview", "wifi-off", "connection"), connection.cleanup)
    }

    @Test
    fun backFromGalleryResumesPreviewBeforeLeavingTheRemoteScreen() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        var exits = 0
        val close = { exits++; controller.disconnect("camera") }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)

        // Day grid -> day list -> leave browser (resume live view) -> close screen.
        model.navigateBack(close)
        runCurrent()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)

        model.navigateBack(close)
        runCurrent()

        assertEquals(0, exits)
        assertEquals("CAMERA", controller.owner.value)
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(2, connection.previewStarts)
        assertFalse("connection" in connection.cleanup)

        model.navigateBack(close)
        runCurrent()
        assertEquals(1, exits)
        assertTrue("connection" in connection.cleanup)
    }

    @Test
    fun backDuringDownloadDoesNotDisconnectOrLeaveTheGallery() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42L)
        runCurrent()

        model.navigateBack { error("Busy gallery must not exit remote shooting") }
        runCurrent()

        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(UNKNOWN_DATE_KEY, registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        assertFalse("connection" in connection.cleanup)
        controller.cancelPhotoOperation("camera")
        runCurrent()
        model.navigateBack { error("Grid must return to day list") }
        runCurrent()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { error("Day list must return to live view") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(2, connection.previewStarts)
        controller.closeAndJoin()
    }

    @Test
    fun propertyProbeReportsEachOutcomeAndCoalescesRepeatedTaps() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        fun state() = registry.get("camera")!!.wifiRemote
        for ((index, outcome) in listOf(PropertyProbeStatus.Unsupported, PropertyProbeStatus.Failed, PropertyProbeStatus.Recorded).withIndex()) {
            val response = CompletableDeferred<PropertyProbeStatus>()
            var reads = 0
            connection.probe = { reads++; response.await() }
            controller.probeProperties("camera")
            controller.probeProperties("camera")
            runCurrent()
            assertEquals(1, reads)
            assertEquals(PropertyProbeStatus.Reading, state().propertyProbe)
            response.complete(outcome)
            runCurrent()
            assertEquals(outcome, state().propertyProbe)
            assertEquals(index + 1, state().probeAttempt)
        }
        controller.closeAndJoin()
    }

    @Test
    fun disconnectFinishesCaptureAndPreviewCleanupBeforeClosingConnection() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, { connection.cleanup += "ble" })
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        controller.capture("camera")
        controller.capture("camera")
        runCurrent()
        assertEquals(1, connection.captures)
        controller.disconnect("camera")
        runCurrent()
        assertEquals(setOf("preview", "capture"), connection.cleanup.take(2).toSet())
        assertEquals(listOf("connection", "ble"), connection.cleanup.takeLast(2))
        assertNull(controller.owner.value)
        assertNull(registry.get("camera"))
    }

    @Test
    fun networkFailureSurvivesCleanupAndSuccessfulRetryClearsGuidance() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        var fail = true
        var releases = 0
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ ->
            if (fail) throw WifiRemoteConnectException(WifiRemoteFailure.NetworkConnectionFailed)
            connection
        }, {}, { releases++ })
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        assertEquals(
            WifiRemoteFailure.NetworkConnectionFailed,
            registry.get("camera")!!.wifiRemote.failure
        )
        assertEquals(1, releases)
        assertNull(controller.owner.value)

        fail = false
        controller.connect("camera", "127.0.0.1")
        assertNull(registry.get("camera")!!.wifiRemote.failure)
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        controller.closeAndJoin()
    }

    @Test
    fun failedOpenCanRetryAndNeverCreatesDuplicateSessions() = runTest {
        val registry = CameraSessionRegistry()
        var opens = 0
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ ->
            opens++
            throw WifiRemoteConnectException(WifiRemoteFailure.JoinCameraWifi)
        }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        assertEquals(WifiRemoteFailure.JoinCameraWifi, registry.get("camera")?.wifiRemote?.failure)
        assertNull(controller.owner.value)
        controller.connect("camera", "127.0.0.1")
        controller.connect("other", "127.0.0.1")
        runCurrent()
        assertEquals(2, opens)
        assertNull(registry.get("other"))
    }

    @Test
    fun captureConfirmationDisappearsAfterThreeSeconds() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.capture("camera")
        connection.result.complete(WifiCaptureStatus.Captured)
        runCurrent()
        advanceTimeBy(2.seconds)
        assertEquals(WifiCaptureStatus.Captured, registry.get("camera")!!.wifiRemote.capture)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(WifiCaptureStatus.Idle, registry.get("camera")!!.wifiRemote.capture)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        controller.closeAndJoin()
    }

    @Test
    fun oldConfirmationTimerCannotClearANewerShotOrItsResult() = runTest {
        for (pending in listOf(false, true)) {
            val registry = CameraSessionRegistry()
            val connection = Connection()
            val controller =
                WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            controller.capture("camera")
            connection.result.complete(WifiCaptureStatus.Captured)
            runCurrent()
            advanceTimeBy(2.seconds)
            connection.result = CompletableDeferred()
            controller.capture("camera")
            if (!pending) connection.result.complete(WifiCaptureStatus.Captured)
            runCurrent()
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(
                if (pending) WifiCaptureStatus.Shooting else WifiCaptureStatus.Captured,
                registry.get("camera")!!.wifiRemote.capture,
            )
            if (pending) {
                connection.result.complete(WifiCaptureStatus.Captured)
                runCurrent()
                advanceTimeBy(2.seconds)
                assertEquals(
                    WifiCaptureStatus.Captured,
                    registry.get("camera")!!.wifiRemote.capture
                )
            }
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(WifiCaptureStatus.Idle, registry.get("camera")!!.wifiRemote.capture)
            controller.closeAndJoin()
        }
    }

    @Test
    fun reportsConfirmedCaptureAndClosesOnNetworkLossWithoutRetry() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.capture("camera")
        runCurrent()
        connection.result.complete(WifiCaptureStatus.Captured)
        runCurrent()
        assertEquals(WifiCaptureStatus.Captured, registry.get("camera")?.wifiRemote?.capture)
        connection.losses.send(Unit)
        runCurrent()
        assertEquals(WifiRemoteFailure.NetworkLost, registry.get("camera")?.wifiRemote?.failure)
        assertEquals(1, connection.captures)
        assertNull(controller.owner.value)
    }

    @Test
    fun cancellationWhileOpeningReleasesBleOwnership() = runTest {
        var released = false
        val controller = WifiRemoteController(backgroundScope, CameraSessionRegistry(), { _, _ -> awaitCancellation() },
            {}, { released = true })
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.closeAndJoin()
        assertTrue(released)
        assertNull(controller.owner.value)
    }

    @Test
    fun cancellationBeforeDispatchDoesNotLeaveBusyOwner() = runTest {
        val controller = WifiRemoteController(backgroundScope, CameraSessionRegistry(), { _, _ -> awaitCancellation() }, {}, {})
        controller.connect("camera", "127.0.0.1")
        controller.disconnect()
        runCurrent()
        assertNull(controller.owner.value)
    }

    @Test
    fun automaticApprovalUsesSessionStateAndExcludesAnotherAttempt() = runTest {
        val registry = CameraSessionRegistry()
        var attempts = 0
        var released = false
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> error("Not manual") }, {},
            { released = true }, testAutomaticConnector { id, _, onPhase ->
                assertEquals("CAMERA", id)
                attempts++
                onPhase(WifiRemotePhase.AwaitingNetworkApproval)
                awaitCancellation()
            })
        controller.connectAutomatically("camera")
        runCurrent()
        assertEquals(WifiRemotePhase.AwaitingNetworkApproval, registry.get("camera")?.wifiRemote?.phase)
        controller.connectAutomatically("other")
        controller.connect("other", "127.0.0.1")
        controller.capture("camera")
        assertEquals(1, attempts)
        controller.closeAndJoin()
        assertTrue(released)
        assertNull(controller.owner.value)
    }

    @Test
    fun disconnectRequestsWifiOffAfterPreviewCleanupAndBeforeClosingSockets() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection().apply { shutdownEnabled = true }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.closeAndJoin()
        assertEquals(listOf("preview", "wifi-off", "connection"), connection.cleanup)
        assertEquals(WifiShutdownStatus.Requested, registry.get("camera")?.wifiRemote?.wifiShutdown)
    }

    @Test
    fun connectionLossDoesNotAttemptWifiShutdown() = runTest {
        val connection = Connection().apply { shutdownEnabled = true }
        val controller = WifiRemoteController(
            backgroundScope,
            CameraSessionRegistry(),
            { _, _ -> connection },
            {},
            {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        connection.losses.send(Unit)
        runCurrent()
        assertFalse("wifi-off" in connection.cleanup)
    }

    @Test
    fun browserPausesPreviewBlocksCaptureAndPreventsDuplicateDownloads() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.capture("camera")
        runCurrent()
        assertEquals(listOf("preview", "browse"), connection.cleanup)
        assertEquals(0, connection.captures)
        controller.downloadPhoto("camera", 42L)
        controller.downloadPhoto("camera", 42L)
        runCurrent()
        assertEquals(1, connection.downloads)
        connection.downloadResult.complete(
            WifiImageTransferState(
                WifiImageTransferStatus.Saved,
                "DSC.JPG"
            )
        )
        runCurrent()
        controller.downloadPhoto("camera", 42L)
        runCurrent()
        assertEquals(1, connection.downloads)
        assertEquals(setOf(WifiPhotoDownload(42)), registry.get("camera")?.wifiRemote?.photoBrowser?.savedDownloads)
        controller.leavePhotoBrowser("camera")
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        controller.closeAndJoin()
        assertEquals(
            listOf("browse-close", "preview", "connection"),
            connection.cleanup.takeLast(3)
        )
    }

    @Test
    fun navigatingPhotosClearsSavedMessagesButRetainsDownloadedFiles() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection().apply {
            downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.openPhoto("photo:0")
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        assertEquals("0.JPG", registry.get("camera")!!.wifiRemote.imageTransfer.filename)
        model.viewPhotoAt(0)
        controller.clearPhotoTransferResult("other-camera")
        assertEquals(
            WifiImageTransferStatus.Saved,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        model.viewPhotoAt(1)
        assertEquals(WifiImageTransferState(), registry.get("camera")!!.wifiRemote.imageTransfer)
        controller.downloadPhoto("camera", 2L)
        runCurrent()
        assertEquals(
            WifiImageTransferStatus.Saved,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        model.closePhoto()
        assertEquals(WifiImageTransferState(), registry.get("camera")!!.wifiRemote.imageTransfer)
        controller.downloadPhoto("camera", 4L)
        runCurrent()
        model.openPhoto("photo:3")
        assertEquals(WifiImageTransferState(), registry.get("camera")!!.wifiRemote.imageTransfer)
        assertEquals(
            setOf(WifiPhotoDownload(0L), WifiPhotoDownload(2L), WifiPhotoDownload(4L)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads,
        )
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        assertEquals(3, connection.downloads)
        controller.closeAndJoin()
    }

    @Test
    fun clearingResultsPreservesDownloadsAndConversionsInProgress() = runTest {
        for (format in WifiPhotoDownloadFormat.entries) {
            val registry = CameraSessionRegistry()
            val connection = Connection().apply {
                photos = listOf(
                    WifiCameraPhoto(
                        42L,
                        "PHOTO.HIF",
                        100L,
                        "image/heif",
                        "",
                        captureId = "photo"
                    )
                )
            }
            val controller =
                WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
            val model = WifiRemoteViewModel("camera", controller)
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)
            controller.downloadPhoto("camera", 42L, format)
            runCurrent()
            val progress = registry.get("camera")!!.wifiRemote.imageTransfer
            assertTrue(progress.busy)
            controller.clearPhotoTransferResult("camera")
            model.openPhoto("photo")
            model.closePhoto()
            assertEquals(progress, registry.get("camera")!!.wifiRemote.imageTransfer)
            connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
            controller.clearPhotoTransferResult("camera")
            assertEquals(
                WifiImageTransferState(),
                registry.get("camera")!!.wifiRemote.imageTransfer
            )
            assertEquals(
                setOf(WifiPhotoDownload(42L, format)),
                registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
            )
            controller.closeAndJoin()
        }
    }

    @Test
    fun pairedCapturesPreferCompanionPreviewsAndDownloadEachSelectedFormatIndependently() =
        runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection().apply {
            photos = listOf(
                WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
                WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
                WifiCameraPhoto(44, "TWO.JPG", 100, "image/jpeg", "", captureId = "two"),
                WifiCameraPhoto(45, "TWO.ARW", 100, "image/x-sony-arw", "", captureId = "two"),
                WifiCameraPhoto(46, "THREE.HIF", 100, "image/heif", "", captureId = "three"),
            )
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, listOf("one", "two", "three"), emptyList())
        runCurrent()
        assertEquals(listOf(43L, 45L, 46L), connection.thumbnailRequests)
            controller.showPhotoPreview("camera", 42L)
            runCurrent()
            controller.showPhotoPreview("camera", 44L)
            runCurrent()
            assertEquals(listOf(42L, 44L), connection.screenPreviewRequests)
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        controller.downloadPhoto("camera", 42)
        runCurrent()
        assertEquals(setOf(WifiPhotoDownload(42)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.downloadPhoto("camera", 43)
        runCurrent()
        assertEquals(listOf(42L, 43L), connection.downloadedHandles)
        assertEquals(setOf(WifiPhotoDownload(42), WifiPhotoDownload(43)), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()
    }

    @Test
    fun heifPairsFallBackToRawWhenCompanionPreviewIsMissingOrThrows() = runTest {
        for (throws in listOf(false, true)) {
            val connection = Connection().apply {
                photos = listOf(
                    WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
                    WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
                )
                thumbnailImage = PreviewBitmap(160, 80)
                if (throws) failingPreviews += 42L else unavailablePreviews += 42L
            }
            val controller = WifiRemoteController(
                backgroundScope,
                CameraSessionRegistry(),
                { _, _ -> connection },
                {},
                {})
            val model = WifiRemoteViewModel("camera", controller)
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            openFirstDay(controller)
            val rev = controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.pageRevision
            controller.requestThumbnails("camera", rev, listOf("one"), emptyList())
            runCurrent()
            assertEquals(listOf(43L), connection.thumbnailRequests)
            val thumbnails = controller.thumbnails.value
            assertEquals(160, thumbnails.getValue(43L).width)
            model.openPhoto("one")
            runCurrent()
            assertEquals(listOf(42L, 43L), connection.screenPreviewRequests)
            assertEquals(42L, controller.photoPreview.value!!.handle)
            assertEquals(connection.screenPreviewImage, controller.photoPreview.value!!.image)
            assertFalse(controller.photoPreview.value!!.loading)
            assertEquals(thumbnails, controller.thumbnails.value)
            controller.closeAndJoin()
        }
    }

    @Test
    fun unavailableHeifAndRawPreviewsKeepTheRawGalleryThumbnail() = runTest {
        val connection = Connection().apply {
            photos = listOf(
                WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
                WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
            )
            thumbnailImage = PreviewBitmap(160, 80)
            unavailablePreviews += listOf(42L, 43L)
        }
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, listOf("one"), emptyList())
        runCurrent()
        controller.showPhotoPreview("camera", 42L)
        runCurrent()
        assertEquals(listOf(42L, 43L), connection.screenPreviewRequests)
        assertNull(controller.photoPreview.value!!.image)
        assertFalse(controller.photoPreview.value!!.loading)
        val capture =
            groupCameraPhotos(registry.get("camera")!!.wifiRemote.photoBrowser.photos).single()
        assertEquals(
            connection.thumbnailImage,
            controller.thumbnails.value[capture.thumbnail.handle]
        )
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.failed)
        controller.closeAndJoin()
    }

    @Test
    fun jpegCopiesAndOriginalsHaveIndependentSavedStateAndRejectUnsupportedConversions() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection().apply {
            photos = listOf(
                WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", ""),
                WifiCameraPhoto(43, "TWO.JPG", 100, "image/jpeg", ""),
            )
            downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        }
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 43, WifiPhotoDownloadFormat.Jpeg)
        assertEquals(0, connection.downloads)
        controller.downloadPhoto("camera", 42, WifiPhotoDownloadFormat.Jpeg)
        runCurrent()
        controller.downloadPhoto("camera", 42, WifiPhotoDownloadFormat.Jpeg)
        runCurrent()
        assertEquals(1, connection.downloads)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        assertEquals(listOf(WifiPhotoDownloadFormat.Jpeg, WifiPhotoDownloadFormat.Original), connection.downloadedFormats)
        assertEquals(setOf(WifiPhotoDownload(42), WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()

        connection.canConvertHeif = false
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42, WifiPhotoDownloadFormat.Jpeg)
        runCurrent()
        assertEquals(2, connection.downloads)
        controller.closeAndJoin()
    }

    private fun batchConnection() = Connection().apply {
        photos = listOf(
            WifiCameraPhoto(42, "ONE.HIF", 100, "image/heif", "", captureId = "one"),
            WifiCameraPhoto(43, "ONE.ARW", 100, "image/x-sony-arw", "", captureId = "one"),
            WifiCameraPhoto(44, "TWO.JPG", 100, "image/jpeg", "", captureId = "two"),
            WifiCameraPhoto(
                45,
                "LARGE.ARW",
                600_000_000,
                "image/x-sony-arw",
                "",
                downloadable = false
            ),
        )
        downloadResults = Channel(Channel.UNLIMITED)
    }

    @Test
    fun batchDownloadsRunSequentiallyAndTrackProgressAcrossConversions() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val batch = listOf(
            WifiPhotoDownload(43),
            WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg),
            WifiPhotoDownload(44)
        )
        controller.downloadPhotos(
            "camera", batch + listOf(
                batch.first(), WifiPhotoDownload(999),
                WifiPhotoDownload(45), WifiPhotoDownload(44, WifiPhotoDownloadFormat.Jpeg)
            )
        )
        runCurrent()
        assertEquals(listOf(43L), connection.downloadedHandles)
        assertEquals(3, registry.get("camera")!!.wifiRemote.imageTransfer.totalFiles)
        controller.downloadPhotos("camera", batch)
        controller.leavePhotoBrowser("camera")
        runCurrent()
        assertEquals(1, connection.downloads)
        assertTrue(connection.browsing)

        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val converting = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(1, converting.completedFiles)
        assertEquals(3, converting.totalFiles)
        assertEquals(WifiImageTransferStatus.Converting, converting.status)
        assertTrue(converting.busy)
        assertEquals(listOf(43L, 42L), connection.downloadedHandles)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(2, registry.get("camera")!!.wifiRemote.imageTransfer.completedFiles)
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val finished = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.Saved, finished.imageTransfer.status)
        assertEquals(3, finished.imageTransfer.completedFiles)
        assertEquals(batch.toSet(), finished.photoBrowser.savedDownloads)
        controller.downloadPhotos("camera", batch)
        runCurrent()
        assertEquals(3, connection.downloads)
        controller.closeAndJoin()
    }

    @Test
    fun cancellingBatchKeepsCompletedFilesAndRetrySkipsThem() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val batch = listOf(WifiPhotoDownload(42), WifiPhotoDownload(43), WifiPhotoDownload(44))
        controller.downloadPhotos("camera", batch)
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        val cancelled = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.Cancelled, cancelled.imageTransfer.status)
        assertEquals(1, cancelled.imageTransfer.completedFiles)
        assertEquals(3, cancelled.imageTransfer.totalFiles)
        assertEquals(setOf(batch.first()), cancelled.photoBrowser.savedDownloads)
        assertEquals(listOf(42L, 43L), connection.downloadedHandles)
        assertEquals("CAMERA", controller.owner.value)

        controller.downloadPhotos("camera", batch)
        runCurrent()
        assertEquals(2, registry.get("camera")!!.wifiRemote.imageTransfer.totalFiles)
        repeat(2) {
            connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
            runCurrent()
        }
        assertEquals(listOf(42L, 43L, 43L, 44L), connection.downloadedHandles)
        assertEquals(batch.toSet(), registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads)
        controller.closeAndJoin()
    }

    @Test
    fun cancellationAfterSavingAFileDoesNotStartTheNextDownload() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        connection.afterDownload = { controller.cancelPhotoOperation("camera") }
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(42), WifiPhotoDownload(43)))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        val cancelled = registry.get("camera")!!.wifiRemote
        assertEquals(listOf(42L), connection.downloadedHandles)
        assertEquals(setOf(WifiPhotoDownload(42)), cancelled.photoBrowser.savedDownloads)
        assertEquals(1, cancelled.imageTransfer.completedFiles)
        assertEquals(WifiImageTransferStatus.Cancelled, cancelled.imageTransfer.status)
        controller.closeAndJoin()
    }

    @Test
    fun failedConversionStopsTheBatchWithoutLosingCompletedFiles() = runTest {
        val registry = CameraSessionRegistry()
        val connection = batchConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos(
            "camera", listOf(
                WifiPhotoDownload(43),
                WifiPhotoDownload(42, WifiPhotoDownloadFormat.Jpeg), WifiPhotoDownload(44)
            )
        )
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.ConversionFailed))
        runCurrent()
        val failed = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.ConversionFailed, failed.imageTransfer.status)
        assertEquals(1, failed.imageTransfer.completedFiles)
        assertEquals(3, failed.imageTransfer.totalFiles)
        assertEquals(setOf(WifiPhotoDownload(43)), failed.photoBrowser.savedDownloads)
        assertEquals(listOf(43L, 42L), connection.downloadedHandles)
        assertFalse(failed.imageTransfer.busy)
        controller.closeAndJoin()
    }

    @Test
    fun selectionGroupsPairsAndBackClearsSelectionBeforeLeavingGallery() = runTest {
        val connection = batchConnection()
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        model.togglePhotoSelection("one")
        assertTrue(model.selectedPhotoIds.isEmpty())
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("one")
        model.togglePhotoSelection("two")
        model.togglePhotoSelection("missing")
        assertEquals(setOf("one", "two"), model.selectedPhotoIds)
        model.reconcilePhotoSelection()
        assertEquals(
            setOf("one", "two"),
            model.selectedPhotoIds,
            "Recreating the screen preserves selection"
        )
        model.togglePhotoSelection("one")
        assertEquals(setOf("two"), model.selectedPhotoIds)
        // Selections survive paging or partial page changes within one catalog generation.
        val current = registry.get("camera")!!.wifiRemote
        registry.updateWifiRemote(
            "camera", current.copy(
                photoBrowser = current.photoBrowser.copy(
                    photos = current.photoBrowser.photos.filterNot { it.captureId == "two" })
            )
        )
        model.reconcilePhotoSelection()
        assertEquals(setOf("two"), model.selectedPhotoIds, "Paging away must keep selection")
        registry.updateWifiRemote("camera", current)
        // A catalog refresh bumps the browser generation and invalidates the selection.
        openFirstDay(controller)
        model.reconcilePhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty(), "Refreshed catalog invalidates selection")
        listOf("one", "two", "file:45").forEach(model::togglePhotoSelection)
        assertEquals(setOf("one", "two", "file:45"), model.selectedPhotoIds)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        model.togglePhotoSelection("one")
        assertEquals(3, model.selectedPhotoIds.size, "Selection stays stable while downloading")
        controller.cancelPhotoOperation("camera")
        runCurrent()
        model.navigateBack { error("Selection must not exit remote shooting") }
        assertTrue(model.confirmClearSelectionBack)
        model.confirmClearSelectionAndBack()
        runCurrent()
        assertTrue(model.selectedPhotoIds.isEmpty())
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { error("Gallery must return to live view") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        controller.closeAndJoin()
    }

    @Test
    fun crossDaySelectionDownloadsOneUnifiedBatch() = runTest {
        val registry = CameraSessionRegistry()
        val connection = twoDayConnection().apply {
            downloadResults = Channel(Channel.UNLIMITED)
            // Unified batch (6 Saved), partial-failure retry run (Saved, Failed), and
            // the one remaining retry item.
            repeat(6) { downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Saved)) }
            downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Saved))
            downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Failed))
            downloadResults?.trySend(WifiImageTransferState(WifiImageTransferStatus.Saved))
        }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        val day2First = 4L // first JPG handle on 2024-05-01 (photo:2)
        // The download request must be derived from the selection, never hand-picked.
        fun selectedBatch() = model.selectedPhotos.values
            .flatMap { capture -> capture.files.map { WifiPhotoDownload(it.handle) } }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        // Select on day 1…
        model.togglePhotoSelection("photo:0")
        assertEquals(setOf("photo:0"), model.selectedPhotoIds)
        // …switch to day 2, the selection survives…
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        model.reconcilePhotoSelection()
        assertEquals(setOf("photo:0"), model.selectedPhotoIds, "Switching days must keep selections")
        // …select on day 2, union with the other day…
        model.togglePhotoSelection("photo:2")
        model.togglePhotoSelection("photo:3")
        assertEquals(
            setOf("photo:0", "photo:2", "photo:3"),
            model.selectedPhotoIds,
            "Selections on the current day union with selections made on other days"
        )
        // …deselecting on the current day keeps other days selected.
        model.togglePhotoSelection("photo:2")
        assertFalse("photo:2" in model.selectedPhotoIds)
        assertTrue("photo:0" in model.selectedPhotoIds)
        model.togglePhotoSelection("photo:2")
        // Return to day 1 and download the mixed JPG+ARW batch from both days at once.
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        model.reconcilePhotoSelection()
        assertTrue("photo:0" in model.selectedPhotoIds && "photo:2" in model.selectedPhotoIds)
        val batch = selectedBatch()
        // Insertion order: photo:0, then photo:3, then photo:2 (toggled off/on re-appends at the end).
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1),
            batch.map { it.handle },
            "The download batch mirrors the selection's insertion order across days"
        )
        controller.downloadPhotos("camera", batch)
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1),
            connection.downloadedHandles,
            "Batch downloads files from every selected day, not just the visible one"
        )
        assertEquals(
            setOf(
                WifiPhotoDownload(0L), WifiPhotoDownload(1L),
                WifiPhotoDownload(day2First), WifiPhotoDownload(day2First + 1),
                WifiPhotoDownload(day2First + 2), WifiPhotoDownload(day2First + 3)
            ),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
        )
        // A refresh starts a new generation: saved markers and selections are invalidated…
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        model.reconcilePhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty(), "Refreshed catalog invalidates selection")
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads.isEmpty())
        controller.clearPhotoTransferResult("camera")
        assertEquals(
            WifiImageTransferStatus.Idle,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        // …and stale day-2 handles from the older catalog cannot be submitted.
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(day2First + 2), WifiPhotoDownload(day2First + 3)))
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1),
            connection.downloadedHandles,
            "Stale handles from an older catalog generation must not download"
        )
        assertEquals(
            WifiImageTransferStatus.Idle,
            registry.get("camera")!!.wifiRemote.imageTransfer.status,
            "A dropped stale request must not even start a transfer"
        )
        // A partial failure stops the batch and marks only the finished files as saved…
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        model.reconcilePhotoSelection()
        model.clearPhotoSelection()
        model.togglePhotoSelection("photo:2")
        val retryBatch = selectedBatch()
        assertEquals(listOf(day2First, day2First + 1), retryBatch.map { it.handle })
        controller.downloadPhotos("camera", retryBatch)
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1, day2First, day2First + 1),
            connection.downloadedHandles,
            "A failing download is attempted but not recorded as saved"
        )
        assertEquals(
            WifiImageTransferStatus.Failed,
            registry.get("camera")!!.wifiRemote.imageTransfer.status
        )
        assertEquals(
            setOf(WifiPhotoDownload(day2First)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads,
            "Only the item that finished before the failure is marked saved"
        )
        // …and a retry only submits what is still unsaved.
        controller.downloadPhotos("camera", retryBatch)
        runCurrent()
        assertEquals(
            listOf(0L, 1L, day2First + 2, day2First + 3, day2First, day2First + 1, day2First, day2First + 1, day2First + 1),
            connection.downloadedHandles,
            "Retrying the batch re-downloads only the failed item"
        )
        assertEquals(
            setOf(WifiPhotoDownload(day2First), WifiPhotoDownload(day2First + 1)),
            registry.get("camera")!!.wifiRemote.photoBrowser.savedDownloads
        )
        controller.closeAndJoin()
    }

    @Test
    fun disconnectAbortsDownloadBeforeLeavingBrowseModeAndTurningOffWifi() = runTest {
        val connection = Connection().apply { shutdownEnabled = true }
        val controller = WifiRemoteController(
            backgroundScope,
            CameraSessionRegistry(),
            { _, _ -> connection },
            {},
            {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42L)
        runCurrent()
        controller.closeAndJoin()
        assertEquals(
            listOf("download", "browse-close", "wifi-off", "connection"),
            connection.cleanup.takeLast(4)
        )
        assertTrue(controller.thumbnails.value.isEmpty())
    }

    @Test
    fun cancelledDownloadKeepsConnectionAndFailedModeExitDoesNotRestartPreview() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhoto("camera", 42L)
        runCurrent()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        assertEquals(
            WifiImageTransferStatus.Cancelled,
            registry.get("camera")?.wifiRemote?.imageTransfer?.status
        )
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        connection.failBrowserExit = true
        controller.leavePhotoBrowser("camera")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.failed)
        controller.capture("camera")
        assertEquals(0, connection.captures)
        connection.failBrowserExit = false
        controller.closeAndJoin()
        assertEquals(1, connection.cleanup.count { it == "preview" })
    }

    @Test
    fun browseOnlyAutoOpensBrowserOnceAndBackDisconnects() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        // The screen effect auto-enters the browser exactly once per connection.
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        // Leaving the browser deliberately must not re-open it — that was the
        // browse-only trap door with no way out.
        controller.leavePhotoBrowser("camera")
        runCurrent()
        model.reconcilePhotoSelection()
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        // Back navigation with the browser open disconnects the session and returns to
        // the caller (device page) instead of stranding the user on a live-view-less
        // Ready screen or an intermediate "connect" page.
        var exits = 0
        controller.browseDates("camera")
        runCurrent()
        model.maybeAutoEnterBrowser()
        try {
            model.navigateBack { exits++ }
            assertEquals(1, exits, "Browse-only back must also leave the screen")
            // Back itself must have started teardown immediately — a Closing phase
            // here proves it, without any closeAndJoin()/disconnect() call that
            // would disconnect on its own and mask a broken Back path.
            assertEquals(
                WifiRemotePhase.Closing,
                registry.get("camera")?.wifiRemote?.phase,
                "Back in browse-only must trigger disconnect right away"
            )
            // Drive only the scheduler: the runSession finally block must finish the
            // cleanup (prepareToDisconnect → close → Idle) and the registry entry
            // must vanish without any further disconnect call.
            runCurrent()
            assertNull(
                registry.get("camera"),
                "Back in browse-only disconnects and fully cleans up the session"
            )
        } finally {
            controller.closeAndJoin()
        }
    }

    @Test
    fun browseOnlyReconnectAfterCleanupAutoEntersBrowserAgain() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        controller.disconnect("camera")
        controller.closeAndJoin()
        // After cleanup the registry entry is gone; the Compose effect only ever
        // observes this null state (same effect keys on reconnect — no transition
        // state in between). maybeAutoEnterBrowser called at null must reset the
        // once-flag, or the next connection never auto-enters.
        assertNull(registry.get("camera"))
        model.maybeAutoEnterBrowser()
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        model.maybeAutoEnterBrowser()
        runCurrent()
        assertTrue(
            registry.get("camera")!!.wifiRemote.photoBrowser.open,
            "A fresh connection after null-cleanup must auto-enter the browser again"
        )
        // And Back on the reconnected session still disconnects and leaves the screen.
        var exits = 0
        try {
            model.navigateBack { exits++ }
            assertEquals(1, exits, "Browse-only back must also leave the screen")
            assertEquals(WifiRemotePhase.Closing, registry.get("camera")?.wifiRemote?.phase)
            runCurrent()
            assertNull(registry.get("camera"))
        } finally {
            controller.closeAndJoin()
        }
    }

    @Test
    fun nonBrowseOnlyBackLeavesBrowserWithoutDisconnecting() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = false }
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        // Outside browse-only, Back leaves the photo browser and keeps the
        // remote-shooting session alive; the screen is not exited either.
        model.navigateBack { error("Back must leave the browser, not exit the screen") }
        runCurrent()
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        controller.closeAndJoin()
    }

    @Test
    fun connectionWithoutLiveViewStreamReportsPreviewUnavailable() = runTest {
        val registry = CameraSessionRegistry()
        val connection = Connection().apply { hasLiveViewStream = false }
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")?.wifiRemote?.phase)
        // A connection that has no live-view stream (browse-only) must not collect
        // the immediately-complete images flow and must not report a preview
        // failure — the stream was never supposed to run.
        assertEquals(0, connection.previewStarts)
        assertEquals(WifiPreviewStatus.Unavailable, registry.get("camera")!!.wifiRemote.preview)
        assertFalse(registry.get("camera")!!.wifiRemote.hasLiveView)
        controller.closeAndJoin()
    }

    @Test
    fun expiredBatchReportsCatalogChangedAndDownloadsNothing() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.downloadResults = Channel(Channel.UNLIMITED)
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0)))
        // A refreshed photo list bumps the generation while the batch is queued.
        registry.updateWifiRemote(
            "camera",
            registry.get("camera")!!.wifiRemote.copy(
                photoBrowser = registry.get("camera")!!.wifiRemote.photoBrowser.copy(
                    browserGeneration = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration + 1
                )
            )
        )
        runCurrent()
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Failed, transfer.status)
        assertEquals(WifiTransferFailureReason.CatalogChanged, transfer.failureReason)
        assertTrue(connection.downloadedHandles.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun batchPhotoTimeoutReportsTimeoutReason() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.failDownloadWith = timeoutException()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0)))
        runCurrent()
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Failed, transfer.status)
        assertEquals(WifiTransferFailureReason.Timeout, transfer.failureReason)
        controller.closeAndJoin()
    }

    @Test
    fun batchPhotoCrashReportsUnknownReason() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        connection.failDownloadWith = IllegalStateException("boom")
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0), WifiPhotoDownload(2)))
        runCurrent()
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(WifiImageTransferStatus.Failed, state.imageTransfer.status)
        assertEquals(WifiTransferFailureReason.Unknown, state.imageTransfer.failureReason)
        assertTrue(state.photoBrowser.failed)
        // Stop-at-first-failure: the second selected photo was never attempted.
        assertEquals(1, connection.downloads)
        assertTrue(connection.downloadedHandles.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun batchStopsAtFirstCommunicationFailureKeepingItsReason() = runTest {
        val registry = CameraSessionRegistry()
        val connection = pagedConnection()
        val downloadResults = Channel<WifiImageTransferState>(Channel.UNLIMITED)
        connection.downloadResults = downloadResults
        // A transport-level failure (e.g. single-command timeout) surfaces as a Failed
        // state carrying its reason — not as a thrown exception.
        downloadResults.trySend(
            WifiImageTransferState(
                WifiImageTransferStatus.Failed,
                failureReason = WifiTransferFailureReason.Timeout
            )
        )
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(0), WifiPhotoDownload(2)))
        runCurrent()
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Failed, transfer.status)
        assertEquals(WifiTransferFailureReason.Timeout, transfer.failureReason)
        // Stop-at-first-failure: the second selected photo was never attempted.
        assertEquals(1, connection.downloads)
        controller.closeAndJoin()
    }

    private suspend fun timeoutException(): TimeoutCancellationException =
        try {
            withTimeout(1.milliseconds) { awaitCancellation() }
            error("unreachable")
        } catch (exception: TimeoutCancellationException) {
            exception
        }


    @Test
    fun floatingDownloadInJpegOnlyModeStartsThePlanAndRemembersTheSummary() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        val state = registry.get("camera")!!.wifiRemote
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state) { started += it }

        // One JPG per capture, never the RAW companions.
        assertEquals(listOf(listOf(WifiPhotoDownload(0), WifiPhotoDownload(2))), started)
        assertEquals(2, model.batchSummary?.downloaded)
        // The selection survives so the result line can be shown over it.
        assertEquals(setOf("photo:0", "photo:1"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun floatingDownloadInOriginalModeDownloadsEveryOriginalFileWithoutAsking() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        model.togglePhotoSelection("photo:1")
        val state = registry.get("camera")!!.wifiRemote
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.Original, state) { started += it }

        // The settings' format decides: no format sheet, JPG + RAW of every selected capture.
        assertEquals(
            listOf(listOf(WifiPhotoDownload(0), WifiPhotoDownload(1), WifiPhotoDownload(2), WifiPhotoDownload(3))),
            started
        )
        assertEquals(WifiBatchSummary(4, emptyMap()), model.batchSummary)
        assertEquals(setOf("photo:0", "photo:1"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun floatingDownloadWithNothingSelectedDoesNothing() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val state = registry.get("camera")!!.wifiRemote
        var started = 0

        // No selection at all.
        model.requestBatchDownload(WifiFormatPolicy.Original, state) { started++ }
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, state) { started++ }

        assertEquals(0, started)
        assertNull(model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun topBarDisconnectEndsTheSessionDropsTheSelectionAndLeavesTheScreen() = runTest {
        val registry = CameraSessionRegistry()
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> pagedConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        assertTrue(controller.reuseVisit(model.visit))
        openFirstDay(controller)
        model.togglePhotoSelection("photo:0")
        var exits = 0

        model.disconnectAndExit { exits++ }

        assertEquals(1, exits)
        assertTrue(model.selectedPhotoIds.isEmpty())
        assertEquals(WifiRemotePhase.Closing, registry.get("camera")?.wifiRemote?.phase)
        runCurrent()
        assertNull(registry.get("camera"))
        controller.closeAndJoin()
    }

    // ---- Batched, non-blocking thumbnail loading ----

    private fun thumbHandle(index: Int) = index * 2L + 1 // RAW is the grid thumbnail of a JPG+ARW capture

    @Test
    fun catalogEndsLoadingBeforeThumbnailsAndTheyArriveInSmallBatches() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle ->
            if (handle == thumbHandle(THUMBNAIL_BATCH_SIZE)) stall.await()
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertFalse(browser.loading, "the grid is usable as soon as the day is in")
        assertFalse(browser.failed)
        assertEquals(pageSize + 2, groupCameraPhotos(browser.photos).size)
        controller.requestThumbnails(
            "camera", browser.pageRevision,
            (0 until pageSize).map { "photo:$it" }, emptyList(),
        )
        runCurrent()
        assertEquals(
            THUMBNAIL_BATCH_SIZE, controller.thumbnails.value.size,
            "the first batch is already on screen while the second is still being fetched"
        )
        assertEquals((0 until THUMBNAIL_BATCH_SIZE).map(::thumbHandle).toSet(), controller.thumbnails.value.keys)
        stall.complete(Unit)
        runCurrent()
        assertEquals(pageSize, controller.thumbnails.value.size)
        assertEquals((0 until pageSize).map(::thumbHandle), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    @Test
    fun aFailedOrMissingThumbnailOnlyAffectsItself() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        connection.throwingThumbnails += thumbHandle(3)
        connection.missingThumbnails += thumbHandle(5)
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, (0 until pageSize).map { "photo:$it" }, emptyList())
        runCurrent()
        val expected = (0 until pageSize).filter { it != 3 && it != 5 }.map(::thumbHandle).toSet()
        assertEquals(expected, controller.thumbnails.value.keys)
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertFalse(browser.failed, "a thumbnail problem must not fail the day")
        assertFalse(browser.loading)
        assertEquals(pageSize, connection.thumbnailRequests.size, "failed ones are not retried in a loop")
        controller.closeAndJoin()
    }

    @Test
    fun changingDayCancelsTheLoaderAndStopsFetchingTheOldDay() = runTest {
        val connection = twoDayConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val never = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle ->
            if (handle == thumbHandle(1)) never.await()
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val rev1 = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev1, listOf("photo:0", "photo:1"), emptyList())
        runCurrent()
        val requestsBefore = connection.thumbnailRequests.size
        assertEquals(2, requestsBefore)
        controller.showDates("camera")
        runCurrent()
        controller.browseDate("camera", "2024-05-01")
        runCurrent()
        val rev2 = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev2, listOf("photo:2", "photo:3"), emptyList())
        runCurrent()
        val later = connection.thumbnailRequests.drop(requestsBefore)
        assertEquals(listOf(thumbHandle(2), thumbHandle(3)), later,
            "only the new day's thumbnails are fetched after the switch")
        assertEquals(setOf(thumbHandle(2), thumbHandle(3)), controller.thumbnails.value.keys)
        controller.closeAndJoin()
    }

    @Test
    fun aDownloadPausesThumbnailLoadingAndItResumesAfterwards() = runTest {
        val connection = pagedConnection()
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle ->
            if (handle == thumbHandle(THUMBNAIL_BATCH_SIZE)) stall.await()
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        val rev = registry.get("camera")!!.wifiRemote.photoBrowser.pageRevision
        controller.requestThumbnails("camera", rev, (0 until pageSize).map { "photo:$it" }, emptyList())
        runCurrent()
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        stall.complete(Unit) // the request in flight finishes, nothing new may start
        runCurrent()
        assertEquals(1, connection.downloads)
        assertEquals(THUMBNAIL_BATCH_SIZE + 1, connection.thumbnailRequests.size,
            "no thumbnail competes with the running download")
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(pageSize, connection.thumbnailRequests.size)
        assertEquals(pageSize, controller.thumbnails.value.size)
        controller.closeAndJoin()
    }

    // ---- Viewport-driven thumbnails of a date page ----

    private fun photoIds(range: IntRange) = range.map { "photo:$it" }

    /** A controller already showing page 0 of the (single, "unknown") day of [pagedConnection]. */
    private suspend fun kotlinx.coroutines.test.TestScope.dayController(
        connection: Connection, registry: CameraSessionRegistry = CameraSessionRegistry()
    ): WifiRemoteController {
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", UNKNOWN_DATE_KEY)
        runCurrent()
        return controller
    }

    private fun CameraSessionRegistry.revision() = get("camera")!!.wifiRemote.photoBrowser.pageRevision

    @Test
    fun aLongDayKeepsTheThumbnailCacheBoundedAndRefetchesEvictedTilesWhenScrolledBack() = runTest {
        val maxItems = (THUMBNAIL_CACHE_BYTES / (640 * 640 * 4)).toInt()
        val count = maxItems + 40
        val connection = Connection().apply {
            photos = (0 until count).map { WifiCameraPhoto(it.toLong(), "$it.JPG", 100, "image/jpeg", "", captureId = "p:$it") }
        }
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        connection.thumbnailImage = PreviewBitmap(640, 640)
        // Scroll through the whole day one 12-tile viewport at a time.
        for (start in 0 until count step THUMBNAIL_BATCH_SIZE) {
            val visible = (start until minOf(start + THUMBNAIL_BATCH_SIZE, count)).map { "p:$it" }
            controller.requestThumbnails("camera", registry.revision(), visible, emptyList())
            runCurrent()
        }
        assertEquals(count, connection.thumbnailRequests.size, "every tile was fetched once, serially")
        assertEquals(maxItems, controller.thumbnails.value.size, "the cache stays bounded")
        assertFalse(0L in controller.thumbnails.value, "the oldest tiles were dropped")
        assertTrue((count - 1).toLong() in controller.thumbnails.value, "the current viewport is kept")
        // Scrolling back asks for the dropped tile again instead of leaving a dead placeholder.
        controller.requestThumbnails("camera", registry.revision(), listOf("p:0"), emptyList())
        runCurrent()
        assertEquals(0L, connection.thumbnailRequests.last())
        assertTrue(0L in controller.thumbnails.value)
        controller.closeAndJoin()
    }


    /** Collects dispatched work until the test drains it, so "queued but not yet run" is observable. */
    private class ManualDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        val pending get() = queue.size
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    private class DiagnosticsProbe {
        val dispatcher = ManualDispatcher()
        var scans = 0
        var failWith: Exception? = null
        val scan: (IntArray, Int, Int, () -> Unit) -> LetterboxBarCounts = { _, _, _, _ ->
            scans++
            failWith?.let { throw it }
            LetterboxBarCounts(0, 0, 0, 0)
        }
    }

    private suspend fun TestScope.probedDayController(
        connection: Connection, registry: CameraSessionRegistry, probe: DiagnosticsProbe,
        dateKey: String = UNKNOWN_DATE_KEY,
    ): WifiRemoteController {
        connection.thumbnailImage = PreviewBitmap(160, 120)
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> connection }, {}, {},
            diagnosticsDispatcher = probe.dispatcher, letterboxScan = probe.scan,
        )
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        controller.browseDate("camera", dateKey)
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        val visibleIds = groupCameraPhotos(browser.photos).take(6).map { it.id }
        controller.requestThumbnails("camera", browser.pageRevision, visibleIds, emptyList())
        runCurrent()
        return controller
    }

    @Test
    fun letterboxDiagnosticsScanTheFirstThreeThumbnailsOfAPage() = runTest {
        val probe = DiagnosticsProbe()
        val controller = probedDayController(pagedConnection(), CameraSessionRegistry(), probe)
        probe.dispatcher.drain()
        runCurrent()
        assertEquals(3, probe.scans, "control: a live session does scan (so the cancel test is not vacuous)")
        controller.closeAndJoin()
    }

    @Test
    fun aQueuedLetterboxScanDiesWithTheSessionInsteadOfOutlivingIt() = runTest {
        val probe = DiagnosticsProbe()
        val controller = probedDayController(pagedConnection(), CameraSessionRegistry(), probe)
        assertEquals(0, probe.scans, "the scans are still queued behind the diagnostics dispatcher")
        controller.disconnect("camera")
        runCurrent()
        // Ending the session never waits for a scan that has not even been scheduled yet.
        assertNull(controller.owner.value)
        probe.dispatcher.drain() // the dispatcher finally gets to them: they must see the cancellation
        runCurrent()
        assertEquals(0, probe.scans, "no diagnostics after the session ended")
    }

    @Test
    fun changingDaysCancelsQueuedScansWithoutEndingTheReadySession() = runTest {
        val probe = DiagnosticsProbe()
        val registry = CameraSessionRegistry()
        val controller = probedDayController(datedConnection(), registry, probe, "2024-05-01")
        val oldBrowser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals(1, probe.dispatcher.pending)
        assertEquals(0, probe.scans)

        controller.browseDate("camera", "2024-05-02")
        runCurrent()
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(WifiRemotePhase.Ready, state.phase)
        assertEquals("2024-05-02", state.photoBrowser.dateKey)
        assertEquals(oldBrowser.browserGeneration, state.photoBrowser.browserGeneration)
        assertTrue(state.photoBrowser.pageRevision > oldBrowser.pageRevision)
        probe.dispatcher.drain()
        assertEquals(0, probe.scans)

        controller.requestThumbnails("camera", registry.revision(), listOf("b"), emptyList())
        runCurrent()
        probe.dispatcher.drain()
        assertEquals(1, probe.scans, "the current day still schedules diagnostics")
        controller.closeAndJoin()
    }

    @Test
    fun refreshingTheCatalogCancelsQueuedScansWithoutEndingTheReadySession() = runTest {
        val probe = DiagnosticsProbe()
        val registry = CameraSessionRegistry()
        val controller = probedDayController(pagedConnection(), registry, probe)
        val oldBrowser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals(3, probe.dispatcher.pending)
        assertEquals(0, probe.scans)

        controller.browseDates("camera")
        runCurrent()
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(WifiRemotePhase.Ready, state.phase)
        assertNull(state.photoBrowser.dateKey)
        assertTrue(state.photoBrowser.browserGeneration > oldBrowser.browserGeneration)
        probe.dispatcher.drain()
        assertEquals(0, probe.scans)
        controller.closeAndJoin()
    }

    @Test
    fun aFailingLetterboxScanIsLoggedAndNeverFailsTheLoaderOrTheSession() = runTest {
        val probe = DiagnosticsProbe().apply { failWith = IllegalStateException("pixels unavailable") }
        val registry = CameraSessionRegistry()
        val controller = probedDayController(pagedConnection(), registry, probe)
        probe.dispatcher.drain()
        runCurrent()
        assertEquals(3, probe.scans)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertEquals(6, controller.thumbnails.value.size, "the loader kept serving the demand")
        controller.requestThumbnails("camera", registry.revision(), photoIds(6..8), emptyList())
        runCurrent()
        assertEquals(9, controller.thumbnails.value.size)
        controller.closeAndJoin()
    }

    @Test
    fun aDayPageFetchesNothingUntilTheViewportIsReportedThenVisibleBeforeMargin() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        assertTrue(connection.thumbnailRequests.isEmpty(), "no demand, no camera traffic")
        assertFalse(controller.thumbnailsLoading.value)
        controller.requestThumbnails("camera", registry.revision(), photoIds(5..8), photoIds(9..25) + photoIds(0..4))
        runCurrent()
        assertEquals(
            (5..25).map(::thumbHandle) + (0..4).map(::thumbHandle), connection.thumbnailRequests,
            "visible first, then the margin; nothing outside the demand"
        )
        assertFalse(controller.thumbnailsLoading.value, "idle again once the demand is served")
        assertEquals(26, controller.thumbnails.value.size)
        controller.closeAndJoin()
    }

    @Test
    fun demandForAnotherPageRevisionIsIgnored() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        controller.requestThumbnails("camera", registry.revision() - 1, photoIds(0..3), emptyList())
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty(), "a late layout of an earlier page cannot steer this one")
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..1), emptyList())
        runCurrent()
        assertEquals(listOf(thumbHandle(0), thumbHandle(1)), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    @Test
    fun scrollingAwayDropsUnstartedTargetsButNeverCancelsTheRequestInFlight() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { handle -> if (handle == thumbHandle(2)) stall.await() }
        val controller = dayController(connection, registry)
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), photoIds(3..20))
        runCurrent()
        assertTrue(controller.thumbnailsLoading.value, "the current demand has pending work")
        assertEquals(listOf(0, 1, 2).map(::thumbHandle), connection.thumbnailRequests)
        controller.requestThumbnails("camera", registry.revision(), photoIds(50..51), emptyList())
        runCurrent()
        assertEquals(3, connection.thumbnailRequests.size, "the in-flight request is left alone")
        stall.complete(Unit)
        runCurrent()
        assertEquals(
            listOf(0, 1, 2, 50, 51).map(::thumbHandle), connection.thumbnailRequests,
            "the rest of the old batch is no longer wanted"
        )
        assertTrue(thumbHandle(2) in controller.thumbnails.value, "what was in flight still arrives")
        assertFalse(controller.thumbnailsLoading.value)
        controller.closeAndJoin()
    }

    @Test
    fun cachedThumbnailsAreNotRefetchedAndFailuresAreNotRetriedUntilTheNextLoad() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        connection.throwingThumbnails += thumbHandle(1)
        val controller = dayController(connection, registry)
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), emptyList())
        runCurrent()
        assertEquals(listOf(0, 1, 2).map(::thumbHandle), connection.thumbnailRequests)
        // The same viewport again, and a viewport that overlaps it: only genuinely new captures are asked for.
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), emptyList())
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..3), emptyList())
        runCurrent()
        assertEquals(listOf(0, 1, 2, 3).map(::thumbHandle), connection.thumbnailRequests)
        assertFalse(thumbHandle(1) in controller.thumbnails.value)
        assertFalse(registry.get("camera")!!.wifiRemote.photoBrowser.failed, "a thumbnail problem is not a page failure")
        assertFalse(controller.thumbnailsLoading.value, "no hot loop on the failed one")
        controller.closeAndJoin()
    }

    @Test
    fun aDownloadPausesDemandLoadingAndItResumes() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        controller.downloadPhoto("camera", 0L)
        runCurrent()
        controller.requestThumbnails("camera", registry.revision(), photoIds(0..2), emptyList())
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty(), "no thumbnail competes with the running download")
        connection.downloadResult.complete(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(listOf(0, 1, 2).map(::thumbHandle), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    @Test
    fun reopeningADayStopsTheOldLoaderAndDropsItsDemand() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        val oldRevision = registry.revision()
        controller.requestThumbnails("camera", oldRevision, photoIds(0..1), emptyList())
        runCurrent()
        assertEquals(2, connection.thumbnailRequests.size)
        // Re-opening the day (same day, same generation) still publishes a new revision.
        controller.browseDate("camera", UNKNOWN_DATE_KEY, expectedRevision = oldRevision)
        runCurrent()
        assertTrue(registry.revision() > oldRevision)
        controller.requestThumbnails("camera", oldRevision, photoIds(2..5), emptyList())
        runCurrent()
        assertEquals(2, connection.thumbnailRequests.size, "the old revision's demand is dead")
        // No page boundary inside a day: a capture past the old 60-capture page is served directly.
        controller.requestThumbnails("camera", registry.revision(), photoIds(pageSize..pageSize), emptyList())
        runCurrent()
        assertEquals(thumbHandle(pageSize), connection.thumbnailRequests.last())
        // A day change issued from an earlier view (A -> B -> A) is refused instead of replacing this one.
        val before = connection.dayRequests.size
        controller.browseDate("camera", UNKNOWN_DATE_KEY, expectedRevision = oldRevision)
        runCurrent()
        assertEquals(before, connection.dayRequests.size)
        // Going back to the day list ends the loader; late layouts of the grid cause no traffic.
        val requests = connection.thumbnailRequests.size
        controller.showDates("camera")
        controller.requestThumbnails("camera", registry.revision() - 1, photoIds(pageSize..pageSize + 1), emptyList())
        runCurrent()
        assertEquals(requests, connection.thumbnailRequests.size)
        controller.closeAndJoin()
    }

    @Test
    fun aDayOpenedForTheViewerNamesTheCaptureItShowsFirst() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = dayController(connection, registry)
        controller.browseDate("camera", UNKNOWN_DATE_KEY, preferredPhotoIndex = pageSize + 1)
        runCurrent()
        assertEquals(listOf(thumbHandle(pageSize + 1)), connection.thumbnailRequests)
        controller.closeAndJoin()
    }

    // ---- Date navigation through the ViewModel ----

    @Test
    fun backConfirmsClearingSelectionBeforeReturningToDates() = runTest {
        val connection = datedConnection()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        model.maybeAutoEnterBrowser()
        runCurrent()
        var browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertTrue(browser.open && browser.dateKey == null, "browse-only opens the day list, not a page")
        model.openDate("2024-05-01")
        runCurrent()
        model.togglePhotoSelection("a")
        assertEquals(setOf("a"), model.selectedPhotoIds)
        var exited = false
        model.navigateBack { exited = true }
        assertTrue(model.confirmClearSelectionBack)
        assertEquals("2024-05-01", registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.cancelClearSelectionBack()
        assertEquals(setOf("a"), model.selectedPhotoIds)
        model.navigateBack { exited = true }
        model.confirmClearSelectionAndBack()
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertTrue(model.selectedPhotoIds.isEmpty())
        assertFalse(exited)
        assertEquals(1, connection.catalogOpens)
        model.openDate("2024-05-02")
        runCurrent()
        model.navigateBack { exited = true }
        assertFalse(model.confirmClearSelectionBack)
        assertNull(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        model.navigateBack { exited = true }
        runCurrent()
        assertTrue(exited)
        controller.closeAndJoin()
    }

    @Test
    fun backWhileBusyIsExplainedInsteadOfIgnored() = runTest {
        val connection = datedConnection()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller).apply { browseOnly = true }
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(model.visit, "127.0.0.1"))
        runCurrent()
        model.maybeAutoEnterBrowser()
        runCurrent()
        model.openDate("2024-05-01")
        runCurrent()
        controller.downloadPhoto("camera", 1L) // stays busy: the download is never completed
        runCurrent()
        var exited = false
        model.navigateBack { exited = true }
        assertTrue(model.backBlockedNotice)
        assertEquals("2024-05-01", registry.get("camera")!!.wifiRemote.photoBrowser.dateKey)
        assertFalse(exited)
        model.dismissBackBlockedNotice()
        controller.cancelPhotoOperation("camera")
        runCurrent()
        controller.closeAndJoin()
    }

    @Test
    fun theViewerWalksTheWholeDayWithoutReloadingAndKeepsTheBatchSummary() = runTest {
        val connection = pagedConnection()
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        model.openDate(UNKNOWN_DATE_KEY)
        runCurrent()
        model.recordBatchSummary(WifiBatchSummary(downloaded = 1, skipped = emptyMap()))
        model.openPhoto("photo:${pageSize - 1}")
        runCurrent()
        model.viewPhotoAt(pageSize) // past the old page boundary: still the same, already loaded day
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        assertEquals(listOf(UNKNOWN_DATE_KEY), connection.dayRequests, "the day is loaded once")
        assertEquals(pageSize, model.viewedPhotoIndex)
        assertEquals("photo:$pageSize", model.viewedCapture()?.id)
        val last = groupCameraPhotos(browser.photos).size - 1
        model.viewPhotoAt(last + 1) // past the end of the day: the viewer stops
        runCurrent()
        assertEquals(pageSize, model.viewedPhotoIndex)
        assertEquals(1, connection.catalogOpens)
        assertTrue(model.batchSummary != null, "moving inside a day does not drop the batch summary")
        controller.closeAndJoin()
    }

    // ---- Drag range selection through the ViewModel ----

    private suspend fun kotlinx.coroutines.test.TestScope.rangeModel(
        connection: Connection = pagedConnection()
    ): Triple<WifiRemoteViewModel, WifiRemoteController, CameraSessionRegistry> {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        model.openDate(UNKNOWN_DATE_KEY)
        runCurrent()
        return Triple(model, controller, registry)
    }

    @Test
    fun dragSetsTheClosedRangeAgainstTheSelectionBeforeTheGestureAndShrinkingRestoresIt() = runTest {
        val (model, controller, _) = rangeModel()
        model.togglePhotoSelection("photo:9")
        val session = model.beginRangeSelection("photo:2")!!
        assertEquals(setOf("photo:9", "photo:2"), model.selectedPhotoIds, "the anchor is applied at once")
        assertTrue(model.updateRangeSelection(session, 5))
        assertEquals(setOf("photo:9") + photoIds(2..5), model.selectedPhotoIds)
        assertTrue(model.updateRangeSelection(session, 0), "dragging past the anchor spans [0, 2]")
        assertEquals(setOf("photo:9") + photoIds(0..2), model.selectedPhotoIds)
        assertTrue(model.updateRangeSelection(session, 2))
        assertEquals(setOf("photo:9", "photo:2"), model.selectedPhotoIds, "shrinking back restores passed tiles")
        controller.closeAndJoin()
    }

    @Test
    fun anAlreadySelectedAnchorMakesTheWholeDragADeselection() = runTest {
        val (model, controller, _) = rangeModel()
        photoIds(0..6).forEach { model.togglePhotoSelection(it) }
        val session = model.beginRangeSelection("photo:3")!!
        assertFalse(session.select)
        assertEquals(photoIds(0..6).toSet() - "photo:3", model.selectedPhotoIds)
        model.updateRangeSelection(session, 5)
        assertEquals(setOf("photo:0", "photo:1", "photo:2", "photo:6"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun aGestureFromAnEarlierDayViewNeverWritesIntoTheSelection() = runTest {
        val (model, controller, registry) = rangeModel()
        val session = model.beginRangeSelection("photo:1")!!
        // The same day opened again (day list -> day): the revision changed.
        controller.showDates("camera")
        model.openDate(UNKNOWN_DATE_KEY)
        runCurrent()
        assertFalse(model.updateRangeSelection(session, 3), "A -> B -> A does not revive the old gesture")
        assertEquals(setOf("photo:1"), model.selectedPhotoIds)
        // A refresh (new generation) is rejected as well.
        val fresh = model.beginRangeSelection("photo:2")!!
        controller.browseDates("camera")
        runCurrent()
        assertFalse(model.updateRangeSelection(fresh, 4))
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.dateKey == null)
        controller.closeAndJoin()
    }

    @Test
    fun rangeSelectionIsRefusedWhileBusyOrViewingAndAnAnchorMustBeOnThePage() = runTest {
        val (model, controller, _) = rangeModel()
        assertNull(model.beginRangeSelection("photo:999"), "anchor not on this day")
        val late = assertNotNull(
            model.beginRangeSelection("photo:${pageSize + 1}"), "the whole day is one range: no page boundary"
        )
        assertTrue(model.updateRangeSelection(late, 2), "a range may span the old page boundary")
        assertEquals(photoIds(2..pageSize + 1).toSet(), model.selectedPhotoIds)
        model.clearPhotoSelection()
        val session = model.beginRangeSelection("photo:1")!!
        model.previewPhoto("photo:2") // the magnifier opens the viewer even while selecting
        runCurrent()
        assertTrue(model.viewedPhotoIndex != null)
        assertFalse(model.updateRangeSelection(session, 3), "the viewer ends the gesture")
        assertNull(model.beginRangeSelection("photo:4"))
        model.closePhoto()
        controller.downloadPhoto("camera", 0L) // never completed: busy
        runCurrent()
        assertFalse(model.updateRangeSelection(session, 3), "a running transfer ends the gesture")
        assertNull(model.beginRangeSelection("photo:4"))
        controller.cancelPhotoOperation("camera")
        runCurrent()
        controller.closeAndJoin()
    }

    @Test
    fun aSecondGestureBegunRetiresTheFirst() = runTest {
        val (model, controller, _) = rangeModel()
        val first = model.beginRangeSelection("photo:1")!!
        val second = model.beginRangeSelection("photo:8")!!

        assertFalse(
            model.updateRangeSelection(first, 4),
            "an update of gesture A after gesture B began must be dropped",
        )
        assertTrue(model.updateRangeSelection(second, 9))
        assertEquals(photoIds(8..9).toSet(), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun aManualSelectionChangeMidDragRetiresTheOldGesture() = runTest {
        val (model, controller, _) = rangeModel()
        val session = model.beginRangeSelection("photo:2")!!
        assertEquals(setOf("photo:2"), model.selectedPhotoIds)

        model.clearPhotoSelection()
        assertTrue(model.selectedPhotoIds.isEmpty(), "the manual clear is applied at once")
        assertFalse(
            model.updateRangeSelection(session, 5),
            "the old gesture must not rebuild the selection from its stale initial",
        )
        assertTrue(model.selectedPhotoIds.isEmpty())

        val second = model.beginRangeSelection("photo:6")!!
        model.togglePhotoSelection("photo:0")
        assertFalse(model.updateRangeSelection(second, 8), "a tap toggle retires the gesture too")
        assertEquals(setOf("photo:6", "photo:0"), model.selectedPhotoIds)
        controller.closeAndJoin()
    }

    @Test
    fun endingTheGestureRetiresItsSessionForGood() = runTest {
        val (model, controller, _) = rangeModel()
        val session = model.beginRangeSelection("photo:2")!!

        model.endRangeSelection()

        assertFalse(model.updateRangeSelection(session, 5), "an ended gesture never writes again")
        assertEquals(setOf("photo:2"), model.selectedPhotoIds)
        val fresh = model.beginRangeSelection("photo:3")!!
        assertTrue(model.updateRangeSelection(fresh, 4), "a later gesture works normally")
        controller.closeAndJoin()
    }

    // ---- Unified download planner through the ViewModel ----

    private fun plannerConnection() = Connection().apply {
        photos = listOf(
            WifiCameraPhoto(1L, "H.HIF", 100, "image/heif", "20240501T100000", captureId = "h"),
            WifiCameraPhoto(2L, "J.JPG", 100, "image/jpeg", "20240501T100001", captureId = "jr"),
            WifiCameraPhoto(3L, "J.ARW", 100, "image/x-sony-arw", "20240501T100001", captureId = "jr"),
            WifiCameraPhoto(4L, "BIG.JPG", 100, "image/jpeg", "20240501T100002", downloadable = false, captureId = "big"),
        )
    }

    @Test
    fun jpegOnlyBatchOfOnlyHeifIsASettledNoOpSummaryAndNeverStartsADownload() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.recordBatchSummary(WifiBatchSummary(5, emptyMap())) // an older summary must not survive
        model.togglePhotoSelection("h")
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, registry.get("camera")!!.wifiRemote) { started += it }

        assertTrue(started.isEmpty(), "no empty download is submitted, no transcode fallback")
        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.NoJpeg to 1)), model.batchSummary)
        assertTrue(model.batchSummarySettled(), "a local no-op result is settled on its own")
        assertEquals(WifiImageTransferStatus.Idle, registry.get("camera")!!.wifiRemote.imageTransfer.status)
        controller.closeAndJoin()
    }

    @Test
    fun aNoOpBatchAfterAFailedTransferClearsTheStaleTerminalAndShowsItsOwnSummary() = runTest {
        val registry = CameraSessionRegistry()
        val connection = plannerConnection()
        val downloadResults = Channel<WifiImageTransferState>(Channel.UNLIMITED)
        connection.downloadResults = downloadResults
        // A previous transfer ended Failed with its reason; the terminal line is still up.
        downloadResults.trySend(
            WifiImageTransferState(
                WifiImageTransferStatus.Failed,
                failureReason = WifiTransferFailureReason.Timeout
            )
        )
        val controller =
            WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        controller.downloadPhotos("camera", listOf(WifiPhotoDownload(2)))
        runCurrent()
        assertEquals(WifiImageTransferStatus.Failed, registry.get("camera")!!.wifiRemote.imageTransfer.status)

        model.togglePhotoSelection("h")
        model.requestBatchDownload(WifiFormatPolicy.JpegOnly, registry.get("camera")!!.wifiRemote) {}

        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.NoJpeg to 1)), model.batchSummary)
        assertTrue(model.batchSummarySettled(), "the no-op result settles locally")
        val transfer = registry.get("camera")!!.wifiRemote.imageTransfer
        assertEquals(WifiImageTransferStatus.Idle, transfer.status, "the stale Failed terminal is cleared")
        assertTrue(
            shouldShowBatchSummary(model.batchSummarySettled(), transfer),
            "the fresh downloaded-0/skipped-N summary is no longer masked",
        )
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchWithNothingLeftIsALocalSummaryAndStartsNothing() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("big")
        var started = 0

        model.requestBatchDownload(WifiFormatPolicy.Original, registry.get("camera")!!.wifiRemote) { started++ }

        assertEquals(0, started)
        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.TooLarge to 1)), model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun originalBatchPlanAndSingleCaptureDownloadBothTakeEveryOriginalFileInOneRequest() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("jr")
        val state = registry.get("camera")!!.wifiRemote
        assertEquals(listOf(WifiPhotoDownload(2), WifiPhotoDownload(3)), model.batchPlan(WifiFormatPolicy.Original, state).downloads)
        assertEquals(listOf(WifiPhotoDownload(2)), model.batchPlan(WifiFormatPolicy.JpegOnly, state).downloads)

        val started = mutableListOf<List<WifiPhotoDownload>>()
        model.recordBatchSummary(WifiBatchSummary(1, emptyMap()))
        model.downloadSingleCapture(listOf(WifiPhotoDownload(2), WifiPhotoDownload(3))) { started += it }
        assertEquals(listOf(listOf(WifiPhotoDownload(2), WifiPhotoDownload(3))), started, "JPG+RAW at once, no format picker")
        assertNull(model.batchSummary, "a single download drops an older batch summary")
        model.downloadSingleCapture(emptyList()) { started += it }
        assertEquals(1, started.size, "an empty plan never submits")
        controller.closeAndJoin()
    }

    @Test
    fun rawOnlyBatchFetchesOnlyRawsAndCountsPhotosWithoutRawAsSkipped() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val started = mutableListOf<List<WifiPhotoDownload>>()

        model.requestBatchDownload(WifiFormatPolicy.RawOnly, registry.get("camera")!!.wifiRemote) { started += it }

        assertEquals(listOf(listOf(WifiPhotoDownload(3))), started, "only the RAW, the HEIF-only photo is not replaced")
        assertEquals(WifiBatchSummary(1, mapOf(WifiSkipReason.NoRaw to 1)), model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun rawOnlyBatchWithoutAnyRawIsASettledNoOpSummary() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        var started = 0

        model.requestBatchDownload(WifiFormatPolicy.RawOnly, registry.get("camera")!!.wifiRemote) { started++ }

        assertEquals(0, started)
        assertEquals(WifiBatchSummary(0, mapOf(WifiSkipReason.NoRaw to 1)), model.batchSummary)
        assertTrue(model.batchSummarySettled())
        controller.closeAndJoin()
    }

    @Test
    fun askBatchChoicesPlanEachFormatOverTheSelectionAndThePickRunsLikeAFixedSetting() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val state = registry.get("camera")!!.wifiRemote

        val choices = model.batchChoices(state)
        assertEquals(listOf(WifiFormatPolicy.JpegOnly, WifiFormatPolicy.RawOnly, WifiFormatPolicy.Original), choices.map { it.policy })
        assertEquals(listOf(WifiPhotoDownload(2)), choices[0].plan.downloads)
        assertEquals(mapOf(WifiSkipReason.NoJpeg to 1), choices[0].plan.skipped, "the HEIF-only photo is skipped under JPG")
        assertEquals(listOf(WifiPhotoDownload(3)), choices[1].plan.downloads)
        assertEquals(mapOf(WifiSkipReason.NoRaw to 1), choices[1].plan.skipped)
        assertEquals(listOf(WifiPhotoDownload(1), WifiPhotoDownload(2), WifiPhotoDownload(3)), choices[2].plan.downloads)
        for (choice in choices) assertEquals(model.batchPlan(choice.policy, state), choice.plan)

        // Confirming a choice is the fixed-setting batch request with that policy.
        val started = mutableListOf<List<WifiPhotoDownload>>()
        model.requestBatchDownload(choices[1].policy, state) { started += it }
        assertEquals(listOf(listOf(WifiPhotoDownload(3))), started)
        assertEquals(WifiBatchSummary(1, mapOf(WifiSkipReason.NoRaw to 1)), model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun pruneHiddenSelectionDropsFullySavedAndPreservesBatchSummary() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val summary = WifiBatchSummary(1, emptyMap())
        model.recordBatchSummary(summary)

        model.pruneHiddenSelection(onlyUnsaved = true, saved = setOf(WifiPhotoDownload(1)))
        assertEquals(setOf("jr"), model.selectedPhotoIds)
        assertEquals(summary, model.batchSummary)
        controller.closeAndJoin()
    }

    @Test
    fun retryableBatchDownloadsAreScopedToCurrentSessionAndCatalogGeneration() = runTest {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> plannerConnection() }, {}, {})
        val model = WifiRemoteViewModel("camera", controller)
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        model.togglePhotoSelection("h")
        model.togglePhotoSelection("jr")
        val state = registry.get("camera")!!.wifiRemote

        val started = mutableListOf<List<WifiPhotoDownload>>()
        model.requestBatchDownload(WifiFormatPolicy.Original, state) { started += it }
        assertEquals(listOf(listOf(WifiPhotoDownload(1), WifiPhotoDownload(2), WifiPhotoDownload(3))), started)

        // Simulate handle 1 already saved while 2 and 3 failed.
        val partialSavedState = state.copy(
            photoBrowser = state.photoBrowser.copy(savedDownloads = setOf(WifiPhotoDownload(1))),
            imageTransfer = WifiImageTransferState(WifiImageTransferStatus.Failed),
        )
        registry.updateWifiRemote("camera", partialSavedState)
        assertEquals(
            listOf(WifiPhotoDownload(2), WifiPhotoDownload(3)),
            model.retryableBatchDownloads(partialSavedState),
        )

        val retried = mutableListOf<List<WifiPhotoDownload>>()
        model.retryFailedBatchDownloads(partialSavedState) { retried += it }
        assertEquals(listOf(listOf(WifiPhotoDownload(2), WifiPhotoDownload(3))), retried)

        // Catalog generation change or disconnect clears retryable handles and blocks stale callbacks.
        val newGenerationState = partialSavedState.copy(
            photoBrowser = partialSavedState.photoBrowser.copy(browserGeneration = state.photoBrowser.browserGeneration + 1),
        )
        registry.updateWifiRemote("camera", newGenerationState)
        assertTrue(model.retryableBatchDownloads(newGenerationState).isEmpty())
        val staleRetried = mutableListOf<List<WifiPhotoDownload>>()
        model.retryFailedBatchDownloads(partialSavedState) { staleRetried += it }
        assertTrue(staleRetried.isEmpty())

        model.disconnectAndExit {}
        runCurrent()
        assertTrue(model.retryableBatchDownloads(partialSavedState).isEmpty())
        controller.closeAndJoin()
    }

    // ---- Date list cover thumbnails (#17) ----

    @Test
    fun dateListCoverThumbnailsDoNotBatchAtRest() = runTest {
        val connection = twoDayConnection().apply { thumbnailImage = PreviewBitmap(160, 120) }
        val controller = WifiRemoteController(backgroundScope, CameraSessionRegistry(), { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty(), "No cover request until visible rows are reported")
        assertTrue(controller.dateCoverThumbnails.value.isEmpty())
        controller.requestDateCovers(
            "camera",
            controller.sessions.value["CAMERA"]!!.wifiRemote.photoBrowser.browserGeneration,
            emptyList(),
        )
        runCurrent()
        assertTrue(connection.thumbnailRequests.isEmpty())
        controller.closeAndJoin()
    }

    @Test
    fun dateListCoverThumbnailsLoadLazilyForVisibleRowsAtMostOncePerDay() = runTest {
        val connection = twoDayConnection().apply { thumbnailImage = PreviewBitmap(160, 120) }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        val cover1 = browser.dates[0].coverHandle!!
        val cover2 = browser.dates[1].coverHandle!!
        // Only the first visible row is reported -> only its cover is requested.
        controller.requestDateCovers("camera", browser.browserGeneration, listOf(cover1))
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        assertEquals(setOf(cover1), controller.dateCoverThumbnails.value.keys)
        // Reporting the same row again or returning from a day must not re-request cover1.
        controller.requestDateCovers("camera", browser.browserGeneration, listOf(cover1))
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        controller.browseDate("camera", browser.dates[0].key)
        runCurrent()
        controller.showDates("camera")
        runCurrent()
        val genAfterReturn = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
        controller.requestDateCovers("camera", genAfterReturn, listOf(cover1, cover2))
        runCurrent()
        assertEquals(listOf(cover1, cover2), connection.thumbnailRequests)
        assertEquals(setOf(cover1, cover2), controller.dateCoverThumbnails.value.keys)
        controller.closeAndJoin()
    }

    @Test
    fun coveredDaysCanBeRefetchedAfterEvictionAndFailuresStaySettled() = runTest {
        val connection = Connection().apply {
            photos = (1L..25L).map { handle ->
                val date = "202611${handle.toString().padStart(2, '0')}T100000"
                WifiCameraPhoto(handle, "$handle.JPG", 100, "image/jpeg", date, captureId = "p:$handle")
            }
            thumbnailHook = { if (it == 2L) error("Unavailable") }
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        connection.thumbnailImage = PreviewBitmap(640, 640)
        try {
            controller.connect("camera", "127.0.0.1")
            runCurrent()
            controller.browseDates("camera")
            runCurrent()
            val generation = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
            for (handle in 1L..25L) {
                controller.requestDateCovers("camera", generation, listOf(handle))
                runCurrent()
            }
            val maxItems = (THUMBNAIL_CACHE_BYTES / (640 * 640 * 4)).toInt()
            assertEquals(maxItems, controller.dateCoverThumbnails.value.size)
            assertFalse(1L in controller.dateCoverThumbnails.value)
            val dateKey = registry.get("camera")!!.wifiRemote.photoBrowser.dates.first { it.coverHandle == 1L }.key
            controller.browseDate("camera", dateKey, preferredPhotoIndex = 0)
            runCurrent()
            assertEquals(setOf(1L), controller.thumbnails.value.keys)
            assertEquals(maxItems - 1, controller.dateCoverThumbnails.value.size, "grid spent the shared budget")
            controller.showDates("camera")
            runCurrent()
            controller.requestDateCovers("camera", generation, listOf(1L, 2L))
            runCurrent()
            assertEquals(3, connection.thumbnailRequests.count { it == 1L }, "initial cover, tile, and refetched cover")
            assertEquals(1, connection.thumbnailRequests.count { it == 2L }, "failed cover was skipped")
        } finally {
            controller.closeAndJoin()
        }
    }

    @Test
    fun dateListCoverThumbnailsCancelImmediatelyOnRefreshAndDisconnect() = runTest {
        val connection = twoDayConnection().apply { thumbnailImage = PreviewBitmap(160, 120) }
        val stall = CompletableDeferred<Unit>()
        connection.thumbnailHook = { stall.await() }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val browser = registry.get("camera")!!.wifiRemote.photoBrowser
        val cover1 = browser.dates[0].coverHandle!!
        val cover2 = browser.dates[1].coverHandle!!
        controller.requestDateCovers("camera", browser.browserGeneration, listOf(cover1, cover2))
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        // Refreshing cancels the in-flight cover1 and never starts cover2.
        controller.browseDates("camera")
        runCurrent()
        assertEquals(listOf(cover1), connection.thumbnailRequests)
        assertTrue(controller.dateCoverThumbnails.value.isEmpty())
        // Re-requesting on the new generation and disconnecting cancels immediately too.
        val gen2 = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
        controller.requestDateCovers("camera", gen2, listOf(cover1, cover2))
        runCurrent()
        assertEquals(listOf(cover1, cover1), connection.thumbnailRequests)
        controller.closeAndJoin()
        assertEquals(listOf(cover1, cover1), connection.thumbnailRequests)
        assertTrue(controller.dateCoverThumbnails.value.isEmpty())
    }

    @Test
    fun dateListCoverThumbnailsDropStaleGenerationBeforeWriteBack() = runTest {
        val lateBitmap = PreviewBitmap(160, 120)
        val stall = CompletableDeferred<Unit>()
        val connection = object : WifiRemoteConnection {
            override val cameraName = "Test camera"
            override val canCapture = false
            override val canTransferImages = true
            override val hasLiveViewStream = false
            private val photos = listOf(
                WifiCameraPhoto(10L, "A.JPG", 100, "image/jpeg", "20240502T100000", captureId = "a"),
                WifiCameraPhoto(20L, "B.JPG", 100, "image/jpeg", "20240501T100000", captureId = "b"),
            )
            private val snapshot = CatalogSnapshot.of(groupCameraPhotos(photos))
            override suspend fun openCatalog() = snapshot.dates
            override suspend fun dayPhotos(dateKey: String) = snapshot.day(dateKey)
            override suspend fun photoThumbnail(handle: Long, stats: ThumbnailStatsSink?): ImageBitmap? {
                // Non-cooperative: ignores cancellation and returns an old bitmap after refresh.
                withContext(NonCancellable) { stall.await() }
                return lateBitmap
            }
            override val images: Flow<ImageBitmap> = emptyFlow()
            override val lost: Flow<Unit> = flow { awaitCancellation() }
            override suspend fun capture() = error("unused")
            override suspend fun close() {}
        }
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        controller.browseDates("camera")
        runCurrent()
        val gen1 = registry.get("camera")!!.wifiRemote.photoBrowser.browserGeneration
        controller.requestDateCovers("camera", gen1, listOf(10L))
        runCurrent()
        // Refresh bumps generation while the old photoThumbnail is in-flight.
        controller.browseDates("camera")
        runCurrent()
        stall.complete(Unit)
        runCurrent()
        assertTrue(
            controller.dateCoverThumbnails.value.isEmpty(),
            "A stale generation response must never be written into dateCoverThumbnails",
        )
        controller.closeAndJoin()
    }
}
