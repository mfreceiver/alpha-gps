package com.sasch.cameragps.sharednew.ui.device

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.ViewModelStore
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.m2_info_rename
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSettingState
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncOutcome
import com.sasch.cameragps.sharednew.bluetooth.status.TimeSyncStatus
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.StatusLine
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListDataSource
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListViewModel
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListItem
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.jetbrains.compose.resources.stringResource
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
 * Batch Q on the JVM (Robolectric + Compose): a device-list row opens its page from anywhere on the
 * card while its ⓘ opens the camera-info dialog without also opening the page; the dialog's name
 * row offers Connect / Cancel / Disconnect by connection state. Cancel ends only this visit's
 * pending connection and leaves the camera enabled.
 *
 * A row's status line only appears once something was read about the camera (December 2026 review):
 * before that the row keeps its name, its ⓘ and its tap and claims nothing.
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

    private fun showList(
        onOpenDetails: () -> Unit,
        onOpenInfo: () -> Unit,
        items: Map<String, DeviceListItem> = emptyMap(),
        statusReady: Boolean = true,
        device: BluetoothDeviceInfo = camera,
    ) {
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    SharedDeviceList(
                        devices = listOf(device),
                        items = items,
                        onConnect = {},
                        onOpenInfo = { onOpenInfo() },
                        onOpenDetails = { onOpenDetails() },
                        onOpenTroubleshooting = {},
                        statusReady = statusReady,
                    )
                }
            }
        }
    }

    private fun item(transmissionActive: Boolean) = DeviceListItem(
        identifier = camera.identifier,
        customName = null,
        isAlwaysOnEnabled = false,
        isTransmissionActive = transmissionActive,
        delivery = if (transmissionActive) LocationDeliveryState.Written else null,
        isRemoteFeatureActive = false,
        isShutterActive = false,
    )

    @Test
    fun aRowWhoseStatusIsNotReadYetCarriesNoStatusLineButStillOpens() {
        var details = 0
        var info = 0
        showList(onOpenDetails = { details++ }, onOpenInfo = { info++ }, statusReady = false)
        compose.onNodeWithText("ILCE-7M4").assertExists()
        // Nothing has been read about this camera yet, so the row claims neither idle nor sending.
        compose.onAllNodesWithText("Location transfer inactive").assertCountEquals(0)
        compose.onAllNodesWithText("Sending location", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Not connected").assertCountEquals(0)
        compose.onNodeWithContentDescription("Camera info: ILCE-7M4").performClick()
        compose.onNodeWithText("ILCE-7M4").performClick()
        compose.waitForIdle()
        assertEquals(1, info)
        assertEquals(1, details)
    }

    @Test
    fun aReadRowWithoutALinkSaysOnceThatNoLocationIsSent() {
        showList(onOpenDetails = {}, onOpenInfo = {})
        compose.onAllNodesWithText("Location transfer inactive").assertCountEquals(1)
        compose.onAllNodesWithText("Not connected").assertCountEquals(0)
    }

    @Test
    fun theRowStatusFollowsTheTransmissionFlagOnly() {
        // The link flag on the item decides; the row never guesses from the device's own flag.
        showList(onOpenDetails = {}, onOpenInfo = {}, device = camera.copy(isConnected = true), items = mapOf(camera.identifier to item(transmissionActive = false)))
        compose.onAllNodesWithText("Location transfer inactive").assertCountEquals(1)
        compose.onAllNodesWithText("Sending location", substring = true).assertCountEquals(0)
    }

    @Test
    fun aRowThatSendsLocationWithoutAFreshWriteTimeSaysJustThat() {
        showList(onOpenDetails = {}, onOpenInfo = {}, items = mapOf(camera.identifier to item(transmissionActive = true)))
        compose.onAllNodesWithText("Sending location").assertCountEquals(1)
        compose.onAllNodesWithText("Location transfer inactive").assertCountEquals(0)
    }

    @Test
    fun failedLocationSourceStartStillShowsTheConnectedCamerasDelivery() {
        val id = camera.identifier
        val sessions = MutableStateFlow(mapOf(id to CameraSession(id, BleSessionPhase.Transmitting)))
        val source = object : DeviceListDataSource {
            override val sessions = sessions
            // AndroidDeviceListDataSource exposes locationManager.isActive here: start() failed.
            override val transmissionActive = MutableStateFlow(false)
            override val deviceSettings = flowOf(listOf(CameraDevice(mac = id)))
            override val liveStatuses = MutableStateFlow(mapOf(id to CameraLiveStatus(id, delivery = LocationDeliveryState.WaitingForFix)))
        }
        val model = DeviceListViewModel(source)
        val store = ViewModelStore().apply { put("devices", model) }
        try {
            compose.setContent {
                val items by model.items.collectAsState()
                CameraGpsTheme {
                    GlassBackground {
                        SharedDeviceList(
                            devices = listOf(camera.copy(isConnected = true)),
                            items = items.orEmpty(), statusReady = items != null,
                            onConnect = {}, onOpenInfo = {}, onOpenDetails = {}, onOpenTroubleshooting = {},
                        )
                    }
                }
            }
            compose.waitUntil(5_000) { model.items.value != null }
            compose.onNodeWithText("Waiting for phone location").assertExists()
            compose.onAllNodesWithText("Location transfer inactive").assertCountEquals(0)
            compose.runOnIdle { sessions.value = emptyMap() }
            compose.waitUntil(5_000) { model.items.value?.get(id)?.delivery == null }
            compose.onNodeWithText("Location transfer inactive").assertExists()
            compose.onAllNodesWithText("Waiting for phone location").assertCountEquals(0)
        } finally {
            store.clear()
        }
    }

    @Test
    fun deliveryDoesNotOverrideLoadingUnsavedOrCameraDisabledStates() {
        var saved by mutableStateOf(true)
        var ready by mutableStateOf(false)
        var disabled by mutableStateOf(false)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    SharedDeviceList(
                        devices = listOf(camera.copy(isConnected = true, isSaved = saved)),
                        items = mapOf(camera.identifier to item(false).copy(
                            delivery = LocationDeliveryState.WaitingForFix,
                            locationDisabledByCamera = disabled,
                        )),
                        statusReady = ready,
                        onConnect = {}, onOpenInfo = {}, onOpenDetails = {}, onOpenTroubleshooting = {},
                    )
                }
            }
        }
        compose.onAllNodesWithText("Waiting for phone location").assertCountEquals(0)
        compose.onAllNodesWithText("Location transfer inactive").assertCountEquals(0)
        compose.runOnIdle { saved = false; ready = true }
        compose.onNodeWithText("Disconnected").assertExists()
        compose.onAllNodesWithText("Waiting for phone location").assertCountEquals(0)
        compose.runOnIdle { saved = true; disabled = true }
        compose.onNodeWithText(
            "The camera reports location linking is off. Enable Location Info. Link in the camera settings.",
        ).assertExists()
        compose.onAllNodesWithText("Waiting for phone location").assertCountEquals(0)
    }

    @Test
    fun deliveryChangesReplaceTheRowStatusWithoutReusingAnOldReceipt() {
        var delivery by mutableStateOf(LocationDeliveryState.Written)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    SharedDeviceList(
                        devices = listOf(camera.copy(isConnected = true)),
                        items = mapOf(camera.identifier to item(true).copy(delivery = delivery, lastWriteAtMillis = 1_000)),
                        onConnect = {}, onOpenInfo = {}, onOpenDetails = {}, onOpenTroubleshooting = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Sending location", substring = true).assertExists()
        compose.runOnIdle { delivery = LocationDeliveryState.Expired }
        compose.onNodeWithText("Phone location expired").assertExists()
        compose.onAllNodesWithText("Sending location", substring = true).assertCountEquals(0)
        compose.runOnIdle { delivery = LocationDeliveryState.WaitingForWrite }
        compose.onNodeWithText("Waiting for camera to confirm location write").assertExists()
        compose.runOnIdle { delivery = LocationDeliveryState.WriteFailed }
        compose.onNodeWithText("GPS write failed", substring = true).assertExists()
    }

    @Test
    fun precisionRestrictionsReplaceTheSendingStatus() {
        var delivery by mutableStateOf(LocationDeliveryState.ApproximateAuthorization)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    SharedDeviceList(
                        devices = listOf(camera.copy(isConnected = true)),
                        items = mapOf(camera.identifier to item(true).copy(delivery = delivery)),
                        onConnect = {}, onOpenInfo = {}, onOpenDetails = {}, onOpenTroubleshooting = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Location restricted: allow precise location permission").assertExists()
        compose.runOnIdle { delivery = LocationDeliveryState.UnknownAccuracy }
        compose.onNodeWithText("Location restricted: accuracy is unknown").assertExists()
        compose.runOnIdle { delivery = LocationDeliveryState.ExcessiveAccuracyRadius }
        compose.onNodeWithText("Location restricted: accuracy is worse than 30 m").assertExists()
        compose.onAllNodesWithText("Sending location", substring = true).assertCountEquals(0)
    }

    @Test
    fun activeLinkWithoutDeliveryDataDoesNotClaimSuccess() {
        showList(onOpenDetails = {}, onOpenInfo = {}, items = mapOf(camera.identifier to item(true).copy(delivery = null)))
        compose.onNodeWithText("GPS write status unknown").assertExists()
        compose.onAllNodesWithText("Sending location", substring = true).assertCountEquals(0)
    }

    @Test
    fun compactStatusStaysPlainForItsParentAndDoesNotMoveWhenTheAgeChanges() {
        var sending by mutableStateOf("Sending · 1 min")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CameraGpsTheme(darkTheme = false) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    Column {
                        StatusLine(sending, StatusTone.Success, Modifier.testTag("compact-status"), compact = true)
                        StatusLine("Inactive", StatusTone.Neutral, compact = true)
                        StatusLine("Warning", StatusTone.Warning, compact = true)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        compose.onAllNodesWithText("Sending · 1 min").assertCountEquals(1)
        // No merge of its own: a clickable card around it keeps the caption in the card's node.
        val status = compose.onNodeWithTag("compact-status")
        assertFalse(status.fetchSemanticsNode().config.isMergingSemanticsOfDescendants)
        val sendingLayout = textLayout("Sending · 1 min").layoutInput
        assertEquals(AlphaType.Caption.fontSize, sendingLayout.style.fontSize)
        assertEquals(LightAlphaColors.success, sendingLayout.style.color)
        assertEquals(1, sendingLayout.maxLines)
        assertEquals(TextOverflow.Ellipsis, sendingLayout.overflow)
        assertEquals(LightAlphaColors.textSecondary, textLayout("Inactive").layoutInput.style.color)
        assertEquals(LightAlphaColors.warningText, textLayout("Warning").layoutInput.style.color)

        val top = compose.onNodeWithText("Sending · 1 min", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle {
            sending = "Sending · 2 min"
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(
            top,
            compose.onNodeWithText("Sending · 2 min", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot.top,
        )
    }

    @Test
    fun theCardReadsItsCameraNameAndStatusAsOneClickableNode() {
        showList(
            onOpenDetails = {},
            onOpenInfo = {},
            items = mapOf(camera.identifier to item(transmissionActive = true)),
        )
        // TalkBack stops on the card once: the status is read with the name, not as a stop of its own.
        compose.onNode(hasText("ILCE-7M4") and hasText("Sending location")).assertHasClickAction()
    }

    @Test
    fun anUnpairedCameraExplainsItselfInTheSecondaryColour() {
        showList(onOpenDetails = {}, onOpenInfo = {}, device = camera.copy(isPaired = false))
        val explanation = textLayout("Not paired. Open the camera and tap Connect to pair again.").layoutInput.style
        assertEquals(LightAlphaColors.textSecondary, explanation.color)
    }

    @Test
    fun aCameraThatPausedLocationIsAWarningOnTheListAsOnItsPage() {
        val paused = item(transmissionActive = false).copy(locationDisabledByCamera = true)
        showList(onOpenDetails = {}, onOpenInfo = {}, items = mapOf(camera.identifier to paused))
        val explanation = textLayout(
            "The camera reports location linking is off. Enable Location Info. Link in the camera settings.",
        ).layoutInput.style
        assertEquals(LightAlphaColors.warningText, explanation.color)
    }

    @Test
    fun cameraReportedDisabledNeverShowsSendingAlongsideWarning() {
        val paused = item(transmissionActive = true).copy(locationDisabledByCamera = true)
        showList(onOpenDetails = {}, onOpenInfo = {}, items = mapOf(camera.identifier to paused))
        compose.onAllNodesWithText("Sending location", substring = true).assertCountEquals(0)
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

    /** The ✎ button's description, read in the composition: it is translated with the locale. */
    private var renameLabel = ""

    private fun showDialog(
        onConnect: () -> Unit = {},
        onCancel: () -> Unit = {},
        onDisconnect: () -> Unit = {},
        timeSync: TimeSyncStatus? = null,
        nowMillis: Long = 0L,
        onOpenBackgroundConditions: (() -> Unit)? = null,
        onKeepActiveChange: (Boolean) -> Unit = {},
        deviceRecord: CameraDevice? = null,
        scale: Float = 1f,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            renameLabel = stringResource(Res.string.m2_info_rename)
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = scale)) {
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
    }

    /** How a text node was laid out: its line count, and where its last line ends. */
    private fun textLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    /**
     * Whether a text node shows its whole string: no line was cut for lack of room. In this Compose
     * version [TextLayoutResult.hasVisualOverflow] also flags a line that used only part of the width
     * it was allowed, so it cannot tell a cut line from an unused allowance.
     */
    private fun TextLayoutResult.showsWholeText(): Boolean =
        !multiParagraph.didExceedMaxLines &&
            getLineEnd(lineCount - 1, visibleEnd = true) >= layoutInput.text.trimEnd().length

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
        // Cancel ends this visit's wait; it does not disable the camera.
        compose.onNodeWithText("Cancel").performClick()
        compose.onAllNodesWithText("Connect").assertCountEquals(0)

        session = phase(BleSessionPhase.Transmitting)
        // Disconnect only asks for the confirmation route; it does not disconnect by itself.
        compose.onNodeWithText("Disconnect").performClick()
        compose.onAllNodesWithText("Cancel").assertCountEquals(0)

        // A disconnect in flight: no action at all.
        pending = PendingConnection.Disconnecting
        compose.waitForIdle()
        listOf("Connect", "Cancel", "Disconnect").forEach {
            compose.onAllNodesWithText(it).assertCountEquals(0)
        }

        assertEquals(1, connects)
        assertEquals(1, cancels)
        assertEquals(1, disconnects)
    }

    @Test
    fun theCancelLabelNeitherSqueezesTheNameNorIsCut() {
        assertHeaderFits(cancelLabel = "Cancel")
    }

    @Test
    fun atDoubleTextSizeTheActionMovesUnderTheNameAndStaysReachable() {
        assertHeaderFits(cancelLabel = "Cancel", scale = 2f, underTheName = true)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun chineseHeaderAtDoubleTextSizeKeepsNameRenameAndCancelReachable() {
        assertHeaderFits(cancelLabel = "取消", scale = 2f, underTheName = true)
    }

    /**
     * The header keeps its name uncut and the ✎ beside it; the link control
     * never overlaps either and its label is never cut. With [underTheName] it sits on its own row
     * below the name (large text), where the full width is its own.
     */
    private fun assertHeaderFits(cancelLabel: String, scale: Float = 1f, underTheName: Boolean = false) {
        var cancels = 0
        session = phase(BleSessionPhase.Connecting)
        showDialog(
            onCancel = { cancels++ },
            deviceRecord = CameraDevice(mac = camera.identifier, deviceName = "My camera", deviceNameIsCustom = true),
            scale = scale,
        )
        val name = compose.onNodeWithText("My camera").fetchSemanticsNode().boundsInRoot
        val rename = compose.onNodeWithContentDescription(renameLabel).fetchSemanticsNode().boundsInRoot
        val cancel = compose.onNodeWithText(cancelLabel).fetchSemanticsNode().boundsInRoot
        // The name keeps its whole words: the control never takes so much room that the name is cut.
        assertTrue("the name is cut: $name", textLayout("My camera").showsWholeText())
        assertTrue("rename $rename stays on the name row $name", kotlin.math.abs(rename.center.y - name.center.y) < 24f)
        val sideBySide = cancel.left >= rename.right - 1f && kotlin.math.abs(cancel.center.y - name.center.y) < 24f
        val below = cancel.top >= name.bottom - 1f
        assertTrue("action $cancel neither covers the name $name nor the ✎ $rename", sideBySide || below)
        if (underTheName) assertTrue("action $cancel must start under the name $name", below)
        val layout = textLayout(cancelLabel)
        assertTrue("$cancelLabel lines ${layout.lineCount}", layout.lineCount in 1..2)
        assertTrue("$cancelLabel is cut", layout.showsWholeText())
        compose.onNodeWithContentDescription(renameLabel).assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText(cancelLabel).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, cancels) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun chineseDialogUsesThePlainCancel() {
        var cancels = 0
        session = phase(BleSessionPhase.Connecting)
        showDialog(onCancel = { cancels++ })
        compose.onNodeWithText("取消").assertIsDisplayed().performClick()
        compose.onAllNodesWithText("取消并断开").assertCountEquals(0)
        compose.runOnIdle { assertEquals(1, cancels) }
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
    fun connectedRowShowsWriteAgeAndNoBatteryTag() {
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
                                delivery = LocationDeliveryState.Written,
                                isRemoteFeatureActive = false,
                                isShutterActive = false,
                                lastWriteAtMillis = Clock.System.now().toEpochMilliseconds() - 3 * 60_000L,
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
