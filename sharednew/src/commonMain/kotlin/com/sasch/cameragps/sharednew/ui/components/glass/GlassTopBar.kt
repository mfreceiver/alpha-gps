package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import com.sasch.cameragps.sharednew.ui.theme.glassBlurActive

/** Pure: whether content has scrolled under the top bar (any offset from the very top). */
fun topBarScrolled(firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int): Boolean =
    firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0

/** [topBarScrolled] for a lazy list. */
val LazyListState.isScrolledUnderTopBar: Boolean
    get() = topBarScrolled(firstVisibleItemIndex, firstVisibleItemScrollOffset)

/** [topBarScrolled] for a plain scroll container. */
val ScrollState.isScrolledUnderTopBar: Boolean get() = value > 0

private val LocalTopBarBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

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
    content: @Composable (PaddingValues) -> Unit,
) {
    val hasPageBackdrop = LocalGlassBackdrop.current != null
    val sampleBody = contentIsBackdropSource && !LocalGlassNavigationInProgress.current
    val backdrop = if (sampleBody && glassBlurActive(AlphaTheme.glassRenderMode, hasPageBackdrop)) {
        rememberGlassBackdrop()
    } else null
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            CompositionLocalProvider(LocalTopBarBackdrop provides backdrop, content = topBar)
        },
    ) { padding ->
        val source = if (backdrop != null) Modifier.glassSource(backdrop) else Modifier
        Box(Modifier.fillMaxSize().then(source)) { content(padding) }
    }
}

private val TopBarShape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)

/**
 * Top bar (N5): left-aligned Title (+ optional Caption [subtitle]), [navigationIcon] / [actions]
 * slots for [GlassIconButton]s, ≥ 64 dp. Transparent over the backdrop at rest; when [scrolled]
 * (content passes under it — use [isScrolledUnderTopBar]) a G2 floating glass layer fades in
 * behind it. Pads the status bar itself ([windowInsets]); the title is a heading for TalkBack.
 * Replaces Material `TopAppBar` / `CenterAlignedTopAppBar`.
 */
@Composable
fun GlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scrolled: Boolean = false,
    windowInsets: WindowInsets = WindowInsets.statusBars,
) {
    val colors = AlphaTheme.colors
    // Prevent taps on the title area from reaching a control that's scrolled behind the bar.
    Box(modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { } }) {
        TopBarGlass(scrolled, Modifier.matchParentSize())
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(windowInsets)
                .heightIn(min = 64.dp)
                .padding(start = if (navigationIcon != null) 4.dp else 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (navigationIcon != null) {
                navigationIcon()
                Spacer(Modifier.width(4.dp))
            }
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(
                    title,
                    style = AlphaType.Title,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() }.motionReplacement(title),
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = AlphaType.Caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.motionReplacement(subtitle),
                    )
                }
            }
            actions()
        }
    }
}

@Composable
private fun TopBarGlass(scrolled: Boolean, modifier: Modifier) {
    val glassAlpha = if (LocalMotionPolicy.current.animate) {
        val opacity = remember { Animatable(if (scrolled) 1f else 0f) }
        var mounted by remember { mutableStateOf(scrolled) }
        LaunchedEffect(scrolled) {
            if (scrolled) mounted = true
            val spec = if (scrolled) MotionTokens.spec<Float>(Pace.Medium)
                else MotionTokens.spec(Pace.Short, MotionTokens.Leaving)
            val target = if (scrolled) 1f else 0f
            if (opacity.value != target) opacity.animateTo(target, spec)
            if (!scrolled) mounted = false
        }
        if (!scrolled && !mounted) return
        opacity.asState()
    } else {
        if (!scrolled) return
        null
    }
    val backdrop = LocalTopBarBackdrop.current ?: LocalGlassBackdrop.current
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        Box(
            modifier
                .graphicsLayer { alpha = glassAlpha?.value ?: 1f }
                .glass(GlassLevel.Float, TopBarShape),
        )
    }
}
