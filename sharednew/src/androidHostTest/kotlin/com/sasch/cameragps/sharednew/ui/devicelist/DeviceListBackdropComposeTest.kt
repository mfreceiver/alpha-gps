package com.sasch.cameragps.sharednew.ui.devicelist

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.add_camera
import cameragps.sharednew.generated.resources.device_list_need_help
import cameragps.sharednew.generated.resources.settings_24px
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.device.SharedDevicesScreen
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.abs
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceListBackdropComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun scrollingHighContrastContentChangesTopBarGlassSampledPixels() {
        val listState = LazyListState()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Blur) {
                val colors = AlphaTheme.colors
                Box(Modifier.size(390.dp, 400.dp).testTag("viewport")) {
                    GlassBackground {
                        SharedDevicesScreen(
                            title = "Cameras",
                            listState = listState,
                            scrollUnderTopBar = true,
                            topBarActions = {
                                GlassIconButton(
                                    icon = painterResource(Res.drawable.settings_24px),
                                    contentDescription = "Settings",
                                    onClick = {},
                                )
                            },
                        ) { innerPadding ->
                            DeviceListLayout(
                                onNeedHelp = {},
                                topInset = innerPadding.calculateTopPadding(),
                                scrollUnderTopBar = true,
                                header = { AddCameraButton {} },
                            ) { listPadding ->
                                LazyColumn(
                                    state = listState,
                                    contentPadding = listPadding,
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    // First screenful matches the backdrop so the collapsed bar has a clean baseline.
                                    item(key = "spacer_top") {
                                        Box(Modifier.fillMaxWidth().height(120.dp).background(colors.backdropBase))
                                    }
                                    item(key = "high_contrast") {
                                        Box(Modifier.fillMaxWidth().height(220.dp).background(colors.danger))
                                    }
                                    item(key = "spacer_bottom") {
                                        Box(Modifier.fillMaxWidth().height(400.dp).background(colors.accent))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())

        // Collapse the top bar over the plain backdrop-coloured spacer first.
        compose.runOnIdle {
            listState.requestScrollToItem(0, 48)
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        compose.onNodeWithTag("top_bar_scroll_edge").assertIsDisplayed()
        val before = compose.onNodeWithTag("viewport").captureToImage().toPixelMap()

        // Scroll the high-contrast block directly underneath the collapsed top bar and settings glass button.
        compose.runOnIdle {
            listState.requestScrollToItem(1, 40)
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        val after = compose.onNodeWithTag("viewport").captureToImage().toPixelMap()

        val settings = compose.onNodeWithContentDescription("Settings").fetchSemanticsNode().boundsInRoot
        var maxDelta = 0f
        var changed = 0
        // Sample inside the glass top bar band (both around the island and behind the settings button).
        val sampleX = (settings.center.x - 10f).toInt()
        for (y in 12..54) {
            val d = colorDelta(before[sampleX, y], after[sampleX, y])
            if (d > maxDelta) maxDelta = d
            if (d > 0.05f) changed++
        }
        for (x in 150..240 step 10) {
            val d = colorDelta(before[x, 28], after[x, 28])
            if (d > maxDelta) maxDelta = d
            if (d > 0.05f) changed++
        }
        assertTrue(
            "Expected top bar glass region to reflect scrolled high-contrast body (changed=$changed, maxDelta=$maxDelta)",
            changed > 0 && maxDelta > 0.08f,
        )
    }

    @Test
    fun emptyAndBlockedStatesKeepFixedLayoutWithoutScrollEdge() {
        val preScrolled = LazyListState(firstVisibleItemIndex = 12)
        var missingPermissions by mutableStateOf(false)
        var bluetoothEnabled by mutableStateOf(true)
        var locationEnabled by mutableStateOf(true)
        var hasDevices by mutableStateOf(false)

        compose.setContent {
            val emptySource = rememberLazyListState()
            val scrollUnder = shouldUseScrollingDeviceList(
                hasDevices = hasDevices,
                missingPermissions = missingPermissions,
                associationsUnreadable = false,
                isBluetoothEnabled = bluetoothEnabled,
                isLocationEnabled = locationEnabled,
            )
            CameraGpsTheme {
                Box(Modifier.size(390.dp, 640.dp)) {
                    GlassBackground {
                        SharedDevicesScreen(
                            title = "Cameras",
                            listState = if (hasDevices) preScrolled else emptySource,
                            scrollUnderTopBar = scrollUnder,
                            topBarActions = {},
                        ) { innerPadding ->
                            DeviceListLayout(
                                onNeedHelp = {},
                                topInset = innerPadding.calculateTopPadding(),
                                scrollUnderTopBar = scrollUnder,
                                header = { AddCameraButton {} },
                            ) { listPadding ->
                                SharedDeviceList(
                                    devices = if (hasDevices) sampleDevices(15) else emptyList(),
                                    items = emptyMap(),
                                    contentPadding = listPadding,
                                    listState = preScrolled,
                                    onConnect = {},
                                    onOpenInfo = {},
                                    onOpenDetails = {},
                                    onOpenTroubleshooting = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        // Empty list: expanded title at 16 dp, no scroll edge.
        val expanded = compose.onNode(heading and hasText("Cameras")).fetchSemanticsNode().boundsInRoot
        assertEquals(16f, expanded.left, 1f)
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()

        // Non-empty but permission blocked -> still fixed, no scroll edge.
        compose.runOnIdle {
            hasDevices = true
            missingPermissions = true
        }
        compose.waitForIdle()
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()

        // Bluetooth off -> persistent notice -> still fixed, no scroll edge.
        compose.runOnIdle {
            missingPermissions = false
            bluetoothEnabled = false
        }
        compose.waitForIdle()
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()

        // Location off -> persistent notice -> still fixed, no scroll edge.
        compose.runOnIdle {
            bluetoothEnabled = true
            locationEnabled = false
        }
        compose.waitForIdle()
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()
    }

    @Test
    fun deletingLastCameraResetsTopBarAndRemovesScrollEdge() {
        var devices by mutableStateOf(sampleDevices(25))
        val listState = LazyListState()
        var headerDisposals = 0

        compose.setContent {
            val emptySource = rememberLazyListState()
            val scrollUnder = shouldUseScrollingDeviceList(
                hasDevices = devices.isNotEmpty(),
                missingPermissions = false,
                associationsUnreadable = false,
                isBluetoothEnabled = true,
                isLocationEnabled = true,
            )
            CameraGpsTheme {
                Box(Modifier.size(390.dp, 640.dp)) {
                    GlassBackground {
                        SharedDevicesScreen(
                            title = "Cameras",
                            listState = if (devices.isNotEmpty()) listState else emptySource,
                            scrollUnderTopBar = scrollUnder,
                            topBarActions = {},
                        ) { innerPadding ->
                            DeviceListLayout(
                                onNeedHelp = {},
                                topInset = innerPadding.calculateTopPadding(),
                                scrollUnderTopBar = scrollUnder,
                                header = {
                                    DisposableEffect(Unit) {
                                        onDispose { headerDisposals++ }
                                    }
                                    AddCameraButton {}
                                },
                            ) { listPadding ->
                                SharedDeviceList(
                                    devices = devices,
                                    items = emptyMap(),
                                    contentPadding = listPadding,
                                    listState = listState,
                                    onConnect = {},
                                    onOpenInfo = {},
                                    onOpenDetails = {},
                                    onOpenTroubleshooting = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
        compose.waitForIdle()
        compose.onNodeWithTag("top_bar_scroll_edge").assertIsDisplayed()
        val collapsed = compose.onNode(heading and hasText("Cameras")).fetchSemanticsNode().boundsInRoot
        assertTrue("expected collapsed island heading, got $collapsed", collapsed.left > 40f)

        // Remove all cameras -> top bar expands and scroll edge disappears without disposing header.
        compose.runOnIdle { devices = emptyList() }
        compose.waitForIdle()
        val expanded = compose.onNode(heading and hasText("Cameras")).fetchSemanticsNode().boundsInRoot
        assertEquals(16f, expanded.left, 1f)
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()
        assertEquals("header/launcher slot must not be disposed across empty transition", 0, headerDisposals)
    }

    @Test
    fun fixedHeaderBlocksTapThroughAndClearsSemanticsForOccludedRows() {
        val listState = LazyListState()
        var addClicks = 0
        var openedDetails = 0
        lateinit var addLabel: String

        compose.setContent {
            addLabel = stringResource(Res.string.add_camera)
            CameraGpsTheme {
                Box(Modifier.size(390.dp, 640.dp).testTag("window")) {
                    GlassBackground {
                        SharedDevicesScreen(
                            title = "Cameras",
                            listState = listState,
                            scrollUnderTopBar = true,
                            topBarActions = {},
                        ) { innerPadding ->
                            DeviceListLayout(
                                onNeedHelp = {},
                                topInset = innerPadding.calculateTopPadding(),
                                scrollUnderTopBar = true,
                                header = {
                                    Box(Modifier.fillMaxWidth().testTag("header_band")) {
                                        AddCameraButton { addClicks++ }
                                    }
                                },
                            ) { listPadding ->
                                SharedDeviceList(
                                    devices = sampleDevices(25),
                                    items = emptyMap(),
                                    contentPadding = listPadding,
                                    listState = listState,
                                    onConnect = {},
                                    onOpenInfo = {},
                                    onOpenDetails = { openedDetails++ },
                                    onOpenTroubleshooting = {},
                                )
                            }
                        }
                    }
                }
            }
        }

        val headerBounds = compose.onNodeWithTag("header_band").fetchSemanticsNode().boundsInRoot
        val firstCardAtRest = compose.onNodeWithText("Camera 0").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "first card $firstCardAtRest must start below fixed header $headerBounds",
            firstCardAtRest.top >= headerBounds.bottom,
        )

        // Scroll past Camera 0 so it sits completely above the fixed header bottom edge.
        compose.runOnIdle { listState.requestScrollToItem(2, 0) }
        compose.waitForIdle()

        // Tapping Add camera still works.
        compose.onNodeWithText(addLabel).assertIsDisplayed().performClick()
        assertEquals(1, addClicks)
        assertEquals(0, openedDetails)

        // Tapping empty padding inside the header band (left margin / top edge) must not click a scrolled-under card.
        compose.onNodeWithTag("window").performTouchInput {
            click(Offset(4f, headerBounds.center.y))
            click(Offset(headerBounds.center.x, headerBounds.top + 2f))
        }
        compose.waitForIdle()
        assertEquals("header band must block taps from reaching scrolled-under cards", 0, openedDetails)

        // Camera 0 is completely above the header bottom and must not remain exposed to screen readers.
        compose.onNodeWithText("Camera 0").assertDoesNotExist()
    }

    @Test
    fun largeTextAndLongListKeepAddCameraLastCameraAndHelpReachable() {
        val listState = LazyListState()
        var addClicks = 0
        var helpClicks = 0
        lateinit var addLabel: String
        lateinit var helpLabel: String

        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2f)) {
                addLabel = stringResource(Res.string.add_camera)
                helpLabel = stringResource(Res.string.device_list_need_help)
                CameraGpsTheme {
                    Box(Modifier.size(390.dp, 720.dp)) {
                        GlassBackground {
                            SharedDevicesScreen(
                                title = "Cameras",
                                listState = listState,
                                scrollUnderTopBar = true,
                                topBarActions = {},
                            ) { innerPadding ->
                                DeviceListLayout(
                                    onNeedHelp = { helpClicks++ },
                                    topInset = innerPadding.calculateTopPadding(),
                                    scrollUnderTopBar = true,
                                    header = { AddCameraButton { addClicks++ } },
                                ) { listPadding ->
                                    SharedDeviceList(
                                        devices = sampleDevices(30),
                                        items = emptyMap(),
                                        contentPadding = listPadding,
                                        listState = listState,
                                        onConnect = {},
                                        onOpenInfo = {},
                                        onOpenDetails = {},
                                        onOpenTroubleshooting = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        compose.onNodeWithText(addLabel).assertIsDisplayed().performClick()
        compose.onNodeWithText(helpLabel).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, addClicks)
            assertEquals(1, helpClicks)
        }

        // One section header plus 30 saved cameras.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.waitForIdle()
        val lastCard = compose.onNodeWithText("Camera 29").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val help = compose.onNodeWithText(helpLabel).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText(addLabel).assertIsDisplayed()
        assertTrue(
            "last card $lastCard must stop cleanly above footer $help",
            lastCard.bottom <= help.top + 1f,
        )
    }

    @Test
    fun missingPermissionsCardAndScanButtonStackWithoutOverlap() {
        var addClicks = 0
        compose.setContent {
            CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                Box(Modifier.size(390.dp, 720.dp)) {
                    GlassBackground {
                        SharedDevicesScreen(
                            title = "Cameras",
                            listState = LazyListState(),
                            scrollUnderTopBar = false,
                            topBarActions = {},
                        ) { innerPadding ->
                            DeviceListLayout(
                                onNeedHelp = {},
                                topInset = innerPadding.calculateTopPadding(),
                                scrollUnderTopBar = false,
                                header = {
                                    Box(Modifier.fillMaxWidth().height(60.dp)) {
                                        Text("Missing permissions")
                                    }
                                    AddCameraButton { addClicks++ }
                                },
                            ) { _ ->
                                Box(Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val permissions = compose.onNodeWithText("Missing permissions").fetchSemanticsNode().boundsInRoot
        val addCamera = compose.onNodeWithText("Add camera").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "permissions card $permissions must sit above add button $addCamera without overlapping",
            permissions.bottom <= addCamera.top + 1f,
        )
        compose.onNodeWithText("Add camera").performClick()
        assertEquals(1, addClicks)
    }

    @Test
    fun tappingBlankSpaceUnderCollapsedTopBarDoesNotClickScrolledCard() {
        val listState = LazyListState()
        var cardClicks = 0
        compose.setContent {
            CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Blur) {
                Box(Modifier.size(390.dp, 720.dp).testTag("window")) {
                    GlassBackground(contentIsBackdropSource = false) {
                        SharedDevicesScreen(
                            title = "Cameras",
                            listState = listState,
                            scrollUnderTopBar = true,
                            topBarActions = {},
                        ) { innerPadding ->
                            DeviceListLayout(
                                onNeedHelp = {},
                                topInset = innerPadding.calculateTopPadding(),
                                scrollUnderTopBar = true,
                                header = { AddCameraButton {} },
                            ) { contentPadding ->
                                SharedDeviceList(
                                    devices = sampleDevices(20),
                                    items = emptyMap(),
                                    contentPadding = contentPadding,
                                    listState = listState,
                                    onConnect = { cardClicks++ },
                                    onOpenInfo = {},
                                    onOpenDetails = { cardClicks++ },
                                    onOpenTroubleshooting = {},
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { listState.requestScrollToItem(6, 0) }
        compose.waitForIdle()
        compose.onNodeWithTag("window").performTouchInput {
            click(Offset(x = width * 0.2f, y = 20f))
        }
        compose.runOnIdle {
            assertEquals(0, cardClicks)
        }
    }

    private fun sampleDevices(count: Int): List<BluetoothDeviceInfo> = List(count) { index ->
        BluetoothDeviceInfo(
            identifier = "CAM-$index",
            name = "Camera $index",
            isConnected = false,
            isSaved = true,
            isPaired = true,
        )
    }

    private fun colorDelta(a: Color, b: Color): Float =
        abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
}
