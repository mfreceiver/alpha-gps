package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasClickAction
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
 * Remote shooting takes the same Bluetooth-first route as photo transfer, so its entry carries the
 * same kind of hint while the link is down instead of letting the Wi-Fi step complain about the
 * phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
class DeviceRemoteHintComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private var bluetoothReady by mutableStateOf(false)
    private var disconnecting by mutableStateOf(false)
    private var remoteEntry by mutableStateOf(PhotoTransferEntry.Idle)
    private var remoteClicks = 0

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
                        )
                    }
                }
            }
        }
    }

    @Test
    fun whileBluetoothIsDownTheRemoteEntrySaysItConnectsFirst() {
        show()
        compose.onNodeWithText("Remote shooting").assertExists()
        compose.onNodeWithText("Bluetooth connects first, then remote shooting opens").assertExists()
        compose.onNodeWithText("Remote shooting").assertHasClickAction()
    }

    @Test
    fun theHintLeavesOnceTheLinkIsUp() {
        show()
        compose.runOnIdle { bluetoothReady = true }
        compose.onNodeWithText("Remote shooting").assertExists()
        compose.onNodeWithText("Bluetooth connects first, then remote shooting opens").assertDoesNotExist()
    }

    @Test
    fun disconnectingReplacesTheHintAndDisablesTheEntry() {
        show()
        compose.runOnIdle { disconnecting = true }
        compose.onNodeWithText("Remote shooting").assertIsNotEnabled()
        // The result card announces the disconnect; the hint stays visual only.
        compose.onNodeWithText("Disconnecting Bluetooth…").assertDoesNotExist()
        compose.onNodeWithText("Bluetooth connects first, then remote shooting opens").assertDoesNotExist()
    }

    @Test
    fun whileTheLinkItAskedForIsConnectingTheEntryKeepsItsHintAndTakesNoSecondTap() {
        show()
        compose.runOnIdle { remoteEntry = PhotoTransferEntry.ConnectingBluetooth }
        compose.onNodeWithText("Bluetooth connects first, then remote shooting opens").assertExists()
        compose.onNodeWithText("Remote shooting").assertIsNotEnabled()
    }

    @Test
    fun aFailedLinkIsReportedUnderTheEntryAndTheEntryCanBeTappedAgain() {
        show()
        compose.runOnIdle { remoteEntry = PhotoTransferEntry.Failed }
        compose.onNodeWithText("Bluetooth could not connect").assertExists()
        compose.onNodeWithText("Bluetooth connects first, then remote shooting opens").assertDoesNotExist()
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
