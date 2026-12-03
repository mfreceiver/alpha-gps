package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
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
 * no standing explanation: the page shows a one-off notice when a tap has to reach for Bluetooth,
 * so nothing changes under the buttons between taps.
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
    private var cancelClicks = 0

    private fun show() {
        compose.setContent {
            CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground(modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.padding(16.dp)) {
                        DeviceTaskEntries(
                            photoTransfer = PhotoTransferEntry.Idle,
                            bluetoothReady = bluetoothReady,
                            disconnecting = disconnecting,
                            remoteEntry = remoteEntry,
                            photoRole = CapsuleRole.Secondary,
                            onPhotoTransfer = null,
                            onRemoteControl = { remoteClicks++ },
                            onCancelWaiting = { cancelClicks++ },
                        )
                    }
                }
            }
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
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.runOnIdle { remoteEntry = PhotoTransferEntry.ConnectingBluetooth }
        compose.onNodeWithText("Remote shooting").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        assertEquals(1, cancelClicks)
    }

    @Test
    fun aReadyLinkOffersNoCancel() {
        show()
        compose.runOnIdle { bluetoothReady = true }
        compose.onNodeWithText("Cancel").assertDoesNotExist()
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
        assertEquals(1, remoteClicks)
    }
}
