package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.util.lerp
import com.sasch.cameragps.sharednew.ui.components.glass.GlassOverlay
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassOverlayHost
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.roundToInt

internal data class PhotoFlightRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val topLeft get() = Offset(left, top)

    fun interpolate(to: PhotoFlightRect, progress: Float) = PhotoFlightRect(
        lerp(left, to.left, progress),
        lerp(top, to.top, progress),
        lerp(width, to.width, progress),
        lerp(height, to.height, progress),
    )
}

internal fun fittedImageRect(containerSize: Size, imageAspect: Float): PhotoFlightRect {
    if (containerSize.isEmpty() || !containerSize.width.isFinite() || !containerSize.height.isFinite() ||
        !imageAspect.isFinite() || imageAspect <= 0f
    ) {
        return PhotoFlightRect(0f, 0f, 0f, 0f)
    }
    val width = minOf(containerSize.width, containerSize.height * imageAspect)
    val height = minOf(containerSize.height, containerSize.width / imageAspect)
    return PhotoFlightRect((containerSize.width - width) / 2f, (containerSize.height - height) / 2f, width, height)
}

/** A zero-sized or partially clipped image has no full-image flight endpoint. */
internal fun LayoutCoordinates.photoFlightRect(image: ImageBitmap): PhotoFlightRect? {
    val box = findRootCoordinates().localBoundingBoxOf(this, clipBounds = false)
    val fit = fittedImageRect(box.size, image.width.toFloat() / image.height)
    if (fit.width <= 0f || fit.height <= 0f) return null
    val left = box.left + fit.left
    val top = box.top + fit.top
    val visible = boundsInRoot()
    // Allow subpixel rounding at layout boundaries.
    if (left < visible.left - 0.5f || top < visible.top - 0.5f ||
        left + fit.width > visible.right + 0.5f || top + fit.height > visible.bottom + 0.5f
    ) return null
    return fit.copy(left = left, top = top)
}

internal fun ImageBitmap.hasSamePhotoAspect(other: ImageBitmap): Boolean =
    width.toLong() * other.height == height.toLong() * other.width

internal class PhotoFlightAnchor(val captureId: String, val rect: PhotoFlightRect, val thumbnail: ImageBitmap)

internal class PhotoFlight(
    val captureId: String,
    val thumbnail: ImageBitmap,
    val from: PhotoFlightRect,
    val to: PhotoFlightRect,
    val returning: Boolean,
) {
    // Hand off visibility only once the overlay image has a laid-out layer.
    var placed by mutableStateOf(false)
}

internal class PhotoFlightState {
    private class Request(val source: PhotoFlightAnchor, val returning: Boolean)

    private var pending by mutableStateOf<Request?>(null)
    var overlayReady by mutableStateOf(false)
    var active by mutableStateOf<PhotoFlight?>(null)
        private set
    var viewerSource: (() -> PhotoFlightAnchor?)? = null

    fun requestOpen(source: PhotoFlightAnchor?) {
        cancel()
        pending = source?.let { Request(it, returning = false) }
    }

    fun requestReturn(captureId: String?) {
        val source = if (active == null && pending == null) viewerSource?.invoke() else null
        cancel()
        pending = source?.takeIf { it.captureId == captureId }?.let { Request(it, returning = true) }
    }

    fun target(anchor: PhotoFlightAnchor, returning: Boolean) {
        active?.let {
            if (it.returning == returning && it.captureId == anchor.captureId &&
                (it.to != anchor.rect || !it.thumbnail.hasSamePhotoAspect(anchor.thumbnail))
            ) cancel()
        }
        val request = pending ?: return
        val source = request.source
        if (request.returning != returning || source.captureId != anchor.captureId) return
        pending = null
        if (source.thumbnail.hasSamePhotoAspect(anchor.thumbnail)) {
            active = PhotoFlight(source.captureId, source.thumbnail, source.rect, anchor.rect, returning)
        }
    }

    fun hidesGrid(captureId: String): Boolean =
        overlayReady && active?.captureId == captureId

    fun hidesViewer(captureId: String): Boolean =
        overlayReady && active?.let { !it.returning && it.captureId == captureId } == true

    fun isOpening(captureId: String): Boolean =
        pending?.let { !it.returning && it.source.captureId == captureId } == true ||
            active?.let { !it.returning && it.captureId == captureId } == true

    fun cancel() {
        pending = null
        active = null
    }

    fun finish(flight: PhotoFlight) {
        if (active === flight) active = null
    }

    @Composable
    fun ExpirePendingRequest() {
        val request = pending ?: return
        LaunchedEffect(request) {
            repeat(2) { withFrameNanos {} }
            if (pending === request) pending = null
        }
    }
}

@Composable
internal fun PhotoFlightOverlay(state: PhotoFlightState) {
    val host = LocalGlassOverlayHost.current ?: return
    DisposableEffect(state) {
        onDispose { state.cancel() }
    }
    if (!LocalMotionPolicy.current.animate || host.hasOverlay) {
        SideEffect { state.cancel() }
        return
    }
    state.ExpirePendingRequest()
    val flight = state.active
    if (flight != null) {
        val clock = LocalBackdropClock.current
        DisposableEffect(clock, flight) {
            val lock = clock?.lockPhase()
            onDispose { lock?.close() }
        }
    }
    // A shell-less entry is removed immediately by the host, including on interruption.
    GlassOverlay(host, modal = false, scrim = Color.Transparent, replacementKey = state) {
        var origin by remember { mutableStateOf<Offset?>(null) }
        DisposableEffect(state) {
            onDispose { state.overlayReady = false }
        }
        Box(
            Modifier.fillMaxSize().onGloballyPositioned {
                origin = it.localPositionOf(it.findRootCoordinates(), Offset.Zero)
                state.overlayReady = true
            }.drawWithContent {
                drawContent()
                val active = state.active ?: return@drawWithContent
                val localOrigin = origin ?: return@drawWithContent
                if (!active.placed) {
                    // Endpoints are delivered during layout. Draw the source on this frame even
                    // when the measured Image can only join the overlay on the next composition.
                    val from = active.from
                    val image = active.thumbnail
                    withTransform({
                        translate(from.left + localOrigin.x, from.top + localOrigin.y)
                        scale(from.width / image.width, from.height / image.height, pivot = Offset.Zero)
                    }) { drawImage(image) }
                }
            },
        ) {
            val localOrigin = origin
            val active = state.active
            if (localOrigin != null && active != null) {
                FlightImage(active, localOrigin, state)
            }
        }
    }
}

@Composable
private fun FlightImage(flight: PhotoFlight, localOrigin: Offset, state: PhotoFlightState) {
    val progress = remember(flight) { Animatable(0f) }
    val local = flight.to.topLeft + localOrigin
    val placement = IntOffset(local.x.roundToInt(), local.y.roundToInt())
    val density = LocalDensity.current
    Image(
        bitmap = flight.thumbnail,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier
            .absoluteOffset { placement }
            .requiredSize(with(density) { flight.to.width.toDp() }, with(density) { flight.to.height.toDp() })
            .onGloballyPositioned { flight.placed = true }
            .graphicsLayer {
                val rect = flight.from.interpolate(flight.to, progress.value)
                alpha = if (state.active === flight) 1f else 0f
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = if (size.width > 0f) rect.width / size.width else 1f
                scaleY = if (size.height > 0f) rect.height / size.height else 1f
                translationX = rect.left + localOrigin.x - placement.x
                translationY = rect.top + localOrigin.y - placement.y
            }
            .testTag("photo_flight")
            .semantics { hideFromAccessibility() },
    )
    LaunchedEffect(flight) {
        val spec = if (flight.returning) {
            MotionTokens.spec<Float>(MotionTokens.Pace.Medium, MotionTokens.Leaving)
        } else MotionTokens.spec(MotionTokens.Pace.Long)
        progress.animateTo(1f, spec)
        state.finish(flight)
    }
}
