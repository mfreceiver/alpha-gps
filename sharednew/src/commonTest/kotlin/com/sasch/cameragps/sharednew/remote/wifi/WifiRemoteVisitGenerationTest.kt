package com.sasch.cameragps.sharednew.remote.wifi

import androidx.lifecycle.ViewModelStore
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two visits of the same camera and purpose across a STOP in the middle of an accepted download:
 * the next visit takes over the live attempt, and what the replaced generation says or reports
 * afterwards changes nothing about the replacement — not its state, not its background deadline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WifiRemoteVisitGenerationTest : WifiLoggingTest() {
    @Test
    fun anOldVisitLeavingInStopDuringAnAcceptedDownloadHandsTheLiveAttemptToTheNextVisit() = runTest {
        val (controller, registry, connection) = backgroundFixture()
        assertBrowserIsOpen(registry)
        val old = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        assertTrue(controller.reuseVisit(old))
        controller.downloadPhoto("camera", 42)
        runCurrent()
        assertEquals(1, connection.downloads)

        // The old page leaves while the app is stopped: the accepted download is retained.
        controller.onAppVisibilityChanged(false)
        controller.onRemoteScreenDisposed(old)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        assertFalse(controller.ownsVisit(old))

        // Back in the foreground the next visit of the same purpose binds the same attempt.
        controller.onAppVisibilityChanged(true)
        runCurrent()
        val next = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        assertTrue(controller.reuseVisit(next), "The next visit takes over the live attempt")
        assertTrue(controller.ownsVisit(next))
        assertEquals(1, connection.catalogOpens, "No second session is opened for the same attempt")
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)

        // What the replaced visit says afterwards is not the user's word about this attempt.
        controller.exitVisit(old, userCancelledConnection = true)
        controller.onRemoteScreenDisposed(old)
        runCurrent()
        assertTrue(controller.ownsVisit(next))
        assertEquals("CAMERA", controller.owner.value)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy, "The download still runs")
        assertFalse("download" in connection.cleanup)
        assertFalse("connection" in connection.cleanup)

        connection.downloadResults!!.send(WifiImageTransferState(WifiImageTransferStatus.Saved))
        runCurrent()
        assertEquals(listOf(42L), connection.downloadedHandles)
        assertEquals(WifiImageTransferStatus.Saved, registry.get("camera")!!.wifiRemote.imageTransfer.status)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertTrue(controller.ownsVisit(next))
        assertFalse("connection" in connection.cleanup, "The replaced visit's exit did not close the session")
        assertEquals(setOf("CAMERA", "OTHER"), registry.readyIdentifiers())
    }

    @Test
    fun lateCallbacksOfARetiredGenerationCannotChangeCloseOrRescheduleItsReplacement() = runTest {
        val requests = mutableListOf<RecordingRequest>()
        val connections = mutableListOf<Connection>()
        val automatic = AutomaticWifiRemoteConnector<String>(
            { CameraWifiCredentials("DIRECT-camera", "secret-pass", null) },
            { RecordingRequest().also(requests::add) },
            { _, _, _ -> batchConnection().also(connections::add) },
        )
        val registry = CameraSessionRegistry()
        var claims = 0
        var releases = 0
        val controller = WifiRemoteController(
            backgroundScope, registry, { _, _ -> error("Manual not expected") },
            { claims++ }, { releases++ },
            automaticConnector = automatic,
            backgroundDownloadTimeoutMs = 1_000,
        )

        // Generation 1: an accepted download, then STOP; its own deadline ends it.
        controller.connectAutomatically("camera")
        runCurrent()
        openFirstDay(controller)
        assertBrowserIsOpen(registry)
        val oldStore = ViewModelStore()
        val oldModel = WifiRemoteViewModel("camera", controller)
        assertTrue(controller.reuseVisit(oldModel.visit))
        oldStore.put("remote", oldModel)
        controller.downloadPhoto("camera", 42)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        advanceTimeBy(1_000)
        runCurrent()
        assertNull(controller.owner.value)
        assertEquals(1, releases)
        assertEquals(1, requests[0].releases)
        assertTrue("connection" in connections[0].cleanup)
        assertFalse(oldModel.visit.isRetired, "The replaced visit was closed, not retired by its page")

        // Generation 2: a new attempt with its own accepted download, then STOP with the deadline running.
        controller.onAppVisibilityChanged(true)
        controller.connectAutomatically("camera")
        runCurrent()
        openFirstDay(controller)
        val next = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        assertTrue(controller.reuseVisit(next))
        controller.downloadPhoto("camera", 43)
        runCurrent()
        controller.onAppVisibilityChanged(false)
        runCurrent()
        assertEquals(2, claims)
        assertEquals(1, releases)
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertEquals("ONE.ARW", registry.get("camera")!!.wifiRemote.imageTransfer.filename)
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)

        // Offset the late callbacks from STOP so restarting the timer would move the deadline.
        advanceTimeBy(400)
        runCurrent()
        var exits = 0
        oldModel.disconnectAndExit(userCancelledConnection = true) { exits++ }
        controller.exitVisit(oldModel.visit, userCancelledConnection = true)
        controller.onRemoteScreenDisposed(oldModel.visit)
        controller.continueManualConnection(oldModel.visit)
        // These sources are no longer collected. This checks subscription isolation; the
        // controller's late-preflight tests cover handlers that actually resume after cancellation.
        val retiredRequest = requests[0]
        val retiredConnection = connections[0]
        val retiredDownload = checkNotNull(retiredConnection.downloadResults)
        val lateResult = WifiImageTransferState(WifiImageTransferStatus.Saved)
        assertEquals(0, retiredRequest.subscribers, "The retired network request has no collector")
        retiredRequest.report(CameraNetworkEvent.Lost("camera-network"))
        retiredRequest.report(CameraNetworkEvent.Unavailable)
        assertTrue(retiredConnection.losses.trySend(Unit).isSuccess)
        assertTrue(retiredDownload.trySend(lateResult).isSuccess)
        runCurrent()
        assertTrue(retiredConnection.losses.tryReceive().isSuccess, "The retired loss event was left in its channel")
        assertEquals(lateResult, retiredDownload.tryReceive().getOrNull(), "The retired download channel was not drained")
        assertEquals(1, exits, "The old page's own exit still completes")
        assertEquals("CAMERA", controller.owner.value)
        assertTrue(controller.ownsVisit(next))
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertEquals("ONE.ARW", registry.get("camera")!!.wifiRemote.imageTransfer.filename)
        assertTrue(registry.get("camera")!!.wifiRemote.imageTransfer.busy)
        assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
        assertEquals(2, claims)
        assertEquals(1, releases, "The background policy was not asked to close the replacement")
        assertFalse("connection" in connections[1].cleanup)
        assertEquals(listOf(43L), connections[1].downloadedHandles)

        // The replacement's deadline is neither shortened nor extended by any of it.
        advanceTimeBy(599)
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        assertEquals(1, releases)
        advanceTimeBy(1)
        runCurrent()
        assertNull(controller.owner.value, "The replacement keeps its own deadline")
        assertEquals(2, releases)
        assertEquals(1, requests[1].releases)
        assertTrue("download" in connections[1].cleanup)
        assertTrue("connection" in connections[1].cleanup)
        oldStore.clear()
    }

    @Test
    fun aVisitIsNeverAnOwnerOnceItsPageHasLeftWhileAnAbandonedCleanupStillRuns() = runTest {
        val connection = batchConnection().apply { browserExitGate = CompletableDeferred() }
        val owner = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val registry = CameraSessionRegistry().apply {
            upsert("camera") { it.copy(phase = BleSessionPhase.Transmitting) }
        }
        val controller = WifiRemoteController(owner, registry, { _, _ -> connection }, {}, {})
        controller.connect("camera", "127.0.0.1")
        runCurrent()
        openFirstDay(controller)
        assertBrowserIsOpen(registry)
        val visit = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        assertTrue(controller.reuseVisit(visit))

        // The owner abandons the controller's scope. What this attempt still has to close keeps
        // waiting for the browser; nothing has unbound the visit or ended the attempt.
        owner.cancel()
        runCurrent()
        assertEquals("CAMERA", controller.owner.value)
        assertEquals(listOf("browse-close"), connection.closingSteps())
        assertTrue(controller.ownsVisit(visit), "Precondition: the visit still owns the abandoned attempt")

        // Its page leaves now: from here on the visit is nobody's word about any session.
        controller.exitVisit(visit)
        assertTrue(visit.isRetired)
        assertFalse(controller.ownsVisit(visit), "A visit whose page left never owns a session again")
        controller.onRemoteScreenDisposed(visit)
        assertFalse(controller.ownsVisit(visit))
        assertEquals("CAMERA", controller.owner.value, "The abandoned cleanup is neither re-run nor cut short")
        assertEquals(listOf("browse-close"), connection.closingSteps())
    }
}

/** One automatic attempt's network request: ready at once, and able to report a loss later. */
private class RecordingRequest : CameraNetworkRequest<String> {
    private val reported = MutableSharedFlow<CameraNetworkEvent<String>>(replay = 1, extraBufferCapacity = 8)
    override val events: Flow<CameraNetworkEvent<String>> = reported
    val subscribers: Int get() = reported.subscriptionCount.value
    var releases = 0
        private set

    init {
        reported.tryEmit(CameraNetworkEvent.Ready("camera-network", "192.168.122.1"))
    }

    fun report(event: CameraNetworkEvent<String>) {
        reported.tryEmit(event)
    }

    override fun close() {
        releases++
    }
}

/** Precondition of every background test: the first day's photo list is open. */
private fun assertBrowserIsOpen(registry: CameraSessionRegistry) {
    assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
}
