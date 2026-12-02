package com.sasch.cameragps.sharednew.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.battery_optimization_open_autostart
import cameragps.sharednew.generated.resources.battery_optimization_settings_description
import cameragps.sharednew.generated.resources.learn_more
import cameragps.sharednew.generated.resources.show_less
import cameragps.sharednew.generated.resources.step1_grant
import cameragps.sharednew.generated.resources.step2_title
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.help.SharedFaqRow
import com.sasch.cameragps.sharednew.ui.help.guideHighlightBorder
import com.sasch.cameragps.sharednew.ui.help.rememberGuideHighlight
import com.sasch.cameragps.sharednew.ui.permissions.SharedLocationPermissionContent
import com.sasch.cameragps.sharednew.ui.settings.SharedBatteryOptimizationCard
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.welcome.WelcomeDot
import kotlin.math.abs
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
class MiscMotionComposeTest {
    private val durationScale = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(1f)
    }

    @get:Rule val compose = createComposeRule(effectContext = durationScale)

    @Test
    fun welcomeDotWidthsChangeInsideFixedSlotsAndSnapAtZeroScale() {
        var selected by mutableIntStateOf(0)
        render {
            Row(Modifier.background(Color.White)) {
                repeat(3) { index -> WelcomeDot(selected == index, Modifier.testTag("dot$index")) }
            }
        }
        val slots = (0..2).map { bounds("dot$it") }
        val initialWidths = listOf(dotWidth(0), dotWidth(1), dotWidth(2))
        assertEquals(listOf(28, 8, 8), initialWidths)

        commit { selected = 1 }
        advance(MotionTokens.MediumMs / 2)
        assertTrue(dotWidth(0) in 9..27)
        assertTrue(dotWidth(1) in 9..27)
        assertEquals(slots, (0..2).map { bounds("dot$it") })

        advance(MotionTokens.MediumMs / 2 + 16)
        assertEquals(listOf(8, 28, 8), (0..2).map(::dotWidth))
        assertEquals(slots, (0..2).map { bounds("dot$it") })

        commit {
            durationScale.scaleFactor = 0f
            selected = 2
        }
        assertEquals(listOf(8, 8, 28), (0..2).map(::dotWidth))
        assertEquals(slots, (0..2).map { bounds("dot$it") })
    }

    @Test
    fun faqAnswerGetsFinalBoundsImmediatelyAndCollapseRemovesItsLink() {
        render {
            SharedFaqRow("Question", null, initiallyExpanded = true, Modifier.testTag("question")) {
                Box(Modifier.size(200.dp, 80.dp).background(Color.Red).testTag("answer")) {
                    Text(
                        text = buildAnnotatedString {
                            withLink(LinkAnnotation.Clickable("more") {}) { append("Read more") }
                        },
                        style = AlphaType.Body,
                    )
                }
            }
        }
        val question = compose.onNodeWithTag("question")
        val link = compose.onNode(
            hasClickAction() and hasAnyAncestor(hasTestTag("answer")),
            useUnmergedTree = true,
        )
        fun toggleQuestion() {
            val click = checkNotNull(question.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            commit { assertTrue(click()) }
        }
        question.performSemanticsAction(SemanticsActions.RequestFocus)
        question.assertIsFocused()
        advance(MotionTokens.MediumMs)
        val opaqueAnswer = centerPixel("answer")
        toggleQuestion()
        link.assertDoesNotExist()
        toggleQuestion()

        question.assertIsFocused()
        link.assertExists()
        compose.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"),
            useUnmergedTree = true,
        ).assertCountEquals(1)
        val answerBounds = bounds("answer")
        val questionBounds = bounds("question")
        assertEquals(80f, answerBounds.height)
        val firstPixel = centerPixel("answer")
        assertNotEquals(opaqueAnswer, firstPixel)
        advance(MotionTokens.MediumMs / 2)
        val midpoint = centerPixel("answer")
        assertNotEquals(firstPixel, midpoint)
        assertNotEquals(opaqueAnswer, midpoint)
        advance(MotionTokens.MediumMs / 2 + 16)

        assertEquals(opaqueAnswer, centerPixel("answer"))
        assertEquals(questionBounds, bounds("question"))
        assertEquals(answerBounds, bounds("answer"))

        toggleQuestion()
        link.assertDoesNotExist()
        compose.onNodeWithTag("answer", useUnmergedTree = true).assertDoesNotExist()
        question.assertIsFocused()
    }

    @Test
    fun troubleshootingOutlineFadesInAndOutAroundTheThreeSecondHighlight() {
        var topic by mutableStateOf<GuideTopic?>(null)
        render {
            val highlight = rememberGuideHighlight(topic)
            Box(
                Modifier.size(100.dp)
                    .background(Color.Black)
                    .guideHighlightBorder(highlight, Color.White)
                    .testTag("highlight"),
            )
        }
        assertEquals(0f, outlineLuma(), 0.01f)

        commit { topic = GuideTopic.LocationLink }
        assertEquals(0f, outlineLuma(), 0.01f)
        advance(MotionTokens.MediumMs / 2)
        assertTrue(outlineLuma() in 0.01f..0.99f)
        advance(MotionTokens.MediumMs / 2 + 16)
        assertEquals(1f, outlineLuma(), 0.01f)
        advance(2_700)
        assertEquals(1f, outlineLuma(), 0.01f)

        advance(200)
        assertTrue(outlineLuma() in 0.01f..0.99f)
        advance(MotionTokens.MediumMs)
        assertEquals(0f, outlineLuma(), 0.01f)
    }

    @Test
    fun batteryDetailsFadeInsideTheFinalCardHeight() {
        lateinit var learnMore: String
        lateinit var showLess: String
        lateinit var description: String
        var ink = Color.Unspecified
        render {
            learnMore = stringResource(Res.string.learn_more)
            showLess = stringResource(Res.string.show_less)
            description = stringResource(Res.string.battery_optimization_settings_description)
            ink = AlphaTheme.colors.textSecondary
            SharedBatteryOptimizationCard(
                shortDescription = AnnotatedString("Battery settings summary"),
                expandIcon = { ColorPainter(Color.Transparent) },
                onOpenOptimizationSettings = {},
                onOpenAutostart = null,
                onOpenAppSettings = {},
                modifier = Modifier.width(350.dp).testTag("battery"),
            )
        }
        val collapsed = bounds("battery")
        val details = compose.onNodeWithText(description, useUnmergedTree = true)
        val toggle = compose.onNodeWithText(learnMore)
        toggle.performSemanticsAction(SemanticsActions.RequestFocus)
        toggle.assertIsFocused()
        toggle.performClick()
        compose.mainClock.advanceTimeByFrame()

        val expanded = bounds("battery")
        assertTrue(expanded.height > collapsed.height)
        details.assertExists()
        assertEquals(0, opaquePixels(details.captureToImage().toPixelMap(), ink))
        compose.onNodeWithText(showLess).assertIsFocused()
        advance(MotionTokens.MediumMs + 16)
        assertTrue(opaquePixels(details.captureToImage().toPixelMap(), ink) > 0)
        assertEquals(expanded, bounds("battery"))

        compose.onNodeWithText(showLess).performClick()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(collapsed, bounds("battery"))
        details.assertDoesNotExist()
    }

    @Test
    fun unavailableAutostartActionDisappearsEvenDuringItsEntrance() {
        var available by mutableStateOf(false)
        lateinit var label: String
        render {
            label = stringResource(Res.string.battery_optimization_open_autostart)
            SharedBatteryOptimizationCard(
                shortDescription = AnnotatedString("Battery settings summary"),
                expandIcon = { ColorPainter(Color.Transparent) },
                onOpenOptimizationSettings = {},
                onOpenAutostart = if (available) ({}) else null,
                onOpenAppSettings = {},
                modifier = Modifier.width(350.dp).testTag("battery"),
            )
        }
        val action = compose.onNodeWithText(label)
        val initial = bounds("battery")
        commit { available = true }
        action.assertExists()
        assertTrue(bounds("battery").height > initial.height)
        commit { available = false }
        action.assertDoesNotExist()
        assertEquals(initial, bounds("battery"))
    }

    @Test
    fun foregroundGrantLaysOutTheBackgroundPermissionStepInOneFrame() {
        var foregroundGranted by mutableStateOf(false)
        lateinit var backgroundStep: String
        lateinit var grantForeground: String
        render {
            backgroundStep = stringResource(Res.string.step2_title)
            grantForeground = stringResource(Res.string.step1_grant)
            SharedLocationPermissionContent(
                foregroundGranted = foregroundGranted,
                backgroundGranted = false,
                denied = false,
                revokedDescriptions = if (foregroundGranted) emptyList() else listOf("Location"),
                onGrantForeground = { foregroundGranted = true },
                onGrantBackground = {},
                onOpenAppSettings = {},
                onContinueAnyway = {},
            ) {
                // A fixed sibling records the layout position below the entering step.
                Spacer(Modifier.size(1.dp).testTag("endOfSteps"))
            }
        }
        val step = compose.onNodeWithText(backgroundStep)
        step.assertDoesNotExist()
        val previousEnd = bounds("endOfSteps")
        compose.onNodeWithText(grantForeground).performClick()
        compose.mainClock.advanceTimeByFrame()

        step.assertExists()
        compose.onNodeWithText(grantForeground).assertDoesNotExist()
        val stepSize = step.fetchSemanticsNode().boundsInRoot.size
        val finalEnd = bounds("endOfSteps")
        assertNotEquals(previousEnd, finalEnd)
        advance(MotionTokens.MediumMs + 16)
        assertEquals(stepSize, step.fetchSemanticsNode().boundsInRoot.size)
        assertEquals(finalEnd, bounds("endOfSteps"))

        commit { foregroundGranted = false }
        step.assertDoesNotExist()
        assertEquals(previousEnd, bounds("endOfSteps"))
    }

    private fun render(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val input = LocalInputModeManager.current
            DisposableEffect(input) {
                input.requestInputMode(InputMode.Keyboard)
                onDispose {}
            }
            ProvideAlphaMotion(visible = true, platformScale = 1f) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid, content = content)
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

    private fun advance(ms: Int) = compose.mainClock.advanceTimeBy(ms.toLong())

    private fun bounds(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun pixels(tag: String) =
        compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()

    private fun centerPixel(tag: String): Color = pixels(tag).let { it[it.width / 2, it.height / 2] }

    private fun outlineLuma(): Float = pixels("highlight").let { it[it.width / 2, 1].red }

    private fun dotWidth(index: Int): Int = pixels("dot$index").let { image ->
        (0 until image.width).count { x -> image[x, image.height / 2].red < 0.9f }
    }

    private fun opaquePixels(image: PixelMap, ink: Color): Int =
        (0 until image.height).sumOf { y ->
            (0 until image.width).count { x ->
                val color = image[x, y]
                abs(color.red - ink.red) + abs(color.green - ink.green) + abs(color.blue - ink.blue) < 0.02f
            }
        }
}
