package com.sasch.cameragps.sharednew.ui.device

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSettingState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncStatus
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListItem
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import kotlin.time.Clock
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction

/**
 * Batch Q on the JVM (Robolectric + Compose): a device-list row opens its page from anywhere on the
 * card while its ⓘ opens the camera-info dialog without also opening the page; the dialog's name
 * row offers Connect / Cancel / Disconnect by connection state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceListInfoComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val camera = BluetoothDeviceInfo(
        identifier = "AA:BB:CC:DD:EE:FF",
        name = "ILCE-7M4",
        isConnected = false,
        isSaved = true,
    )

    private fun showList(onOpenDetails: () -> Unit, onOpenInfo: () -> Unit) {
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    SharedDeviceList(
                        devices = listOf(camera),
                        items = emptyMap(),
                        onConnect = {},
                        onOpenInfo = { onOpenInfo() },
                        onOpenDetails = { onOpenDetails() },
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }
    }

    @Test
    fun tappingTheCardOpensTheDevicePage() {
        var details = 0
        var info = 0
        showList(onOpenDetails = { details++ }, onOpenInfo = { info++ })
        compose.onNodeWithText("ILCE-7M4")
            .assert(SemanticsMatcher("open-page click label") {
                it.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == "Open camera page"
            })
            .performClick()
        compose.waitForIdle()
        assertEquals(1, details)
        assertEquals(0, info)
    }

    @Test
    fun infoButtonOpensTheDialogOnly() {
        var details = 0
        var info = 0
        showList(onOpenDetails = { details++ }, onOpenInfo = { info++ })
        compose.onNodeWithContentDescription("Camera info: ILCE-7M4").performClick()
        compose.waitForIdle()
        assertEquals(1, info)
        assertEquals(0, details)
    }

    private var session by mutableStateOf<CameraSession?>(null)
    private var pending by mutableStateOf(PendingConnection.None)

    private fun showDialog(
        onConnect: () -> Unit = {},
        onCancel: () -> Unit = {},
        onDisconnect: () -> Unit = {},
        timeSync: TimeSyncStatus? = null,
        nowMillis: Long = 0L,
        onOpenBackgroundConditions: (() -> Unit)? = null,
        onKeepActiveChange: (Boolean) -> Unit = {},
        deviceRecord: CameraDevice? = null,
    ) {
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    DeviceInfoDialog(
                        deviceName = deviceRecord?.takeIf { it.deviceNameIsCustom }?.deviceName ?: camera.name,
                        bluetoothName = camera.name,
                        deviceId = camera.identifier,
                        deviceRecord = deviceRecord,
                        session = session,
                        pending = pending,
                        onConnect = onConnect,
                        onCancelConnecting = onCancel,
                        onDisconnect = onDisconnect,
                        keepActive = false,
                        onKeepActiveChange = onKeepActiveChange,
                        onClose = {},
                        onRename = {},
                        onRemove = {},
                        timeSync = timeSync,
                        nowMillis = nowMillis,
                        onOpenBackgroundConditions = onOpenBackgroundConditions,
                    )
                }
            }
        }
    }

    private fun phase(p: BleSessionPhase) = CameraSession(
        "AA:BB:CC:DD:EE:FF",
        phase = p,
        autoTimeCorrection = CameraSettingState(supported = true, enabled = true),
        autoAreaAdjustment = CameraSettingState(supported = true, enabled = false),
    )

    @Test
    fun nameRowActionFollowsTheConnectionState() {
        var connects = 0
        var cancels = 0
        var disconnects = 0
        showDialog(onConnect = { connects++ }, onCancel = { cancels++ }, onDisconnect = { disconnects++ })

        // Not connected (works for a camera that is out of range, from the list).
        compose.onNodeWithText("Connect").performClick()
        compose.onAllNodesWithText("Disconnect").assertCountEquals(0)

        session = phase(BleSessionPhase.Connecting)
        compose.onNodeWithText("Cancel").performClick()
        compose.onAllNodesWithText("Connect").assertCountEquals(0)

        session = phase(BleSessionPhase.Transmitting)
        // Disconnect only asks for the confirmation route; it does not disconnect by itself.
        compose.onNodeWithText("Disconnect").performClick()
        compose.onAllNodesWithText("Cancel").assertCountEquals(0)

        // A disconnect in flight: no action at all.
        pending = PendingConnection.Disconnecting
        compose.waitForIdle()
        listOf("Connect", "Cancel", "Disconnect").forEach { compose.onAllNodesWithText(it).assertCountEquals(0) }

        assertEquals(1, connects)
        assertEquals(1, cancels)
        assertEquals(1, disconnects)
    }

    @Test
    fun autoRowNamesTheSettingThatIsOff() {
        session = phase(BleSessionPhase.Transmitting)
        showDialog()
        compose.onNodeWithText("Auto time & area", substring = true).assertExists()
        compose.onNodeWithText("Area adjustment off", substring = true).assertExists()
    }

    @Test
    fun showsBluetoothIdentityWithoutNicknameOrCachedInformation() {
        showDialog(deviceRecord = CameraDevice(mac = camera.identifier, deviceName = camera.name))
        // The header already shows the Bluetooth name and the action chip the link state, so the
        // list repeats neither.
        compose.onNodeWithText("Bluetooth address").assertExists()
        compose.onNodeWithText(camera.identifier).assertExists()
        compose.onAllNodesWithText(camera.name).assertCountEquals(1)
        listOf("Nickname", "Bluetooth name", "Bluetooth", "Model", "Firmware", "Last read").forEach { label ->
            compose.onNodeWithText(label).assertDoesNotExist()
        }
    }

    @Test
    fun bluetoothRowNamesTheStateOnlyWhileTheHeaderHasNoAction() {
        pending = PendingConnection.Disconnecting
        showDialog()
        compose.onNodeWithText("Disconnecting…").assertExists()
    }

    @Test
    fun infoRowsShareOnePitch() {
        showDialog(
            deviceRecord = CameraDevice(mac = camera.identifier, deviceName = "My camera", deviceNameIsCustom = true, model = "ILCE-7M4"),
        )
        val labels = listOf("Bluetooth name", "Model", "Bluetooth address", "Location writing", "Auto time & area")
        val centers = labels.map { label ->
            compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.center.y
        }
        val pitches = centers.zipWithNext { a, b -> b - a }
        // Every row is at least 40 dp tall and the rows are stacked without extra spacing.
        pitches.forEach { pitch -> assertTrue("pitch $pitch", pitch >= 40f && pitch < 41f) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun chinesePageKeepsOnlyTheLabelTheExplainerAndTheSwitch() {
        var opened = 0
        showDialog(onOpenBackgroundConditions = { opened++ })
        // No hint line any more (v0.15.0): the explainer behind the ⓘ carries it.
        compose.onNodeWithText("离开范围后仍保持后台，更耗电").assertDoesNotExist()
        compose.onNodeWithText("后台与运行条件").assertDoesNotExist()
        val label = compose.onNodeWithText("保持活跃", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithContentDescription("后台与运行条件")
        val info = button.fetchSemanticsNode().boundsInRoot
        assertTrue(info.left >= label.right && info.left - label.right < 16f)
        assertTrue(kotlin.math.abs(info.center.y - label.center.y) < 1f)
        compose.onNodeWithText("保持活跃").assertHasClickAction()
        button.performTouchInput { click() }
        assertEquals(1, opened)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun backgroundConditionsButtonSitsBesideTheLabelAndTapsAreIndependent() {
        var opened = 0
        var toggled = 0
        showDialog(
            onOpenBackgroundConditions = { opened++ },
            onKeepActiveChange = { toggled++ },
        )

        val label = compose.onNodeWithText("保持活跃", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithContentDescription("后台与运行条件")
        val info = button.fetchSemanticsNode().boundsInRoot
        assertTrue(info.left >= label.right)
        assertTrue(kotlin.math.abs(info.center.y - label.center.y) < 1f)

        compose.onNodeWithText("保持活跃").performTouchInput { click() }
        assertEquals(1, toggled)
        assertEquals(0, opened)

        button.performTouchInput { click() }
        assertEquals(1, opened)
        assertEquals("A tap on the explainer must not flip the switch", 1, toggled)
    }

    @Test
    fun noExplainerButtonWithoutAHostPage() {
        showDialog()
        compose.onNodeWithContentDescription("Background & running conditions").assertDoesNotExist()
        compose.onNodeWithText("Stays active out of range; uses more battery").assertDoesNotExist()
        compose.onNodeWithText("Keep active").assertIsDisplayed()
    }

    @Test
    fun connectedRowShowsWriteAgeAndOnlyAFreshBatteryTag() {
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    SharedDeviceList(
                        devices = listOf(camera.copy(isConnected = true)),
                        items = mapOf(
                            camera.identifier to DeviceListItem(
                                identifier = camera.identifier,
                                customName = null,
                                isAlwaysOnEnabled = false,
                                isTransmissionActive = true,
                                isRemoteFeatureActive = false,
                                isShutterActive = false,
                                lastWriteAtMillis = Clock.System.now().toEpochMilliseconds() - 3 * 60_000L,
                                freshBatteryPercent = 87,
                            ),
                        ),
                        onConnect = {},
                        onOpenInfo = {},
                        onOpenDetails = {},
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Sending location · 3 min ago").assertExists()
        compose.onNodeWithText("87%").assertDoesNotExist()
    }
}
