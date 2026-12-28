package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.remote.wifi.CameraPropertiesState
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassPopover
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassAnchor
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The live viewfinder top bar on the real viewer shell: one transparent row with the standard
 * navigation, a title capsule, an optional read-only telemetry capsule and the actions, or a
 * second row for the telemetry when a narrow bar cannot fit the title next to it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteViewerTopBarComposeTest {

    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule
    val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private var cameraName by mutableStateOf("Camera")
    private var battery by mutableStateOf<Int?>(null)
    private var shots by mutableStateOf<Int?>(null)
    private var backClicks = 0
    private var moreClicks = 0
    private var onPhoto = Color.Unspecified
    private var onPhotoWarning = Color.Unspecified

    @Before
    fun manualClock() {
        compose.mainClock.autoAdvance = false
    }

    private fun state() = WifiRemoteState(
        phase = WifiRemotePhase.Ready,
        purpose = WifiSessionPurpose.RemoteControl,
        cameraName = cameraName,
        canCaptureStill = true,
        supportsLiveView = true,
        cameraProperties = CameraPropertiesState(
            canWrite = true,
            batteryPercent = battery,
            remainingShots = shots,
        ),
    )

    private fun show(fontScale: Float = 1f, contentWidth: Dp? = null) = compose.setContent {
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = true) {
                    val colors = AlphaTheme.colors
                    SideEffect {
                        onPhoto = colors.onPhoto
                        onPhotoWarning = colors.onPhotoWarning
                    }
                    ViewerStage(backdrop = null) {
                        Box(
                            Modifier.fillMaxSize().testTag("window")
                                .background(colors.viewerBackground),
                        ) {
                            val chrome: @Composable () -> Unit = {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                    RemoteLiveTopBar(
                                        state = state(),
                                        onBack = { backClicks++ },
                                        onOpenMore = { moreClicks++ },
                                        moreAnchor = rememberGlassAnchor(),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Box(Modifier.fillMaxWidth().height(1.dp).testTag("below"))
                                }
                            }
                            if (contentWidth == null) {
                                chrome()
                            } else {
                                Box(Modifier.width(contentWidth)) { chrome() }
                            }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    @Test
    fun mergedStatusDescribesBatteryAndRemainingShots() {
        battery = 82
        shots = 1240
        show()

        compose.onNodeWithContentDescription("82%, 1240 left")
            .assertExists()
            .assertHasNoClickAction()
            .assert(
                SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion),
            )
        compose.onNodeWithText("Battery 82%", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("1240", useUnmergedTree = true).assertExists()
    }

    @Test
    fun touchTargetsStayAtLeastFortyEightDp() {
        battery = 82
        shots = 1240
        show()

        compose.onNodeWithContentDescription("Back")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("More camera settings")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-port-mdpi")
    fun theOrderIsBackThenTitleThenStatusThenActions() {
        battery = 82
        shots = 1240
        show()

        val back = bounds("Back")
        val title = headingBounds()
        val status = bounds("82%, 1240 left")
        val more = bounds("More camera settings")

        assertTrue("Back ${back.right} overlaps $title", back.right <= title.left)
        assertTrue("Title ${title.right} overlaps $status", title.right <= status.left)
        assertTrue("Status ${status.right} overlaps $more", status.right <= more.left)
        assertEquals(back.center.y, more.center.y, 1f)
        assertTrue("The status shares the single row", status.top < title.bottom)
    }

    @Test
    fun fifteenPercentWarnsAndSixteenDoesNot() {
        shots = 1240
        battery = 15
        show()
        val warningBounds = bounds("15%, 1240 left")
        assertTrue(colourWithin(warningBounds, onPhotoWarning))
        compose.onNodeWithText("Battery 15%", useUnmergedTree = true).assertExists()

        commit { battery = 16 }
        val regularBounds = bounds("16%, 1240 left")
        assertFalse(colourWithin(regularBounds, onPhotoWarning))
        compose.onNodeWithText("Battery 16%", useUnmergedTree = true).assertExists()
    }

    @Test
    fun unknownBatteryShowsOnlyTheRemainingShots() {
        battery = null
        shots = 1240
        show()

        compose.onNodeWithContentDescription("1240 left").assertExists()
        compose.onNodeWithText("Battery", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun zeroIsAValueForBothSlots() {
        battery = 0
        shots = 0
        show()

        compose.onNodeWithContentDescription("0%, 0 left").assertExists()
        compose.onNodeWithText("Battery 0%", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("0", useUnmergedTree = true).assertExists()
    }

    @Test
    fun theVisibleLabelKeepsASinglePercent() {
        shots = 1240
        battery = 0
        show()

        for (value in listOf(0, 15, 16, 100)) {
            commit { battery = value }
            compose.onNodeWithText("Battery $value%", useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun allUnknownKeepsTheBarOnASingleRow() {
        show()

        assertEquals(bounds("Back").center.y, bounds("More camera settings").center.y, 1f)
        assertEquals(dp(56), belowTop(), 1f)
        compose.onNodeWithText("Battery", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun narrowWidthMovesTheStatusToASecondRow() {
        cameraName = "ILCE-1"
        battery = 82
        shots = 1240
        show(contentWidth = 240.dp)

        val back = bounds("Back")
        val title = headingBounds()
        val status = bounds("82%, 1240 left")
        val more = bounds("More camera settings")

        assertEquals(more.center.y, back.center.y, 1f)
        assertEquals(back.right + dp(8), status.left, 1f)
        assertTrue("Status ${status.top} sits below $title", status.top >= title.bottom)
        assertTrue(belowTop() > dp(56) + 1)
    }

    @Test
    @Config(qualifiers = "w844dp-h390dp-land")
    fun landscapeUsesTheImageColumnWidth() {
        // The bar is as wide as the image column, not the window: window − controls − 24 dp.
        val column = 540.dp
        cameraName = "ILCE-7RM5 Alpha"
        battery = 82
        shots = 1240
        show(contentWidth = column)

        val back = bounds("Back")
        val status = bounds("82%, 1240 left")
        val more = bounds("More camera settings")

        assertTrue("$more leaves the image column", more.right <= dp(540))
        assertEquals(dp(540 - 12), more.right, 1f)
        assertTrue(more.center.y == back.center.y)
        assertTrue("$status shares the row", status.top < headingBounds().bottom)
        compose.onAllNodes(Heading, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun changingTheValuesKeepsTheMoreButtonIdentity() {
        battery = 82
        shots = 1240
        show()
        val before = bounds("More camera settings")
        val node = compose.onNodeWithContentDescription("More camera settings")
            .fetchSemanticsNode().id

        commit { battery = 81 }

        val after = compose.onNodeWithContentDescription("More camera settings")
            .fetchSemanticsNode().id
        assertEquals(node, after)
        assertEquals(before, bounds("More camera settings"))
        compose.onNodeWithContentDescription("81%, 1240 left").assertExists()
    }

    @Test
    fun backAndMoreFireOncePerClick() {
        show()

        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("More camera settings").performClick()

        assertEquals(1, backClicks)
        assertEquals(1, moreClicks)
    }

    @Test
    fun aBlankCameraNameFallsBackToTheModeTitle() {
        cameraName = ""
        battery = 82
        show()

        compose.onNodeWithText("Wi-Fi live view").assertExists()
    }

    @Test
    fun largeTextKeepsOneHeadingAndItsCompleteName() {
        cameraName = "ILCE-7RM5 Alpha"
        show(fontScale = 2f)

        compose.onAllNodes(Heading, useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(Heading).assert(hasText("ILCE-7RM5 Alpha"))
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-port-mdpi")
    fun portrait360MovesTheStatusToASecondRowButKeepsBothActions() {
        cameraName = "ILCE-7RM5 Alpha"
        battery = 82
        shots = 1240
        show()

        val back = bounds("Back")
        val more = bounds("More camera settings")
        val title = headingBounds()
        val status = bounds("82%, 1240 left")

        assertEquals(back.center.y, more.center.y, 1f)
        assertTrue("status starts inside the bar", status.left >= dp(12))
        assertTrue("status ends inside the bar", status.right <= dp(360) - dp(12))
        assertTrue("status moves below the title", status.top >= title.bottom)
        assertTrue(belowTop() > dp(56) + 1)
        compose.onAllNodes(Heading, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    @Config(qualifiers = "w600dp-h600dp")
    fun nearSquareWindowKeepsTheStatusOnTheHeaderRow() {
        cameraName = "ILCE-7RM5 Alpha"
        battery = 82
        shots = 1240
        show()

        val back = bounds("Back")
        val more = bounds("More camera settings")
        val status = bounds("82%, 1240 left")

        assertEquals(back.center.y, more.center.y, 1f)
        assertTrue("status shares the title row", status.top < headingBounds().bottom)
        assertEquals(dp(56), belowTop(), 1f)
        compose.onAllNodes(Heading, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun closingTheMorePopoverRestoresFocusToTheMoreButton() {
        compose.mainClock.autoAdvance = true
        var expanded by mutableStateOf(false)
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            DisposableEffect(inputMode) {
                inputMode.requestInputMode(InputMode.Keyboard)
                onDispose {}
            }
            CameraGpsTheme(darkTheme = true) {
                GlassBackground {
                    Box(Modifier.fillMaxSize().testTag("window")) {
                        val anchor = rememberGlassAnchor()
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            RemoteLiveTopBar(
                                state = state(),
                                onBack = {},
                                onOpenMore = { expanded = true },
                                moreAnchor = anchor,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        GlassPopover(
                            expanded = expanded,
                            onDismissRequest = { expanded = false },
                            anchor = anchor,
                            paneTitle = "More",
                        ) {
                            Box(Modifier.size(48.dp).focusable().testTag("more-item"))
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()

        val more = compose.onNodeWithContentDescription("More camera settings")
        more.requestFocus().assertIsFocused()
        more.performClick()
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        println(compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 15))

        compose.runOnIdle { expanded = false }
        compose.waitForIdle()
        more.assertIsFocused()
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun bounds(description: String): Rect =
        compose.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot

    private fun headingBounds(): Rect =
        compose.onNode(Heading).fetchSemanticsNode().boundsInRoot

    private fun belowTop(): Float =
        compose.onNodeWithTag("below").fetchSemanticsNode().boundsInRoot.top

    private fun dp(value: Int): Float = with(compose.density) { value.dp.toPx() }

    private fun pixels(): PixelMap =
        compose.onNodeWithTag("window").captureToImage().toPixelMap()

    private fun colourWithin(bounds: Rect, target: Color, tolerance: Float = 0.06f): Boolean {
        val pixels = pixels()
        val left = bounds.left.toInt().coerceIn(0, pixels.width - 1)
        val top = bounds.top.toInt().coerceIn(0, pixels.height - 1)
        val right = bounds.right.toInt().coerceIn(0, pixels.width - 1)
        val bottom = bounds.bottom.toInt().coerceIn(0, pixels.height - 1)
        for (y in top..bottom) {
            for (x in left..right) {
                val pixel = pixels[x, y]
                val delta = abs(pixel.red - target.red) +
                    abs(pixel.green - target.green) +
                    abs(pixel.blue - target.blue)
                if (delta <= tolerance) return true
            }
        }
        return false
    }

    private companion object {
        val Heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    }
}
