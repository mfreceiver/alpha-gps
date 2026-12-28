package com.sasch.cameragps.sharednew.ui.remote

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.sasch.cameragps.sharednew.remote.wifi.CameraPropertiesState
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingProperty
import com.sasch.cameragps.sharednew.remote.wifi.CameraShootingPropertyKey
import com.sasch.cameragps.sharednew.remote.wifi.WifiLiveViewFrame
import com.sasch.cameragps.sharednew.remote.wifi.WifiPreviewStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBottomSheet
import com.sasch.cameragps.sharednew.ui.components.glass.GlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.glass.OverlayPhase
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideBackdropMotion
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

    private val frame = mutableStateOf<WifiLiveViewFrame?>(null)
    private var state by mutableStateOf(
        WifiRemoteState(
            phase = WifiRemotePhase.Ready,
            purpose = WifiSessionPurpose.RemoteControl,
            cameraName = "Camera",
            supportsLiveView = true,
            hasLiveView = true,
            preview = WifiPreviewStatus.Streaming,
            canCaptureStill = true,
        ),
    )
    private lateinit var host: GlassOverlayHost
    private var viewerBackground = Color.Unspecified
    private var sheetFill = Color.Unspecified
    private var closes = 0

    @Test
    fun readyShowsTheFrameAtItsFinalBoundsWhileChromeEnters() {
        var ready by mutableStateOf(false)
        frame.value = solidFrame(Color.White, width = 400, height = 750)
        show {
            val settled = rememberCompositionSettled()
            if (ready) LiveView(settled)
        }
        commit { ready = true }
        val initialBounds = viewfinder().bounds()
        shutter().assertExists()
        val starting = dockPixel()
        assertEquals(viewerBackground.toArgb(), starting.toArgb())

        compose.mainClock.advanceTimeBy(96)
        val middle = dockPixel()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() - 96L)
        compose.mainClock.advanceTimeByFrame()
        val settled = dockPixel()
        assertTrue(starting.red < middle.red && middle.red < settled.red)
        assertEquals(initialBounds, viewfinder().bounds())
        compose.mainClock.advanceTimeBy(64)
        assertEquals(settled, dockPixel())
    }

    @Test
    fun readyWithZeroScaleShowsChromeOnTheFirstFrame() {
        durationScale.scaleFactor = 0f
        var ready by mutableStateOf(false)
        frame.value = solidFrame(Color.White, width = 400, height = 750)
        show {
            val settled = rememberCompositionSettled()
            if (ready) LiveView(settled)
        }
        commit { ready = true }
        val firstPixel = dockPixel()
        assertNotEquals(viewerBackground.toArgb(), firstPixel.toArgb())
        shutter().assertExists()
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        assertEquals(firstPixel, dockPixel())
    }

    @Test
    fun viewerChromeUsesSolidFillAboveInstantFrameReplacementsEvenInBlurMode() {
        frame.value = solidFrame(Color.Black)
        show(mode = GlassRenderMode.Blur) { LiveView() }
        val frameBounds = viewfinder().bounds()
        val back = compose.onNodeWithContentDescription("Back").bounds()
        val x = (back.center.x + back.width / 3f).toInt()
        val y = back.center.y.toInt()

        commit { frame.value = solidFrame(Color.Black, frameBounds.width.toInt(), frameBounds.height.toInt()) }
        val blackFrame = pixel(x, y)
        assertEquals(Color.Black.toArgb(), pixel(x, y + back.height.toInt()).toArgb())

        commit { frame.value = solidFrame(Color.White, frameBounds.width.toInt(), frameBounds.height.toInt()) }
        val whiteFrame = pixel(x, y)
        assertTrue(pixel(x, y + back.height.toInt()).red > 0.98f)
        assertTrue("The GV fallback transmits only a small fraction of the frame", abs(whiteFrame.red - blackFrame.red) < 0.08f)
        assertTrue("The button retains its dark GV fill", whiteFrame.red < 0.2f)
        assertEquals(frameBounds, viewfinder().bounds())
    }

    @Test
    fun moreSettingsKeepsAnOpaqueMovingShellAndReturnsFocusAfterTheLastFrame() {
        frame.value = solidFrame(Color.White)
        val clock = BackdropClock().apply {
            setForeground(true)
            setFocused(true)
        }
        val back = object : NavigationEventInput() {
            fun complete() = dispatchOnBackCompleted()
        }
        show {
            val dispatcher = checkNotNull(LocalNavigationEventDispatcherOwner.current).navigationEventDispatcher
            DisposableEffect(dispatcher) {
                dispatcher.addInput(back)
                onDispose { dispatcher.removeInput(back) }
            }
            ProvideBackdropMotion(clock) { LiveView() }
        }
        val opener = compose.onNodeWithContentDescription("More camera settings")
        opener.requestFocus().assertIsFocused()
        opener.performClick()
        compose.mainClock.advanceTimeByFrame()
        val entry = compose.runOnIdle { host.entries.single() }
        startTransition()
        assertEquals(0f, compose.runOnIdle { entry.motion.progress })
        compose.mainClock.advanceTimeBy(MotionTokens.LongMs.toLong())
        assertEquals(1f, compose.runOnIdle { entry.motion.progress })
        assertTrue("more_settings" in clock.playback.value.pausedBy)
        compose.onNodeWithText("No readable shooting parameters.").assertExists()

        val shell = compose.runOnIdle { checkNotNull(entry.shell) }
        val x = shell.bounds.center.x
        val bottom = shell.bounds.bottom - 3
        val upper = shell.bounds.top + shell.bounds.height / 8
        assertEquals(sheetFill.toArgb(), pixel(x, bottom).toArgb())
        val phase = clock.phase.value
        compose.onNodeWithContentDescription("Close").performClick()
        compose.mainClock.advanceTimeByFrame()
        startTransition()
        compose.onNodeWithText("No readable shooting parameters.").assertDoesNotExist()
        opener.assertDoesNotExist()

        compose.mainClock.advanceTimeBy(96)
        compose.runOnIdle {
            back.complete()
            assertEquals(1, closes)
            assertEquals(OverlayPhase.Exiting, entry.phase)
            assertTrue(entry.motion.progress > 0f && entry.motion.progress < 0.875f)
        }
        assertEquals(sheetFill.toArgb(), pixel(x, bottom).toArgb())
        assertNotEquals(sheetFill.toArgb(), pixel(x, upper).toArgb())
        assertEquals(phase, clock.phase.value, 0.0)
        assertTrue("live_view" in clock.playback.value.pausedBy)
        // D4: the panel's pause reason covers its exit window and releases only when the entry
        // is removed from the host.
        assertTrue("more_settings" in clock.playback.value.pausedBy)

        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() - 96L)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertTrue(host.entries.isEmpty())
            assertNull(entry.shellFill)
            assertFalse("more_settings" in clock.playback.value.pausedBy)
        }
        opener.assertIsFocused()
    }

    @Test
    fun defaultTallSheetStillFadesItsGlassShellOnExit() {
        var open by mutableStateOf(false)
        show {
            Box(Modifier.fillMaxSize().background(Color.White))
            GlassBottomSheet(visible = open, onDismissRequest = { open = false }, title = "Glass panel") {
                Box(Modifier.height(160.dp))
                Text("Glass content", style = AlphaType.Body)
            }
        }
        commit { open = true }
        startTransition()
        compose.mainClock.advanceTimeBy(MotionTokens.LongMs.toLong())
        val entry = compose.runOnIdle { host.entries.single() }
        assertNull(entry.shellFill)
        val bounds = compose.runOnIdle { checkNotNull(entry.shell).bounds }
        val x = bounds.center.x
        val y = bounds.bottom - 8

        commit { open = false }
        startTransition()
        val initial = pixel(x, y)
        compose.mainClock.advanceTimeBy(96)
        compose.onNodeWithText("Glass content").assertDoesNotExist()
        val middle = pixel(x, y)
        assertTrue("The glass shell fades against the light background", middle.red > initial.red + 0.08f)
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong() - 96L)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertTrue(host.entries.isEmpty()) }
        assertEquals(Color.White.toArgb(), pixel(x, y).toArgb())
    }

    @Test
    fun recordingAndFocusAppearInSlotsWithoutMovingTheShutter() {
        show { LiveView() }
        val bounds = shutter().bounds()

        commit { state = state.copy(canRecordMovie = true) }
        compose.onNodeWithText("REC").assertExists()
        assertEquals(bounds, shutter().bounds())
        commit { state = state.copy(canFocus = true) }
        compose.onNodeWithText("AF").assertExists()
        assertEquals(bounds, shutter().bounds())
        compose.mainClock.advanceTimeBy(MotionTokens.MediumMs.toLong())
        assertEquals(bounds, shutter().bounds())

        commit { state = state.copy(canRecordMovie = false, canFocus = false) }
        compose.onNodeWithText("REC").assertDoesNotExist()
        compose.onNodeWithText("AF").assertDoesNotExist()
        assertEquals(bounds, shutter().bounds())
    }

    @Test
    fun exposureValueAndWriteIndicatorKeepTheSameCellBounds() {
        val iso = CameraShootingProperty(CameraShootingPropertyKey.Iso, 6, 100L, "ISO 100", writable = true)
        var properties by mutableStateOf(CameraPropertiesState(properties = listOf(iso)))
        show { RemoteExposureBar(properties, activeDialKey = iso.key, onSelectKey = {}) }
        val cell = compose.onNode(hasClickAction() and hasText("ISO"))
        val spinner = compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
            useUnmergedTree = true,
        )
        val bounds = cell.bounds()

        commit { properties = properties.copy(writingKey = iso.key) }
        spinner.assertExists()
        compose.onNodeWithText("100").assertDoesNotExist()
        assertEquals(bounds, cell.bounds())
        compose.mainClock.advanceTimeBy(64)
        assertEquals(bounds, cell.bounds())

        commit { properties = properties.copy(writingKey = null, properties = listOf(iso.copy(rawValue = 200L))) }
        spinner.assertDoesNotExist()
        compose.onNodeWithText("200").assertExists()
        assertEquals(bounds, cell.bounds())
        compose.mainClock.advanceTimeBy(MotionTokens.ShortMs.toLong())
        assertEquals(bounds, cell.bounds())
    }

    @Composable
    private fun LiveView(settled: Boolean = false) {
        RemoteLiveView(
            state, frame, onBack = {}, onShutter = {}, onRetryLiveView = {},
            onFocus = {}, onToggleMovie = {}, onClearWriteStatus = { closes++ }, settled = settled,
        )
    }

    private fun show(mode: GlassRenderMode = GlassRenderMode.Solid, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            DisposableEffect(inputMode) {
                inputMode.requestInputMode(InputMode.Keyboard)
                onDispose {}
            }
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = true, glassRenderMode = mode) {
                    GlassBackground(Modifier.testTag("window"), contentIsBackdropSource = false) {
                        host = checkNotNull(LocalGlassOverlayHost.current)
                        viewerBackground = AlphaTheme.colors.viewerBackground
                        sheetFill = AlphaTheme.colors.viewerSheet
                        content()
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun commit(change: () -> Unit) {
        compose.runOnIdle {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun startTransition() {
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun dockPixel(): Color {
        val window = compose.onNodeWithTag("window").captureToImage().toPixelMap()
        return window[window.width / 10, window.height - 44]
    }

    private fun pixel(x: Int, y: Int): Color =
        compose.onNodeWithTag("window").captureToImage().toPixelMap()[x, y]

    private fun shutter() = compose.onNodeWithContentDescription("Shutter")
    private fun viewfinder() = compose.onNodeWithContentDescription("Live view")
    private fun SemanticsNodeInteraction.bounds(): Rect = fetchSemanticsNode().boundsInRoot

    private fun solidFrame(color: Color, width: Int = 32, height: Int = 32) = WifiLiveViewFrame(
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color.toArgb()) }.asImageBitmap(),
    )
}
