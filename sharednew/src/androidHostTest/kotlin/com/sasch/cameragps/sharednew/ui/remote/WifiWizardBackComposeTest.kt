package com.sasch.cameragps.sharednew.ui.remote

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.CameraWifiCredentials
import com.sasch.cameragps.sharednew.remote.wifi.WifiManualSetupConnector
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteConnection
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteVisit
import com.sasch.cameragps.sharednew.remote.wifi.WifiPhotoBrowserState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The system Back contract while a Wi-Fi attempt is really running: leaving the page is recorded as
 * the user's own request, exactly like the card's Cancel button and the page's Disconnect button,
 * and the old page can never notify the camera for a visit it no longer owns.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiWizardBackComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(effectContext = durationScale)
    private val backdrop = BackdropClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val registry = CameraSessionRegistry()
    private var userCancels = 0
    private var closes = 0

    private val controller = WifiRemoteController(
        scope, registry,
        connector = { _, _ -> awaitCancellation() },
        claimControls = {}, releaseControls = {},
        manualSetupConnector = object : WifiManualSetupConnector {
            override suspend fun prepare(identifier: String): CameraWifiCredentials =
                CameraWifiCredentials("Test camera", "test-password", null)

            override suspend fun open(
                credentials: CameraWifiCredentials,
                scope: CoroutineScope,
            ): WifiRemoteConnection = awaitCancellation()
        },
        onUserCancelRequested = { userCancels++ },
    )

    @After
    fun release() {
        scope.cancel()
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalBackdropClock provides backdrop) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                        Box(Modifier.size(360.dp, 650.dp)) {
                            GlassBackground(contentIsBackdropSource = false) { content() }
                        }
                    }
                }
            }
        }
        frame()
    }

    private fun back() {
        compose.runOnIdle {
            compose.activity.onBackPressedDispatcher.onBackPressed()
            Snapshot.sendApplyNotifications()
        }
        frame()
    }

    private fun start(visit: WifiRemoteVisit, host: String? = null) {
        compose.runOnIdle { scope.launch { controller.switchPurpose(visit, host) } }
        frame()
    }

    private fun publish(state: WifiRemoteState) {
        compose.runOnIdle { registry.upsert(Camera) { it.copy(wifiRemote = state) } }
        frame()
    }

    // --- The pure stage predicate -------------------------------------------------------------

    private fun cancels(
        state: WifiRemoteState,
        owner: String? = Camera,
        visitActive: Boolean = true,
        visitOwnsSession: Boolean = true,
        catalogShown: Boolean = false,
        purpose: WifiSessionPurpose = WifiSessionPurpose.Browse,
        shownFrame: WifiConnectionFrame? = null,
    ): Boolean = wifiBackCancelsConnection(
        entry = state,
        identifier = Camera,
        owner = owner,
        purpose = purpose,
        visitActive = visitActive,
        visitOwnsSession = visitOwnsSession,
        catalogShown = catalogShown,
        shownFrame = shownFrame,
    )

    private fun phase(value: WifiRemotePhase, failure: WifiRemoteFailure? = null) =
        WifiRemoteState(phase = value, failure = failure)

    @Test
    fun theActuallyShownCardDecidesTheSyntheticIdleCase() {
        assertTrue(cancels(phase(WifiRemotePhase.Idle), shownFrame = WifiConnectionFrame.Progress(WifiConnectStep.PrepareCamera)))
        assertFalse(cancels(phase(WifiRemotePhase.Idle)))
        // A stale Progress frame can never turn a finished or a leaving attempt into a cancel.
        assertFalse(cancels(phase(WifiRemotePhase.Closing), shownFrame = WifiConnectionFrame.Progress(WifiConnectStep.PrepareCamera)))
        assertFalse(
            cancels(
                phase(WifiRemotePhase.Failed, WifiRemoteFailure.ProtocolError),
                shownFrame = WifiConnectionFrame.Progress(WifiConnectStep.PrepareCamera),
            )
        )
    }

    @Test
    fun everyPreparingPhaseIsTheUsersCancel() {
        for (phase in listOf(
            WifiRemotePhase.PreparingCamera,
            WifiRemotePhase.AwaitingNetworkApproval,
            WifiRemotePhase.AwaitingManualNetwork,
            WifiRemotePhase.JoiningNetwork,
            WifiRemotePhase.OpeningSession,
        )) {
            assertTrue("$phase", cancels(phase(phase)))
        }
    }

    @Test
    fun readyOnlyCancelsWhileTheFirstCatalogCardIsShown() {
        val ready = phase(WifiRemotePhase.Ready)
        assertTrue(cancels(ready, shownFrame = WifiConnectionFrame.Progress(WifiConnectStep.ReadCatalog)))
        assertFalse(cancels(ready))
        assertFalse(cancels(ready, shownFrame = WifiConnectionFrame.Progress(WifiConnectStep.JoinCamera)))
        assertFalse(cancels(ready, shownFrame = WifiConnectionFrame.Ready))
        // A later refresh never regains the cancellable card once the day list was shown.
        assertFalse(
            cancels(
                ready,
                catalogShown = true,
                shownFrame = WifiConnectionFrame.Progress(WifiConnectStep.ReadCatalog),
            )
        )
    }

    @Test
    fun anotherOwnerARetiredVisitOrAnotherPurposeIsNeverThisPagesAttempt() {
        assertFalse(cancels(phase(WifiRemotePhase.PreparingCamera), owner = "OTHER"))
        assertTrue(cancels(phase(WifiRemotePhase.PreparingCamera), owner = "camera"))
        assertFalse(cancels(phase(WifiRemotePhase.PreparingCamera), visitActive = false))
        // A stale page of the same camera whose visit no longer owns the attempt must not end it.
        assertFalse(cancels(phase(WifiRemotePhase.PreparingCamera), visitOwnsSession = false))
        assertFalse(
            cancels(
                WifiRemoteState(phase = WifiRemotePhase.PreparingCamera, purpose = WifiSessionPurpose.RemoteControl),
                purpose = WifiSessionPurpose.Browse,
            )
        )
    }

    // --- Production wiring through the real screens -------------------------------------------

    @Test
    fun browseBackDuringAManualAttemptCancelsOnce() {
        val browse = WifiRemoteViewModel(Camera, controller)
        show {
            WifiRemoteScreen(
                browse,
                onConnect = {},
                onWifiSettings = {},
                onClose = { closes++ },
                isExperimentalNoticeAcknowledged = { true },
                onAcknowledgeExperimentalNotice = {},
            )
        }
        start(browse.visit, host = "127.0.0.1")
        compose.runOnIdle {
            assertTrue(controller.ownsVisit(browse.visit))
            assertTrue(browse.visit.purpose == WifiSessionPurpose.Browse)
        }

        back()
        compose.runOnIdle {
            assertEquals(1, userCancels)
            assertEquals(1, closes)
            assertTrue(browse.visit.isRetired)
            assertFalse(controller.ownsVisit(browse.visit))
        }
    }

    @Test
    fun browseBackTwiceInOneFrameLeavesOnce() {
        val browse = WifiRemoteViewModel(Camera, controller)
        show {
            WifiRemoteScreen(
                browse,
                onConnect = {},
                onWifiSettings = {},
                onClose = { closes++ },
                isExperimentalNoticeAcknowledged = { true },
                onAcknowledgeExperimentalNotice = {},
            )
        }
        start(browse.visit, host = "127.0.0.1")
        compose.runOnIdle {
            repeat(2) { compose.activity.onBackPressedDispatcher.onBackPressed() }
            Snapshot.sendApplyNotifications()
        }
        frame()
        compose.runOnIdle {
            assertEquals(1, userCancels)
            assertEquals(1, closes)
        }
    }

    @Test
    fun browseDisconnectButtonSharesTheCancelPath() {
        val browse = WifiRemoteViewModel(Camera, controller)
        show {
            WifiRemoteScreen(
                browse,
                onConnect = {},
                onWifiSettings = {},
                onClose = { closes++ },
                isExperimentalNoticeAcknowledged = { true },
                onAcknowledgeExperimentalNotice = {},
            )
        }
        compose.runOnIdle { controller.prepareManualConnection(Camera, WifiSessionPurpose.Browse, browse.visit) }
        frame()
        advance(1_000)
        compose.runOnIdle {
            assertTrue(controller.ownsVisit(browse.visit))
            assertEquals(WifiRemotePhase.AwaitingManualNetwork, registry.get(Camera)?.wifiRemote?.phase)
        }

        compose.onNodeWithText("Disconnect").performClick()
        frame()
        compose.runOnIdle {
            assertEquals(1, userCancels)
            assertEquals(1, closes)
        }
    }

    @Test
    fun browseBackOnAReadyCatalogOnlyClosesThePage() {
        val browse = WifiRemoteViewModel(Camera, controller)
        show {
            WifiRemoteScreen(
                browse,
                onConnect = {},
                onWifiSettings = {},
                onClose = { closes++ },
                isExperimentalNoticeAcknowledged = { true },
                onAcknowledgeExperimentalNotice = {},
            )
        }
        publish(
            WifiRemoteState(
                phase = WifiRemotePhase.Ready,
                purpose = WifiSessionPurpose.Browse,
                canTransferImages = true,
                photoBrowser = WifiPhotoBrowserState(open = true),
            )
        )
        advance(500)
        back()
        compose.runOnIdle {
            assertEquals(0, userCancels)
            assertEquals(1, closes)
        }
    }

    @Test
    fun remoteBackDuringAnAttemptCancelsOnce() {
        val remote = WifiRemoteVisit(Camera, WifiSessionPurpose.RemoteControl)
        show {
            WifiRemoteControlScreen(
                Camera,
                controller,
                hapticsEnabled = false,
                onConnect = {},
                onWifiSettings = {},
                onClose = { closes++ },
                visit = remote,
            )
        }
        start(remote, host = "127.0.0.1")
        compose.runOnIdle { assertTrue(controller.ownsVisit(remote)) }

        back()
        compose.runOnIdle {
            assertEquals(1, userCancels)
            assertEquals(1, closes)
            assertFalse(controller.ownsVisit(remote))
        }
    }

    @Test
    fun remoteBackArrowSharesTheCancelPath() {
        val remote = WifiRemoteVisit(Camera, WifiSessionPurpose.RemoteControl)
        show {
            WifiRemoteControlScreen(
                Camera,
                controller,
                hapticsEnabled = false,
                onConnect = {},
                onWifiSettings = {},
                onClose = { closes++ },
                visit = remote,
            )
        }
        start(remote, host = "127.0.0.1")
        compose.runOnIdle { assertTrue(controller.ownsVisit(remote)) }

        compose.onNodeWithContentDescription("Back").performClick()
        frame()
        compose.runOnIdle {
            assertEquals(1, userCancels)
            assertEquals(1, closes)
            assertFalse(controller.ownsVisit(remote))
        }
    }

    @Test
    fun remoteReadyBackKeepsTheSession() {
        val remote = WifiRemoteVisit(Camera, WifiSessionPurpose.RemoteControl)
        show {
            WifiRemoteControlScreen(
                Camera,
                controller,
                hapticsEnabled = false,
                onConnect = {},
                onWifiSettings = {},
                onClose = { closes++ },
                visit = remote,
            )
        }
        publish(WifiRemoteState(phase = WifiRemotePhase.Ready, purpose = WifiSessionPurpose.RemoteControl))
        advance(500)
        back()
        compose.runOnIdle {
            assertEquals(0, userCancels)
            assertEquals(1, closes)
        }
    }

    @Test
    fun aRetiredVisitCannotCancelTheNewOwner() {
        show { Box(Modifier.size(10.dp)) }
        val old = WifiRemoteVisit(Camera, WifiSessionPurpose.Browse)
        start(old, host = "127.0.0.1")
        compose.runOnIdle {
            assertTrue(controller.ownsVisit(old))
            controller.onRemoteScreenDisposed(old)
        }
        frame()
        val next = WifiRemoteVisit(Camera, WifiSessionPurpose.Browse)
        start(next, host = "127.0.0.1")
        compose.runOnIdle {
            assertTrue(controller.ownsVisit(next))
            // A late Back on the old page retires nothing and notifies no camera.
            controller.exitVisit(old, userCancelledConnection = true)
        }
        frame()
        compose.runOnIdle {
            assertEquals(0, userCancels)
            assertTrue(controller.ownsVisit(next))
        }
    }

    private companion object {
        const val Camera = "CAMERA"
    }
}
