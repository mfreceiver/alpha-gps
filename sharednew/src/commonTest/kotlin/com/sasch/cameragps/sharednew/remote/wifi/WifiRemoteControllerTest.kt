package com.sasch.cameragps.sharednew.remote.wifi

import androidx.lifecycle.ViewModelStore
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class WifiRemoteControllerTest : WifiLoggingTest() {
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
}
