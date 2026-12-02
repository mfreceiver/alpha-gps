package com.sasch.cameragps.sharednew.ui.components.glass

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.BackdropRibbon
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.DarkAlphaColors
import com.sasch.cameragps.sharednew.ui.theme.LightAlphaColors
import kotlin.math.abs
import org.junit.Assert.assertEquals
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
class BackdropMasterComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun lightPortraitMatchesMaster() = assertMaster(LightAlphaColors, 390, 844, "light-portrait")

    @Test
    fun darkPortraitMatchesMaster() = assertMaster(DarkAlphaColors, 390, 844, "dark-portrait")

    @Test
    @Config(qualifiers = "w844dp-h390dp-land-mdpi")
    fun lightLandscapeMatchesMaster() = assertMaster(LightAlphaColors, 844, 390, "light-landscape")

    @Test
    @Config(qualifiers = "w844dp-h390dp-land-mdpi")
    fun darkLandscapeMatchesMaster() = assertMaster(DarkAlphaColors, 844, 390, "dark-landscape")

    private val rgbaShifts = intArrayOf(16, 8, 0, 24)

    private fun assertMaster(colors: AlphaColors, width: Int, height: Int, name: String) {
        compose.setContent {
            CameraGpsTheme(darkTheme = colors.isDark) {
                GlassBackground(
                    modifier = Modifier.size(width.dp, height.dp).testTag("g0"),
                    contentIsBackdropSource = false,
                ) {}
            }
        }

        val rendered = compose.onNodeWithTag("g0").captureToImage().asAndroidBitmap()
        val path = "/backdrop/background-$name.png"
        val master = checkNotNull(javaClass.getResourceAsStream(path)) { "Missing resource $path" }
            .use { checkNotNull(BitmapFactory.decodeStream(it)) { "Invalid image $path" } }
        for (image in listOf(rendered, master)) {
            assertEquals("$name width", width, image.width)
            assertEquals("$name height", height, image.height)
        }

        val actual = rendered.readPixels()
        val reference = master.readPixels()
        val totals = LongArray(rgbaShifts.size)
        var outliers = 0
        for (i in actual.indices) {
            var worst = 0
            for (c in rgbaShifts.indices) {
                val diff = channelDifference(actual[i], reference[i], rgbaShifts[c])
                totals[c] += diff.toLong()
                worst = maxOf(worst, diff)
            }
            if (worst > 16) outliers++
        }
        val means = totals.map { it.toDouble() / actual.size }
        val outlierPercent = 100.0 * outliers / actual.size
        val report = "G0 master $name mean(R,G,B,A)=$means over16=$outlierPercent% ($outliers pixels)"
        println(report)
        assertTrue(report, means.all { it <= 1.5 })
        assertTrue(report, outlierPercent <= 0.5)

        assertPointSamples(actual, reference, colors, width, height, name)
    }

    private fun assertPointSamples(
        rendered: IntArray,
        reference: IntArray,
        colors: AlphaColors,
        width: Int,
        height: Int,
        name: String,
    ) {
        val sampledRibbons = mutableSetOf<BackdropRibbon>()
        var sampleCount = 0
        var outsideCount = 0
        var maxDifference = 0
        val w = width.toFloat()
        val h = height.toFloat()
        for (y in 1 until height - 1 step 8) {
            for (x in 1 until width - 1 step 8) {
                val index = y * width + x
                // Use flat 3 × 3 patches of the master to avoid antialiased ribbon edges.
                val flat = (-1..1).all { dy ->
                    (-1..1).all { dx -> reference[index + dy * width + dx] == reference[index] }
                }
                if (!flat) continue
                val px = x + 0.5f
                val py = y + 0.5f
                val sample = backdropColorAt(colors, px, py, w, h).toArgb()
                val diff = rgbaShifts.maxOf { channelDifference(rendered[index], sample, it) }
                assertTrue("$name sample ($px, $py) differs by $diff", diff <= 3)
                val ribbons = colors.ribbons.filter { ribbonColorAt(it, px, py, w, h) != null }
                sampledRibbons.addAll(ribbons)
                if (ribbons.isEmpty()) outsideCount++
                maxDifference = maxOf(maxDifference, diff)
                sampleCount++
            }
        }
        println("G0 samples $name count=$sampleCount maxChannelDifference=$maxDifference")
        assertTrue("$name needs multiple stable samples outside the ribbons", outsideCount >= 10)
        assertEquals("$name must sample every ribbon", colors.ribbons.toSet(), sampledRibbons)
    }

    private fun Bitmap.readPixels(): IntArray = IntArray(width * height).also {
        getPixels(it, 0, width, 0, 0, width, height)
    }

    private fun channelDifference(a: Int, b: Int, shift: Int): Int =
        abs((a ushr shift and 0xff) - (b ushr shift and 0xff))
}
