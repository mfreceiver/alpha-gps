package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.glass.overlayFocusLevel
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.WindowClass
import com.sasch.cameragps.sharednew.ui.theme.windowClassOf
import kotlin.math.roundToInt

@Composable
internal fun DeviceHeroLayout(
    contentPadding: PaddingValues,
    scrollState: ScrollState,
    status: @Composable () -> Unit,
    camera: @Composable () -> Unit,
    indicators: @Composable () -> Unit,
    entries: @Composable () -> Unit,
) {
    val direction = LocalLayoutDirection.current
    val topInset = contentPadding.calculateTopPadding()
    val framePadding = PaddingValues(
        start = contentPadding.calculateStartPadding(direction),
        end = contentPadding.calculateEndPadding(direction),
        bottom = contentPadding.calculateBottomPadding(),
    )
    BoxWithConstraints(Modifier.fillMaxSize().padding(framePadding), contentAlignment = Alignment.TopCenter) {
        val window = windowClassOf(maxWidth.value, (maxHeight - topInset).coerceAtLeast(0.dp).value)
        val frame = Modifier
            .fillMaxSize()
            .padding(horizontal = AlphaDimens.screenMargin)
            .padding(bottom = 16.dp)
        val maxContentWidth = if (window == WindowClass.NearSquare) 560.dp else maxWidth
        Box(frame, contentAlignment = Alignment.TopCenter) {
            DevicePageColumn(
                modifier = Modifier.widthIn(max = maxContentWidth).fillMaxSize(),
                landscape = window == WindowClass.Landscape,
                topInset = topInset,
                scrollState = scrollState,
                status = status,
                camera = camera,
                indicators = indicators,
                entries = entries,
            )
        }
    }
}

private enum class PageSlot { Footer, Body, CompactBody, SideCamera, Status, Camera, Indicators }

@Composable
private fun DevicePageColumn(
    modifier: Modifier,
    landscape: Boolean,
    topInset: Dp,
    scrollState: ScrollState,
    status: @Composable () -> Unit,
    camera: @Composable () -> Unit,
    indicators: @Composable () -> Unit,
    entries: @Composable () -> Unit,
) {
    var compact by remember { mutableStateOf(false) }
    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val columnGap = if (landscape) AlphaDimens.screenMargin.roundToPx().coerceAtMost(width) else 0
        val cameraWidth = if (landscape) ((width - columnGap) * 0.45f).roundToInt() else 0
        val columnX = cameraWidth + columnGap
        val columnWidth = width - columnX
        val footer = subcompose(PageSlot.Footer) {
            // In compact mode this slot only supplies the natural footer height.
            val access = if (compact) Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false }
            else Modifier
            Box(access) { entries() }
        }.single().measure(Constraints.fixedWidth(columnWidth))
        val gap = if (footer.height > 0) 12.dp.roundToPx() else 0
        val bodyHeight = (height - footer.height - gap).coerceAtLeast(0)
        val scrollWholePage = bodyHeight <= (topInset + 8.dp).roundToPx()
        compact = scrollWholePage
        if (scrollWholePage) {
            // In a short split window, scroll the whole page so even the last action is reachable.
            val combined = subcompose(PageSlot.CompactBody) {
                Column(
                    Modifier.fillMaxWidth().overlayFocusLevel().verticalScroll(scrollState)
                        .padding(top = topInset + 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    status()
                    indicators()
                    entries()
                }
            }.single().measure(Constraints.fixed(width, height))
            layout(width, height) { combined.placeRelative(0, 0) }
        } else {
            val viewport = bodyHeight.toDp()
            val body = subcompose(PageSlot.Body) {
                DeviceScrollableBody(viewport, topInset, scrollState, status, camera.takeUnless { landscape }, indicators)
            }.single().measure(Constraints.fixed(columnWidth, bodyHeight))
            val sideCamera = if (landscape) {
                subcompose(PageSlot.SideCamera) {
                    Box(Modifier.padding(top = topInset + 8.dp), contentAlignment = Alignment.Center) { camera() }
                }.single().measure(Constraints.fixed(cameraWidth, height))
            } else null
            layout(width, height) {
                sideCamera?.placeRelative(0, 0)
                body.placeRelative(columnX, 0)
                footer.placeRelative(columnX, height - footer.height)
            }
        }
    }
}

@Composable
private fun DeviceScrollableBody(
    viewport: Dp,
    topInset: Dp,
    scrollState: ScrollState,
    status: @Composable () -> Unit,
    camera: (@Composable () -> Unit)?,
    indicators: @Composable () -> Unit,
) {
    SubcomposeLayout(Modifier.overlayFocusLevel().verticalScroll(scrollState)) { constraints ->
        val width = constraints.maxWidth
        val natural = Constraints.fixedWidth(width)
        val header = subcompose(PageSlot.Status) { Box { status() } }.single().measure(natural)
        val strip = subcompose(PageSlot.Indicators) { Box { indicators() } }.single().measure(natural)
        val top = (topInset + 8.dp).roundToPx()
        val gap = 12.dp.roundToPx()
        val stripGap = if (strip.height > 0) gap else 0
        val free = viewport.roundToPx() - top - header.height - strip.height - stripGap
        // The image competes only for spare viewport height. Text may scroll at its natural size.
        val imageHeight = free - gap
        val image = if (camera != null && imageHeight >= 64.dp.roundToPx()) {
            subcompose(PageSlot.Camera) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { camera() }
            }.single().measure(Constraints.fixed(width, imageHeight))
        } else null
        val stripTop = top + header.height + stripGap + (image?.let { gap + it.height } ?: 0)
        layout(width, maxOf(stripTop + strip.height, viewport.roundToPx())) {
            header.placeRelative(0, top)
            image?.placeRelative(0, top + header.height + gap)
            strip.placeRelative(0, stripTop)
        }
    }
}
