package com.sasch.cameragps.sharednew.ui

import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.battery_optimization_open_autostart
import cameragps.sharednew.generated.resources.battery_optimization_settings_description
import cameragps.sharednew.generated.resources.guide_intro
import cameragps.sharednew.generated.resources.learn_more
import cameragps.sharednew.generated.resources.permissions_required_app_error
import cameragps.sharednew.generated.resources.show_less
import cameragps.sharednew.generated.resources.step1_grant
import cameragps.sharednew.generated.resources.step1_granted
import cameragps.sharednew.generated.resources.step2_title
import cameragps.sharednew.generated.resources.welcome_get_started_button
import cameragps.sharednew.generated.resources.welcome_gps_title
import cameragps.sharednew.generated.resources.welcome_next
import cameragps.sharednew.generated.resources.welcome_page_position
import cameragps.sharednew.generated.resources.welcome_pair_title
import cameragps.sharednew.generated.resources.welcome_ready_title
import cameragps.sharednew.generated.resources.welcome_remote_title
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.help.SharedFaqRow
import com.sasch.cameragps.sharednew.ui.help.TroubleshootingGuideContent
import com.sasch.cameragps.sharednew.ui.help.guideHighlightBorder
import com.sasch.cameragps.sharednew.ui.help.rememberGuideHighlight
import com.sasch.cameragps.sharednew.ui.permissions.SharedLocationPermissionContent
import com.sasch.cameragps.sharednew.ui.settings.SharedBatteryOptimizationCard
import com.sasch.cameragps.sharednew.ui.settings.SharedToggleRow
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.welcome.SharedWelcomeScreen
import com.sasch.cameragps.sharednew.ui.welcome.WelcomeDot
import kotlin.math.abs
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @get:Rule val compose = createComposeRule(ComposeUiTestConfig(effectContext = durationScale))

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
        val finalTextBounds = details.fetchSemanticsNode().boundsInRoot
        assertEquals(0, opaquePixels(details.captureToImage().toPixelMap(), ink))
        compose.onNodeWithText(showLess).assertIsFocused()
        advance(MotionTokens.MediumMs + 16)
        assertTrue(opaquePixels(details.captureToImage().toPixelMap(), ink) > 0)
        assertEquals(expanded, bounds("battery"))
        assertEquals(finalTextBounds, details.fetchSemanticsNode().boundsInRoot)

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

    @Test
    fun welcomeNextPageSnapsWhenMotionIsRemoved() {
        var started = 0
        lateinit var next: String
        lateinit var getStarted: String
        var positions: List<String> = emptyList()
        var titles: List<String> = emptyList()
        render {
            next = stringResource(Res.string.welcome_next)
            getStarted = stringResource(Res.string.welcome_get_started_button)
            positions = (1..4).map { stringResource(Res.string.welcome_page_position, it, 4) }
            titles = listOf(
                Res.string.welcome_gps_title,
                Res.string.welcome_remote_title,
                Res.string.welcome_pair_title,
                Res.string.welcome_ready_title,
            ).map { stringResource(it) }
            SharedWelcomeScreen(onGetStarted = { started++ })
        }
        // Titles are centred in their page, so the page's centre tells travel from rest whatever
        // the title's own width is.
        fun pageCentre(text: String): Float =
            compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center.x
        fun page(): String? = compose.onAllNodes(hasStateDescription())
            .fetchSemanticsNodes()
            .singleOrNull()
            ?.config
            ?.getOrNull(SemanticsProperties.StateDescription)
        val restCentre = pageCentre(titles[0])
        // Every page is the pager's width and centres its title, so at rest they share one centre
        // up to the pixel rounding of each title's own width.
        fun assertAtRest(text: String) {
            val centre = pageCentre(text)
            assertTrue("'$text' is at rest: $centre vs $restCentre", abs(centre - restCentre) <= 1f)
        }

        // Reference turn with motion on: one frame after the tap the next page is not in place yet.
        compose.onNodeWithText(next).performClick()
        compose.mainClock.advanceTimeByFrame()
        val travelling = compose.onAllNodesWithText(titles[1]).fetchSemanticsNodes()
        assertTrue(
            "the next page is still travelling: ${travelling.map { it.boundsInRoot }}",
            travelling.isEmpty() || travelling.any { it.boundsInRoot.center.x > restCentre + 1f },
        )
        advance(1_000)
        assertAtRest(titles[1])

        // The same turn without motion lands on the very next frame, one page per tap, and
        // nothing keeps moving afterwards.
        commit { durationScale.scaleFactor = 0f }
        for (target in 2..3) {
            compose.onNodeWithText(next).assertIsDisplayed().performClick()
            compose.mainClock.advanceTimeByFrame()
            assertEquals(positions[target], page())
            assertAtRest(titles[target])
            val landed = pageCentre(titles[target])
            advance(1_000)
            assertEquals(landed, pageCentre(titles[target]))
            assertEquals(0, started)
        }
        compose.onNodeWithText(getStarted).assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, started)
        assertEquals(positions[3], page())
        assertAtRest(titles[3])
        compose.onNodeWithText(getStarted).assertIsDisplayed()
    }

    @Test
    fun permissionsAnnounceTheResultOnly() = assertPermissionResult("Location", "Nearby devices")

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
    fun permissionsAnnounceTheResultOnlyInChinese() = assertPermissionResult("定位", "附近设备")

    private fun assertPermissionResult(first: String, second: String) {
        var granted by mutableStateOf(false)
        var denied by mutableStateOf(false)
        var foreground = 0
        var background = 0
        var settings = 0
        var anyway = 0
        lateinit var grantLabel: String
        lateinit var grantedLabel: String
        lateinit var required: String
        render {
            grantLabel = stringResource(Res.string.step1_grant)
            grantedLabel = stringResource(Res.string.step1_granted)
            required = stringResource(Res.string.permissions_required_app_error, listOf(first, second).joinToString())
            SharedLocationPermissionContent(
                foregroundGranted = granted,
                backgroundGranted = false,
                denied = denied,
                revokedDescriptions = if (granted) emptyList() else listOf(first, second),
                onGrantForeground = { foreground++ },
                onGrantBackground = { background++ },
                onOpenAppSettings = { settings++ },
                onContinueAnyway = { anyway++ },
            ) {}
        }
        // Nothing has happened yet: the request is offered, nothing is announced.
        compose.onNodeWithText(grantLabel).assertIsDisplayed()
        assertEquals(emptyList<String>(), announced())

        // The grant replaces the request with its result; only that result is announced.
        commit { granted = true }
        compose.onNodeWithText(grantLabel).assertDoesNotExist()
        assertEquals(listOf(grantedLabel), announced())

        // A denial names every permission it needs, once, in the language of the page.
        commit {
            granted = false
            denied = true
        }
        assertEquals(listOf(required), announced())
        assertTrue(required.contains(first) && required.contains(second))
        compose.onNodeWithText(grantLabel).assertIsDisplayed()
        assertEquals(0 to 0, foreground to background)
        assertEquals(0 to 0, settings to anyway)
    }

    @Test
    fun singleSwitchReadsTitleAndDescriptionOnce() {
        var title by mutableStateOf("")
        var description by mutableStateOf("")
        var changes = 0
        render {
            SharedToggleRow(title, description, checked = false, onCheckedChange = { changes++ })
        }
        for ((writtenTitle, writtenDescription) in listOf(
            "Keep location running" to "Run while the screen is off",
            "保持定位运行" to "屏幕关闭时继续运行",
        )) {
            commit {
                title = writtenTitle
                description = writtenDescription
            }
            compose.onAllNodesWithText(writtenTitle).assertCountEquals(1)
            compose.onAllNodesWithText(writtenDescription).assertCountEquals(1)
            compose.onAllNodes(hasClickAction()).assertCountEquals(1)
            val toggle = compose.onNode(hasClickAction())
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            assertFalse(toggle.fetchSemanticsNode().config.contains(SemanticsProperties.ContentDescription))
            toggle.performClick()
        }
        assertEquals(2, changes)
    }

    @Test
    fun guideDeepLinksStillTargetTheRequestedSection() {
        var topic by mutableStateOf<GuideTopic?>(null)
        lateinit var list: LazyListState
        var intro = ""
        render {
            intro = stringResource(Res.string.guide_intro)
            // A short viewport: only the first card fits, so a scroll to any other card is visible.
            Box(Modifier.size(width = 390.dp, height = 300.dp)) {
                list = rememberLazyListState()
                TroubleshootingGuideContent(PaddingValues(0.dp), list, topic, rememberGlassSnackbarHostState())
            }
        }
        fun landing() = compose.runOnIdle { list.firstVisibleItemIndex }
        commit { durationScale.scaleFactor = 0f }
        // No topic: the guide starts at the top and stays there.
        advance(1_000)
        assertEquals(0, landing())
        // The entry card on the help page keeps this sentence; the guide itself no longer repeats it.
        assertTrue(intro.isNotBlank())
        compose.onNodeWithText(intro).assertDoesNotExist()

        // First card, the repair card and the last deep-linkable card all land in one commit.
        for ((target, index) in listOf(
            GuideTopic.Repair to 1,
            GuideTopic.Remote to 2,
            GuideTopic.LocationLink to 0,
        )) {
            commit { topic = target }
            assertEquals("landing card of $target", index, landing())
        }
        // A reader who moved on is not pulled back when the motion policy changes later.
        compose.onNode(hasScrollToIndex()).performScrollToIndex(4)
        assertEquals(4, landing())
        commit { durationScale.scaleFactor = 1f }
        assertEquals(4, landing())
    }

    /** Texts of the polite live regions on the page, in traversal order. */
    private fun announced(): List<String> = compose.onAllNodes(POLITE_REGION)
        .fetchSemanticsNodes()
        .map { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: "" }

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

    private companion object {
        val POLITE_REGION = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        fun hasStateDescription() = SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)
        fun hasScrollToIndex() = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
    }
}
