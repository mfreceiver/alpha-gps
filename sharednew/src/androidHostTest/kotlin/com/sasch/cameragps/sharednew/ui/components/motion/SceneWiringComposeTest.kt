package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailTopBar
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceCard
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsScreen
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SceneWiringComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val backdrop = BackdropClock()
    private lateinit var host: SceneTransitionHost
    private var detail by mutableStateOf(false)
    private var destinationTitle by mutableStateOf(Title)
    private var sourceTitle = Title
    private var destinationKey = CameraKey
    private var sourceVisible by mutableStateOf(true)
    private var sectionCollapsed by mutableStateOf(false)
    private var rowMinTop by mutableStateOf(0f)
    private var platformScale by mutableStateOf(1f)
    private var modal by mutableStateOf(false)
    private var closes = 0

    @Test
    fun cameraTilePaintHandsOffToTheRealTopBarAndBack() {
        show { CameraPages() }
        change { backdrop.allow("user", false) }
        clickCamera()
        val flight = active()
        assertEquals(CameraKey, flight.key)
        assertEquals(0f, progress())
        assertEquals(15f / 22f, flight.fromScale, 0.001f)
        assertTrue(flight.from.top > flight.to.bottom)
        assertTitleCount(1)
        val targetBounds = compose.onNode(hasText(Title)).fetchSemanticsNode().boundsInRoot
        assertEquals(flight.to, targetBounds)
        assertGlyphs(flight.from)

        advance(96)
        val middle = lerp(flight.from, flight.to, progress())
        assertGlyphs(middle)
        assertEquals(targetBounds, compose.onNode(hasText(Title)).fetchSemanticsNode().boundsInRoot)
        advance(192)
        assertIdle()
        assertGlyphs(flight.to)
        assertTitleCount(1)

        change { close(CameraKey) }
        val returned = active()
        assertTrue(returned.returning)
        assertEquals(flight.to, returned.from)
        assertEquals(flight.from, returned.to)
        advance(96)
        assertEquals(MotionTokens.Regular.transform(96f / MotionTokens.MediumMs), progress(), 0.001f)
        advance(112)
        assertIdle()
        assertGlyphs(returned.to)
        assertEquals(1, closes)
    }

    @Test
    fun cameraBackWhileMovingAndReturnWithTheTileMissingLandImmediately() {
        show { CameraPages() }
        clickCamera()
        advance(96)
        change { close(CameraKey) }
        assertIdle()
        assertTitleCount(1)
        assertEquals(1, closes)

        clickCamera()
        advance(288)
        change {
            sourceVisible = false
            close(CameraKey)
        }
        assertNull(compose.runOnIdle { host.active.value })
        // The request waits for its target before publishing the fallback.
        advance(240)
        assertIdle()
        assertTitleCount(0)
    }

    @Test
    fun cameraRenameAndSameNameWithDifferentIdentityBothFallBack() {
        show { CameraPages() }
        change { destinationTitle = "Renamed" }
        clickCamera()
        // The renamed destination cannot share the captured glyphs.
        advance(240)
        assertIdle()
        compose.onAllNodesWithText("Renamed").assertCountEquals(1)

        change {
            detail = false
            destinationTitle = Title
            destinationKey = "other-association"
        }
        clickCamera()
        assertNull(compose.runOnIdle { host.active.value })
        advance(240)
        assertIdle()
        assertTitleCount(1)
    }

    @Test
    fun anAddressInPlaceOfACameraNameNeverBecomesAnEndpoint() {
        sourceTitle = Address
        destinationTitle = Address
        show { CameraPages() }
        clickCamera()
        assertIdle()
        compose.onAllNodesWithText(Address).assertCountEquals(1)
    }

    @Test
    fun settingsRowCapturesBeforeClickAndReturnsUnderACollapsedOverviewBar() {
        show { SettingsPages() }
        clickSetting()
        val flight = active()
        assertEquals(SettingsKey, flight.key)
        assertEquals(0f, progress())
        assertTitleCount(1)
        assertGlyphs(flight.from)
        compose.onAllNodesWithText("Row description").assertCountEquals(0)
        advance(96)
        assertGlyphs(lerp(flight.from, flight.to, progress()))
        advance(192)
        assertIdle()

        change { close(SettingsKey) }
        assertTrue(active().returning)
        advance(96)
        assertNotNull(compose.runOnIdle { host.active.value })
        advance(112)
        assertIdle()
        assertTitleCount(1)
    }

    @Test
    fun aSettingsRowCanOpenButDoesNotFlyWhileItsTitleIsUnderTheBar() {
        rowMinTop = 300f
        show { SettingsPages() }
        clickSetting()
        assertIdle()
        assertTitleCount(1)
        change { close(SettingsKey) }
        assertIdle()
        assertTitleCount(1)
    }

    @Test
    fun collapsedTargetFallsBackAndFrozenBackgroundStillAllowsFlight() {
        sectionCollapsed = true
        show { SettingsPages() }
        clickSetting()
        advance(240)
        assertIdle()
        assertTitleCount(1)
        change {
            detail = false
            sectionCollapsed = false
            backdrop.setCap(0)
        }
        clickSetting()
        assertEquals(SettingsKey, active().key)
        advance(288)
        assertIdle()
        assertTitleCount(1)
    }

    @Test
    fun removingMotionWhileMovingRestoresTheRealSettingsTitle() {
        show { SettingsPages() }
        clickSetting()
        val flight = active()
        advance(96)
        change { platformScale = 0f }
        assertIdle()
        assertTitleCount(1)
        assertGlyphs(flight.to)
    }

    @Test
    fun aModalOnTheDevicePageRetiresTheTitleFlightAndPhaseLock() {
        show { CameraPages() }
        clickCamera()
        assertNotNull(compose.runOnIdle { host.active.value })
        advance(96)
        change { modal = true }
        assertIdle()
        advance(288)
        compose.onAllNodesWithText("Camera information").assertCountEquals(1)
    }

    // Host mechanics for the card-row → top-bar edge, including the return flight.
    // Production enters the device page with the standard slide (CameraDeviceManager
    // primes the return leg only); these tests keep covering the flight itself.
    @Composable
    private fun CameraPages() {
        if (detail) {
            DeviceDetailTopBar(
                title = destinationTitle,
                bluetoothName = "Bluetooth name",
                model = null,
                firmware = null,
                onBack = { close(destinationKey) },
                onInfo = {},
                sceneKey = destinationKey,
            )
            if (modal) CapsuleDialog(
                onDismissRequest = { modal = false },
                title = "Camera information",
                message = null,
                confirm = null,
                dismiss = null,
            )
        } else if (sourceVisible) {
            Box(Modifier.offset(y = 180.dp).fillMaxWidth()) {
                DeviceCard(
                    device = BluetoothDeviceInfo(
                        identifier = Address, name = sourceTitle, isConnected = false,
                        isSaved = true, isPaired = true,
                    ),
                    item = null,
                    onConnect = {},
                    onOpenDetails = {
                        host.captureTitle(CameraKey)
                        detail = true
                        Snapshot.sendApplyNotifications()
                    },
                    onOpenInfo = {},
                    onOpenTroubleshooting = {},
                    titleSceneKey = CameraKey,
                )
            }
        }
    }

    @Composable
    private fun SettingsPages() {
        if (detail) {
            val endpoint = rememberSceneTitleEndpoint(SettingsKey, Title, enabled = !sectionCollapsed)
            SharedSettingsScreen(
                title = Title,
                onBackClick = { close(SettingsKey) },
                scrolled = sectionCollapsed,
                titleModifier = Modifier.sceneTitleEndpoint(endpoint),
                titleOnTextLayout = endpoint?.onTextLayout,
            ) {}
        } else {
            SharedSettingsScreen(title = "Settings", onBackClick = {}, scrolled = true) { padding ->
                Box(Modifier.padding(padding).offset(y = 130.dp)) {
                    SharedSettingsNavRow(
                        title = Title,
                        description = "Row description",
                        sceneKey = SettingsKey,
                        sceneTitleMinTop = { rowMinTop },
                        onClick = {
                            detail = true
                            Snapshot.sendApplyNotifications()
                        },
                    )
                }
            }
        }
    }

    private fun show(pages: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val window = LocalWindowInfo.current
            val focused = remember(window) {
                object : WindowInfo by window {
                    override val isWindowFocused: Boolean get() = true
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides focused, LocalBackdropClock provides backdrop) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    ProvideAlphaMotion(visible = true, platformScale = platformScale) {
                        Box(Modifier.size(320.dp, 420.dp).testTag("scene_wiring")) {
                            GlassBackground(contentIsBackdropSource = false) {
                                val current = checkNotNull(LocalSceneTransitionHost.current)
                                SideEffect { host = current }
                                pages()
                            }
                        }
                    }
                }
            }
        }
        frame()
    }

    private fun clickCamera() {
        compose.onNode(hasText(sourceTitle) and hasClickAction()).performClick()
        frame()
    }

    private fun clickSetting() {
        compose.onNode(hasText(Title) and hasClickAction()).performClick()
        frame()
    }

    private fun close(key: Any) {
        host.captureTitle(key, returning = true)
        closes++
        detail = false
        Snapshot.sendApplyNotifications()
    }

    private fun change(action: () -> Unit) {
        compose.runOnIdle {
            action()
            Snapshot.sendApplyNotifications()
        }
        frame()
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun active(): SceneActive = compose.runOnIdle { checkNotNull(host.active.value) }
    private fun progress(): Float = compose.runOnIdle { checkNotNull(host.active.value).progress.value }
    private fun assertTitleCount(count: Int) = compose.onAllNodesWithText(Title, useUnmergedTree = true)
        .assertCountEquals(count)

    private fun assertIdle() = compose.runOnIdle {
        assertNull(host.active.value)
        assertNull(host.pending.value)
        assertFalse(backdrop.playback.value.locked)
    }

    private fun assertGlyphs(bounds: Rect) {
        val slot = compose.onNodeWithTag("scene_wiring")
        val origin = slot.fetchSemanticsNode().boundsInRoot.topLeft
        val rect = bounds.translate(-origin)
        val pixels = slot.captureToImage().toPixelMap()
        var darkPixels = 0
        for (y in rect.top.roundToInt() until rect.bottom.roundToInt()) {
            for (x in rect.left.roundToInt() until rect.left.roundToInt() + 32) {
                val pixel = pixels[x, y]
                if (pixel.red < 0.25f && pixel.green < 0.25f && pixel.blue < 0.25f) darkPixels++
            }
        }
        assertTrue("No title glyphs in $rect", darkPixels > 20)
    }

    private companion object {
        const val Title = "Camera"
        const val Address = "00:00:00:00:00:01"
        const val CameraKey = "camera-association"
        const val SettingsKey = "event-sounds"
    }
}
