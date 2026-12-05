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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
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
}
