package com.sasch.cameragps.sharednew.ui.help

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.guide_accuracy_cause
import cameragps.sharednew.generated.resources.guide_accuracy_description
import cameragps.sharednew.generated.resources.guide_accuracy_step_battery
import cameragps.sharednew.generated.resources.guide_accuracy_step_precise
import cameragps.sharednew.generated.resources.guide_accuracy_step_precise_path_android
import cameragps.sharednew.generated.resources.guide_accuracy_title
import cameragps.sharednew.generated.resources.guide_common_cause_prefix
import cameragps.sharednew.generated.resources.guide_link_location_a6400
import cameragps.sharednew.generated.resources.guide_link_location_zve10
import cameragps.sharednew.generated.resources.guide_link_remote_a6400
import cameragps.sharednew.generated.resources.guide_location_link_cause
import cameragps.sharednew.generated.resources.guide_location_link_description
import cameragps.sharednew.generated.resources.guide_location_link_step_enable
import cameragps.sharednew.generated.resources.guide_location_link_step_enable_path
import cameragps.sharednew.generated.resources.guide_location_link_remote_note_title
import cameragps.sharednew.generated.resources.guide_location_link_step_remote_note
import cameragps.sharednew.generated.resources.guide_location_link_step_time
import cameragps.sharednew.generated.resources.guide_location_link_step_time_path
import cameragps.sharednew.generated.resources.guide_location_link_title
import cameragps.sharednew.generated.resources.guide_remote_cause
import cameragps.sharednew.generated.resources.guide_remote_description
import cameragps.sharednew.generated.resources.guide_remote_step_app
import cameragps.sharednew.generated.resources.guide_remote_step_camera
import cameragps.sharednew.generated.resources.guide_remote_step_camera_path
import cameragps.sharednew.generated.resources.guide_remote_title
import cameragps.sharednew.generated.resources.guide_repair_cause
import cameragps.sharednew.generated.resources.guide_repair_description
import cameragps.sharednew.generated.resources.guide_repair_step_camera
import cameragps.sharednew.generated.resources.guide_repair_step_camera_path
import cameragps.sharednew.generated.resources.guide_repair_step_pair_again
import cameragps.sharednew.generated.resources.guide_repair_step_phone
import cameragps.sharednew.generated.resources.guide_repair_step_phone_path_android
import cameragps.sharednew.generated.resources.guide_repair_step_sony_app
import cameragps.sharednew.generated.resources.guide_repair_step_sony_app_path
import cameragps.sharednew.generated.resources.guide_repair_title
import cameragps.sharednew.generated.resources.guide_startup_cause
import cameragps.sharednew.generated.resources.guide_startup_description
import cameragps.sharednew.generated.resources.guide_startup_step_disable
import cameragps.sharednew.generated.resources.guide_startup_title
import com.sasch.cameragps.sharednew.ui.components.ScreenContent
import com.sasch.cameragps.sharednew.ui.components.ScrollbarLazyColumn
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassInsetBlock
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.GlassWarningCard
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.components.motion.rememberMotionFloat
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

private data class GuideStep(
    val text: StringResource,
    val menuPath: StringResource? = null,
)

/**
 * Deep-link target of the guide: opening it with a topic scrolls to that problem card and
 * highlights it for a moment; without one the guide starts at the top.
 */
enum class GuideTopic {
    /** "Enable location & time zone linking" — camera-side linking and time settings. */
    LocationLink,

    /** "Camera connects but GPS doesn't work" — remove the old pairing and pair again. */
    Repair,

    /** "Turn off the Bluetooth remote" — remote / location-linking exclusivity. */
    Remote,
}

/** A warning-styled note shown under a section's steps ([GlassWarningCard]). */
private data class GuideNote(val title: StringResource, val message: StringResource)

private data class GuideSection(
    val topic: GuideTopic?,
    val title: StringResource,
    val commonCause: StringResource,
    val description: StringResource,
    val steps: List<GuideStep>,
    val links: List<Pair<StringResource, String>> = emptyList(),
    val note: GuideNote? = null,
)

/**
 * Visual step-by-step guide for the most common issues, shared by both platforms.
 * Each platform wraps it in its own scaffold (see the Android `TroubleshootingScreen`
 * and `IosTroubleshootingScreen`); hoist [listState] to drive the top bar's `scrolled`.
 */
@Composable
fun TroubleshootingGuideContent(
    innerPadding: PaddingValues,
    listState: LazyListState = rememberLazyListState(),
    topic: GuideTopic? = null,
) {
    val sections = listOf(
        GuideSection(
            topic = GuideTopic.LocationLink,
            title = Res.string.guide_location_link_title,
            commonCause = Res.string.guide_location_link_cause,
            description = Res.string.guide_location_link_description,
            steps = listOf(
                GuideStep(
                    Res.string.guide_location_link_step_enable,
                    Res.string.guide_location_link_step_enable_path
                ),
                GuideStep(
                    Res.string.guide_location_link_step_time,
                    Res.string.guide_location_link_step_time_path
                ),
            ),
            note = GuideNote(
                Res.string.guide_location_link_remote_note_title,
                Res.string.guide_location_link_step_remote_note,
            ),
            links = listOf(
                Res.string.guide_link_location_a6400 to SonyDocLinks.LOCATION_LINK_MENU_A6400,
                Res.string.guide_link_location_zve10 to SonyDocLinks.LOCATION_LINK_MENU_ZVE10,
            ),
        ),
        GuideSection(
            topic = GuideTopic.Repair,
            title = Res.string.guide_repair_title,
            commonCause = Res.string.guide_repair_cause,
            description = Res.string.guide_repair_description,
            steps = listOf(
                GuideStep(
                    Res.string.guide_repair_step_phone,
                    Res.string.guide_repair_step_phone_path_android
                ),
                GuideStep(
                    Res.string.guide_repair_step_camera,
                    Res.string.guide_repair_step_camera_path
                ),
                GuideStep(
                    Res.string.guide_repair_step_sony_app,
                    Res.string.guide_repair_step_sony_app_path
                ),
                GuideStep(Res.string.guide_repair_step_pair_again),
            ),
        ),
        GuideSection(
            topic = GuideTopic.Remote,
            title = Res.string.guide_remote_title,
            commonCause = Res.string.guide_remote_cause,
            description = Res.string.guide_remote_description,
            steps = listOf(
                GuideStep(
                    Res.string.guide_remote_step_camera,
                    Res.string.guide_remote_step_camera_path
                ),
                GuideStep(Res.string.guide_remote_step_app),
            ),
            links = listOf(
                Res.string.guide_link_remote_a6400 to SonyDocLinks.BLUETOOTH_REMOTE_MENU_A6400,
            ),
        ),
        GuideSection(
            topic = null,
            title = Res.string.guide_accuracy_title,
            commonCause = Res.string.guide_accuracy_cause,
            description = Res.string.guide_accuracy_description,
            steps = buildList {
                add(
                    GuideStep(
                        Res.string.guide_accuracy_step_precise,
                        Res.string.guide_accuracy_step_precise_path_android
                    )
                )
                add(GuideStep(Res.string.guide_accuracy_step_battery))
            },
        ),
        GuideSection(
            topic = null,
            title = Res.string.guide_startup_title,
            commonCause = Res.string.guide_startup_cause,
            description = Res.string.guide_startup_description,
            steps = listOf(GuideStep(Res.string.guide_startup_step_disable)),
        ),
    )

    // Keep the emphasis clock outside the lazy item and independent of scroll cancellation.
    val highlight = rememberGuideHighlight(topic)
    // Captured once per composition and used by an effect keyed on the topic alone: a later policy
    // change never pulls a reader who scrolled on back to the deep-linked card.
    val animate = LocalMotionPolicy.current.animate
    LaunchedEffect(topic) {
        val index = sections.indexOfFirst { topic != null && it.topic == topic }
        if (index < 0) return@LaunchedEffect
        if (animate) listState.animateScrollToItem(index) else listState.scrollToItem(index)
    }

    val snackbar = rememberGlassSnackbarHostState()
    val open = rememberOpenExternalLink(snackbar)
    ScreenContent(modifier = Modifier.fillMaxSize()) {
        // Same-page host: a documentation link no app could open is reported here.
        GlassSnackbarHost(snackbar)
        ScrollbarLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(AlphaDimens.cardGap),
            scrollbarGutter = 0.dp,
            contentPadding = PaddingValues(
                start = AlphaDimens.screenMargin + innerPadding.calculateStartPadding(LocalLayoutDirection.current),
                end = AlphaDimens.screenMargin + innerPadding.calculateEndPadding(LocalLayoutDirection.current),
                top = 8.dp + innerPadding.calculateTopPadding(),
                bottom = 32.dp + innerPadding.calculateBottomPadding(),
            ),
        ) {
            itemsIndexed(sections) { index, section ->
                GuideSectionCard(
                    number = index + 1,
                    section = section,
                    highlight = highlight.takeIf { section.topic != null && section.topic == topic },
                    open = open,
                )
            }
        }
    }
}

@Composable
internal fun rememberGuideHighlight(topic: GuideTopic?): State<Float> {
    val animate = LocalMotionPolicy.current.animate
    val active = remember(topic) { mutableStateOf(topic != null && !animate) }
    LaunchedEffect(topic) {
        if (topic == null) return@LaunchedEffect
        active.value = true
        delay(HIGHLIGHT_MILLIS)
        active.value = false
    }
    return key(topic) {
        rememberMotionFloat(if (active.value) 1f else 0f, Pace.Medium, "guideHighlight")
    }
}

internal fun Modifier.guideHighlightBorder(alpha: State<Float>, color: Color): Modifier = drawWithCache {
    val strokeWidth = 2.dp.toPx().coerceAtMost(size.minDimension)
    val inset = strokeWidth / 2f
    val outline = AlphaShapes.card.createOutline(size, layoutDirection, this) as? Outline.Rounded
    val outerRadius = outline?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val radius = (outerRadius - inset).coerceAtLeast(0f)
    val stroke = Stroke(strokeWidth)
    onDrawWithContent {
        drawContent()
        val opacity = alpha.value
        if (opacity > 0f) {
            drawRoundRect(
                color = color,
                topLeft = Offset(inset, inset),
                size = Size(size.width - strokeWidth, size.height - strokeWidth),
                cornerRadius = CornerRadius(radius),
                alpha = opacity,
                style = stroke,
            )
        }
    }
}

/** One problem: a G1 card with a numbered heading, its explanation, the steps and doc links. */
@Composable
private fun GuideSectionCard(number: Int, section: GuideSection, highlight: State<Float>?, open: (String) -> Unit) {
    val colors = AlphaTheme.colors
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (highlight != null) Modifier.guideHighlightBorder(highlight, colors.accent) else Modifier,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Section number on a small floating glass disc (decorative: the order is the list order).
            GlassSurface(
                modifier = Modifier.size(32.dp).clearAndSetSemantics { },
                level = GlassLevel.Float,
                shape = CircleShape,
                contentAlignment = Alignment.Center,
            ) {
                Text(text = number.toString(), style = AlphaType.Label, color = colors.accent)
            }
            Text(
                text = stringResource(section.title),
                style = AlphaType.Heading,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        Text(
            text = stringResource(Res.string.guide_common_cause_prefix, stringResource(section.commonCause)),
            style = AlphaType.Caption,
            color = colors.textSecondary,
        )
        Text(
            text = stringResource(section.description),
            style = AlphaType.Body,
            color = colors.textSecondary,
        )
        section.steps.forEachIndexed { index, step ->
            GuideStepRow(
                number = index + 1,
                text = stringResource(step.text),
                menuPath = step.menuPath?.let { stringResource(it) },
            )
        }
        section.note?.let { note ->
            GlassWarningCard(
                title = stringResource(note.title),
                message = stringResource(note.message),
            )
        }
        section.links.forEach { (labelRes, url) ->
            val label = stringResource(labelRes)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = AlphaDimens.minTouchTarget)
                    .clickable(role = Role.Button) { open(url) },
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = label,
                    style = AlphaType.Label,
                    color = colors.accent,
                    textDecoration = TextDecoration.Underline,
                )
            }
        }
    }
}

/** A numbered step; a camera / phone menu path (or expected screen) is shown below it on an inset block. */
@Composable
fun GuideStepRow(number: Int, text: String, menuPath: String? = null) {
    val colors = AlphaTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassInsetBlock(
            modifier = Modifier.size(24.dp),
            contentPadding = PaddingValues(0.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = number.toString(), style = AlphaType.Tag, color = colors.textSecondary)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = text,
                style = AlphaType.Body,
                color = colors.textPrimary,
            )
            menuPath?.let { path ->
                GlassInsetBlock(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    Text(
                        text = path,
                        style = AlphaType.Caption,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }
}

/** How long a deep-linked card keeps its highlight border. */
private const val HIGHLIGHT_MILLIS = 3_000L
