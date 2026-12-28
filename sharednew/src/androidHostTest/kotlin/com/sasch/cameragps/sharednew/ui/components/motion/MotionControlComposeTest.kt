package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSegmented
import com.sasch.cameragps.sharednew.ui.components.glass.GlassShutterButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSwitch
import com.sasch.cameragps.sharednew.ui.components.glass.StatusBadge
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.components.glass.glassSwitchColors
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionControlComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private var visible by mutableStateOf(true)
    private var pressed by mutableStateOf(false)
    private var enabled by mutableStateOf(true)
    private lateinit var pressScale: State<Float>

    @Test
    fun pressAndReleaseReachTheirTargetsAtTheShortPace() {
        showPress()
        startMotion { pressed = true }
        assertEquals(1f, readScale())
        assertShortTransition(MotionTokens.PressedScale)

        startMotion { pressed = false }
        assertEquals(MotionTokens.PressedScale, readScale())
        assertShortTransition(1f)
    }

    @Test
    fun zeroScaleAndInvisibleUseTheTargetOnTheCommitFrame() {
        durationScale.scaleFactor = 0f
        showPress()
        commit { pressed = true }
        assertEquals(MotionTokens.PressedScale, readScale())
        commit { enabled = false }
        assertEquals(1f, readScale())

        commit {
            enabled = true
            visible = false
            pressed = false
            durationScale.scaleFactor = 1f
        }
        commit { pressed = true }
        assertEquals(MotionTokens.PressedScale, readScale())
        commit { pressed = false }
        assertEquals(1f, readScale())
    }

    @Test
    fun capsuleStillAcceptsAnEdgeTapWhileItsVisualLayerIsPressed() {
        var clicks = 0
        render {
            CapsuleButton("Connect", onClick = { clicks++ }, modifier = Modifier.width(200.dp).testTag("capsule"))
        }
        val node = compose.onNodeWithTag("capsule")
        val bounds = node.fetchSemanticsNode().boundsInRoot
        node.performTouchInput { down(Offset(1f, centerY)) }
        advance(MotionTokens.ShortMs)
        assertEquals(bounds, node.fetchSemanticsNode().boundsInRoot)
        node.performTouchInput { up() }
        assertEquals(1, clicks)
    }

    @Test
    fun defaultCapsuleGrowsToFitTranslatedLabelAtDoubleScale() {
        // A narrow sample: a 150 dp default capsule in a 320 dp viewport at 200 % text size.
        var label by mutableStateOf(ENGLISH_LABEL)
        var maxLines by mutableIntStateOf(Int.MAX_VALUE)
        var clicks = 0
        render(viewport = 320.dp) {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                CapsuleButton(
                    text = label,
                    onClick = { clicks++ },
                    modifier = Modifier.width(150.dp).testTag("capsule"),
                    maxLines = maxLines,
                )
            }
        }
        val capsule = compose.onNodeWithTag("capsule")
        println(
            "Wrapped label: default CapsuleButton (Primary, Regular) 150 dp wide in a 320 dp viewport, " +
                "fontScale 2, LocalDensity override. Screens that rely on this default: permission " +
                "explanations and the battery optimization card, the welcome pages, the Wi-Fi " +
                "connection overlay / manual join / photo transfer prompts, the remote shutter and " +
                "Wi-Fi remote pages, device list rows and dialogs, About, Licenses (retry), " +
                "snackbar actions and status rows. Callers that pass maxLines explicitly keep their " +
                "own contract (CapsuleDialog side-by-side row = 1, device detail rows = 2)."
        )
        for ((language, value) in listOf("English" to ENGLISH_LABEL, "Chinese" to CHINESE_LABEL)) {
            commit { label = value }
            val layout = labelLayout(value)
            println("$language label \"$value\": ${layout.lineCount} lines, " +
                "${capsule.fetchSemanticsNode().boundsInRoot.height} dp tall")
            assertTrue("$language label wraps", layout.lineCount > 1)
            assertFalse("$language label is not clipped", layout.hasVisualOverflow)
            capsule.assertHeightIsAtLeast(48.dp)
            capsule.assertHasClickAction()
            val text = compose.onNodeWithText(value, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val button = capsule.fetchSemanticsNode().boundsInRoot
            assertTrue("label inside the capsule", text.left >= button.left && text.right <= button.right)
            assertTrue("label inside the capsule", text.top >= button.top && text.bottom <= button.bottom)
        }
        capsule.performClick()
        assertEquals(1, clicks)

        // A caller that needs one line still gets the old contract.
        commit { maxLines = 1 }
        val clamped = labelLayout(CHINESE_LABEL)
        assertEquals(1, clamped.lineCount)
        assertTrue(clamped.hasVisualOverflow)
        assertTrue(clamped.isLineEllipsized(0))
        capsule.assertHeightIsEqualTo(48.dp)
    }

    @Test
    fun anInFlightBluetoothShutterShrinksOnlyTheDiscWhileInputIsDisabled() {
        var pressing by mutableStateOf(false)
        render {
            GlassShutterButton({}, "Shutter", Modifier.testTag("shutter"), enabled = !pressing, pressing = pressing)
        }
        val node = compose.onNodeWithTag("shutter")
        val bounds = node.fetchSemanticsNode().boundsInRoot
        startMotion { pressing = true }
        node.assertIsNotEnabled()
        val start = pixels("shutter")
        advance(MotionTokens.ShortMs)
        val end = pixels("shutter")
        assertEquals(bounds, node.fetchSemanticsNode().boundsInRoot)
        assertEquals(start[2, start.height / 2], end[2, end.height / 2])
        assertEquals(start[start.width / 2, start.height / 2], end[end.width / 2, end.height / 2])
        assertNotEquals(start[start.width / 2 + 25, start.height / 2], end[end.width / 2 + 25, end.height / 2])
    }

    @Test
    fun indicatorsMoveInTheMediumPaceAndKeepTheirBounds() {
        assertIndicators(LayoutDirection.Ltr)
    }

    @Test
    fun indicatorsMirrorTheirTravelInRtl() {
        assertIndicators(LayoutDirection.Rtl)
    }

    @Test
    fun hidingOrReducingMotionStopsTheSharedProgressClock() {
        var first: State<Float>? = null
        var second: State<Float>? = null
        var demand by mutableStateOf(true)
        render {
            Column {
                if (demand) GlassProgressCircle(Modifier.testTag("progress"))
                val phase = rememberActivityPhase(demand)
                val concurrentPhase = rememberActivityPhase(demand)
                SideEffect {
                    first = phase
                    second = concurrentPhase
                }
            }
        }

        val running = compose.runOnIdle { checkNotNull(first).also { assertSame(it, second) } }
        advance(MotionTokens.ActivityCycleMs / 4)
        val beforeHiding = pixels("progress").colors()
        advance(MotionTokens.ActivityCycleMs / 4)
        assertNotEquals(beforeHiding, pixels("progress").colors())

        commit { visible = false }
        assertNull(compose.runOnIdle { first })
        val stopped = compose.runOnIdle { running.value }
        val staticArc = pixels("progress").colors()
        advance(MotionTokens.ActivityCycleMs)
        assertEquals(stopped, compose.runOnIdle { running.value })
        assertEquals(staticArc, pixels("progress").colors())

        commit {
            visible = true
            durationScale.scaleFactor = 0f
        }
        advance(MotionTokens.ActivityCycleMs)
        assertNull(compose.runOnIdle { first })
        assertEquals(staticArc, pixels("progress").colors())

        commit { durationScale.scaleFactor = 1f }
        advance(MotionTokens.ActivityCycleMs / 4)
        val restarted = compose.runOnIdle { checkNotNull(first) }
        commit { demand = false }
        val lastPhase = compose.runOnIdle { restarted.value }
        advance(MotionTokens.ActivityCycleMs)
        assertNull(compose.runOnIdle { first })
        assertEquals(lastPhase, compose.runOnIdle { restarted.value })
    }

    @Test
    fun anIndicatorOutsideTheViewportUnsubscribes() {
        var offscreen by mutableStateOf(false)
        var current: State<Float>? = null
        render {
            ActivityIndicator(Modifier.offset(y = if (offscreen) 1000.dp else 0.dp).size(24.dp), active = true) { bounds, phase ->
                Box(bounds)
                SideEffect { current = phase }
            }
        }
        advance(MotionTokens.ActivityCycleMs / 4)
        val running = compose.runOnIdle { checkNotNull(current) }
        assertTrue(compose.runOnIdle { running.value } > 0f)

        commit { offscreen = true }
        compose.mainClock.advanceTimeByFrame()
        assertNull(compose.runOnIdle { current })
        val stopped = compose.runOnIdle { running.value }
        advance(MotionTokens.ActivityCycleMs)
        assertEquals(stopped, compose.runOnIdle { running.value })
    }

    @Test
    fun statusBadgeShowsOnlyTheNewTextAndGrowsAtLargeFontScale() {
        var label by mutableStateOf("已配对")
        val replacement = "位置传输已暂停，蓝牙仍连接，请检查相机上的位置连接设置。"
        render {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                Box(Modifier.width(180.dp)) {
                    StatusBadge(label, StatusTone.Success, Modifier.testTag("badge"))
                }
            }
        }
        val short = compose.onNodeWithTag("badge").fetchSemanticsNode().boundsInRoot
        commit { label = replacement }
        compose.onNodeWithText("已配对").assertDoesNotExist()
        compose.onNodeWithText(replacement).assertExists()
        val long = compose.onNodeWithTag("badge").fetchSemanticsNode().boundsInRoot
        assertTrue(long.height > short.height)
        advance(MotionTokens.ShortMs)
        assertEquals(long, compose.onNodeWithTag("badge").fetchSemanticsNode().boundsInRoot)
    }

    private fun assertIndicators(direction: LayoutDirection) {
        var selection by mutableIntStateOf(0)
        var checked by mutableStateOf(false)
        render {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Column(Modifier.width(240.dp)) {
                    GlassSegmented(List(3) { "" }, selection, {}, Modifier.testTag("segments"))
                    GlassSwitch(checked, {}, Modifier.testTag("switch"))
                }
            }
        }
        val segmentBounds = compose.onNodeWithTag("segments").fetchSemanticsNode().boundsInRoot
        val switchBounds = compose.onNodeWithTag("switch").fetchSemanticsNode().boundsInRoot
        fun assertBounds() {
            assertEquals(segmentBounds, compose.onNodeWithTag("segments").fetchSemanticsNode().boundsInRoot)
            assertEquals(switchBounds, compose.onNodeWithTag("switch").fetchSemanticsNode().boundsInRoot)
        }
        val initialSegments = pixels("segments")
        val y = initialSegments.height / 2
        val ltr = direction == LayoutDirection.Ltr
        val segmentFill = initialSegments[if (ltr) initialSegments.width / 6 else initialSegments.width * 5 / 6, y]
        val segmentBackground = initialSegments[initialSegments.width / 2, y]
        val initialSegment = initialSegments.centerOf(segmentFill, segmentBackground, y)
        val initialSwitch = switchCenter(checked = false)

        startMotion {
            selection = 2
            checked = true
        }
        assertBounds()
        advance(MotionTokens.MediumMs / 2)
        assertBounds()
        val middleSegment = pixels("segments").centerOf(segmentFill, segmentBackground, y)
        val middleSwitch = switchCenter(checked = true)
        advance(MotionTokens.MediumMs / 2)
        assertBounds()
        val finalSegment = pixels("segments").centerOf(segmentFill, segmentBackground, y)
        val finalSwitch = switchCenter(checked = true)

        val sign = if (ltr) 1 else -1
        assertTrue("Slider positions: $initialSegment, $middleSegment, $finalSegment",
            sign * initialSegment < sign * middleSegment && sign * middleSegment < sign * finalSegment)
        assertTrue("Thumb positions: $initialSwitch, $middleSwitch, $finalSwitch",
            sign * initialSwitch < sign * middleSwitch && sign * middleSwitch < sign * finalSwitch)
        assertEquals(20f, abs(finalSwitch - initialSwitch).toFloat(), 1f)
        assertEquals(156f, abs(finalSegment - initialSegment).toFloat(), 2f)
    }

    private fun switchCenter(checked: Boolean): Double {
        val image = pixels("switch")
        val colors = glassSwitchColors(checked, LightAlphaColors)
        return (0 until image.width).filter { x ->
            distance(image[x, image.height / 2], colors.thumb) < 0.06f
        }.average().also { assertTrue("Visible thumb colour", it.isFinite()) }
    }

    private fun PixelMap.centerOf(fill: Color, background: Color, y: Int): Double =
        (0 until width).filter { x ->
            distance(this[x, y], fill) < distance(this[x, y], background)
        }.average().also { assertTrue("Visible segment slider", it.isFinite()) }

    private fun distance(first: Color, second: Color): Float =
        abs(first.red - second.red) + abs(first.green - second.green) + abs(first.blue - second.blue)

    private fun pixels(tag: String): PixelMap = compose.onNodeWithTag(tag).captureToImage().toPixelMap()

    private fun PixelMap.colors(): List<Color> =
        List(width * height) { this[it % width, it / width] }

    private fun labelLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun showPress() = render {
        val scale = rememberPressScale(pressed, enabled)
        SideEffect { pressScale = scale }
    }

    private fun assertShortTransition(target: Float) {
        advance(MotionTokens.ShortMs - MotionTokens.ShortMs / 4)
        assertTrue(readScale() in MotionTokens.PressedScale..1f)
        assertNotEquals(target, readScale())
        advance(MotionTokens.ShortMs / 4)
        assertEquals(target, readScale())
    }

    private fun readScale() = compose.runOnIdle { pressScale.value }

    private fun render(viewport: Dp = 300.dp, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible, platformScale = 1f) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    Box(Modifier.size(viewport).background(Color.Gray)) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun startMotion(change: () -> Unit) {
        commit(change)
        compose.mainClock.advanceTimeByFrame()
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun advance(ms: Int) = compose.mainClock.advanceTimeBy(ms.toLong())

    private companion object {
        /** Every word fits a 110 dp line even at 200 % text, so the label wraps instead of clipping. */
        const val ENGLISH_LABEL = "Pair the device again"
        const val CHINESE_LABEL = "打开应用设置并检查电池"
    }
}
