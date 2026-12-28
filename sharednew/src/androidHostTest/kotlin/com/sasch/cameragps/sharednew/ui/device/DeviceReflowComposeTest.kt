package com.sasch.cameragps.sharednew.ui.device

import android.graphics.Bitmap
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h700dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceReflowComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))
    private var page by mutableStateOf(
        devicePagePresentation(
            session = CameraSession("camera", BleSessionPhase.Transmitting),
            pending = PendingConnection.None,
            live = null,
            phoneFix = null,
            nowMillis = 0L,
        ),
    )
    private val scroll = ScrollState(0)
    private val reflow = DeviceReflowScope(scroll)
    private lateinit var scope: CoroutineScope
    private var position by mutableStateOf(75.dp)
    private var action by mutableStateOf<DeviceRecoveryAction?>(null)

    @Test
    fun addedExplanationMovesTheRealCameraFromItsOldBoundsToTheNewBounds() {
        showDevice()
        val before = bounds("camera_body")
        val cardBefore = bounds("device_status_card")

        commit { page = page.copy(timeSync = TimeSyncInfo(TimeSyncInfoKind.Applied, RelativeAge.JustNow)) }
        assertRectEquals(before, bounds("camera_body"))
        export("0")
        startTransition()
        advance(96)
        val middle = bounds("camera_body")
        export("96")
        advance(104)
        val settled = bounds("camera_body")
        export("200")
        assertTrue(middle.center.y in before.center.y..<settled.center.y)
        // The connected card is title + receipt line (v0.15.0), so the third line only leaves the
        // row's 48 dp minimum by a few dp: the card grows by that much and the camera, pinned to
        // the page below, moves by half of it.
        assertTrue(bounds("device_status_card").bottom - cardBefore.bottom > 4f)
        assertTrue(settled.center.y - before.center.y > 2f)
        assertTrue(before.width / settled.width in 0.88f..1.14f)

        commit { page = page.copy(phoneAccuracyMeters = 47.0, writesThisLink = 126, timeSync = page.timeSync?.copy(age = RelativeAge.Minutes(2))) }
        assertRectEquals(settled, bounds("camera_body"))
        startTransition()
        advance(96)
        assertRectEquals(settled, bounds("camera_body"))
    }

    @Test
    fun largeMovementAndDataOnlyRelayoutSettleImmediately() {
        showProbe()
        commit {
            reflow.statusCategory = "with explanation"
            position = 145.dp
        }
        assertEquals(145f, bounds("reflow_probe").top, 0.1f)

        commit { position = 160.dp }
        assertEquals(160f, bounds("reflow_probe").top, 0.1f)
        advance(96)
        assertEquals(160f, bounds("reflow_probe").top, 0.1f)
    }

    @Test
    fun disablingMotionWhileMovingSettlesInTheSameFrameAndDoesNotReplay() {
        showProbe()
        moveTo(95, "warning")
        startTransition()
        advance(48)
        assertTrue(bounds("reflow_probe").top < 95f)

        commit { durationScale.scaleFactor = 0f }
        assertEquals(95f, bounds("reflow_probe").top, 0.1f)
        commit { durationScale.scaleFactor = 1f }
        advance(96)
        assertEquals(95f, bounds("reflow_probe").top, 0.1f)
    }

    @Test
    fun activeScrollingPreventsAStateChangeFromMovingTheCamera() {
        showProbe()
        val job = compose.runOnIdle {
            scope.launch { scroll.scroll { awaitCancellation() } }
        }
        advance(16)
        assertTrue(scroll.isScrollInProgress)
        moveTo(95, "warning")
        assertEquals(95f, bounds("reflow_probe").top, 0.1f)

        compose.runOnIdle { job.cancel() }
        advance(96)
        assertEquals(95f, bounds("reflow_probe").top, 0.1f)
    }

    @Test
    fun recoveryPixelsFollowTheSameActionWhileItsRealHitBoundsStayAtTheDestination() {
        action = DeviceRecoveryAction.Troubleshoot(GuideTopic.LocationLink)
        showProbe()
        moveTo(95, "with explanation")
        compose.onNodeWithTag("reflow_probe").assertHasClickAction()
        assertEquals(95f, bounds("reflow_probe").top, 0.1f)
        assertTrue(redAt(76))
        assertTrue(!redAt(114))
        startTransition()
        advance(96)
        assertTrue(!redAt(76))
        assertTrue(redAt(95))
        advance(120)
        assertTrue(redAt(112))

        commit {
            reflow.statusCategory = "different topic"
            position = 110.dp
            action = DeviceRecoveryAction.Troubleshoot(GuideTopic.Remote)
        }
        assertTrue(!redAt(98))
        assertTrue(redAt(129))
    }

    private fun showDevice() = render {
        DeviceHeroLayout(
            contentPadding = PaddingValues(top = 64.dp),
            scrollState = scroll,
            status = { DeviceResultCard(page, onRecovery = {}) },
            camera = { CameraBody(page.state) },
            indicators = { DeviceIndicatorStrip(page, nowMillis = 0L, onRecovery = {}) },
            entries = { Box(Modifier.size(220.dp, 72.dp)) },
        )
    }

    private fun showProbe() = render {
        scope = rememberCoroutineScope()
        CompositionLocalProvider(LocalDeviceReflow provides reflow) {
            val recovery = if (action == null) Modifier else Modifier.clickable {}
            Box(
                Modifier.offset(x = 30.dp, y = position).size(100.dp, 20.dp)
                    .deviceReflow(action).then(recovery).background(Color.Red).testTag("reflow_probe"),
            )
        }
    }

    private fun render(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(true, 1f) {
                CameraGpsTheme(darkTheme = true, glassRenderMode = GlassRenderMode.Solid) {
                    Box(Modifier.size(390.dp, 530.dp).testTag("reflow_canvas")) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) { content() }
                    }
                }
            }
        }
        startTransition()
    }

    private fun moveTo(y: Int, category: String) = commit {
        position = y.dp
        reflow.statusCategory = category
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun startTransition() {
        advance(16)
        advance(16)
    }

    private fun advance(millis: Long) = compose.mainClock.advanceTimeBy(millis)
    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun redAt(y: Int) = compose.onNodeWithTag("reflow_canvas").captureToImage().toPixelMap()[40, y] == Color.Red

    private fun assertRectEquals(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left, 0.75f)
        assertEquals(expected.top, actual.top, 0.75f)
        assertEquals(expected.right, actual.right, 0.75f)
        assertEquals(expected.bottom, actual.bottom, 0.75f)
    }

    private fun export(frame: String) {
        if (System.getenv("ALPHAGPS_HERO_SCREENSHOTS") != "1") return
        val bitmap = compose.onNodeWithTag("reflow_canvas").captureToImage().asAndroidBitmap()
        val target = File("/tmp/opencode/ui-track", "reflow-$frame.png")
        target.parentFile?.mkdirs()
        target.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
