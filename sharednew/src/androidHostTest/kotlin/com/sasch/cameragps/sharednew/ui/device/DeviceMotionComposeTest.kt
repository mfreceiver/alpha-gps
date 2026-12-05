package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.status.CameraLiveStatus
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
import com.sasch.cameragps.sharednew.ui.components.motion.StateTransitionBox
import com.sasch.cameragps.sharednew.ui.components.motion.capture
import com.sasch.cameragps.sharednew.ui.components.motion.LocalSceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.SceneTransitionHost
import com.sasch.cameragps.sharednew.ui.components.motion.rememberSceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.components.motion.sceneTitleEndpoint
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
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
class DeviceMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(effectContext = durationScale)
    private var page by mutableStateOf(presentation(BleSessionPhase.Transmitting))
    private val CameraTitleKey = SceneKey.DeviceTitle("camera")
    private var detailOpen by mutableStateOf(false)
    private var listDisposals = 0
    private var returned by mutableStateOf(false)
    private lateinit var titleHost: SceneTransitionHost

    @Test
    fun pausedResultReplacesTheOldTextBeforeSettling() {
        showResultWithStrip()
        val strip = compose.onNodeWithTag("device_indicator_strip")
        val stripBefore = bounds(strip)
        changePage(presentation(BleSessionPhase.Transmitting, paused = true))
        val paused = compose.onNodeWithText("Location transfer paused · Bluetooth still connected")
        compose.onNodeWithText("Bluetooth connected · GPS write status unknown").assertDoesNotExist()
        val startingY = bounds(paused).top
        assertEquals(stripBefore, bounds(strip))

        advance(MotionTokens.ShortMs / 2)
        val middleY = bounds(paused).top
        assertEquals(stripBefore, bounds(strip))
        advance(MotionTokens.ShortMs / 2)
        val finalY = bounds(paused).top
        assertEquals(stripBefore, bounds(strip))
        assertEquals(MotionTokens.TextShift.value, startingY - finalY, 0.1f)
        assertTrue(middleY in finalY..<startingY)
    }

    @Test
    fun cancelEntersInItsMeasuredSlotAndIsRemovedAtConnection() {
        page = presentation()
        showResultWithStrip()
        compose.onNodeWithText("Connect").assertExists()

        changePage(presentation(BleSessionPhase.EnablingGps))
        val cancel = compose.onNodeWithText("Cancel").assertHasClickAction()
        val slot = compose.onNodeWithTag("device_recovery_slot", useUnmergedTree = true)
        val initialBounds = bounds(slot)
        val point = Offset(initialBounds.left + 14f, initialBounds.bottom - 12f)
        val hidden = pixel(point)
        compose.onNodeWithText("Connect").assertDoesNotExist()
        // The text and action already resolve to the new button while its pixels enter.
        assertEquals(initialBounds.size, bounds(cancel).size)

        advance(MotionTokens.MediumMs / 2)
        val entering = pixel(point)
        assertEquals(initialBounds, bounds(slot))

        advance(MotionTokens.MediumMs / 2)
        val visible = pixel(point)
        assertEquals(initialBounds, bounds(slot))
        assertEquals(initialBounds, bounds(cancel))
        assertTrue(colorDistance(hidden, entering) > 0.01f)
        assertTrue(colorDistance(hidden, entering) < colorDistance(hidden, visible))

        changePage(presentation(BleSessionPhase.Transmitting))
        cancel.assertDoesNotExist()
        slot.assertDoesNotExist()
    }

    @Test
    fun signalChangeUsesNewSweepOnCommit() {
        // The arc is a status value like its colour: the new sweep is in the commit frame itself.
        page = signalPresentation(rssi = -50)
        show { DeviceResultCard(page, onRecovery = {}) }
        arcCenter = bounds(compose.onNode(hasContentDescription("Bluetooth signal", substring = true))).center
        // Top right is drawn by every level above none; left only by a full ring, bottom by half.
        fun arc() = sweepColours(-45f, 180f, 90f)
        val strong = arc()
        assertTrue("a full ring is drawn on every side: $strong", strong.all { isArcColour(it) })

        // Strong -> weak: the arc now stops at the right, with no halfway frame in between.
        changePage(signalPresentation(rssi = -95))
        val weak = arc()
        assertTrue("the quarter arc still covers the top right: ${weak[0]}", isArcColour(weak[0]))
        assertTrue("left ${weak[1]} should be track, not arc", isTrackColour(weak[1]))
        assertTrue("bottom ${weak[2]} should be track, not arc", isTrackColour(weak[2]))
        advance(MotionTokens.MediumMs / 2)
        assertEquals(weak, arc())
        advance(MotionTokens.MediumMs / 2)
        assertEquals(weak, arc())

        // And back: the closed ring is complete in its commit frame too.
        changePage(signalPresentation(rssi = -50))
        val closed = arc()
        assertTrue("the full ring is back at once: $closed", closed.all { isArcColour(it) })
        advance(MotionTokens.MediumMs)
        assertEquals(closed, arc())
    }

    /** Centre of the signal ring in root pixels; written by the test that samples the arc. */
    private var arcCenter = Offset.Zero

    /** The stroke centreline of the signal arc: its 42 dp canvas less half of the 3 dp stroke. */
    private val arcRadius = 19.5f

    /**
     * The most colourful pixel where the arc passes at each of [angles] (degrees, 0 = right,
     * clockwise). Samples sit on pixel centres inside the stroke band: a pixel at the band's edge
     * is blended with what is under it, so where a fractional point rounds to must not matter.
     */
    private fun sweepColours(vararg angles: Float): List<Color> {
        val pixels = compose.onNodeWithTag("motion_canvas").captureToImage().toPixelMap()
        return angles.map { angleDegrees ->
            val angle = (angleDegrees * PI / 180.0).toFloat()
            var best = Color.Black
            for (step in -2..2) {
                val radius = arcRadius + step * 0.25f
                val x = (arcCenter.x + radius * cos(angle) - 0.5f).roundToInt()
                val y = (arcCenter.y + radius * sin(angle) - 0.5f).roundToInt()
                val color = pixels[x, y]
                if (chroma(color) > chroma(best)) best = color
            }
            best
        }
    }

    /** The arc takes its level's status colour; the faint track under it is neutral grey. */
    private fun isArcColour(color: Color) = chroma(color) > 0.12f

    private fun isTrackColour(color: Color) = chroma(color) < 0.06f

    private fun chroma(color: Color): Float =
        maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)

    private fun signalPresentation(rssi: Int): DevicePagePresentation {
        val session = CameraSession("camera", BleSessionPhase.Transmitting)
        val status = CameraLiveStatus(session.identifier, session.phase, rssiDbm = rssi, rssiAtMillis = 1_000L)
        return devicePagePresentation(
            session = session,
            pending = PendingConnection.None,
            live = status,
            phoneFix = null,
            nowMillis = 1_000L,
            canOpenGuide = false,
        )
    }

    @Test
    fun bodyChangesFilterAtOnceAndSettlesItsOpacityWithoutFrameRecomposition() {
        var renders = 0
        show { CountedCameraBody { renders++ } }
        val point = bodySamplePoint()
        val connected = pixel(point)
        assertTrue(connected.red - connected.green > 0.2f)

        changePage(presentation())
        val gray = pixel(point)
        assertGray(gray)
        advance(MotionTokens.ShortMs / 2)
        val middle = pixel(point)
        assertGray(middle)
        advance(MotionTokens.ShortMs / 2)
        val dim = pixel(point)
        assertGray(dim)
        assertTrue(middle.red in dim.red..<gray.red)
        assertEquals(gray.red * MotionTokens.MutedImageAlpha, dim.red, 0.015f)

        // The body sees the state change once. The progress State is read by its graphics layer.
        assertEquals(2, compose.runOnIdle { renders })
        advance(MotionTokens.MediumMs)
        assertEquals(2, compose.runOnIdle { renders })
    }

    @Test
    fun listRestsOnItsFirstFrameAndOnlyTheCommittedDetailEnters() {
        show { Routes() }
        val list = compose.onNodeWithTag("device_list_slot", useUnmergedTree = true)
        val settledBounds = bounds(list)
        val point = settledBounds.center
        assertEquals(Color.Blue, pixel(point))
        assertEquals(0, listDisposals)

        openDetail()
        list.assertDoesNotExist()
        compose.onNodeWithText("Camera details").assertExists()
        val detail = compose.onNodeWithTag("device_detail_slot", useUnmergedTree = true)
        assertEquals(settledBounds, bounds(detail))
        assertEquals(Color.Black, pixel(point))
        assertEquals(1, listDisposals)

        advance(MotionTokens.MediumMs / 2)
        val middleBlue = pixel(point).blue
        assertTrue(middleBlue > 0f && middleBlue < 1f)
        assertEquals(settledBounds, bounds(detail))
        assertEquals(Color.Black, pixel(Offset(settledBounds.left + 1f, point.y)))
        advance(MotionTokens.MediumMs / 2)
        assertEquals(Color.Blue, pixel(point))
        assertEquals(settledBounds, bounds(detail))
    }

    @Test
    fun listReturnFromTheStartSideInLtr() = assertReturnShift(LayoutDirection.Ltr)

    @Test
    fun listReturnFromTheStartSideInRtl() = assertReturnShift(LayoutDirection.Rtl)

    private fun assertReturnShift(direction: LayoutDirection) {
        show { CompositionLocalProvider(LocalLayoutDirection provides direction) { Routes() } }
        val list = compose.onNodeWithTag("device_list_slot", useUnmergedTree = true)
        val rest = bounds(list)
        val start = Offset(if (direction == LayoutDirection.Ltr) rest.left + 1f else rest.right - 2f, rest.center.y)
        val end = Offset(if (direction == LayoutDirection.Ltr) rest.right - 2f else rest.left + 1f, rest.center.y)
        openDetail()
        commit { detailOpen = false }
        advance(48)
        assertTrue(pixel(start).blue > 0f)
        assertEquals(Color.Black, pixel(end))
        advance(MotionTokens.MediumMs)
        assertEquals(Color.Blue, pixel(end))
    }

    @Test
    fun missingForwardEndpointStillAllowsAReturnFlightWithAnInstantListBody() {
        show {
            Box(Modifier.size(280.dp, 320.dp)) {
                GlassBackground(contentIsBackdropSource = false) {
                    val host = checkNotNull(LocalSceneTransitionHost.current)
                    SideEffect { titleHost = host }
                    Routes(withTitle = true)
                }
            }
        }
        openDetail()
        advance(MotionTokens.MediumMs)
        compose.runOnIdle {
            assertEquals(null, titleHost.pending.value)
            assertEquals(null, titleHost.active.value)
        }
        commit {
            titleHost.capture(deviceTransition(CameraTitleKey, null))
            returned = true
            detailOpen = false
        }
        compose.waitForIdle()
        val list = compose.onNodeWithTag("device_list_slot", useUnmergedTree = true)
        assertEquals(Color.Blue, pixel(bounds(list).center))
        compose.runOnIdle { assertTrue(titleHost.active.value?.returning == true) }
    }

    @Test
    fun zeroScaleAppliesAllTargetsInTheCommitFrame() {
        durationScale.scaleFactor = 0f
        show {
            Column {
                DeviceResultCard(page, onRecovery = {})
                DeviceIndicatorStrip(page, nowMillis = 0L, onRecovery = {})
                Box(Modifier.size(176.dp, 120.dp)) { CameraBody(page.state) }
                Routes()
            }
        }
        changePage(presentation())
        val point = bodySamplePoint()
        val dim = pixel(point)
        assertGray(dim)
        advance(MotionTokens.ShortMs)
        assertEquals(dim, pixel(point))

        changePage(presentation(BleSessionPhase.EnablingGps))
        val cancel = compose.onNodeWithText("Cancel").assertHasClickAction()
        val cancelBounds = bounds(cancel)
        assertEquals(bounds(compose.onNodeWithTag("device_recovery_slot", useUnmergedTree = true)), cancelBounds)
        val buttonPixel = cancelBounds.center + Offset(-14f, 12f)
        val visible = pixel(buttonPixel)
        advance(MotionTokens.MediumMs)
        assertEquals(cancelBounds, bounds(cancel))
        assertEquals(visible, pixel(buttonPixel))

        changePage(presentation(BleSessionPhase.Transmitting, paused = true))
        cancel.assertDoesNotExist()
        val paused = compose.onNodeWithText("Location transfer paused · Bluetooth still connected")
        val pausedBounds = bounds(paused)
        val strip = compose.onNodeWithTag("device_indicator_strip")
        val stripBounds = bounds(strip)
        advance(MotionTokens.MediumMs)
        assertEquals(pausedBounds, bounds(paused))
        assertEquals(stripBounds, bounds(strip))

        openDetail()
        val detail = compose.onNodeWithTag("device_detail_slot", useUnmergedTree = true)
        assertEquals(Color.Blue, pixel(bounds(detail).center))
    }

    private fun showResultWithStrip() {
        show {
            Column(Modifier.padding(8.dp)) {
                Box(Modifier.height(136.dp)) { DeviceResultCard(page, onRecovery = {}) }
                DeviceIndicatorStrip(page, nowMillis = 0L, onRecovery = {})
            }
        }
    }

    @Composable
    private fun CountedCameraBody(onComposition: () -> Unit) {
        val state = page.state
        SideEffect(onComposition)
        CameraBody(state)
    }

    @Composable
    private fun Routes(withTitle: Boolean = false) {
        val state = CameraTitleKey.takeIf { detailOpen }
        StateTransitionBox(
            state,
            specOf = { from, to -> deviceTransition(from, to) },
            modifier = Modifier.size(160.dp, 48.dp)
                .testTag(if (state == null) "device_list_slot" else "device_detail_slot"),
        ) { route ->
            if (route == null) {
                DisposableEffect(Unit) { onDispose { listDisposals++ } }
                RouteContent("Camera list", titleEnabled = withTitle && returned)
            } else {
                RouteContent("Camera details", titleEnabled = withTitle)
            }
        }
    }

    @Composable
    private fun RouteContent(label: String, titleEnabled: Boolean = false) {
        Box(Modifier.fillMaxSize().background(Color.Blue), contentAlignment = Alignment.TopStart) {
            Text(label, color = Color.Black)
            if (titleEnabled) {
                val endpoint = rememberSceneTitleEndpoint(CameraTitleKey, "Camera")
                Text(
                    "Camera", Modifier.align(if (detailOpen) Alignment.BottomStart else Alignment.BottomEnd)
                        .sceneTitleEndpoint(endpoint),
                    color = Color.Black, style = AlphaType.Label,
                    onTextLayout = { endpoint?.onTextLayout?.invoke(it) },
                )
            }
        }
    }

    private fun presentation(phase: BleSessionPhase? = null, paused: Boolean = false): DevicePagePresentation =
        devicePagePresentation(
            session = phase?.let { CameraSession("camera", it, locationDisabledByCamera = paused) },
            pending = PendingConnection.None,
            live = null,
            phoneFix = null,
            nowMillis = 0L,
            canOpenGuide = false,
        )

    private fun show(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    Box(Modifier.fillMaxSize().background(Color.Black).testTag("motion_canvas")) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun changePage(target: DevicePagePresentation) = commit { page = target }

    private fun openDetail() = commit { detailOpen = true }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun advance(millis: Int) {
        compose.mainClock.advanceTimeBy(millis.toLong())
        // The first dispatched frame establishes the animation's time origin.
        compose.mainClock.advanceTimeByFrame()
    }

    private fun bounds(node: SemanticsNodeInteraction): Rect = node.fetchSemanticsNode().boundsInRoot

    private fun bodySamplePoint(): Offset {
        val body = bounds(compose.onNodeWithTag("camera_body"))
        return Offset(body.left + body.width * 0.35f, body.top + body.height * 0.5f)
    }

    private fun pixel(point: Offset): Color {
        val canvas = compose.onNodeWithTag("motion_canvas")
        val local = point - bounds(canvas).topLeft
        return canvas.captureToImage().toPixelMap()[local.x.roundToInt(), local.y.roundToInt()]
    }

    private fun assertGray(color: Color) {
        assertEquals(color.red, color.green, 0.015f)
        assertEquals(color.red, color.blue, 0.015f)
        assertTrue(color.red > 0.1f)
    }

    private fun colorDistance(a: Color, b: Color): Float =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))
}
