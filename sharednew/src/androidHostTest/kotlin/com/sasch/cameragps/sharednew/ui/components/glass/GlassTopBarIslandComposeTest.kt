package com.sasch.cameragps.sharednew.ui.components.glass

import android.graphics.Bitmap
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.arrow_back_24px
import cameragps.sharednew.generated.resources.header_device_list
import cameragps.sharednew.generated.resources.info_24px
import cameragps.sharednew.generated.resources.settings_24px
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.device.SharedDevicesScreen
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListLayout
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import java.io.File
import kotlin.math.abs
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassTopBarIslandComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))
    private lateinit var scroll: ScrollState
    private var visible by mutableStateOf(true)
    private var dark by mutableStateOf(false)
    private var width by mutableStateOf(360.dp)
    private var ink = Color.Unspecified
    private var background = Color.Unspecified
    private var bodyClicks = 0
    private val buttonClicks = mutableListOf<String>()
    private var bodyMeasures = 0
    private var pageBackdrop by mutableStateOf(false)
    private var bareBar by mutableStateOf(false)
    private var blur by mutableStateOf(false)
    private var resolveTick by mutableIntStateOf(0)
    private var resolveRuns = 0
    private var pageSource: GlassBackdrop? = null
    private var barSource: GlassBackdrop? = null

    @Before
    fun manualClock() {
        compose.mainClock.autoAdvance = false
    }

    @Test
    fun scrollThresholdsKeepThePreviousLayoutBetweenFourAndSixteenDp() {
        render()
        assertEquals(56f, heading().left)
        val padding = bodyTop()
        scrollTo(8)
        assertEquals(56f, heading().left)
        scrollTo(16)
        settle()
        assertTrue(heading().left > 56f)
        assertEquals(padding, bodyTop())
        scrollTo(8)
        settle()
        assertTrue(heading().left > 56f)
        scrollTo(4)
        settle()
        assertEquals(56f, heading().left)
        assertEquals(padding, bodyTop())
    }

    @Test
    fun animatedGlyphsMoveBetweenBaselinesWhileTheHeadingIsAlreadyLaidOut() {
        render()
        val expandedInk = inkBounds()
        val expandedButton = button("Back")
        scrollTo(16)
        val targetHeading = heading()
        val measureCount = compose.runOnIdle { bodyMeasures }
        assertEquals(expandedInk, inkBounds())
        assertEquals(expandedButton, button("Back"))
        assertHeadingUnique()
        assertEquals(64f, bodyTop())
        compose.onNodeWithText("Identity").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(96)
        val middle = inkBounds()
        assertTrue("Expanded $expandedInk, middle $middle, heading $targetHeading",
            middle.left > expandedInk.left && middle.left < targetHeading.left + 5)
        assertEquals(targetHeading, heading())
        assertHeadingUnique()
        settle()
        val islandInk = inkBounds()
        assertTrue(middle.left < islandInk.left && islandInk.width < expandedInk.width)
        assertTrue("Expanded $expandedInk, middle $middle, island $islandInk",
            middle.bottom in minOf(islandInk.bottom, expandedInk.bottom) - 2f..
                maxOf(islandInk.bottom, expandedInk.bottom) + 2f)
        assertEquals(10f, button("Back").left)
        assertEquals(targetHeading, heading())
        assertEquals(64f, bodyTop())
        compose.runOnIdle { assertEquals(measureCount, bodyMeasures) }
    }

    @Test
    fun reversingAtMidpointContinuesFromTheCurrentDrawing() {
        render()
        val start = inkBounds()
        scrollTo(16)
        compose.mainClock.advanceTimeBy(80)
        val beforeReverse = inkBounds()
        assertTrue(beforeReverse.left > start.left)
        scrollTo(4)
        val afterReverse = inkBounds()
        assertTrue("Before $beforeReverse after $afterReverse", abs(beforeReverse.left - afterReverse.left) < 16f)
        compose.mainClock.advanceTimeBy(96)
        assertTrue(inkBounds().left < afterReverse.left)
        settle()
        assertEquals(start, inkBounds())
        compose.onNodeWithText("Identity").assertIsDisplayed()
    }

    @Test
    fun disablingMotionDuringATransitionPresentsNativeTitleImmediately() {
        render()
        scrollTo(16)
        compose.mainClock.advanceTimeBy(64)
        val intermediate = inkBounds()
        commit { durationScale.scaleFactor = 0f }
        assertTrue(inkBounds().left > intermediate.left)
        assertTrue(abs(inkBounds().left - heading().left) < 4f)
        assertEquals(10f, button("Back").left)
        assertHeadingUnique()
    }

    @Test
    fun restorationAndWindowChangesUseRestingLayouts() {
        render(initialOffset = 16)
        assertEquals(10f, button("Back").left)
        assertTrue(abs(inkBounds().left - heading().left) < 4f)
        scrollTo(0)
        compose.mainClock.advanceTimeBy(64)
        commit { width = 300.dp }
        assertEquals(56f, heading().left)
        assertTrue(abs(inkBounds().left - heading().left) < 4f)
        commit { visible = false }
        scrollTo(18)
        assertTrue(abs(inkBounds().left - heading().left) < 4f)
        assertEquals(10f, button("Back").left)
    }

    @Test
    fun staticIslandRespectsInsetsAndTheAsymmetricButtonBudget() {
        render(title = "Hi", actionCount = 2, scrolled = true, safeTop = 13.dp, scrollEdge = false)
        val title = heading()
        assertEquals(180f, title.center.x, 1f)
        assertEquals(41f, title.center.y, 1f)
        val back = button("Back")
        val first = button("Action 1")
        val last = button("Action 2")
        assertEquals(48f, back.width)
        assertEquals(48f, back.height)
        assertEquals(10f, back.left)
        assertEquals(350f, last.right)
        assertEquals(last.left, first.right)
        assertEquals(41f, back.center.y)
        assertEquals(77f, bodyTop())
        val pixels = pixels()
        // The middle of the short title island covers 80 × 40 pixels; the 44 px
        // circle sits 2 px inside the measured 48 px button. Avoid shadow/rim transitions.
        assertNotEquals(background, pixels[180, 22])
        assertTrue(colorDelta(background, pixels[180, 16]) < colorDelta(background, pixels[180, 22]))
        assertNotEquals(pixels[138, 41], pixels[141, 41])
        assertNotEquals(pixels[219, 41], pixels[222, 41])
        assertNotEquals(pixels[10, 41], pixels[13, 41])
        assertNotEquals(pixels[54, 41], pixels[57, 41])
        assertNotEquals(background, pixels[302, 41])
        compose.onNodeWithText("Identity").assertDoesNotExist()
        assertHeadingUnique()
    }

    @Test
    fun centersBetweenGroupsWhenSymmetricSpaceDoesNotFit() {
        width = 303.dp
        render(title = "Hi", actionCount = 2, scrolled = true)
        assertEquals(127f, heading().center.x, 1f)
        assertEquals(64f, bodyTop())
    }

    @Test
    fun narrowToolbarUsesTwoLinesAndLargeTextKeepsTheSameReservedHeight() {
        width = 212.dp
        val title = "The complete camera troubleshooting and connection guide"
        render(title = title, actionCount = 2, fontScale = 2f)
        val height = bodyTop()
        scrollTo(16)
        val heading = heading()
        assertTrue(heading.top > button("Back").bottom)
        assertEquals(height, bodyTop())
        assertEquals(48f, button("Back").width)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(title).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(1))
        assertHeadingUnique()
    }

    @Test
    fun titleOnlyInterceptsTouchesInsideTheCurrentTitleRegion() {
        render()
        tap(100f, 50f)
        assertEquals(0, bodyClicks)
        scrollTo(16)
        settle()
        tap(100f, 20f)
        assertEquals(1, bodyClicks)
        tap(180f, 20f)
        assertEquals(1, bodyClicks)
        tap(180f, 54f)
        assertEquals(2, bodyClicks)
    }

    @Test
    fun mirrorsTheButtonsAndKeepsTheIslandCenteredInRtl() {
        render(title = "Hi", scrolled = true, direction = LayoutDirection.Rtl)
        assertEquals(180f, heading().center.x, 1f)
        assertEquals(350f, button("Back").right)
        assertEquals(10f, button("Action 1").left)
        assertHeadingUnique()
    }

    @Test
    fun movingButtonsRetainTheSameFocusTarget() {
        render(keyboardInput = true)
        val back = compose.onNodeWithContentDescription("Back").requestFocus().assertIsFocused()
        val originalId = back.fetchSemanticsNode().id
        scrollTo(16)
        compose.mainClock.advanceTimeBy(96)
        back.assertIsFocused()
        settle()
        back.assertIsFocused()
        assertEquals(originalId, back.fetchSemanticsNode().id)
        assertEquals(48f, button("Back").width)
    }

    @Test
    fun deviceListUsesTheRestoredAndLivePositionOfTheHoistedState() {
        lateinit var list: LazyListState
        compose.setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = 2)
                SideEffect { list = listState }
                Box(Modifier.size(360.dp, 280.dp)) {
                    GlassBackground {
                        SharedDevicesScreen(title = "My Cameras", topBarActions = {}, listState = listState) {
                            DeviceListLayout(onNeedHelp = {}) {
                                SharedDeviceList(
                                    devices = List(12) {
                                        BluetoothDeviceInfo(
                                            identifier = "camera-$it",
                                            name = "Camera $it",
                                            isConnected = false,
                                            isSaved = true,
                                            isPaired = true,
                                        )
                                    },
                                    items = emptyMap(),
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
        compose.runOnIdle { assertEquals(2, list.firstVisibleItemIndex) }
        // The list has section headings of its own; the bar's title is the heading named here.
        fun title(): Rect =
            compose.onNode(Heading and hasText("My Cameras")).fetchSemanticsNode().boundsInRoot
        assertEquals(180f, title().center.x, 1f)
        commit { list.requestScrollToItem(0, 0) }
        assertEquals(16f, title().left)
        commit { list.requestScrollToItem(1) }
        assertEquals(180f, title().center.x, 1f)
    }

    @Test
    fun foregroundMorphIsIndependentOfBackdropBudget() {
        // The frame budget only paces the backdrop. The bar's morph follows the motion
        // policy, so every budget draws the same in-flight frame and lands the same way.
        val clock = BackdropClock().apply { setCap(20) }
        render(clock = clock)
        val expandedInk = inkBounds()
        for (budget in listOf(20, 12, 0)) {
            commit { clock.setCap(budget) }
            assertEquals(budget, clock.playback.value.fpsCap)
            scrollTo(16)
            val islandHeading = heading()
            compose.mainClock.advanceTimeBy(96)
            val middle = inkBounds()
            assertTrue(
                "Budget $budget: expanded $expandedInk, middle $middle, heading $islandHeading",
                middle.left > expandedInk.left && middle.left < islandHeading.left + 5,
            )
            assertEquals(islandHeading, heading())
            assertHeadingUnique()
            settle()
            assertTrue(
                "Budget $budget: the glyphs land on the island heading",
                abs(inkBounds().left - islandHeading.left) < 4f,
            )
            assertTrue(inkBounds().width < expandedInk.width)
            scrollTo(0)
            settle()
            assertEquals(expandedInk, inkBounds())
        }
    }

    @Test
    fun budgetChangeKeepsEffectiveTopBarSource() {
        // The bar resolves its source through topBarBackdrop(), the same function the real
        // bar calls, inside the slot the scaffold provides to it.
        val clock = BackdropClock().apply { setCap(20) }
        blur = true
        pageBackdrop = true
        render(clock = clock)
        val page = pageSource
        val dedicated = barSource
        assertNotNull(page)
        assertNotNull("A blurred scaffold gives the bar a source of its own", dedicated)
        assertNotSame(page, dedicated)
        // The frame budget takes no part in resolving that source.
        for (budget in listOf(12, 0, 20)) {
            val probesBefore = compose.runOnIdle { resolveRuns }
            commit {
                clock.setCap(budget)
                resolveTick++
            }
            assertEquals(budget, clock.playback.value.fpsCap)
            compose.runOnIdle { assertEquals(probesBefore + 1, resolveRuns) }
            assertSame(page, pageSource)
            assertSame("Budget $budget", dedicated, barSource)
        }
        // A bar outside a scaffold samples the page's source.
        commit { bareBar = true }
        assertSame(page, barSource)
        // So does a bar in a scaffold that does not blur.
        commit {
            bareBar = false
            blur = false
        }
        assertSame(page, barSource)
        // Without a page backdrop there is nothing for the bar to sample.
        commit { pageBackdrop = false }
        assertNull(pageSource)
        assertNull(barSource)
        // Back on a paused budget, the morph still runs; removing motion lands it at once.
        commit { pageBackdrop = true }
        commit { blur = true }
        val paused = barSource
        assertNotNull(paused)
        commit { clock.setCap(0) }
        assertSame(paused, barSource)
        scrollTo(16)
        compose.mainClock.advanceTimeBy(64)
        val intermediate = inkBounds()
        assertTrue(intermediate.left < heading().left - 4f)
        commit { visible = false }
        assertTrue(inkBounds().left > intermediate.left)
        assertTrue(abs(inkBounds().left - heading().left) < 4f)
        assertHeadingUnique()
        assertSame(paused, barSource)
    }

    @Test
    fun callersWithoutAScrollSourceMorphToo() {
        val collapsed = mutableStateOf(false)
        render(scrolledState = collapsed)
        assertEquals(56f, heading().left)
        assertTrue(abs(inkBounds().left - heading().left) < 4f)
        commit { collapsed.value = true }
        compose.mainClock.advanceTimeBy(96)
        assertTrue(abs(inkBounds().left - heading().left) >= 4f)
        settle()
        assertEquals(180f, heading().center.x, 1f)
        assertTrue(abs(inkBounds().left - heading().left) < 4f)
        assertHeadingUnique()
    }

    @Test
    fun scrollEdgeFollowsATwoRowIsland() {
        render(title = "Background & running conditions", actionCount = 1, safeTop = 24.dp, fontScale = 2f)
        settle()
        val edge = compose.onNodeWithTag("top_bar_scroll_edge").fetchSemanticsNode().boundsInRoot
        assertTrue("edge height ${edge.height}", edge.height > 84f)
    }

    @Test
    fun scrollEdgeCoversTheStatusBarAndTheWholeIslandBand() {
        render(initialOffset = 16, safeTop = 24.dp)
        settle()
        val edge = compose.onNodeWithTag("top_bar_scroll_edge").fetchSemanticsNode().boundsInRoot
        assertEquals(0f, edge.top, 0.5f)
        assertEquals(84f, edge.height, 0.5f)
        assertEquals(360f, edge.width, 0.5f)
    }

    @Test
    fun scrollEdgeVeilsTheContentBesideTheIsland() {
        val edge = mutableStateOf(false)
        render(title = "Settings", actionCount = 0, safeTop = 24.dp, initialOffset = 48, scrollEdgeState = edge, inkColumn = true)
        settle()
        val top = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot.top.toInt()
        val paper = background!!.toArgb()

        // The column between the Back button and the island, across the island's own height.
        fun strongestInk(): Int {
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            var strongest = 0
            for (y in 36..70) {
                for (x in 76..124) {
                    val c = image.getPixel(x, top + y)
                    val d = abs(((c shr 16) and 0xFF) - ((paper shr 16) and 0xFF)) +
                        abs(((c shr 8) and 0xFF) - ((paper shr 8) and 0xFF)) +
                        abs((c and 0xFF) - (paper and 0xFF))
                    if (d > strongest) strongest = d
                }
            }
            return strongest
        }

        val bare = strongestInk()
        assertTrue("the sampled column must cross the ink block (strongest $bare)", bare > 400)
        commit { edge.value = true }
        settle()
        val veiled = strongestInk()
        assertTrue("ink beside the island must sink under the veil ($veiled vs $bare)", veiled < bare / 2)
    }

    @Test
    fun scrollEdgeIsAbsentWhenTheCallerOptsOut() {
        render(safeTop = 24.dp, scrollEdge = false)
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()
    }

    @Test
    fun referenceFramesAreACheckedBarWithOrWithoutTheExport() {
        // The reference frames are only produced on request; what they show is checked here
        // every time, from the same real page (cards under the bar, 24 dp status inset).
        // Expanded: one heading, drawn in the page ink, above the content it belongs to.
        render(title = "Settings", referenceFrame = true, safeTop = 24.dp)
        assertHeadingUnique()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        val expanded = heading()
        assertTrue("expanded heading $expanded must clear the 24 dp inset", expanded.top >= 24f)
        assertTrue("expanded glyphs ${inkBounds()} must start at the heading $expanded", abs(inkBounds().left - expanded.left) < 4f)
        compose.onNodeWithText("Camera 1").assertIsDisplayed()
        val lightInk = ink
        val lightPaper = background
        export("expanded")

        // Scrolled into the island: the same single heading, moved to the middle, still drawn.
        scrollTo(16)
        settle()
        assertHeadingUnique()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        val island = heading()
        assertTrue("island $island must sit right of the expanded heading $expanded", island.left > expanded.left)
        assertTrue("island glyphs ${inkBounds()} must start at the heading $island", abs(inkBounds().left - island.left) < 4f)
        export("island")

        // Dark theme: the same geometry, redrawn with the dark ink on the dark page.
        commit { dark = true }
        assertNotEquals(lightInk, ink)
        assertNotEquals(lightPaper, background)
        assertEquals(island, heading())
        assertHeadingUnique()
        assertTrue("dark island glyphs ${inkBounds()} must start at the heading $island", abs(inkBounds().left - island.left) < 4f)
        export("island-dark")

        // Back at the top the expanded heading returns to where it was, and the buttons answer.
        commit { dark = false }
        scrollTo(0)
        settle()
        assertEquals(expanded, heading())
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Action 1").performClick()
        assertEquals(listOf("Back", "Action 1"), buttonClicks)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun exportsTheLocalizedTitleWhenEnabled() {
        render(scrolled = true, localizedTitle = true, back = false, referenceFrame = true, safeTop = 24.dp)
        compose.onNodeWithText("我的相机").assertIsDisplayed()
        export("zh-island")
    }

    @Test
    fun optionalViewerEntryLeavesTheDefaultExpandedBarGeometryAndPixelsUnchanged() {
        renderDefaultEntryComparison(scrolled = false)
        assertDefaultEntryMatches()
    }

    @Test
    fun optionalViewerEntryLeavesTheDefaultCollapsedBarGeometryAndPixelsUnchanged() {
        renderDefaultEntryComparison(scrolled = true)
        assertDefaultEntryMatches()
    }

    private val viewerSlot: @Composable () -> Unit = {
        GlassFloatingBar(
            modifier = Modifier.semantics { contentDescription = "82%, 1240 left" },
            level = GlassLevel.Viewer,
        ) {
            Text("82%, 1240 left", style = AlphaType.Caption, color = AlphaTheme.colors.onPhoto)
        }
    }

    @Test
    fun viewerEntryStaysExpandedWithoutAScrollSource() {
        render(viewer = true, viewerStatus = viewerSlot, scrolled = true)

        compose.onAllNodes(Heading, useUnmergedTree = true).assertCountEquals(1)
        assertEquals(68f, heading().left, 1f)
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()
        compose.onNodeWithText("Identity").assertDoesNotExist()
    }

    @Test
    fun viewerEntryIgnoresTheScrollPositionAndKeepsNoScrollEdge() {
        render(viewer = true, viewerStatus = viewerSlot, scrollEdge = true)
        val expanded = heading()

        scrollTo(16)
        settle()
        assertEquals(expanded, heading())
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()
        compose.onNodeWithText("Identity").assertDoesNotExist()
    }

    @Test
    fun viewerEntryKeepsItsBoundsAcrossBackdropBudgets() {
        val clock = BackdropClock().apply { setCap(20) }
        render(viewer = true, viewerStatus = viewerSlot, clock = clock)
        val headingBefore = heading()
        val statusBefore = button("82%, 1240 left")

        for (budget in listOf(20, 12, 0)) {
            commit { clock.setCap(budget) }
            assertEquals(budget, clock.playback.value.fpsCap)
            assertEquals(headingBefore, heading())
            assertEquals(statusBefore, button("82%, 1240 left"))
        }
    }

    @Test
    fun viewerEntryUsesTheSolidFallbackWithoutABackdropSource() {
        blur = true
        pageBackdrop = false
        render(viewer = true, viewerStatus = viewerSlot)
        val status = button("82%, 1240 left")
        val pixel = pixels()[(status.left + 6f).toInt(), status.center.y.toInt()]
        assertTrue("viewer capsule stays dark over the page: $pixel", pixel.red < 0.2f)
    }

    @Test
    fun viewerEntryMovesTheStatusToASecondRowWhenTheActionsNeedTheWidth() {
        width = 200.dp
        render(viewer = true, viewerStatus = viewerSlot, title = "ILCE-7RM5 Alpha")

        val back = button("Back")
        val title = heading()
        val status = button("82%, 1240 left")
        val action = button("Action 1")
        assertTrue(status.left >= back.right + 7f)
        assertTrue("status ${status.top} below title ${title.bottom}", status.top >= title.bottom)
        assertEquals(back.center.y, action.center.y, 1f)
    }

    private fun renderDefaultEntryComparison(scrolled: Boolean) {
        compose.setContent {
            ProvideAlphaMotion(true, platformScale = 1f) {
                CameraGpsTheme(
                    dark,
                    glassRenderMode = if (blur) GlassRenderMode.Blur else GlassRenderMode.Solid,
                ) {
                    Box(
                        Modifier.size(width, 240.dp)
                            .background(AlphaTheme.colors.backdropBase)
                            .testTag("window"),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            ComparisonBar("plain-bar", explicitDefaults = false, scrolled = scrolled)
                            Box(Modifier.height(40.dp))
                            ComparisonBar("explicit-bar", explicitDefaults = true, scrolled = scrolled)
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        settle()
    }

    @Composable
    private fun ComparisonBar(tag: String, explicitDefaults: Boolean, scrolled: Boolean) {
        if (explicitDefaults) {
            GlassTopBar(
                title = "Photos",
                modifier = Modifier.testTag(tag),
                titleModifier = Modifier.testTag("$tag-title"),
                navigationIcon = {
                    GlassIconButton(
                        icon = painterResource(Res.drawable.arrow_back_24px),
                        contentDescription = "Back",
                        onClick = {},
                        modifier = Modifier.testTag("$tag-back"),
                    )
                },
                actions = {
                    GlassIconButton(
                        icon = painterResource(Res.drawable.settings_24px),
                        contentDescription = "Action 1",
                        onClick = {},
                        modifier = Modifier.testTag("$tag-action"),
                    )
                },
                scrolled = scrolled,
                scrollEdge = false,
                viewer = false,
                viewerStatus = null,
            )
        } else {
            GlassTopBar(
                title = "Photos",
                modifier = Modifier.testTag(tag),
                titleModifier = Modifier.testTag("$tag-title"),
                navigationIcon = {
                    GlassIconButton(
                        icon = painterResource(Res.drawable.arrow_back_24px),
                        contentDescription = "Back",
                        onClick = {},
                        modifier = Modifier.testTag("$tag-back"),
                    )
                },
                actions = {
                    GlassIconButton(
                        icon = painterResource(Res.drawable.settings_24px),
                        contentDescription = "Action 1",
                        onClick = {},
                        modifier = Modifier.testTag("$tag-action"),
                    )
                },
                scrolled = scrolled,
                scrollEdge = false,
            )
        }
    }

    private fun assertDefaultEntryMatches() {
        val plain = compose.onNodeWithTag("plain-bar").fetchSemanticsNode().boundsInRoot
        val explicit = compose.onNodeWithTag("explicit-bar").fetchSemanticsNode().boundsInRoot
        assertEquals(plain.width, explicit.width, 0.01f)
        assertEquals(plain.height, explicit.height, 0.01f)
        fun relative(tag: String, origin: Rect): Rect {
            val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            return Rect(
                bounds.left - origin.left,
                bounds.top - origin.top,
                bounds.right - origin.left,
                bounds.bottom - origin.top,
            )
        }
        val plainTitle = relative("plain-bar-title", plain)
        val explicitTitle = relative("explicit-bar-title", explicit)
        assertEquals(plainTitle.left, explicitTitle.left, 0.01f)
        assertEquals(plainTitle.top, explicitTitle.top, 0.01f)
        assertEquals(plainTitle.width, explicitTitle.width, 0.01f)
        assertEquals(plainTitle.height, explicitTitle.height, 0.01f)
        val plainBack = relative("plain-bar-back", plain)
        val explicitBack = relative("explicit-bar-back", explicit)
        assertEquals(plainBack, explicitBack)
        val plainAction = relative("plain-bar-action", plain)
        val explicitAction = relative("explicit-bar-action", explicit)
        assertEquals(plainAction, explicitAction)

        val plainPixels = compose.onNodeWithTag("plain-bar").captureToImage().toPixelMap()
        val explicitPixels = compose.onNodeWithTag("explicit-bar").captureToImage().toPixelMap()
        assertEquals(plainPixels.width, explicitPixels.width)
        assertEquals(plainPixels.height, explicitPixels.height)
        var diffCount = 0
        var maxDelta = 0f
        var first = ""
        for (y in 0 until plainPixels.height) {
            for (x in 0 until plainPixels.width) {
                val delta = colorDelta(plainPixels[x, y], explicitPixels[x, y])
                if (delta >= 0.01f) {
                    if (diffCount == 0) first = "$x,$y: ${plainPixels[x, y]} vs ${explicitPixels[x, y]}"
                    diffCount++
                    if (delta > maxDelta) maxDelta = delta
                }
            }
        }
        assertEquals("Default bar pixels differ ($diffCount, max $maxDelta, first $first)", 0, diffCount)
    }

    private fun render(
        title: String = "Photos",
        actionCount: Int = 1,
        initialOffset: Int = 0,
        back: Boolean = true,
        safeTop: Dp = 0.dp,
        scrolled: Boolean? = null,
        scrolledState: MutableState<Boolean>? = null,
        fontScale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
        scrollEdge: Boolean = true,
        scrollEdgeState: MutableState<Boolean>? = null,
        inkColumn: Boolean = false,
        localizedTitle: Boolean = false,
        clock: BackdropClock? = null,
        referenceFrame: Boolean = false,
        keyboardInput: Boolean = false,
        viewer: Boolean = false,
        viewerStatus: (@Composable () -> Unit)? = null,
    ) {
        compose.setContent {
            val density = Density(LocalDensity.current.density, fontScale)
            if (keyboardInput) {
                val inputMode = LocalInputModeManager.current
                DisposableEffect(inputMode) {
                    inputMode.requestInputMode(InputMode.Keyboard)
                    onDispose {}
                }
            }
            CompositionLocalProvider(
                LocalLayoutDirection provides direction,
                LocalDensity provides density,
                LocalBackdropClock provides clock,
            ) {
                ProvideAlphaMotion(visible, platformScale = 1f) {
                    CameraGpsTheme(
                        dark,
                        glassRenderMode = if (blur) GlassRenderMode.Blur else GlassRenderMode.Solid,
                    ) {
                        val colors = AlphaTheme.colors
                        val scrollState = rememberScrollState(initialOffset)
                        SideEffect {
                            scroll = scrollState
                            ink = colors.textPrimary
                            background = colors.backdropBase
                        }
                        val bar: @Composable () -> Unit = {
                            val page = LocalGlassBackdrop.current
                            val resolved = topBarBackdrop()
                            // Reading the tick lets a test ask for the sources again after a change
                            // nothing in this bar observes, such as the frame budget.
                            val tick = resolveTick
                            SideEffect {
                                pageSource = page
                                barSource = resolved
                                resolveRuns = tick
                            }
                            val navigation: (@Composable () -> Unit)? =
                                if (back) ({ ButtonIcon("Back") }) else null
                            GlassTopBar(
                                title = if (localizedTitle) stringResource(Res.string.header_device_list) else title,
                                subtitle = if (referenceFrame) null else "Identity",
                                navigationIcon = navigation,
                                actions = { repeat(actionCount) { ButtonIcon("Action ${it + 1}") } },
                                scrolled = scrolledState?.value ?: (scrolled == true),
                                collapsedState = if (scrolled == null && scrolledState == null) {
                                    rememberTopBarCollapsed(scrollState)
                                } else null,
                                windowInsets = WindowInsets(top = safeTop),
                                scrollEdge = scrollEdgeState?.value ?: scrollEdge,
                                viewer = viewer,
                                viewerStatus = viewerStatus,
                            )
                        }
                        val toolbar: @Composable () -> Unit = {
                            GlassScrollingScaffold(topBar = bar) { padding ->
                                val body = Modifier.fillMaxSize().verticalScroll(scrollState)
                                if (referenceFrame) {
                                    Column(body.padding(padding).padding(horizontal = 16.dp, vertical = 6.dp)) {
                                        repeat(7) { index ->
                                            GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                                                Text(
                                                    if (localizedTitle) "相机 ${index + 1}" else "Camera ${index + 1}",
                                                    style = AlphaType.Label,
                                                    color = colors.textPrimary,
                                                )
                                                Text(
                                                    if (localizedTitle) "已保存 · 准备连接" else "Saved · Ready to connect",
                                                    style = AlphaType.Body,
                                                    color = colors.textSecondary,
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    Box(
                                        Modifier.background(colors.backdropBase).clickable { bodyClicks++ }.then(body),
                                    ) {
                                        if (inkColumn) {
                                            Box(
                                                Modifier.offset(y = 70.dp).size(200.dp, 200.dp)
                                                    .background(colors.textPrimary),
                                            )
                                        }
                                        Box(Modifier.height(900.dp))
                                    }
                                    Box(Modifier.padding(padding).size(1.dp).testTag("body").layout { measurable, constraints ->
                                        bodyMeasures++
                                        val probe = measurable.measure(constraints)
                                        layout(probe.width, probe.height) { probe.place(0, 0) }
                                    })
                                }
                            }
                        }
                        val page: @Composable () -> Unit = { if (bareBar) bar() else toolbar() }
                        Box(Modifier.size(width, if (referenceFrame) 260.dp else 152.dp).testTag("window")) {
                            if (referenceFrame || pageBackdrop) GlassBackground { page() } else page()
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    @Composable
    private fun ButtonIcon(label: String) {
        val icon = when (label) {
            "Back" -> Res.drawable.arrow_back_24px
            "Action 1" -> Res.drawable.settings_24px
            else -> Res.drawable.info_24px
        }
        GlassIconButton(painterResource(icon), label, onClick = { buttonClicks += label })
    }

    private fun scrollTo(value: Int) = commit {
        scroll.dispatchRawDelta((value - scroll.value).toFloat())
        assertEquals(value, scroll.value)
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun settle() = compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())

    private fun assertHeadingUnique() = compose.onAllNodes(Heading, useUnmergedTree = true).assertCountEquals(1)
    private fun heading(): Rect = compose.onNode(Heading).fetchSemanticsNode().boundsInRoot
    private fun bodyTop(): Float = compose.onNodeWithTag("body").fetchSemanticsNode().boundsInRoot.top
    private fun button(label: String): Rect = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
    private fun tap(x: Float, y: Float) = compose.onNodeWithTag("window").performTouchInput { click(Offset(x, y)) }
    private fun pixels(): PixelMap = compose.onNodeWithTag("window").captureToImage().toPixelMap()

    private fun inkBounds(): Rect {
        val pixels = pixels()
        val points = buildList {
            for (y in 5 until 64) {
                for (x in 52 until pixels.width - 55) {
                    if (colorDelta(pixels[x, y], ink) < 0.045f) add(Offset(x.toFloat(), y.toFloat()))
                }
            }
        }
        assertFalse("Expected visible title glyphs", points.isEmpty())
        return Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }

    private fun colorDelta(a: Color, b: Color): Float =
        abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)

    private fun export(name: String) {
        if (System.getenv("ALPHAGPS_HERO_SCREENSHOTS") != "1") return
        val bitmap = compose.onNodeWithTag("window").captureToImage().asAndroidBitmap()
        val target = File("/tmp/opencode/ui-track", "topbar-$name.png")
        target.parentFile?.mkdirs()
        target.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private companion object {
        val Heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    }
}
