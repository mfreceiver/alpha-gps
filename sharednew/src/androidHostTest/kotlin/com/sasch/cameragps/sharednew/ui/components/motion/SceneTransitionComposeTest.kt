package com.sasch.cameragps.sharednew.ui.components.motion

import com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassOverlay
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SceneTransitionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(effectContext = durationScale))
    private val lockChanges = mutableListOf<Boolean>()
    private val backdrop = BackdropClock(onPlaybackChange = {
        if (it.locked != (lockChanges.lastOrNull() ?: false)) lockChanges += it.locked
    })
    private lateinit var host: SceneTransitionHost
    private lateinit var nestedHost: SceneTransitionHost
    private var target by mutableStateOf(false)
    private var mounted by mutableStateOf(true)
    private var modal by mutableStateOf(false)
    private var scaffold by mutableStateOf(false)
    private var notice by mutableStateOf(false)
    private var focused by mutableStateOf(true)
    private var targetEnabled by mutableStateOf(true)
    private var titleModifierAttached by mutableStateOf(true)
    private var shell by mutableStateOf(false)
    private var wideShell by mutableStateOf(false)
    private var longShellTravel by mutableStateOf(false)
    private var viewportHeight by mutableStateOf(420.dp)
    private var targetHeight by mutableStateOf(144.dp)
    private var label by mutableStateOf("Camera")
    private var clipTitle by mutableStateOf(false)
    private var delayTextLayout by mutableStateOf(false)
    private var applyFallback = false
    private var persistentForwardRoot = false
    private var omitTarget by mutableStateOf(false)
    private var rtl by mutableStateOf(false)
    private var releaseTextLayout: (() -> Unit)? = null
    private var clicks = 0
    private var page by mutableStateOf(0)
    private var pageText by mutableStateOf("Camera")
    private var pageTitleWidth by mutableStateOf(150.dp)
    private var pageSourceEnabled = true
    private var pageMotionVisible by mutableStateOf(true)
    private var pageModal by mutableStateOf(false)
    private var targetShellEndpoint by mutableStateOf(true)
    private val pageTitleBounds = mutableMapOf<Int, Rect>()
    private val titleBounds = mutableMapOf<Boolean, Rect>()
    private val slot get() = compose.onNodeWithTag("scene_fixture")

    @Test
    fun titleTakesOverOnTheFirstDrawAndRestoresTheSameTargetLayoutAtTheEnd() {
        show()
        val source = compose.runOnIdle { titleBounds.getValue(false) }
        // Fixed anchors of the fixture (mdpi): the label is placed at (32, 148), the title at (100, 56),
        // both 110 wide; 18 and 25 are one line of each tier with the test font. The flight starts
        // small and low-left and ends large and higher.
        assertEquals(Rect(32f, 148f, 142f, 166f), source)
        val originalGlyphs = redPixels()
        open()
        val flight = active()
        assertEquals(SceneKind.Title, flight.kind)
        assertEquals(0f, progress())
        assertEquals(source, flight.from)
        assertEquals(15f / 22f, flight.fromScale, 0.001f)
        assertEquals(1f, flight.toScale)
        val targetRect = compose.runOnIdle { titleBounds.getValue(true) }
        assertEquals(Rect(100f, 56f, 210f, 81f), targetRect)
        assertEquals(targetRect, flight.to)
        val firstGlyphs = redPixels()
        assertEquals(originalGlyphs.center.x, firstGlyphs.center.x, 3f)
        assertEquals(originalGlyphs.center.y, firstGlyphs.center.y, 3f)
        assertTrue(firstGlyphs.top > targetRect.bottom)
        compose.onAllNodesWithText("Camera", useUnmergedTree = true).assertCountEquals(1)

        advance(96)
        val middleGlyphs = redPixels()
        assertTrue(middleGlyphs.center.x in firstGlyphs.center.x..targetRect.right)
        assertTrue(middleGlyphs.center.y in targetRect.top..(firstGlyphs.center.y - 1f))
        assertEquals(targetRect, compose.runOnIdle { titleBounds.getValue(true) })
        assertEquals(MotionTokens.Regular.transform(96f / MotionTokens.LongMs), progress(), 0.001f)

        advance(176)
        assertNotNull(compose.runOnIdle { host.active.value })
        frame()
        assertIdle()
        assertTrue(redPixels().bottom <= targetRect.bottom)
        assertEquals(targetRect, compose.runOnIdle { titleBounds.getValue(true) })
        compose.onAllNodesWithText("Camera", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun returnUsesRegularCurveAndTheSameLargeGlyphAtBothEnds() {
        show()
        open()
        advance(288)
        close()
        val flight = active()
        assertTrue(flight.returning)
        assertEquals(1f, flight.fromScale)
        assertEquals(15f / 22f, flight.toScale, 0.001f)
        assertEquals(0f, progress())
        advance(96)
        assertEquals(MotionTokens.Regular.transform(96f / MotionTokens.MediumMs), progress(), 0.001f)
        advance(96)
        assertNotNull(compose.runOnIdle { host.active.value })
        frame()
        assertIdle()
        assertTrue(redPixels().top >= flight.to.top)
    }

    @Test
    fun differentTextFallsBackWithoutTakingTheTargetPaint() {
        show()
        change {
            host.captureTitle(Key)
            label = "Renamed"
            target = true
        }
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
        compose.onAllNodesWithText("Renamed").assertCountEquals(1)
    }

    @Test
    fun ellipsizedTargetFallsBackWithoutTakingTheTargetPaint() {
        show()
        change { clipTitle = true }
        open()
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
        compose.onAllNodesWithText("Camera").assertCountEquals(1)
    }

    @Test
    fun delayedTitleStaysHiddenUntilItsLayoutStartsTheFlight() {
        show()
        change { delayTextLayout = true }
        open()
        assertNull(compose.runOnIdle { host.active.value })
        assertNotNull(compose.runOnIdle { host.pending.value })
        assertEquals(0, redGlyphCount())
        change { checkNotNull(releaseTextLayout).invoke() }
        assertNotNull(compose.runOnIdle { host.active.value })
        advance(288)
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
    }

    @Test
    fun pendingSurvivesTheWindowWithoutATargetThenExpires() {
        show()
        change { omitTarget = true }
        open()
        assertNotNull(compose.runOnIdle { host.pending.value })
        frame()
        // A heavy destination frame must not drop the handoff (wall-clock budget).
        compose.runOnIdle { assertNotNull(host.pending.value) }
        advance(220)
        assertIdle()
        change { omitTarget = false }
        assertTrue(redPixels().bottom < 100f)
        assertIdle()
    }

    @Test
    fun nestedModalCancelsAtOnceAndReleasesTheOnlyLock() {
        show()
        assertSame(host, nestedHost)
        open()
        assertLocked()
        advance(48)
        change { modal = true }
        assertIdle()
        assertLocks(true, false)
    }

    @Test
    fun scaffoldNoticeDrawsAboveAnActiveTitleFlightUntilAModalOpens() {
        scaffold = true
        show()
        open()
        advance(48)
        assertLocked()
        assertTrue(redGlyphCount() > 0)
        change { notice = true }
        advance(32)
        assertLocked()
        assertNotNull(compose.runOnIdle { host.drawableScene() })
        assertEquals(0, redGlyphCount())
        assertTrue(isYellow(pixels()[80, 160]))
        change { modal = true }
        assertIdle()
        assertLocks(true, false)
    }

    @Test
    fun slowerPolicyScaleExtendsTheSameFlight() {
        durationScale.scaleFactor = 2f
        show()
        open()
        advance(320)
        assertLocked()
        advance(320)
        assertIdle()
    }

    @Test
    fun removingMotionMidFlightRestoresTheRealTargetOnTheNextDraw() {
        show()
        open()
        advance(48)
        assertLocked()
        change { durationScale.scaleFactor = 0f }
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
        assertLocks(true, false)
    }

    @Test
    fun zeroFrameCapStillAllowsTheSceneAndDoesNotLogABlock() {
        show()
        change { backdrop.setCap(0) }
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
        ShadowLog.clear()
        open()
        assertLocked()
        assertTrue(ShadowLog.getLogsForTag("AlphaScene").none { "fpsCap" in it.msg })
        val flight = active()
        change {
            host.cancel("another key")
            backdrop.setCap(12)
        }
        assertSame(flight, active())
        advance(288)
        assertIdle()
        assertLocks(true, false)
    }

    @Test
    fun captureReportsEverySynchronousFailure() {
        show()
        fun checkFailure(key: Any, expected: CaptureFailure, returning: Boolean = false) {
            val result = compose.runOnIdle { host.captureTitle(key, returning) }
            assertEquals(expected, (result as CaptureResult.NotCaptured).failure)
            assertTrue(result.detail.isNotBlank())
        }

        checkFailure("missing", CaptureFailure.NoSource)
        change { focused = false }
        checkFailure(Key, CaptureFailure.DisabledByPolicy)
        change { focused = true }
        change { modal = true }
        checkFailure(Key, CaptureFailure.BlockedByOverlay)
        change { modal = false }
        advance(288)
        change { viewportHeight = 144.dp }
        checkFailure(Key, CaptureFailure.OutOfBounds)
        change { viewportHeight = 420.dp }
        change { assertTrue(host.captureTitle(Key) is CaptureResult.Captured) }
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
        ShadowLog.clear()
        checkFailure(Key, CaptureFailure.Interrupted, returning = true)
        assertInterruptionLogs("pending", "interrupted by opposite pending direction")
        assertIdle()
    }

    @Test
    fun customWindowPublishesTheRequestedFallbackAndExpiresUnclaimed() {
        show()
        change {
            val result = host.captureTitle(Key, fallback = FallbackMotion.ShiftFromBottom, pendingWindowMs = 64)
            assertTrue(result is CaptureResult.Captured)
            omitTarget = true
            target = true
        }
        advance(48)
        assertNotNull(compose.runOnIdle { host.pending.value })
        frame()
        val event = compose.runOnIdle { checkNotNull(host.fallback.value) }
        assertEquals(FallbackMotion.ShiftFromBottom, event.motion)
        assertEquals(64L, event.waitedMs)
        assertTrue("timed out" in event.reason)
        change { host.cancel("another key") }
        assertEquals(event, compose.runOnIdle { host.fallback.value })
        advance(80)
        assertNull(compose.runOnIdle { host.fallback.value })
    }

    @Test
    fun unusableTargetPublishesTheDeclaredMotionAndKeyedCancellation() {
        show()
        val captured = compose.runOnIdle {
            host.captureTitle(Key, fallback = FallbackMotion.ShiftFromStart) as CaptureResult.Captured
        }
        change { host.cancel("another key") }
        assertNotNull(compose.runOnIdle { host.pending.value })
        change {
            label = "Renamed"
            target = true
        }
        val event = compose.runOnIdle { checkNotNull(host.fallback.value) }
        assertEquals(captured.generation, event.generation)
        assertEquals(FallbackMotion.ShiftFromStart, event.motion)
        assertTrue("cannot be drawn" in event.reason)
        change { host.consumeFallback(captured.generation - 1) }
        assertEquals(event, compose.runOnIdle { host.fallback.value })
        change { host.cancel(Key) }
        assertNull(compose.runOnIdle { host.fallback.value })
    }

    @Test
    fun cancelReleasesHeldTitleAndBodyWithoutAnAnimation() {
        show()
        change { delayTextLayout = true }
        open()
        assertEquals(0, redGlyphCount())
        assertFalse(pixels()[248, 300] == Color.Green)
        change { host.cancel(Key) }
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
        assertEquals(Color.Green, pixels()[248, 300])
    }

    @Test
    fun fallbackRootStaysHiddenOnPublicationThenAnimatesAndConsumesTheEvent() {
        applyFallback = true
        show()
        change {
            host.captureTitle(Key, fallback = FallbackMotion.Fade, pendingWindowMs = 64)
            delayTextLayout = true
            target = true
        }
        val background = pixels()[207, 307]
        assertFalse(background == Color.Magenta)
        advance(64)
        assertNotNull(compose.runOnIdle { host.fallback.value })
        assertEquals(background, pixels()[207, 307])
        advance(112)
        val middle = pixels()[207, 307]
        assertFalse(middle == background || middle == Color.Magenta)
        advance(144)
        assertEquals(Color.Magenta, pixels()[207, 307])
        assertNull(compose.runOnIdle { host.fallback.value })
    }

    @Test
    fun aFlightTheDestinationRetiresLeavesItsDestinationOnScreen() {
        applyFallback = true
        show()
        open()
        advance(48)
        assertEquals(SceneKind.Title, active().kind)
        // The flight already revealed its destination; only the title is still in the air.
        val shown = magentaBounds()
        assertNotNull(shown)
        change {
            assertFalse(host.fallback(SceneKind.Shell, Key, "another kind"))
            assertTrue(host.fallback(SceneKind.Title, Key, "target hidden under the top bar"))
            assertNull(host.active.value)
            assertNull(host.pending.value)
            val event = checkNotNull(host.fallback.value)
            assertEquals(FallbackMotion.Fade, event.motion)
            assertEquals("target hidden under the top bar", event.reason)
            assertTrue(event.afterTakeoff)
        }
        // What is on screen stays; nothing fades in a second time and the title lands at once.
        assertEquals(shown, magentaBounds())
        assertNull(host.fallback.value)
        advance(256)
        assertEquals(shown, magentaBounds())
        assertFalse(host.fallback(SceneKind.Title, Key, "nothing left to retire"))
    }

    @Test
    fun aWaitingSceneTheDestinationRetiresFallsBackWithoutWaiting() {
        applyFallback = true
        show()
        change { host.captureTitle(Key, fallback = FallbackMotion.Fade); delayTextLayout = true; target = true }
        assertNotNull(host.pending.value)
        change {
            assertTrue(host.fallback(SceneKind.Title, Key, "target hidden under the top bar"))
            assertNull(host.pending.value)
            val event = checkNotNull(host.fallback.value)
            assertEquals(FallbackMotion.Fade, event.motion)
            assertTrue(event.waitedMs < DefaultPendingWindowMs)
        }
        assertNull(magentaBounds())
        awaitMarker()
        advance(256)
        val rest = checkNotNull(magentaBounds())
        assertEquals(200f, rest.left, 1f)
        assertEquals(300f, rest.top, 1f)
    }

    @Test
    fun aRootLeftFromTheForwardLegDoesNotClaimTheReturnFallback() {
        persistentForwardRoot = true
        show()
        compose.runOnIdle {
            assertTrue(
                host.captureTitle(Key, returning = true, fallback = FallbackMotion.Fade, pendingWindowMs = 64)
                    is CaptureResult.Captured,
            )
        }
        advance(64)
        frame()
        val event = compose.runOnIdle { checkNotNull(host.fallback.value) }
        assertTrue(event.returning)
        assertEquals(Color.Magenta, pixels()[47, 307])
        advance(48)
        assertEquals(Color.Magenta, pixels()[47, 307])
        compose.runOnIdle { assertEquals(event, host.fallback.value) }
        advance(80)
        assertNull(compose.runOnIdle { host.fallback.value })
    }

    @Test
    fun aFreshCaptureDuringFallbackImmediatelyRestoresTheRealPage() {
        applyFallback = true
        show()
        change {
            host.captureTitle(Key)
            label = "Renamed"
            target = true
        }
        advance(80)
        assertNotNull(compose.runOnIdle { host.fallback.value })
        assertFalse(pixels()[248, 300] == Color.Green)
        change { assertTrue(host.captureTitle(Key, returning = true) is CaptureResult.Captured) }
        assertNull(compose.runOnIdle { host.fallback.value })
        assertEquals(Color.Green, pixels()[248, 300])
    }

    @Test
    fun fallbackFromTheEndEntersFromTheTrailingSide() {
        val (middle, rest) = enterWithFallback(rtl = false, motion = FallbackMotion.ShiftFromEnd)
        assertEquals(200f, rest.left, 1f)
        assertEquals(300f, middle.top, 1f)
        assertTrue("entered from the trailing side", middle.left > rest.left + 2f)
    }

    @Test
    fun fallbackFromTheStartEntersFromTheLeadingSide() {
        val (middle, rest) = enterWithFallback(rtl = false, motion = FallbackMotion.ShiftFromStart)
        assertEquals(200f, rest.left, 1f)
        assertTrue("entered from the leading side", middle.left < rest.left - 2f)
    }

    @Test
    fun fallbackFromTheEndMirrorsWithTheLayoutDirection() {
        val (middle, rest) = enterWithFallback(rtl = true, motion = FallbackMotion.ShiftFromEnd)
        assertEquals(200f, rest.left, 1f)
        assertTrue("the trailing side is on the left in RTL", middle.left < rest.left - 2f)
    }

    @Test
    fun fallbackFromTheStartMirrorsWithTheLayoutDirection() {
        val (middle, rest) = enterWithFallback(rtl = true, motion = FallbackMotion.ShiftFromStart)
        assertEquals(200f, rest.left, 1f)
        assertTrue("the leading side is on the right in RTL", middle.left > rest.left + 2f)
    }

    @Test
    fun fallbackFromBelowRisesTwelveDp() {
        val (middle, rest) = enterWithFallback(rtl = false, motion = FallbackMotion.ShiftFromBottom)
        assertEquals(300f, rest.top, 1f)
        assertEquals(rest.left, middle.left, 1f)
        assertTrue("entered from below", middle.top > rest.top + 3f)
    }

    @Test
    fun fallbackNoneShowsThePageOnThePublicationFrame() {
        applyFallback = true
        show()
        change {
            host.captureTitle(Key, fallback = FallbackMotion.None, pendingWindowMs = 64)
            delayTextLayout = true
            target = true
        }
        val background = pixels()[207, 307]
        assertFalse(background == Color.Magenta)
        var frames = 0
        while (pixels()[207, 307] == background && frames < 16) {
            frame()
            frames++
        }
        assertEquals(Color.Magenta, pixels()[207, 307])
        // The event is consumed by the effect of the frame after its publication.
        frame()
        compose.runOnIdle { assertNull(host.fallback.value) }
    }

    @Test
    fun removingMotionDuringTheFallbackShowsThePageAtOnce() {
        applyFallback = true
        show()
        change {
            host.captureTitle(Key, fallback = FallbackMotion.ShiftFromBottom, pendingWindowMs = 64)
            delayTextLayout = true
            target = true
        }
        assertTrue(awaitMarker().top > 303f)
        change { durationScale.scaleFactor = 0f }
        assertEquals(300f, checkNotNull(magentaBounds()).top, 1f)
        compose.runOnIdle { assertNull(host.fallback.value) }
    }

    @Test
    fun aNonFlightSpecRetiresTheSceneItReplaces() {
        show()
        open()
        assertNotNull(compose.runOnIdle { host.active.value })
        change {
            val result = host.capture(TransitionSpec(TransitionRecipe.Instant)) as CaptureResult.NotCaptured
            assertEquals(CaptureFailure.NoFlight, result.failure)
        }
        assertIdle()
        assertTrue(redPixels().bottom < 100f)

        change { target = false }
        assertIdle()
        change { delayTextLayout = true }
        open()
        assertNotNull(compose.runOnIdle { host.pending.value })
        change {
            val result = host.capture(TransitionSpec(TransitionRecipe.InPlace(FallbackMotion.Fade)))
            assertEquals(CaptureFailure.NoFlight, (result as CaptureResult.NotCaptured).failure)
        }
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
    }

    @Test
    fun aDestinationCardStaysBlankUntilItsShellTakesOver() {
        shell = true
        targetShellEndpoint = false
        show()
        open()
        assertNotNull(compose.runOnIdle { host.pending.value })
        assertNull(compose.runOnIdle { host.active.value })
        assertFalse(pixels()[145, 105] == Color.Green)
        change { targetShellEndpoint = true }
        assertEquals(0f, progress())
        advance(288)
        assertIdle()
        assertEquals(Color.Green, pixels()[145, 105])
    }

    @Test
    fun focusLossDoesNotReplayOnReturn() {
        show()
        open()
        assertLocked()
        change { focused = false }
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
        change { focused = true }
        assertIdle()
        assertLocks(true, false)
    }

    @Test
    fun backDuringFlightCancelsAndShowsTheReturnedPageImmediately() {
        show()
        open()
        advance(48)
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
        ShadowLog.clear()
        close()
        assertInterruptionLogs("flight", "interrupted by active flight")
        assertIdle()
        assertTrue(redPixels().top > 140f)
        assertLocks(true, false)
    }

    @Test
    fun disablingTargetOrDestroyingHostReleasesItsLock() {
        show()
        open()
        assertLocked()
        change { targetEnabled = false }
        assertIdle()
        assertLocks(true, false)
        change {
            targetEnabled = true
            target = false
        }
        open()
        assertLocked()
        change { mounted = false }
        assertIdle()
        assertLocks(true, false, true, false)
    }

    @Test
    fun viewportChangeRetiresTheFlightWithoutReplay() {
        show()
        open()
        assertLocked()
        change { viewportHeight = 400.dp }
        assertIdle()
        assertLocks(true, false)
        assertTrue(redPixels().bottom < 100f)
    }

    @Test
    fun detachingTheModifierCancelsEvenWhenItsRememberedHandleRemains() {
        show()
        open()
        assertLocked()
        change { titleModifierAttached = false }
        assertIdle()
        assertTrue(redPixels().bottom < 100f)
        close()
        assertIdle()
        assertLocks(true, false)
    }

    @Test
    fun replacingPendingCaptureRetiresTheOldGeneration() {
        show()
        var old = 0L
        change {
            host.captureTitle(Key)
            old = checkNotNull(host.pending.value).generation
        }
        change {
            host.captureTitle(Key)
            target = true
        }
        val current = active()
        assertTrue(current.generation > old)
        frame()
        assertSame(current, active())
        assertLocks(true)
        advance(288)
        assertIdle()
        assertLocks(true, false)
    }

    @Test
    fun shellOwnsTheOuterPaintWhileTheRealContentsRemainAtTheirDestination() {
        shell = true
        show()
        open()
        val flight = active()
        assertEquals(SceneKind.Shell, flight.kind)
        assertEquals(0f, progress())
        assertEquals(144f, flight.to.height)
        assertEquals(40f, flight.from.height)
        val initial = pixels()
        assertTrue(initial[flight.from.center.x.toInt(), flight.from.center.y.toInt()].blue > 0.5f)
        assertFalse(initial[flight.from.left.toInt() + 2, flight.from.top.toInt() + 2] ==
            initial[flight.from.center.x.toInt(), flight.from.center.y.toInt()])
        assertFalse(isYellow(initial[100, 160]))
        assertTrue(initial[145, 105].red > 0.8f)
        compose.onNodeWithTag("shell_content").performClick()
        assertEquals(1, compose.runOnIdle { clicks })

        advance(96)
        val middle = pixels()
        assertFalse(isYellow(middle[100, 160]))
        val center = androidx.compose.ui.geometry.lerp(flight.from.center, flight.to.center, progress())
        assertTrue(middle[center.x.toInt(), center.y.toInt()].blue > 0.5f)
        assertTrue(middle[145, 105].red < initial[145, 105].red)

        advance(192)
        assertIdle()
        assertTrue(isYellow(pixels()[100, 160]))
        assertEquals(Color.Green, pixels()[145, 105])
    }

    @Test
    fun shellHeightRatioOverSixFallsBack() {
        shell = true
        targetHeight = 241.dp
        show()
        open()
        assertIdle()
        assertTrue(isYellow(pixels()[100, 160]))
    }

    @Test
    fun shellWidthRatioOverOnePointSixFallsBack() {
        shell = true
        wideShell = true
        show()
        open()
        assertIdle()
        assertTrue(isYellow(pixels()[100, 160]))
    }

    @Test
    fun shellCenterTravelOverSevenTenthsOfTheViewportFallsBack() {
        shell = true
        longShellTravel = true
        show()
        open()
        assertIdle()
        assertTrue(isYellow(pixels()[100, 100]))
    }

    @Test
    fun bodySettlesFromTwelveDpOnOpenAndMinusEightDpOnReturn() {
        show()
        val background = pixels()[248, 292]
        assertEquals(Color.Green, pixels()[248, 300])

        open()
        assertEquals(background, pixels()[248, 292])
        assertTrue(pixels()[248, 313].red > 0.8f)
        compose.onNodeWithTag("body").performClick()
        assertEquals(1, compose.runOnIdle { clicks })
        advance(96)
        val enterY = 296 + (12 * (1f - progress())).toInt()
        assertTrue(pixels()[248, enterY].red < 0.5f)
        assertTrue(pixels()[248, 291].red > 0.8f)
        advance(192)
        assertEquals(Color.Green, pixels()[248, 300])

        close()
        val first = pixels()
        assertTrue(first[248, 291].red in 0.6f..0.85f)
        assertTrue(first[248, 308].red > 0.8f)
        advance(96)
        val returnY = 296 - (8 * (1f - progress())).toInt()
        assertTrue(pixels()[248, returnY].red < first[248, 291].red)
        advance(112)
        assertEquals(Color.Green, pixels()[248, 300])
    }

    @Test
    fun rtlTitleUsesTheRightEdgeOfEachRealLine() {
        rtl = true
        show()
        val source = redPixels()
        open()
        val from = redPixels()
        assertEquals(0f, progress())
        assertEquals(source.right, from.right, 2f)
        advance(96)
        val mid = redPixels()
        advance(192)
        val end = redPixels()
        assertTrue(mid.right in minOf(from.right, end.right)..maxOf(from.right, end.right))
        assertIdle()
    }

    @Test
    fun twoPageHostRunsTheTitleFlightWhenTheDestinationAppears() {
        showPages()
        change { page = 1 }
        val destination = redPixels()
        change { page = 0 }
        change {
            host.captureTitle(Key)
            page = 1
        }
        val flight = active()
        assertEquals(SceneKind.Title, flight.kind)
        assertEquals(0f, progress())
        assertTrue(flight.to.top < flight.from.top)
        advance(96)
        assertEquals(MotionTokens.Regular.transform(96f / MotionTokens.LongMs), progress(), 0.001f)
        advance(176)
        assertNotNull(compose.runOnIdle { host.active.value })
        frame()
        assertIdle()
        assertRectEquals(destination, redPixels())
    }

    @Test
    fun twoPageHostDoesNotFlyWhenTheDestinationTitleCannotBeUsed() {
        showPages()
        change {
            host.captureTitle(Key)
            pageText = "Renamed"
            page = 1
        }
        assertIdle()
        frame()
        assertIdle()

        change { page = 0 }
        change {
            host.captureTitle(Key)
            pageText = "Camera"
            pageTitleWidth = 30.dp
            page = 1
        }
        assertIdle()
        frame()
        assertIdle()
    }

    @Test
    fun removingMotionDuringTheTwoPageFlightShowsTheDestinationAtOnce() {
        showPages()
        change { page = 1 }
        val destination = redPixels()
        change { page = 0 }
        change {
            host.captureTitle(Key)
            page = 1
        }
        advance(96)
        assertNotNull(compose.runOnIdle { host.active.value })
        change { pageMotionVisible = false }
        assertIdle()
        assertRectEquals(destination, redPixels())
    }

    @Test
    fun stateBoxRunsADeclaredFlightAndItsPostCommitFallback() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
        ShadowLog.clear()
        showPages(::flightSpec)
        change {
            assertTrue(host.capture(flightSpec(0, 1)) is CaptureResult.Captured)
            page = 1
        }
        val scene = active()
        assertEquals(SceneKey.HelpAbout, scene.key)
        advance(288)
        assertIdle()
        val lines = ShadowLog.getLogsForTag("AlphaScene").map { it.msg }
        val recipe = flightSpec(0, 1).recipe
        assertEquals(
            "phase=replace from=0 to=1 recipe=$recipe captured=true motion=$recipe",
            lines.single { it.startsWith("phase=replace ") },
        )
        val identity = "kind=Title key=HelpAbout returning=false generation=${scene.generation}"
        val takeoff = lines.single { it.startsWith("phase=takeoff ") }
        val landed = lines.single { it.startsWith("phase=landed ") }
        assertTrue(takeoff.startsWith("phase=takeoff $identity waitedMs="))
        assertTrue(landed.startsWith("phase=landed $identity durationMs="))
        assertTrue(landed.substringAfter("durationMs=").toLong() in 280L..296L)
        assertTrue(lines.indexOf(takeoff) < lines.indexOf(landed))

        change { page = 0 }
        advance(256)
        change {
            assertTrue(host.capture(flightSpec(0, 1)) is CaptureResult.Captured)
            pageText = "Renamed"
            page = 1
        }
        val event = compose.runOnIdle { checkNotNull(host.fallback.value) }
        assertEquals(FallbackMotion.Fade, event.motion)
        assertEquals(0, redGlyphCount())
        advance(256)
        assertNull(compose.runOnIdle { host.fallback.value })
        assertTrue(redPixels().bottom < 100f)
    }

    @Test
    fun stateBoxUsesTheFlightFallbackWhenCaptureFailsBeforeCommit() {
        pageSourceEnabled = false
        showPages(::flightSpec)
        change {
            val result = host.capture(flightSpec(0, 1)) as CaptureResult.NotCaptured
            assertEquals(CaptureFailure.NoSource, result.failure)
            page = 1
        }
        assertIdle()
        assertEquals(0, redGlyphCount())
        advance(256)
        assertTrue(redPixels().bottom < 100f)
        assertNull(compose.runOnIdle { host.fallback.value })
    }

    @Test
    fun stateBoxLandsAtOnceWhenAnOverlayBlocksTheFlight() {
        pageModal = true
        showPages(::flightSpec)
        change {
            val result = host.capture(flightSpec(0, 1)) as CaptureResult.NotCaptured
            assertEquals(CaptureFailure.BlockedByOverlay, result.failure)
            page = 1
        }
        assertTrue("a blocked flight is a cut, not an entrance", reddishCount() > 0)
        assertIdle()
        advance(256)
        assertNull(compose.runOnIdle { host.fallback.value })
    }

    @Test
    fun stateBoxUsesInPlaceMotionOnlyForTheDeclaredSwitch() {
        showPages { _, to ->
            TransitionSpec(
                if (to == 1) TransitionRecipe.InPlace(FallbackMotion.ShiftFromBottom) else TransitionRecipe.Instant,
            )
        }
        val initial = redPixels()
        change { page = 1 }
        assertEquals(0, redGlyphCount())
        advance(256)
        assertTrue(redPixels().bottom < initial.top)
        change { page = 0 }
        assertRectEquals(initial, redPixels())
    }

    private fun flightSpec(from: Int, to: Int): TransitionSpec = TransitionSpec(
        TransitionRecipe.Flight(SceneKey.HelpAbout, SceneKind.Title, returning = from > to, fallback = FallbackMotion.Fade),
    )

    private fun showPages(specOf: ((Int, Int) -> TransitionSpec)? = null) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val window = LocalWindowInfo.current
            val controlledWindow = remember(window) {
                object : androidx.compose.ui.platform.WindowInfo by window {
                    override val isWindowFocused: Boolean get() = focused
                }
            }
            CompositionLocalProvider(
                LocalWindowInfo provides controlledWindow,
                LocalBackdropClock provides backdrop,
            ) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    ProvideAlphaMotion(visible = pageMotionVisible, platformScale = 1f) {
                        Box(Modifier.size(320.dp, 420.dp).testTag("scene_fixture")) {
                            GlassBackground(contentIsBackdropSource = false) {
                                val sceneHost = checkNotNull(LocalSceneTransitionHost.current)
                                SideEffect { host = sceneHost }
                                if (specOf != null) {
                                    StateTransitionBox(page, specOf, Modifier.fillMaxSize()) {
                                        Page(it, SceneKey.HelpAbout)
                                    }
                                } else if (page == 0) Page(page = 0) else Page(page = 1)
                                if (pageModal) CapsuleDialog(
                                    onDismissRequest = {},
                                    title = "Modal",
                                    message = null,
                                    confirm = null,
                                    dismiss = null,
                                )
                            }
                        }
                    }
                }
            }
        }
        frame()
    }

    @Composable
    private fun Page(page: Int, sceneKey: Any = Key) {
        val settled = rememberCompositionSettled()
        val atTarget = page == 1
        val text = if (atTarget) pageText else "Camera"
        val endpoint = rememberSceneTitleEndpoint(sceneKey, text, enabled = atTarget || pageSourceEnabled)
        Box(Modifier.fillMaxSize()) {
            Text(
                text = text,
                modifier = Modifier.offset(if (atTarget) 40.dp else 24.dp, if (atTarget) 40.dp else 180.dp)
                    .width(if (atTarget) pageTitleWidth else 150.dp)
                    .onGloballyPositioned { pageTitleBounds[page] = Rect(it.positionInRoot(), it.size.toSize()) }
                    .sceneTitleEndpoint(endpoint),
                color = Color.Red,
                style = if (atTarget) AlphaType.Title else AlphaType.Label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { endpoint?.onTextLayout?.invoke(it) },
            )
            MotionEnter(settled, Modifier.offset(24.dp, 300.dp)) {
                Box(Modifier.size(24.dp).background(Color.Cyan).testTag("page_body"))
            }
        }
    }

    private fun assertRectEquals(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left, 1f)
        assertEquals(expected.top, actual.top, 1f)
        assertEquals(expected.right, actual.right, 1f)
        assertEquals(expected.bottom, actual.bottom, 1f)
    }

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val window = LocalWindowInfo.current
            val controlledWindow = remember(window) {
                object : androidx.compose.ui.platform.WindowInfo by window {
                    override val isWindowFocused: Boolean get() = focused
                }
            }
            CompositionLocalProvider(
                LocalWindowInfo provides controlledWindow,
                LocalBackdropClock provides backdrop,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    ProvideAlphaMotion(visible = true, platformScale = 1f) {
                        if (mounted) Box(Modifier.size(320.dp, viewportHeight).testTag("scene_fixture")) {
                            GlassBackground(contentIsBackdropSource = false) {
                                val sceneHost = checkNotNull(LocalSceneTransitionHost.current)
                                SideEffect { host = sceneHost }
                                GlassBackground(contentIsBackdropSource = false) {
                                    val nestedScene = checkNotNull(LocalSceneTransitionHost.current)
                                    SideEffect { nestedHost = nestedScene }
                                    if (!target || !omitTarget) androidx.compose.runtime.key(target) {
                                        if (shell) Shell() else {
                                            if (applyFallback && target) {
                                                Box(Modifier.fillMaxSize().sceneFallbackMotion(Key)) {
                                                    Marker(x = 200, y = 300)
                                                    Title()
                                                    Body()
                                                }
                                            } else if (persistentForwardRoot && !target) {
                                                Box(Modifier.fillMaxSize().sceneFallbackMotion(Key, returning = false)) {
                                                    Box(Modifier.absoluteOffset(40.dp, 300.dp).size(14.dp)
                                                        .background(Color.Magenta))
                                                    Title()
                                                    Body()
                                                }
                                            } else {
                                                Title()
                                                Body()
                                            }
                                        }
                                    }
                                    if (modal) CapsuleDialog(
                                        onDismissRequest = {},
                                        title = "Modal",
                                        message = null,
                                        confirm = null,
                                        dismiss = null,
                                    )
                                    if (scaffold) GlassPageScaffold("Scaffold", onBackClick = {}) {
                                        if (notice) GlassOverlay(checkNotNull(LocalGlassOverlayHost.current), modal = false) {
                                            Box(Modifier.fillMaxSize().background(Color.Yellow))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        frame()
    }

    @Composable
    private fun Title() {
        val atTarget = target
        val text = if (atTarget) label else "Camera"
        val endpoint = rememberSceneTitleEndpoint(Key, text, enabled = !atTarget || targetEnabled)
        val width = if (atTarget && clipTitle) 28.dp else 110.dp
        Text(
            text = text,
            modifier = Modifier.offset(if (atTarget) 100.dp else 32.dp, if (atTarget) 56.dp else 148.dp)
                .width(width)
                .onGloballyPositioned { titleBounds[atTarget] = Rect(it.positionInRoot(), it.size.toSize()) }
                .sceneTitleEndpoint(endpoint.takeIf { titleModifierAttached }),
            color = Color.Red,
            style = if (atTarget) AlphaType.Title else AlphaType.Label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (atTarget && delayTextLayout) releaseTextLayout = { endpoint?.onTextLayout?.invoke(result) }
                else endpoint?.onTextLayout?.invoke(result)
            },
        )
    }

    /** A 14 px magenta block at ([x], [y]) from the top-left corner, whatever the layout direction. */
    @Composable
    private fun Marker(x: Int, y: Int) {
        Box(
            Modifier.fillMaxSize().layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints())
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            },
        ) {
            Box(Modifier.size(14.dp).background(Color.Magenta))
        }
    }

    @Composable
    private fun Body() {
        Box(
            Modifier.absoluteOffset(240.dp, 294.dp).size(28.dp, 20.dp)
                .sceneBodySettle(Key, entering = target)
                .background(Color.Green)
                .clickable { clicks++ }
                .testTag("body"),
        )
    }

    @Composable
    private fun Shell() {
        val atTarget = target
        val sceneHost = checkNotNull(LocalSceneTransitionHost.current)
        val shape = if (atTarget) RoundedCornerShape(28.dp) else RoundedCornerShape(percent = 50)
        val top = when {
            longShellTravel && atTarget -> 30.dp
            longShellTravel -> 380.dp
            atTarget -> 76.dp
            else -> 240.dp
        }
        Box(
            Modifier.absoluteOffset(70.dp, top)
                .size(if (atTarget && wideShell) 161.dp else 100.dp, if (atTarget) targetHeight else 40.dp)
                .then(if (atTarget && !targetShellEndpoint) Modifier else Modifier.sceneShellEndpoint(Key, shape, primary = !atTarget))
                .drawBehind { if (!sceneHost.hidesShell(Key)) drawRect(Color.Yellow) },
        ) {
            if (atTarget) Box(
                Modifier.absoluteOffset(70.dp, 24.dp).size(12.dp)
                    .sceneShellContent(Key)
                    .background(Color.Green)
                    .clickable { clicks++ }
                    .testTag("shell_content"),
            )
        }
    }

    private fun open() = change {
        if (shell) host.captureShell(Key) else host.captureTitle(Key)
        target = true
    }

    private fun close() = change {
        if (shell) host.captureShell(Key, returning = true) else host.captureTitle(Key, returning = true)
        target = false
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

    private fun assertIdle() = compose.runOnIdle {
        assertNull(host.active.value)
        assertNull(host.pending.value)
        assertFalse(backdrop.playback.value.locked)
    }

    private fun assertInterruptionLogs(stage: String, rejection: String) {
        val messages = ShadowLog.getLogsForTag("AlphaScene").map { it.msg }
        assertEquals(2, messages.size)
        assertTrue(messages[0].startsWith("phase=cancel stage=$stage "))
        assertTrue(messages[0].endsWith("reason=interrupted by new capture"))
        assertTrue(messages[1].startsWith("phase=capture "))
        assertTrue(messages[1].endsWith("reason=$rejection"))
    }

    private fun assertLocked() = compose.runOnIdle { assertTrue(backdrop.playback.value.locked) }
    private fun assertLocks(vararg expected: Boolean) = compose.runOnIdle {
        assertEquals(expected.toList(), lockChanges)
    }

    private fun pixels(): PixelMap = slot.captureToImage().toPixelMap()

    private fun redPixels(): Rect {
        val pixels = pixels()
        var left = pixels.width
        var top = pixels.height
        var right = -1
        var bottom = -1
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val p = pixels[x, y]
            if (p.red > 0.9f && p.green < 0.1f && p.blue < 0.1f) {
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x)
                bottom = maxOf(bottom, y)
            }
        }
        assertTrue("No title glyphs drawn", right >= left)
        return Rect(Offset(left.toFloat(), top.toFloat()), Offset(right.toFloat(), bottom.toFloat()))
    }

    private fun redGlyphCount(): Int {
        val pixels = pixels()
        return (0 until pixels.height).sumOf { y ->
            (0 until pixels.width).count { x ->
                val color = pixels[x, y]
                color.red > 0.9f && color.green < 0.1f && color.blue < 0.1f
            }
        }
    }

    private fun isYellow(pixel: Color) = pixel.red > 0.9f && pixel.green > 0.9f && pixel.blue < 0.1f

    private fun reddishCount(): Int {
        val pixels = pixels()
        return (0 until pixels.height).sumOf { y ->
            (0 until pixels.width).count { x ->
                val color = pixels[x, y]
                color.red > 0.3f && color.red - color.green > 0.3f && color.red - color.blue > 0.3f
            }
        }
    }

    /** Bounds of the 14 px magenta marker, faded or not; null while nothing of it shows. */
    private fun magentaBounds(): Rect? {
        val pixels = pixels()
        var left = pixels.width
        var top = pixels.height
        var right = -1
        var bottom = -1
        for (y in 270 until 350) for (x in 160 until 260) {
            val p = pixels[x, y]
            if (p.red - p.green > 0.25f && p.blue - p.green > 0.25f) {
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x)
                bottom = maxOf(bottom, y)
            }
        }
        return if (right >= left) Rect(Offset(left.toFloat(), top.toFloat()), Offset(right.toFloat(), bottom.toFloat())) else null
    }

    /** Advances frame by frame to the first draw in which the fading marker shows. */
    private fun awaitMarker(): Rect {
        var bounds: Rect? = null
        var frames = 0
        while (bounds == null && frames < 16) {
            frame()
            frames++
            bounds = magentaBounds()
        }
        return checkNotNull(bounds) { "the marker stays invisible" }
    }

    /** Runs a title request whose target never lands into its fallback: marker mid-way, then at rest. */
    private fun enterWithFallback(rtl: Boolean, motion: FallbackMotion): Pair<Rect, Rect> {
        this.rtl = rtl
        applyFallback = true
        show()
        change {
            host.captureTitle(Key, fallback = motion, pendingWindowMs = 64)
            delayTextLayout = true
            target = true
        }
        val middle = awaitMarker()
        advance(256)
        return middle to checkNotNull(magentaBounds()) { "the marker is missing at rest" }
    }

    private companion object {
        const val Key = "camera-1"
    }
}
