package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.CaptureFailure
import com.sasch.cameragps.sharednew.ui.components.motion.CaptureResult
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.ToolKind
import com.sasch.cameragps.sharednew.ui.components.motion.capture
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Remote shooting takes the same Bluetooth-first route as photo transfer. The entry itself carries
 * no standing explanation and no third slot opens under the buttons: while a tap waits for the
 * link the page's notice bar says why (see DeviceHeroComposeTest). The entries never offer a
 * Cancel for the link; it stays in the status card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
class DeviceRemoteEntryComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private var bluetoothReady by mutableStateOf(false)
    private var disconnecting by mutableStateOf(false)
    private var remoteEntry by mutableStateOf(PhotoTransferEntry.Idle)
    private var remoteClicks = 0
    private var photoClicks = 0

    private val toolKey = SceneKey.ToolShell("camera", ToolKind.Remote)
    private lateinit var host: SceneTransitionHost

    private fun show(withPhotoEntry: Boolean = false, toolbarBottom: Float = 0f) {
        compose.setContent {
            CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    GlassBackground(modifier = Modifier.fillMaxWidth()) {
                        val current = checkNotNull(LocalSceneTransitionHost.current)
                        SideEffect { host = current }
                        Box(Modifier.padding(16.dp)) {
                            DeviceTaskEntries(
                                photoTransfer = PhotoTransferEntry.Idle,
                                bluetoothReady = bluetoothReady,
                                disconnecting = disconnecting,
                                remoteEntry = remoteEntry,
                                photoRole = CapsuleRole.Secondary,
                                onPhotoTransfer = if (withPhotoEntry) ({ photoClicks++ }) else null,
                                onRemoteControl = { remoteClicks++ },
                                remoteHandoffKey = toolKey,
                                toolbarBottom = { toolbarBottom },
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun aButtonCoveredByTheToolbarCannotSupplyAShell() {
        show(toolbarBottom = Float.MAX_VALUE)
        compose.runOnIdle {
            val result = host.capture(toolTransition(toolKey)) as CaptureResult.NotCaptured
            assertEquals(CaptureFailure.NoSource, result.failure)
        }
    }

    @Test
    fun theRemoteEntryCarriesNoStandingExplanation() {
        show()
        compose.onNodeWithText("Remote shooting").assertExists().assertHasClickAction()
        compose.onNodeWithText("Bluetooth connects first, then remote shooting opens").assertDoesNotExist()
        compose.onNodeWithText("Bluetooth could not connect").assertDoesNotExist()
    }

    @Test
    fun disconnectingDisablesTheEntryWithoutAddingATextLine() {
        show()
        compose.runOnIdle { disconnecting = true }
        compose.onNodeWithText("Remote shooting").assertIsNotEnabled()
        compose.onNodeWithText("Disconnecting Bluetooth…").assertDoesNotExist()
    }

    @Test
    fun whileTheLinkItAskedForIsConnectingTheEntryTakesNoSecondTap() {
        show()
        assertNoPersistentCancel()
        compose.runOnIdle { remoteEntry = PhotoTransferEntry.ConnectingBluetooth }
        compose.onNodeWithText("Remote shooting").assertIsNotEnabled()
        // The buttons keep their two slots whatever the link does. Cancelling the link also
        // switches the camera off: that stays in the status card, never in a third row here.
        assertNoPersistentCancel()
    }

    @Test
    fun aReadyLinkOffersNoCancel() {
        show()
        compose.runOnIdle { bluetoothReady = true }
        assertNoPersistentCancel()
    }

    /** The entries offer no cancel of the link: neither a plain one nor the card's Cancel. */
    private fun assertNoPersistentCancel() {
        compose.onAllNodes(hasText("Cancel") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun aFailedEntryIsStillTappable() {
        show()
        compose.runOnIdle { remoteEntry = PhotoTransferEntry.Failed }
        compose.onNodeWithText("Bluetooth could not connect").assertDoesNotExist()
        compose.onNodeWithText("Remote shooting").assertHasClickAction()
        compose.onNodeWithText("Remote shooting").performClick()
        assertEquals(1, remoteClicks)
    }

    @Test
    fun tappingTheEntryStillReachesTheHost() {
        show()
        compose.onNodeWithText("Remote shooting").performClick()
        // One tap is one call, before and after a recomposition of the entries.
        compose.runOnIdle { bluetoothReady = true }
        compose.onNodeWithText("Remote shooting").performClick()
        compose.runOnIdle { assertEquals(2, remoteClicks) }
    }

    @Test
    fun bothEntriesAreInPlaceAtOnceAndEachAnswersOncePerTap() {
        // The photo entry no longer enters on its own: both are laid out when the parent commits.
        show(withPhotoEntry = true)
        compose.onNodeWithText("Photo transfer").assertHasClickAction()
        compose.onNodeWithText("Remote shooting").assertHasClickAction()
        compose.onNodeWithText("Photo transfer").performClick()
        compose.onNodeWithText("Remote shooting").performClick()
        compose.runOnIdle {
            assertEquals(1, photoClicks)
            assertEquals(1, remoteClicks)
        }
    }
}
