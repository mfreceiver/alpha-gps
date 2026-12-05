package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NavigationSlideComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun pushLtr() = verifySlide(LayoutDirection.Ltr, returning = false)
    @Test fun popLtr() = verifySlide(LayoutDirection.Ltr, returning = true)
    @Test fun pushRtl() = verifySlide(LayoutDirection.Rtl, returning = false)
    @Test fun popRtl() = verifySlide(LayoutDirection.Rtl, returning = true)

    private fun verifySlide(direction: LayoutDirection, returning: Boolean) {
        val blueOnTop = mutableStateOf(returning)
        val ltr = direction == LayoutDirection.Ltr
        val end = if (ltr) 1 else -1
        val underlaySizes = mutableListOf<IntSize>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.size(240.dp, 80.dp).background(Color.Green).testTag("slide")) {
                    AnimatedContent(
                        targetState = blueOnTop.value,
                        transitionSpec = {
                            navigationSlide(end, returning).apply {
                                // Match NavDisplay's stack order and disabled size transform.
                                targetContentZIndex = if (targetState) 1f else 0f
                            }.using(null)
                        },
                    ) { blue ->
                        if (blue) {
                            Box(Modifier.fillMaxSize().background(Color.Blue.copy(alpha = 0.5f)))
                        } else {
                            val coverage = transition.animateNavigationSlideCoverage(returning)
                            Box(Modifier.fillMaxSize().clipNavigationUnderlay(coverage, end)) {
                                Box(Modifier.fillMaxSize().background(Color.Red).onGloballyPositioned {
                                    underlaySizes += it.size
                                })
                            }
                        }
                    }
                }
            }
        }

        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        if (!returning) assertUnderlaySize(underlaySizes)
        compose.runOnIdle {
            blueOnTop.value = !returning
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        repeat(2) {
            compose.mainClock.advanceTimeBy(48)
            val row = pixels(ltr)
            assertUnderlaySize(underlaySizes)
            val seam = row.indexOfFirst { it.blue > 0.4f }
            assertTrue("Expected both pages in the frame, seam=$seam", seam in 3 until row.size - 3)
            assertTrue("Uncovered columns must be pure red", row.take(seam - 2).all { it == Color.Red })
            assertTrue("Covered columns must have blue and no red", row.drop(seam + 2).all(::isBlueOnGreen))
        }

        compose.mainClock.advanceTimeBy(320)
        val finalRow = pixels(ltr)
        assertUnderlaySize(underlaySizes)
        assertEquals(240, finalRow.size)
        assertTrue("The final page must fill the viewport", finalRow.all {
            if (returning) it == Color.Red else isBlueOnGreen(it)
        })
    }

    private fun assertUnderlaySize(sizes: List<IntSize>) = compose.runOnIdle {
        assertTrue("The underlay should be laid out", sizes.isNotEmpty())
        assertEquals(setOf(IntSize(240, 80)), sizes.toSet())
    }

    private fun pixels(ltr: Boolean): List<Color> {
        val image = compose.onNodeWithTag("slide").captureToImage().toPixelMap()
        return List(image.width) { x -> image[if (ltr) x else image.width - 1 - x, image.height / 2] }
    }

    private fun isBlueOnGreen(color: Color): Boolean =
        color.red == 0f && color.blue in 0.49f..0.51f && color.green in 0.49f..0.51f

    @Test
    fun slideBoxLtrPushAndPopClipUnderlayAndLockBackdrop() = verifySlideBox(LayoutDirection.Ltr)

    @Test
    fun slideBoxRtlPushAndPopClipUnderlayAndLockBackdrop() = verifySlideBox(LayoutDirection.Rtl)

    @Test
    fun slideBoxInstantSnapsMidFlightAndUnlocksBackdrop() {
        val durationScale = object : MotionDurationScale {
            override var scaleFactor by mutableFloatStateOf(1f)
        }
        val lockChanges = mutableListOf<Boolean>()
        val backdrop = BackdropClock(onPlaybackChange = { lockChanges += it.locked })
        var step by mutableStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalBackdropClock provides backdrop) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    Box(Modifier.size(240.dp, 80.dp)) {
                        NavigationSlideBox(
                            state = step,
                            directionOf = { from, to ->
                                when {
                                    to == 2 -> NavigationSlideDirection.Instant
                                    to > from -> NavigationSlideDirection.Push
                                    else -> NavigationSlideDirection.Pop
                                }
                            },
                        ) { route ->
                            Box(Modifier.fillMaxSize()) { Text("route-$route") }
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.runOnIdle {
            step = 1
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(48)
        compose.runOnIdle { assertTrue(backdrop.playback.value.locked) }

        compose.runOnIdle {
            step = 2
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("route-2").assertExists()
        compose.onNodeWithText("route-0").assertDoesNotExist()
        compose.onNodeWithText("route-1").assertDoesNotExist()
        compose.runOnIdle { assertFalse(backdrop.playback.value.locked) }
        assertTrue(durationScale.scaleFactor == 1f)
    }

    @Test
    fun slideBoxBackDuringPopReachesOnlyActiveBranch() {
        var detail by mutableStateOf(true)
        val calls = mutableListOf<String>()
        val input = DirectNavigationEventInput()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                val owner = LocalNavigationEventDispatcherOwner.current!!
                androidx.compose.runtime.DisposableEffect(owner) {
                    owner.navigationEventDispatcher.addInput(input)
                    onDispose { owner.navigationEventDispatcher.removeInput(input) }
                }
                NavigationSlideBox(
                    state = detail,
                    directionOf = { from, to ->
                        when {
                            from == to -> NavigationSlideDirection.Instant
                            to -> NavigationSlideDirection.Push
                            else -> NavigationSlideDirection.Pop
                        }
                    },
                ) { isDetail ->
                    NavigationBackHandler(
                        state = rememberNavigationEventState(NavigationEventInfo.None),
                        isBackEnabled = true,
                        onBackCompleted = { calls += if (isDetail) "detail" else "list" },
                    )
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.runOnIdle {
            detail = false
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(Pace.Medium.ms / 2L)
        compose.runOnIdle {
            input.backCompleted()
            assertEquals(listOf("list"), calls)
        }
    }

    private fun verifySlideBox(direction: LayoutDirection) {
        val ltr = direction == LayoutDirection.Ltr
        var blueOnTop by mutableStateOf(false)
        val underlaySizes = mutableListOf<IntSize>()
        val lockChanges = mutableListOf<Boolean>()
        val backdrop = BackdropClock(onPlaybackChange = { lockChanges += it.locked })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides direction,
                LocalBackdropClock provides backdrop,
            ) {
                ProvideAlphaMotion(visible = true, platformScale = 1f) {
                    Box(Modifier.size(240.dp, 80.dp).background(Color.Green).testTag("slideBox")) {
                        NavigationSlideBox(
                            state = blueOnTop,
                            directionOf = { from, to ->
                                when {
                                    from == to -> NavigationSlideDirection.Instant
                                    to -> NavigationSlideDirection.Push
                                    else -> NavigationSlideDirection.Pop
                                }
                            },
                        ) { blue ->
                            if (blue) {
                                Box(Modifier.fillMaxSize().background(Color.Blue.copy(alpha = 0.5f)))
                            } else {
                                Box(
                                    Modifier.fillMaxSize().background(Color.Red).onGloballyPositioned {
                                        underlaySizes += it.size
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertUnderlaySize(underlaySizes)

        compose.runOnIdle {
            blueOnTop = true
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        repeat(2) {
            compose.mainClock.advanceTimeBy(48)
            val image = compose.onNodeWithTag("slideBox").captureToImage().toPixelMap()
            val row = List(image.width) { x -> image[if (ltr) x else image.width - 1 - x, image.height / 2] }
            assertUnderlaySize(underlaySizes)
            val seam = row.indexOfFirst { it.blue > 0.4f }
            assertTrue("Expected both pages in Push frame, seam=$seam", seam in 3 until row.size - 3)
            assertTrue("Uncovered columns must be pure red", row.take(seam - 2).all { it == Color.Red })
            assertTrue("Covered columns must have blue and no red", row.drop(seam + 2).all(::isBlueOnGreen))
            assertTrue(backdrop.playback.value.locked)
        }
        compose.mainClock.advanceTimeBy(Pace.Long.ms.toLong())
        compose.runOnIdle { assertFalse(backdrop.playback.value.locked) }

        compose.runOnIdle {
            blueOnTop = false
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        repeat(2) {
            compose.mainClock.advanceTimeBy(48)
            val image = compose.onNodeWithTag("slideBox").captureToImage().toPixelMap()
            val row = List(image.width) { x -> image[if (ltr) x else image.width - 1 - x, image.height / 2] }
            assertUnderlaySize(underlaySizes)
            val seam = row.indexOfFirst { it.blue > 0.4f }
            assertTrue("Expected both pages in Pop frame, seam=$seam", seam in 3 until row.size - 3)
            assertTrue("Uncovered columns must be pure red", row.take(seam - 2).all { it == Color.Red })
            assertTrue("Covered columns must have blue and no red", row.drop(seam + 2).all(::isBlueOnGreen))
            assertTrue(backdrop.playback.value.locked)
        }
        compose.mainClock.advanceTimeBy(Pace.Medium.ms.toLong())
        compose.runOnIdle {
            assertFalse(backdrop.playback.value.locked)
            assertEquals(listOf(true, false, true, false), lockChanges)
        }
    }
}
