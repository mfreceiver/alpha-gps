package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberMotionFloat
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassOpticalRole
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import com.sasch.cameragps.sharednew.ui.theme.glassBlurActive

/** Pure legacy test for any offset from the top. */
fun topBarScrolled(firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int): Boolean =
    firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0

/** Whether the lazy list has crossed the top bar's collapse threshold. */
val LazyListState.isScrolledUnderTopBar: Boolean
    @Composable get() = rememberTopBarCollapsed(this).value

/** Whether the scroll container has crossed the top bar's collapse threshold. */
val ScrollState.isScrolledUnderTopBar: Boolean
    @Composable get() = rememberTopBarCollapsed(this).value

@Composable
fun rememberTopBarCollapsed(listState: LazyListState): State<Boolean> =
    rememberTopBarCollapsed(listState, { listState.firstVisibleItemIndex }, { listState.firstVisibleItemScrollOffset })

@Composable
fun rememberTopBarCollapsed(scrollState: ScrollState): State<Boolean> =
    rememberTopBarCollapsed(scrollState, { 0 }, { scrollState.value })

@Composable
private fun rememberTopBarCollapsed(
    source: Any,
    index: () -> Int,
    offset: () -> Int,
): State<Boolean> {
    val density = LocalDensity.current
    val expandAt = with(density) { 4.dp.toPx() }
    val collapseAt = with(density) { 16.dp.toPx() }
    val previous = remember(source, density) { mutableStateOf(false) }
    val state = remember(source, density) {
        derivedStateOf(structuralEqualityPolicy()) {
            when {
                index() > 0 || offset() >= collapseAt -> true
                offset() <= expandAt -> false
                else -> previous.value
            }
        }
    }
    // Latch the last presented state so travel inside the dead zone emits no new target.
    val collapsed = state.value
    SideEffect { previous.value = collapsed }
    return state
}

private val LocalTopBarBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

/**
 * The glass source of the island and of both round button groups. It is the bar's dedicated body
 * source when [GlassScrollingScaffold] provides one, else the page's source; it does not depend on
 * the backdrop clock's frame budget.
 */
@Composable
internal fun topBarBackdrop(): GlassBackdrop? = LocalTopBarBackdrop.current ?: LocalGlassBackdrop.current

/**
 * Floats [topBar] over the full-size body inside the current [GlassBackground]. Apply the returned
 * top padding inside the scrollable content so items can move through the bar's bounds.
 *
 * The bar samples a dedicated body source: the page's ordinary source contains the bar itself
 * and is still used by cards and overlays in the existing host.
 */
@Composable
fun GlassScrollingScaffold(
    topBar: @Composable () -> Unit,
    contentIsBackdropSource: Boolean = true,
    snackbarHost: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val hasPageBackdrop = LocalGlassBackdrop.current != null
    val sampleBody = contentIsBackdropSource && !LocalGlassNavigationInProgress.current
    val backdrop = if (sampleBody && glassBlurActive(AlphaTheme.glassRenderMode, hasPageBackdrop)) {
        rememberGlassBackdrop()
    } else null
    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = snackbarHost,
        topBar = {
            CompositionLocalProvider(LocalTopBarBackdrop provides backdrop, content = topBar)
        },
    ) { padding ->
        val source = if (backdrop != null) Modifier.glassSource(backdrop) else Modifier
        Box(Modifier.fillMaxSize().then(source)) { content(padding) }
    }
}

private val BarHeight = 64.dp
private val HitSize = 48.dp
private val ButtonSize = 44.dp
private val ButtonInset = 12.dp
private val IslandInset = 8.dp
private val IslandMinWidth = 80.dp
private val IslandMaxWidth = 320.dp
private val IslandMinHeight = 40.dp
private val TitlePadding = 18.dp
private val ExpandedButtonInset = 4.dp
private val ScrollEdgeHeight = 60.dp
private val ScrollEdgeHoldHeight = 12.dp
private val ScrollEdgeMidHeight = 40.dp
private val ScrollEdgeLowHeight = 50.dp
private val ScrollEdgeAlpha get() = GlassTokens.scrollEdge.peakAlpha
private val ScrollEdgeMidAlphaFactor get() = GlassTokens.scrollEdge.midAlphaFactor
private val ScrollEdgeLowAlphaFactor get() = GlassTokens.scrollEdge.lowAlphaFactor
private const val IslandAppearanceStart = 0.25f
private const val IslandInitialScale = 0.94f
private const val ButtonAppearanceStart = 0.15f
private const val ButtonInitialScale = 0.92f

/**
 * A transparent large title at rest, and a floating title island with separate button groups
 * when collapsed. Pass [collapsedState] from [rememberTopBarCollapsed] for hysteresis, or
 * [scrolled] when the caller already knows. Either way the title morphs over [Pace.Medium]
 * unless motion is off. Both layouts share the same reserved height. The bar's glass and its
 * morph follow the motion policy alone: a lower or paused backdrop frame budget changes neither.
 *
 * [scrollEdge] tints the window's top edge (status bar included) while collapsed. The veil holds
 * full strength to 12 dp below the safe top, stays strong past the island's lower edge and fades out
 * by the bottom of the band the island
 * and the round buttons sit in (safe top + 60 dp), so scrolled content sinks under the bar instead
 * of showing crisp beside the island. Set it to false when the scroll source stays entirely below
 * the toolbar.
 *
 * Set [viewer] for the full-screen live viewfinder: the bar keeps the standard navigation, title
 * and action layout but has no scroll source, no morph and no scroll edge. [viewerStatus] adds an
 * optional read-only status capsule after the title; it stays beside the title when the row has
 * room and moves to a second bar row when the actions need the width. Pass zero [windowInsets] when
 * the viewer shell already applies the safe area.
 */
@Composable
fun GlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scrolled: Boolean = false,
    windowInsets: WindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
    titleModifier: Modifier = Modifier,
    collapsedState: State<Boolean>? = null,
    scrollEdge: Boolean = true,
    titleOnTextLayout: ((TextLayoutResult) -> Unit)? = null,
    subtitleModifier: Modifier = Modifier,
    viewer: Boolean = false,
    viewerStatus: (@Composable () -> Unit)? = null,
) {
    if (viewer) {
        ViewerTopBar(
            title = title,
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = actions,
            status = viewerStatus,
            windowInsets = windowInsets,
            titleModifier = titleModifier,
            titleOnTextLayout = titleOnTextLayout,
        )
        return
    }
    val collapsed = collapsedState?.value ?: scrolled
    val target = if (collapsed) 1f else 0f
    // The backdrop's frame budget limits the background only: the island and the round buttons
    // follow the foreground motion policy and always sample whatever source the page provides.
    val animate = LocalMotionPolicy.current.animate
    val backdrop = topBarBackdrop()
    val colors = AlphaTheme.colors
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current

    BoxWithConstraints(modifier.fillMaxWidth().semantics { isTraversalGroup = true }) {
        // Reset the animation when the safe width, font scale, or direction changes.
        val (motion, subtitleMotion) = key(constraints.maxWidth, density, direction) {
            rememberMotionFloat(target, Pace.Medium, "top bar island", animate) to
                rememberMotionFloat(target, Pace.Short, "top bar subtitle", animate && subtitle != null)
        }
        val textMeasurer = rememberTextMeasurer()
        val islandStyle = AlphaType.Label.copy(textAlign = TextAlign.Center)
        val titleScale = with(density) { AlphaType.Label.fontSize.toPx() / AlphaType.Title.fontSize.toPx() }

        // Two-row islands sit lower than the bar row; the veil follows them so the second row's
        // title does not have crisper content beside it than the first.
        val stackedBand = remember { mutableStateOf(0.dp) }
        // The scroll edge sits outside the bar's insets so the status bar stays covered too.
        if (scrollEdge) {
            val safeTop = windowInsets.getTop(density)
            val extra = stackedBand.value
            val edgeHeight = safeTop + with(density) { (ScrollEdgeHeight + extra).roundToPx() }
            if (edgeHeight > 0) {
                Box(
                    Modifier.fillMaxWidth().height(with(density) { edgeHeight.toDp() }).testTag("top_bar_scroll_edge")
                        .drawWithCache {
                        val tint = colors.backdropBase.copy(alpha = ScrollEdgeAlpha)
                        val safeTop = windowInsets.getTop(this).toFloat()
                        val scale = this.density
                        fun fraction(dp: Float): Float =
                            ((safeTop + (dp + extra.value) * scale) / size.height).coerceIn(0f, 1f)
                        // Stops below the safe top: hold over the island, ease off under the buttons.
                        val stops = mutableListOf(0f to tint, fraction(ScrollEdgeHoldHeight.value) to tint)
                        val mid = fraction(ScrollEdgeMidHeight.value)
                        val low = fraction(ScrollEdgeLowHeight.value)
                        if (mid > stops.last().first) stops += mid to tint.copy(alpha = ScrollEdgeAlpha * ScrollEdgeMidAlphaFactor)
                        if (low > stops.last().first) stops += low to tint.copy(alpha = ScrollEdgeAlpha * ScrollEdgeLowAlphaFactor)
                        stops += 1f to Color.Transparent
                        val brush = Brush.verticalGradient(*stops.toTypedArray())
                        onDrawBehind {
                            val opacity = motion.value
                            if (opacity > 0f) drawRect(brush, alpha = opacity)
                        }
                    },
                )
            }
        }

        SubcomposeLayout(Modifier.fillMaxWidth().windowInsetsPadding(windowInsets)) { constraints ->
            val width = constraints.maxWidth
            val hitSize = HitSize.roundToPx()
            val buttonSize = ButtonSize.roundToPx()
            val buttonInset = ButtonInset.roundToPx()
            val hitInset = buttonInset - (hitSize - buttonSize) / 2
            val buttonSpace = (width - hitInset * 2).coerceAtLeast(0)
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val nav = subcompose(TopBarSlot.Navigation) {
                TopBarButtons(-1f) { navigationIcon?.invoke() }
            }.single().measure(loose.copy(maxWidth = buttonSpace))
            val end = subcompose(TopBarSlot.Actions) {
                TopBarButtons(1f, actions)
            }.single().measure(loose.copy(maxWidth = buttonSpace - nav.width))

            val expandedInset = ExpandedButtonInset.roundToPx()
            val expandedStart = if (navigationIcon == null) 16.dp.roundToPx()
                else expandedInset * 2 + nav.width
            val expandedWidth = (width - expandedStart - expandedInset - end.width).coerceAtLeast(0)
            val expandedTitle = textMeasurer.measure(
                title, AlphaType.Title, overflow = TextOverflow.Ellipsis, maxLines = 1,
                constraints = Constraints(maxWidth = expandedWidth),
            )
            val caption = subtitle?.let {
                textMeasurer.measure(
                    it, AlphaType.Caption, overflow = TextOverflow.Ellipsis, maxLines = 1,
                    constraints = Constraints(maxWidth = expandedWidth),
                )
            }
            val expandedTextHeight = expandedTitle.size.height + (caption?.size?.height ?: 0)
            val barHeight = BarHeight.roundToPx()
            val islandInset = IslandInset.roundToPx()
            val expandedHeight = maxOf(barHeight, expandedTextHeight + islandInset * 2, nav.height, end.height)
            val expandedY = (expandedHeight - expandedTextHeight) / 2

            val minIsland = IslandMinWidth.roundToPx()
            val maxIsland = IslandMaxWidth.roundToPx()
            val titlePadding = TitlePadding.roundToPx()
            val symmetricSpace = width - 2 * (buttonInset + maxOf(nav.width, end.width) + islandInset)
            val betweenStart = if (nav.width == 0) islandInset else buttonInset + nav.width + islandInset
            val betweenEnd = width - if (end.width == 0) islandInset else buttonInset + end.width + islandInset
            val betweenSpace = betweenEnd - betweenStart
            val centered = symmetricSpace >= minIsland
            val oneLineSpace = (if (centered) symmetricSpace else betweenSpace).coerceAtMost(maxIsland)
            val label = textMeasurer.measure(title, islandStyle, maxLines = 1)
            val stacked = oneLineSpace < minIsland ||
                (density.fontScale > 1f && label.size.width + titlePadding * 2 > oneLineSpace)
            val islandWidth = if (stacked) {
                (width - buttonInset * 2).coerceIn(0, maxIsland)
            } else {
                (label.size.width + titlePadding * 2).coerceIn(minIsland, oneLineSpace)
            }
            val islandStart = if (centered || stacked) (width - islandWidth) / 2
                else betweenStart + (betweenSpace - islandWidth) / 2
            val islandTextWidth = (islandWidth - titlePadding * 2).coerceAtLeast(0)
            val islandTitle = textMeasurer.measure(
                title, islandStyle, overflow = TextOverflow.Ellipsis,
                maxLines = if (stacked) 2 else 1,
                constraints = Constraints(maxWidth = islandTextWidth),
            )
            val islandHeight = maxOf(IslandMinHeight.roundToPx(), islandTitle.size.height + islandInset * 2)
            val islandY = if (stacked) barHeight else islandInset
            val islandTitleX = islandStart + (islandWidth - islandTitle.size.width) / 2
            val islandTitleY = islandY + (islandHeight - islandTitle.size.height) / 2
            val collapsedHeight = islandY + islandHeight + islandInset
            val stackedBandNow = if (stacked) with(density) {
                (collapsedHeight - barHeight).coerceAtLeast(0).toDp()
            } else 0.dp
            if (stackedBand.value != stackedBandNow) stackedBand.value = stackedBandNow
            val height = maxOf(expandedHeight, collapsedHeight).coerceIn(constraints.minHeight, constraints.maxHeight)
            val progress = { if (stacked) target else motion.value }

            val island = subcompose(TopBarSlot.Island) {
                TopBarGlass(backdrop, progress, IslandAppearanceStart, IslandInitialScale)
            }.single().measure(Constraints.fixed(islandWidth, islandHeight))
            val titleHit = subcompose(TopBarSlot.TitleHit) {
                Box(Modifier.pointerInput(Unit) { detectTapGestures { } })
            }.single().measure(
                if (collapsed) Constraints.fixed(islandWidth, islandHeight)
                else Constraints.fixed(expandedWidth, expandedHeight),
            )

            val titleLayout = if (collapsed) islandTitle else expandedTitle
            val titleX = if (collapsed) islandTitleX else expandedStart
            val titleY = if (collapsed) islandTitleY else expandedY
            // The one real heading is laid out at its target immediately. While both endpoints
            // fit, draw the larger glyphs along the measured first-baseline path in that node.
            fun physicalX(start: Int, text: TextLayoutResult): Int =
                if (layoutDirection == LayoutDirection.Ltr) start else width - start - text.size.width
            val titlePlaceable = subcompose(TopBarSlot.Title) {
                Text(
                    text = title,
                    style = if (collapsed) islandStyle else AlphaType.Title,
                    color = colors.textPrimary,
                    maxLines = if (collapsed && stacked) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = titleOnTextLayout,
                    modifier = titleModifier.semantics { heading() }.motionReplacement(title)
                        .drawWithContent {
                            val p = progress()
                            if (p == target || expandedTitle.hasVisualOverflow || islandTitle.hasVisualOverflow) {
                                drawContent()
                            } else {
                                val scale = lerp(1f, titleScale, p)
                                val x = lerp(
                                    physicalX(expandedStart, expandedTitle).toFloat(),
                                    physicalX(islandTitleX, islandTitle).toFloat(), p,
                                ) - physicalX(titleX, titleLayout)
                                val baseline = lerp(
                                    expandedY + expandedTitle.firstBaseline,
                                    islandTitleY + islandTitle.firstBaseline, p,
                                ) - titleY
                                scale(scale, scale, pivot = Offset(x, baseline)) {
                                    drawText(expandedTitle, colors.textPrimary,
                                        topLeft = Offset(x, baseline - expandedTitle.firstBaseline))
                                }
                            }
                        },
                )
            }.single().measure(Constraints.fixedWidth(titleLayout.size.width))

            val captionPlaceable = caption?.let { captionLayout ->
                val opacity = { if (stacked) 1f - target else 1f - subtitleMotion.value }
                subcompose(TopBarSlot.Subtitle) {
                    if (collapsed) {
                        Box(Modifier.drawBehind {
                            val alpha = opacity()
                            if (alpha > 0f) drawText(captionLayout, colors.textSecondary, alpha = alpha)
                        })
                    } else {
                        Text(
                            text = subtitle.orEmpty(),
                            style = AlphaType.Caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = subtitleModifier.motionReplacement(subtitle).graphicsLayer { alpha = opacity() },
                        )
                    }
                }.single().measure(Constraints.fixed(captionLayout.size.width, captionLayout.size.height))
            }

            val expandedAxis = expandedHeight / 2
            val islandAxis = if (stacked) barHeight / 2 else islandY + islandHeight / 2
            val navStart = if (collapsed) hitInset else expandedInset
            val endStart = width - end.width - if (collapsed) hitInset else expandedInset
            val buttonAxis = if (collapsed) islandAxis else expandedAxis

            fun buttonGlass(slot: TopBarSlot, groupWidth: Int) = if (groupWidth > 0) {
                val visualWidth = (groupWidth - (hitSize - buttonSize)).coerceAtLeast(0)
                subcompose(slot) {
                    TopBarGlass(backdrop, progress, ButtonAppearanceStart, ButtonInitialScale)
                }.single().measure(Constraints.fixed(visualWidth, buttonSize))
            } else null
            val navGlass = buttonGlass(TopBarSlot.NavigationGlass, nav.width)
            val endGlass = buttonGlass(TopBarSlot.ActionsGlass, end.width)

            layout(width, height) {
                fun placeButton(placeable: Placeable, x: Int, shift: Int, centerY: Int) {
                    placeable.placeRelativeWithLayer(x, centerY - placeable.height / 2) {
                        val p = progress()
                        translationX = (p - target) * shift * if (direction == LayoutDirection.Ltr) 1 else -1
                        translationY = (p - target) * (islandAxis - expandedAxis)
                    }
                }
                island.placeRelative(islandStart, islandY)
                titleHit.placeRelative(
                    if (collapsed) islandStart else expandedStart,
                    if (collapsed) islandY else 0,
                )
                titlePlaceable.placeRelative(titleX, titleY)
                captionPlaceable?.placeRelative(expandedStart, expandedY + expandedTitle.size.height)
                val shift = hitInset - expandedInset
                navGlass?.let { placeButton(it, navStart + (nav.width - it.width) / 2, shift, buttonAxis) }
                endGlass?.let { placeButton(it, endStart + (end.width - it.width) / 2, -shift, buttonAxis) }
                placeButton(nav, navStart, shift, buttonAxis)
                placeButton(end, endStart, -shift, buttonAxis)
            }
        }
    }
}

private enum class TopBarSlot { Navigation, Actions, Island, TitleHit, Title, Subtitle, NavigationGlass, ActionsGlass }

private enum class ViewerSlot { Navigation, Title, Status, Actions }

private val ViewerBarMinHeight = 48.dp
private val ViewerGap = 8.dp

/**
 * Viewer layout: navigation, title, optional status and actions on one transparent row. The status
 * shares the row only when the measured title still fits next to it; otherwise the status moves to
 * a second row so the navigation, the title and both action slots keep their width. There is no
 * scroll source, so the bar never morphs, backs itself with a full-width veil, or reads a backdrop
 * frame budget.
 */
@Composable
private fun ViewerTopBar(
    title: String,
    modifier: Modifier,
    navigationIcon: (@Composable () -> Unit)?,
    actions: @Composable RowScope.() -> Unit,
    status: (@Composable () -> Unit)?,
    windowInsets: WindowInsets,
    titleModifier: Modifier,
    titleOnTextLayout: ((TextLayoutResult) -> Unit)?,
) {
    SubcomposeLayout(
        modifier.fillMaxWidth()
            .windowInsetsPadding(windowInsets)
            .semantics { isTraversalGroup = true },
    ) { constraints ->
        val width = constraints.maxWidth
        val gap = ViewerGap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val nav = navigationIcon?.let { icon ->
            subcompose(ViewerSlot.Navigation) { ViewerBarGroup(-1f) { icon() } }
                .single()
                .measure(loose)
        }
        val end = subcompose(ViewerSlot.Actions) { ViewerActionsGroup(2f, actions) }
            .single()
            .measure(loose.copy(maxWidth = width))
        val statusPlaceable = status?.let { slot ->
            subcompose(ViewerSlot.Status) { ViewerBarGroup(1f) { slot() } }
                .single()
                .measure(loose.copy(maxWidth = (width - (nav?.width ?: 0) - gap).coerceAtLeast(0)))
        }
        val navWidth = nav?.width ?: 0
        val actionsWidth = navWidth + end.width
        val titleMax = (width - actionsWidth - gap * 2).coerceAtLeast(0)
        val titlePlaceable = if (title.isNotEmpty()) {
            subcompose(ViewerSlot.Title) {
                ViewerTitle(title = title, modifier = titleModifier, onTextLayout = titleOnTextLayout)
            }.single().measure(loose.copy(maxWidth = titleMax))
        } else null
        val statusInline = statusPlaceable != null &&
            navWidth + gap + (titlePlaceable?.width ?: 0) + gap +
            statusPlaceable.width + gap + end.width <= width
        val rowHeight = maxOf(
            ViewerBarMinHeight.roundToPx(),
            nav?.height ?: 0,
            end.height,
            titlePlaceable?.height ?: 0,
        )
        val secondRowTop = rowHeight + gap
        val barHeight = if (statusPlaceable != null && !statusInline) {
            secondRowTop + statusPlaceable.height
        } else {
            rowHeight
        }

        layout(width, barHeight) {
            nav?.placeRelative(0, (rowHeight - nav.height) / 2)
            titlePlaceable?.placeRelative(navWidth + gap, (rowHeight - titlePlaceable.height) / 2)
            statusPlaceable?.let {
                if (statusInline) {
                    it.placeRelative(
                        width - end.width - gap - it.width,
                        (rowHeight - it.height) / 2,
                    )
                } else {
                    it.placeRelative(navWidth + gap, secondRowTop)
                }
            }
            end.placeRelative(width - end.width, (rowHeight - end.height) / 2)
        }
    }
}

@Composable
private fun ViewerBarGroup(order: Float, content: @Composable () -> Unit) {
    Box(
        Modifier.semantics {
            isTraversalGroup = true
            traversalIndex = order
        },
    ) {
        content()
    }
}

@Composable
private fun ViewerActionsGroup(order: Float, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.semantics {
            isTraversalGroup = true
            traversalIndex = order
        },
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun ViewerTitle(
    title: String,
    modifier: Modifier,
    onTextLayout: ((TextLayoutResult) -> Unit)?,
) {
    GlassFloatingBar(
        level = GlassLevel.Viewer,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = title,
            style = AlphaType.Label,
            color = AlphaTheme.colors.onPhoto,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.semantics { heading() },
            onTextLayout = { onTextLayout?.invoke(it) },
        )
    }
}


@Composable
private fun TopBarButtons(order: Float, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.semantics {
            isTraversalGroup = true
            traversalIndex = order
        },
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun TopBarGlass(
    backdrop: GlassBackdrop?,
    progress: () -> Float,
    appearanceStart: Float,
    initialScale: Float,
) {
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        GlassSurface(
            modifier = Modifier.graphicsLayer {
                val appearance = ((progress() - appearanceStart) / (1f - appearanceStart)).coerceIn(0f, 1f)
                alpha = appearance
                scaleX = lerp(initialScale, 1f, appearance)
                scaleY = scaleX
            },
            level = GlassLevel.Float,
            shape = AlphaShapes.capsule,
            opticalRole = GlassOpticalRole.TopBar,
            contentPadding = PaddingValues(0.dp),
        ) {}
    }
}
