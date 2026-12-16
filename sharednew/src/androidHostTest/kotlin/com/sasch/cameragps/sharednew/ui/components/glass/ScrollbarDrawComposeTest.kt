package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.verticalScrollbar
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h480dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScrollbarDrawComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun verticalScrollbarDrawsThumbOnOverflowMovesOnScrollAndHidesWhenContentFits() {
        var contentHeight by mutableStateOf(360.dp)
        lateinit var scrollState: ScrollState
        lateinit var scope: CoroutineScope
        var expectedThumbColor = Color.Unspecified
        var sampleX = 0

        compose.setContent {
            CameraGpsTheme(darkTheme = false) {
                scrollState = rememberScrollState()
                scope = rememberCoroutineScope()
                val bgColor = AlphaTheme.colors.backdropBase
                expectedThumbColor = AlphaTheme.colors.textSecondary.copy(alpha = 0.5f).compositeOver(bgColor)
                val density = LocalDensity.current
                sampleX = with(density) { (120.dp - 3.5.dp).roundToPx() }
                Column(
                    Modifier
                        .size(120.dp, 120.dp)
                        .background(bgColor)
                        .verticalScrollbar(scrollState.scrollIndicatorState)
                        .verticalScroll(scrollState)
                        .testTag("scrollbar_target"),
                ) {
                    Box(Modifier.fillMaxWidth().height(contentHeight).background(bgColor))
                }
            }
        }
        compose.waitForIdle()

        fun thumbYs(): List<Int> {
            val pixels = compose.onNodeWithTag("scrollbar_target").captureToImage()
            val map = IntArray(pixels.width * pixels.height)
            pixels.readPixels(map)
            val ys = mutableListOf<Int>()
            for (y in 0 until pixels.height) {
                val c = Color(map[y * pixels.width + sampleX])
                val closeToExpected =
                    abs(c.red - expectedThumbColor.red) < 0.06f &&
                        abs(c.green - expectedThumbColor.green) < 0.06f &&
                        abs(c.blue - expectedThumbColor.blue) < 0.06f
                if (closeToExpected) ys += y
            }
            return ys
        }

        // 1. Content overflows (360dp in 120dp viewport): thumb appears near the top.
        val initialYs = thumbYs()
        assertTrue("Expected scrollbar thumb pixels when content overflows (x=$sampleX)", initialYs.isNotEmpty())
        val initialTop = initialYs.first()
        val initialBottom = initialYs.last()
        assertTrue("Expected thumb near top before scroll: $initialTop..$initialBottom", initialTop < initialBottom)

        // 2. Scroll to bottom: thumb moves downward.
        compose.runOnIdle {
            scope.launch { scrollState.scrollTo(scrollState.maxValue) }
        }
        compose.waitForIdle()
        val scrolledYs = thumbYs()
        assertTrue("Expected scrollbar thumb pixels after scrolling", scrolledYs.isNotEmpty())
        assertTrue(
            "Expected thumb to move down on scroll: before=$initialTop after=${scrolledYs.first()}",
            scrolledYs.first() > initialTop,
        )

        // 3. Content fits (100dp in 120dp viewport): thumb disappears.
        compose.runOnIdle { contentHeight = 100.dp }
        compose.waitForIdle()
        val fittedYs = thumbYs()
        assertTrue(
            "Expected no scrollbar thumb pixels when content fits, found ${fittedYs.size}",
            fittedYs.isEmpty(),
        )
    }
}
