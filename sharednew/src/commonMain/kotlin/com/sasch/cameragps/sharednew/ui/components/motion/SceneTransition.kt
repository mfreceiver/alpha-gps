package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.ui.components.glass.GlassOverlayHost
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.components.glass.glassRimBrush
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.GlassToken
import com.sasch.cameragps.sharednew.ui.theme.GlassTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy

internal val sceneLog = logging("AlphaScene")

class ScenePending internal constructor(
    val kind: SceneKind,
    val key: Any,
    val generation: Long,
    val returning: Boolean,
    internal val source: SceneEndpoint,
    internal val anchor: SceneAnchor,
    internal val fallback: FallbackMotion,
    internal val pendingWindowMs: Long,
) {
    internal var firstFrameNanos: Long? = null
    internal var frameNanos: Long? = null
    internal val waitedMs: Long
        get() = ((frameNanos ?: 0L) - (firstFrameNanos ?: 0L)) / NanosPerMillisecond
    internal var loggedMissingSafeBounds = false
}

class SceneActive internal constructor(
    val kind: SceneKind,
    val key: Any,
    val generation: Long,
    val returning: Boolean,
    val from: Rect,
    to: Rect,
    val fromScale: Float,
    val toScale: Float,
    internal val source: SceneEndpoint,
    target: SceneEndpoint,
    internal val drawing: SceneDrawing,
    internal val fallback: FallbackMotion,
    internal val pendingWindowMs: Long,
    internal val waitedMs: Long,
) {
    internal var target = target
    private val initialTarget = to
    val to: Rect get() = (drawing as? SceneDrawing.Photo)?.destination ?: initialTarget
    internal val fraction = mutableFloatStateOf(0f)
    val progress: State<Float> get() = fraction
    internal var shellContent: SceneShellContent? = null
}

/** One scene slot per window. Capture immediately before committing navigation. */
@Stable
class SceneTransitionHost internal constructor(
    private val scope: CoroutineScope,
    private val clock: BackdropClock?,
    private val animate: () -> Boolean,
    private val scale: () -> Float,
) {
    private val activeState = mutableStateOf<SceneActive?>(null)
    private val pendingState = mutableStateOf<ScenePending?>(null)
    private val fallbackState = mutableStateOf<SceneFallbackEvent?>(null)
    /** The current destination fallback, until consumed, expired, or interrupted. */
    val fallback: State<SceneFallbackEvent?> get() = fallbackState
    val active: State<SceneActive?> get() = activeState
    val pending: State<ScenePending?> get() = pendingState

    private val endpoints = mutableSetOf<SceneEndpoint>()
    private val overlays = mutableStateListOf<SceneOverlay>()
    private var generation = 0L
    private var phaseLock: AutoCloseable? = null
    private var pendingJob: Job? = null
    private var flightJob: Job? = null
    private var fallbackExpiry: Job? = null
    private var viewport by mutableStateOf<SceneViewport?>(null)
    private var insets = IntRect.Zero

    /** Captures a laid-out title immediately before committing its destination. */
    fun captureTitle(
        key: Any,
        returning: Boolean = false,
        fallback: FallbackMotion = FallbackMotion.Fade,
        pendingWindowMs: Long = DefaultPendingWindowMs,
    ): CaptureResult = capture(SceneKind.Title, key, returning, fallback, pendingWindowMs)

    /** Captures a laid-out shell immediately before committing its destination. */
    fun captureShell(
        key: Any,
        returning: Boolean = false,
        fallback: FallbackMotion = FallbackMotion.Fade,
        pendingWindowMs: Long = DefaultPendingWindowMs,
    ): CaptureResult = capture(SceneKind.Shell, key, returning, fallback, pendingWindowMs)

    /** Captures a grid thumbnail or a settled viewer photo before changing pages. */
    fun capturePhoto(
        key: SceneKey.Photo,
        returning: Boolean = false,
        fallback: FallbackMotion = FallbackMotion.Fade,
        pendingWindowMs: Long = DefaultPendingWindowMs,
    ): CaptureResult = capture(SceneKind.Photo, key, returning, fallback, pendingWindowMs)

    /** Retires matching scene work. A null key retires the entire slot. */
    fun cancel(key: Any? = null) = cancelScene("explicit cancellation", key = key)

    internal fun cancelPhoto() {
        val key = sceneKey
        if (key is SceneKey.Photo) cancel(key)
    }

    /**
     * Ends the waiting or flying [kind]/[key] scene the way a failed handoff ends, instead of
     * being cut in by a plain [cancel]. A waiting scene's destination plays the fallback its
     * edge declared; a flying one leaves its destination, which is already on screen, as it is
     * and lands the shared element at once. Returns false when no such scene is waiting or flying.
     */
    fun fallback(kind: SceneKind, key: Any, reason: String): Boolean {
        val request = pendingState.value
        if (request != null && request.kind == kind && request.key == key) {
            publishFallback(request, reason)
            return true
        }
        val scene = activeState.value
        if (scene != null && scene.kind == kind && scene.key == key) {
            fallback(scene, reason, waitedMs = 0L)
            return true
        }
        return false
    }

    /** [waitedMs] adds the time an airborne scene spent waiting for its target to come back. */
    private fun fallback(scene: SceneActive, reason: String, waitedMs: Long) {
        publishFallback(
            SceneFallbackEvent(
                scene.key, scene.generation, scene.kind, scene.returning,
                scene.fallback, scene.waitedMs + waitedMs, reason, afterTakeoff = true,
            ),
            scene.pendingWindowMs,
        )
    }

    internal fun cancelScene(reason: String, key: Any? = null) {
        pendingState.value?.takeIf { key == null || it.key == key }?.let {
            log("cancel", it.kind, it.key, it.returning, it.generation, reason, stage = "pending")
            clearPending()
        }
        activeState.value?.takeIf { key == null || it.key == key }?.let {
            log("cancel", it.kind, it.key, it.returning, it.generation, reason, stage = "flight")
            clearFlight()
        }
        fallbackState.value?.takeIf { key == null || it.key == key }?.let {
            log("cancel", it.kind, it.key, it.returning, it.generation, reason, stage = "fallback")
            consumeFallback(it.generation)
        }
    }

    private fun log(
        phase: String,
        kind: SceneKind,
        key: Any,
        returning: Boolean,
        generation: Long,
        reason: String? = null,
        timing: String = "",
        stage: String? = null,
    ) {
        sceneLog.i {
            val stageField = stage?.let { " stage=$it" }.orEmpty()
            val reasonField = reason?.let { " reason=$it" }.orEmpty()
            "phase=$phase$stageField kind=$kind key=$key returning=$returning generation=$generation$timing$reasonField"
        }
    }

    private fun clearPending() {
        pendingState.value = null
        pendingJob?.cancel()
        pendingJob = null
    }

    private fun clearFlight() {
        activeState.value?.shellContent = null
        activeState.value = null
        flightJob?.cancel()
        flightJob = null
        phaseLock?.close()
        phaseLock = null
    }

    /** Retires the fallback only if it still belongs to [generation]. */
    fun consumeFallback(generation: Long) {
        if (fallbackState.value?.generation != generation) return
        fallbackState.value = null
        fallbackExpiry?.cancel()
        fallbackExpiry = null
    }

    /** A mounted destination owns the event through the end of its entrance. */
    internal fun beginFallback(generation: Long) {
        if (fallbackState.value?.generation != generation) return
        fallbackExpiry?.cancel()
        fallbackExpiry = null
    }

    /** Read from the draw/layer callback on the real shell only. */
    fun hidesShell(key: Any): Boolean =
        drawableScene()?.let { it.kind == SceneKind.Shell && it.key == key } == true

    /** Accepts a source snapshot or reports why the caller must use its pre-commit fallback. */
    fun capture(
        kind: SceneKind,
        key: Any,
        returning: Boolean = false,
        fallback: FallbackMotion = FallbackMotion.Fade,
        pendingWindowMs: Long = DefaultPendingWindowMs,
    ): CaptureResult {
        val opening = drawableScene()?.takeIf {
            kind == SceneKind.Photo && it.kind == kind && it.key == key && returning &&
                !it.returning && it.target.photoEnabled()
        }
        val reverseAnchor = (opening?.drawing as? SceneDrawing.Photo)?.let {
            SceneAnchor.Photo(it.rectAt(opening.progress.value), it.bitmap, it.bitmap)
        }
        val interruption = when {
            activeState.value != null && reverseAnchor == null -> "interrupted by active flight"
            pendingState.value?.let { it.returning != returning } == true -> "interrupted by opposite pending direction"
            else -> null
        }
        cancelScene(if (interruption != null) "interrupted by new capture" else "replaced by new capture")
        val attempt = ++generation
        fun fail(failure: CaptureFailure, detail: String): CaptureResult.NotCaptured {
            log("capture", kind, key, returning, attempt, detail)
            return CaptureResult.NotCaptured(failure, detail)
        }
        if (interruption != null) return fail(CaptureFailure.Interrupted, interruption)
        policyBlockedReason()?.let { return fail(CaptureFailure.DisabledByPolicy, it) }
        if (overlays.any { it.blocksScene(kind) }) return fail(CaptureFailure.BlockedByOverlay, "overlay blocks scene")

        val matching = endpoints.filter {
            it.kind == kind && it.key == key &&
                (kind != SceneKind.Photo || it.photoRole == photoSourceRole(returning) && it.photoEnabled())
        }
        val visible = matching.filter { isInside(it.anchor) }
        val source = opening?.target ?: visible.singleOrNull() ?: return when {
            matching.isEmpty() -> fail(CaptureFailure.NoSource, "source endpoint unregistered")
            matching.none { it.anchor != null } -> fail(CaptureFailure.OutOfBounds, "source anchor missing")
            visible.isEmpty() -> fail(CaptureFailure.OutOfBounds, "source anchor outside safe bounds")
            else -> fail(CaptureFailure.Interrupted, "multiple source endpoints inside safe bounds")
        }
        val request = ScenePending(
            kind, key, attempt, returning, source, reverseAnchor ?: checkNotNull(source.anchor),
            fallback, pendingWindowMs.coerceAtLeast(0L),
        )
        pendingState.value = request
        // Frame timestamps measure elapsed time independently of the animation scale and refresh rate.
        // Keep the latest timestamp as the flight's time base if the target lays out late.
        pendingJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            do {
                withFrameNanos {
                    if (request.firstFrameNanos == null) request.firstFrameNanos = it
                    request.frameNanos = it
                    if (request.kind == SceneKind.Photo) {
                        findPhotoTarget(request.key, request.returning)?.let { endpoint ->
                            tryStart(request, endpoint, endpoint.anchor)
                        }
                    }
                }
            } while (pendingState.value === request && request.waitedMs < request.pendingWindowMs)
            if (pendingState.value === request) {
                publishFallback(request, "target timed out after ${request.pendingWindowMs} ms")
            }
        }
        return CaptureResult.Captured(attempt)
    }

    private fun publishFallback(request: ScenePending, reason: String) = publishFallback(
        SceneFallbackEvent(
            request.key, request.generation, request.kind, request.returning,
            request.fallback, request.waitedMs, reason,
        ),
        request.pendingWindowMs,
    )

    private fun publishFallback(event: SceneFallbackEvent, windowMs: Long) {
        fallbackExpiry?.cancel()
        fallbackState.value = event
        clearPending()
        clearFlight()
        log("fallback", event.kind, event.key, event.returning, event.generation,
            event.reason, timing = " motion=${event.motion} waitedMs=${event.waitedMs}" +
                if (event.afterTakeoff) " afterTakeoff=true" else "")
        fallbackExpiry = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val start = withFrameNanos { it }
            while ((withFrameNanos { it } - start) / NanosPerMillisecond < windowMs) {
                // Give the destination one window to pick up the event.
            }
            consumeFallback(event.generation)
        }
    }

    private fun policyBlockedReason(): String? = when {
        !animate() -> "motion disabled or window unfocused"
        !(scale() > 0f) -> "duration scale is not positive"
        else -> null
    }

    internal fun blockedReason(): String? =
        policyBlockedReason() ?: if (overlays.any { it.blocksScene(sceneKind) }) "overlay blocks scene" else null

    internal fun addOverlay(overlay: SceneOverlay) {
        overlays.add(overlay)
        if (overlay.blocksScene(sceneKind)) cancelScene("overlay blocks scene")
    }

    internal fun removeOverlay(overlay: SceneOverlay) {
        overlays.remove(overlay)
    }

    internal fun place(bounds: Rect, rootSize: IntSize) {
        updateViewport(SceneViewport(bounds, rootSize))
    }

    internal fun setInsets(insets: IntRect) {
        if (this.insets == insets) return
        this.insets = insets
        cancelNonPhotoScene("safe drawing insets changed")
    }

    private fun updateViewport(next: SceneViewport) {
        if (viewport == next) return
        if (viewport != null) cancelNonPhotoScene("viewport changed")
        viewport = next
    }

    private val sceneKind: SceneKind?
        get() = pendingState.value?.kind ?: activeState.value?.kind ?: fallbackState.value?.kind

    private val sceneKey: Any?
        get() = pendingState.value?.key ?: activeState.value?.key ?: fallbackState.value?.key

    internal fun cancelNonPhotoScene(reason: String) {
        if (sceneKind != SceneKind.Photo) cancelScene(reason)
    }

    internal fun register(endpoint: SceneEndpoint) {
        endpoint.attachment++
        endpoints.add(endpoint)
    }

    internal fun unregister(endpoint: SceneEndpoint) {
        endpoints.remove(endpoint)
        endpoint.anchor = null
        endpoint.presented = false
        val scene = activeState.value
        when {
            scene?.kind == SceneKind.Photo -> Unit
            scene?.target === endpoint -> cancelScene("target endpoint unregistered")
            scene?.source === endpoint -> cancelScene("source endpoint unregistered")
        }
        // The committed navigation may remove the captured page before measuring its replacement.
        // Pending owns only the measured snapshot, so this expected removal does not lose it.
    }

    internal fun update(endpoint: SceneEndpoint, anchor: SceneAnchor?) {
        val before = endpoint.anchor
        endpoint.anchor = anchor
        if (endpoint !in endpoints) return

        val scene = activeState.value
        if (scene != null && scene.kind != SceneKind.Photo && (scene.target === endpoint || scene.source === endpoint) && before != anchor) {
            val role = if (scene.source === endpoint) "source" else "target"
            cancelScene("$role anchor changed during flight")
            return
        }
        val request = pendingState.value ?: return
        if (request.kind == SceneKind.Photo) {
            if (!endpoint.isPhotoTarget(request.key, request.returning) ||
                !endpoint.photoEnabled() || !isInside(anchor)
            ) return
        } else if (request.source === endpoint) {
            if (request.anchor != anchor) cancelScene("source anchor changed while pending")
            return
        }
        if (request.kind != endpoint.kind || request.key != endpoint.key) return
        tryStart(request, endpoint, anchor)
    }

    private fun findPhotoTarget(key: Any, returning: Boolean): SceneEndpoint? =
        endpoints.firstOrNull { it.isPhotoTarget(key, returning) && it.photoEnabled() && isInside(it.anchor) }

    private fun tryStart(request: ScenePending, endpoint: SceneEndpoint, anchor: SceneAnchor?) {
        val safe = safeBounds()
        if (safe == null) {
            if (!request.loggedMissingSafeBounds) {
                request.loggedMissingSafeBounds = true
                log("pending", request.kind, request.key, request.returning, request.generation, "safe bounds unavailable")
            }
            return
        }
        blockedReason()?.let {
            cancelScene(it)
            return
        }
        val mismatch = when {
            anchor == null -> "target anchor missing"
            endpoint.presented && request.kind != SceneKind.Photo -> "target already presented"
            else -> when {
                !isInside(anchor) -> "target anchor outside safe bounds"
                request.kind != SceneKind.Photo && !isInside(request.anchor) -> "source anchor outside safe bounds"
                else -> null
            }
        }
        if (mismatch != null) {
            publishFallback(request, mismatch)
            return
        }
        val drawing = sceneDrawing(request.anchor, checkNotNull(anchor), safe.height)
        if (drawing == null) {
            publishFallback(request, if (request.kind == SceneKind.Photo) "photo aspect ratio mismatch"
            else "source and target cannot be drawn together")
            return
        }
        start(request, endpoint, anchor, drawing)
    }

    private fun start(
        request: ScenePending,
        target: SceneEndpoint,
        anchor: SceneAnchor,
        drawing: SceneDrawing,
    ) {
        val scene = SceneActive(
            request.kind, request.key, request.generation, request.returning,
            request.anchor.rect, anchor.rect, drawing.fromScale, drawing.toScale, request.source, target, drawing,
            request.fallback, request.pendingWindowMs, request.waitedMs,
        )
        clearPending()
        phaseLock = clock?.lockPhase()
        activeState.value = scene
        log("takeoff", scene.kind, scene.key, scene.returning, scene.generation, timing = " waitedMs=${scene.waitedMs}")
        val pace = if (request.returning) MotionTokens.Pace.Medium else MotionTokens.Pace.Long
        flightJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var firstFrame = request.frameNanos
            var lastFrame = firstFrame
            var elapsed = 0.0
            var missingTargetNanos = 0L
            var waitingForPhoto = false
            while (activeState.value === scene) {
                // Start at the layout handoff's vsync. Read scale on each tick so changing it to
                // zero can retire the proxy without waiting for a recomposition or a tween to end.
                withFrameNanos { now ->
                    val durationScale = scale()
                    val blocked = blockedReason()
                    if (blocked != null) {
                        cancelScene(blocked)
                        return@withFrameNanos
                    }
                    val started = firstFrame ?: now.also { firstFrame = it }
                    val previous = lastFrame ?: now
                    lastFrame = now
                    if (drawing is SceneDrawing.Photo) {
                        val targetEndpoint = findPhotoTarget(scene.key, scene.returning)
                        val photo = targetEndpoint?.anchor as? SceneAnchor.Photo
                        if (photo == null) {
                            waitingForPhoto = true
                            missingTargetNanos += now - previous
                            val missingMs = missingTargetNanos / NanosPerMillisecond
                            if (missingMs >= scene.pendingWindowMs) {
                                fallback(scene, "photo target did not return within ${scene.pendingWindowMs} ms", missingMs)
                            }
                            return@withFrameNanos
                        }
                        if (!drawing.bitmap.hasSamePhotoAspect(photo.image)) {
                            fallback(scene, "photo aspect ratio mismatch", missingTargetNanos / NanosPerMillisecond)
                            return@withFrameNanos
                        }
                        scene.target = targetEndpoint
                        drawing.redirect(photo.rect, scene.progress.value)
                        if (waitingForPhoto) {
                            waitingForPhoto = false
                            return@withFrameNanos
                        }
                    }
                    elapsed += (now - previous) / durationScale.toDouble()
                    val time = (elapsed / (pace.ms * NanosPerMillis)).toFloat().coerceIn(0f, 1f)
                    scene.fraction.floatValue = MotionTokens.Regular.transform(time)
                    if (time == 1f && activeState.value === scene) {
                        val durationMs = (now - started) / NanosPerMillisecond
                        log("landed", scene.kind, scene.key, scene.returning, scene.generation, timing = " durationMs=$durationMs")
                        clearFlight()
                    }
                }
            }
        }
    }

    internal fun holdsDestination(kind: SceneKind, key: Any, returning: Boolean): Boolean =
        pendingState.value?.let { it.kind == kind && it.key == key && it.returning == returning } == true &&
            blockedReason() == null

    internal fun holdsEndpoint(endpoint: SceneEndpoint): Boolean =
        pendingState.value?.let {
            (if (it.kind == SceneKind.Photo) endpoint.isPhotoTarget(it.key, it.returning)
            else it.source !== endpoint) && holdsDestination(endpoint.kind, endpoint.key, it.returning)
        } == true

    internal fun hidesEndpoint(endpoint: SceneEndpoint): Boolean =
        holdsEndpoint(endpoint) || drawableScene()?.let {
            it.source === endpoint || it.target === endpoint ||
                (it.kind == SceneKind.Photo && endpoint.isPhotoTarget(it.key, it.returning))
        } == true

    internal fun drawableScene(): SceneActive? = activeState.value?.takeIf { blockedReason() == null }

    internal fun releaseShellContent(content: SceneShellContent) {
        val scene = activeState.value ?: return
        if (scene.shellContent === content) scene.shellContent = null
    }

    private fun safeBounds(): Rect? {
        val placed = viewport ?: return null
        return placed.bounds.intersect(
            Rect(
                insets.left.toFloat(), insets.top.toFloat(),
                (placed.rootSize.width - insets.right).toFloat(),
                (placed.rootSize.height - insets.bottom).toFloat(),
            ),
        ).takeUnless { it.isEmpty }
    }

    private fun isInside(anchor: SceneAnchor?): Boolean =
        anchor != null && safeBounds()?.covers(anchor.rect) == true

    internal fun draw(scope: DrawScope, material: GlassToken, accent: Color) {
        val scene = drawableScene() ?: return
        val placed = viewport ?: return
        val clip = safeBounds()?.translate(-placed.bounds.topLeft) ?: return
        with(scope) {
            clipRect(clip.left, clip.top, clip.right, clip.bottom) {
                val progress = scene.progress.value
                val origin = placed.bounds.topLeft
                scene.drawing.draw(this, progress, origin, material, accent)
                scene.shellContent?.draw(this, progress, origin)
            }
        }
    }
}

/**
 * Captures the declared flight before the caller commits the state change. A spec without a flight
 * retires the scene it replaces, so nothing keeps flying or waiting over a slide or a cut.
 */
fun SceneTransitionHost.capture(spec: TransitionSpec): CaptureResult {
    val recipe = spec.recipe as? TransitionRecipe.Flight
    if (recipe == null) {
        cancelScene("replaced by a non-flight transition")
        return CaptureResult.NotCaptured(CaptureFailure.NoFlight, "recipe has no flight")
    }
    return capture(recipe.kind, recipe.key, recipe.returning, recipe.fallback, spec.pendingWindowMs)
}

private data class SceneViewport(val bounds: Rect, val rootSize: IntSize)

internal class SceneOverlay(private val host: GlassOverlayHost) {
    fun blocksScene(@Suppress("UNUSED_PARAMETER") kind: SceneKind?): Boolean = host.hasOverlay
}

val LocalSceneTransitionHost = compositionLocalOf<SceneTransitionHost?> { null }

@Composable
internal fun rememberSceneTransitionHost(): SceneTransitionHost {
    val scope = rememberCoroutineScope()
    val clock = LocalBackdropClock.current
    val window = LocalWindowInfo.current
    val size = window.containerSize
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val locale = LocalLocaleList.current
    val policy = LocalMotionPolicy.current
    val animate = rememberUpdatedState(policy.animate)
    val latestPolicy = rememberUpdatedState(policy)
    val host = remember(scope, clock, window, density, direction, locale) {
        SceneTransitionHost(
            scope, clock,
            animate = { animate.value && window.isWindowFocused },
            scale = { latestPolicy.value.scale },
        )
    }
    DisposableEffect(host, size) {
        onDispose { host.cancelNonPhotoScene("window size changed") }
    }
    DisposableEffect(host) { onDispose { host.cancelScene("scene host disposed") } }
    LaunchedEffect(host) {
        snapshotFlow { host.blockedReason() }
            .distinctUntilChangedBy { it != null }
            .collect { reason -> if (reason != null) host.cancelScene(reason) }
    }
    return host
}

@Composable
internal fun ObserveSceneOverlay(host: SceneTransitionHost, overlay: GlassOverlayHost) {
    DisposableEffect(host, overlay) {
        val entry = SceneOverlay(overlay)
        host.addOverlay(entry)
        onDispose { host.removeOverlay(entry) }
    }
}

@Composable
internal fun BoxScope.SceneTransitionLayer(host: SceneTransitionHost) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing
    val insets = IntRect(
        safeDrawing.getLeft(density, direction), safeDrawing.getTop(density),
        safeDrawing.getRight(density, direction), safeDrawing.getBottom(density),
    )
    SideEffect { host.setInsets(insets) }
    val material = GlassTokens.of(GlassLevel.Modal, AlphaTheme.colors.isDark)
    val accent = AlphaTheme.colors.accent
    Box(
        Modifier.matchParentSize()
            .onGloballyPositioned { host.place(it.sceneRect(), it.findRootCoordinates().size) }
            .drawBehind { host.draw(this, material, accent) },
    )
}

private fun photoSourceRole(returning: Boolean) = if (returning) ScenePhotoRole.Viewer else ScenePhotoRole.Grid

internal class SceneEndpoint(
    val key: Any,
    val kind: SceneKind,
    val photoRole: ScenePhotoRole? = null,
    val photoEnabled: () -> Boolean = { true },
) {
    fun isPhotoTarget(key: Any, returning: Boolean) =
        kind == SceneKind.Photo && this.key == key && photoRole != photoSourceRole(returning)

    var attachment = 0
    var anchor: SceneAnchor? = null
    var presented = false
}

internal sealed interface SceneAnchor {
    val rect: Rect

    data class Photo(
        override val rect: Rect,
        val image: ImageBitmap,
        val thumbnail: ImageBitmap?,
    ) : SceneAnchor

    data class Title(
        override val rect: Rect,
        val layout: TextLayoutResult,
        val textSize: Float,
        val lineStart: Offset,
        val color: Color,
    ) : SceneAnchor

    data class Shell(
        override val rect: Rect,
        val radius: Float,
        val primary: Boolean,
    ) : SceneAnchor
}

/** Connect [onTextLayout] to the same Text that receives [sceneTitleEndpoint]. */
@Stable
class SceneTitleEndpoint internal constructor(
    internal val host: SceneTransitionHost,
    internal val endpoint: SceneEndpoint,
    private val text: String,
    private val fallbackColor: Color,
) {
    private var rect: Rect? = null
    private var layout: TextLayoutResult? = null
    private var positionedIn = -1

    val onTextLayout: (TextLayoutResult) -> Unit = {
        layout = it
        report()
    }

    internal fun place(coordinates: LayoutCoordinates) {
        rect = coordinates.visibleSceneRect()
        positionedIn = endpoint.attachment
        report()
    }

    private fun report() {
        if (positionedIn != endpoint.attachment) return
        val result = layout ?: return
        val bounds = rect
        val input = result.layoutInput
        val textUnit = input.style.fontSize
        val sizePx = if (textUnit.isSp) with(input.density) { textUnit.toPx() } else 0f
        val anchor = if (bounds != null && input.text.text == text && text.isNotEmpty() &&
            result.lineCount == 1 && !result.hasVisualOverflow && !result.isLineEllipsized(0) &&
            sizePx.isFinite() && sizePx > 0f
        ) {
            val x = if (input.layoutDirection == LayoutDirection.Rtl) result.getLineRight(0)
            else result.getLineLeft(0)
            SceneAnchor.Title(
                bounds, result, sizePx, Offset(x, result.firstBaseline),
                input.style.color.takeOrElse { fallbackColor },
            )
        } else null
        host.update(endpoint, anchor)
    }
}

/** [enabled] must be false while a sticky header, title island, or other chrome obscures the text. */
@Composable
fun rememberSceneTitleEndpoint(key: Any?, text: String, enabled: Boolean = true): SceneTitleEndpoint? {
    val host = LocalSceneTransitionHost.current ?: return null
    if (key == null || !enabled || !LocalGlassNavigationTarget.current) return null
    val color = LocalContentColor.current
    return remember(host, key, text, color) {
        SceneTitleEndpoint(host, SceneEndpoint(key, SceneKind.Title), text, color)
    }
}

/** Apply at the text's own bounds, inside any padding. Only the text draw is gated. */
fun Modifier.sceneTitleEndpoint(endpoint: SceneTitleEndpoint?): Modifier {
    if (endpoint == null) return this
    return then(SceneRegistration(endpoint.host, endpoint.endpoint))
        .onGloballyPositioned(endpoint::place)
        .drawWithContent {
            if (!endpoint.host.hidesEndpoint(endpoint.endpoint)) {
                endpoint.endpoint.presented = true
                drawContent()
            }
        }
}

/** Apply to the fitted image's container, so only its paint is suppressed during a handoff. */
@Composable
fun Modifier.scenePhotoEndpoint(
    key: SceneKey.Photo,
    image: ImageBitmap,
    thumbnail: ImageBitmap?,
    role: ScenePhotoRole,
    enabled: Boolean = true,
): Modifier = scenePhotoEndpoint(key, image, thumbnail, role) { enabled }

@Composable
internal fun Modifier.scenePhotoEndpoint(
    key: SceneKey.Photo,
    image: ImageBitmap,
    thumbnail: ImageBitmap?,
    role: ScenePhotoRole,
    enabled: () -> Boolean,
): Modifier {
    val host = LocalSceneTransitionHost.current ?: return this
    if (!LocalGlassNavigationTarget.current) return this
    val currentEnabled = rememberUpdatedState(enabled)
    val endpoint = remember(host, key, role) {
        SceneEndpoint(key, SceneKind.Photo, role) { currentEnabled.value() }
    }
    val placement = remember(endpoint) { PhotoEndpointPlacement() }
    fun update() {
        if (placement.attachment != endpoint.attachment) return
        val fit = placement.coordinates?.photoFlightRect(image)
        host.update(endpoint, fit?.let {
            SceneAnchor.Photo(Rect(it.topLeft, Size(it.width, it.height)), image, thumbnail)
        })
    }
    SideEffect { update() }
    return then(SceneRegistration(host, endpoint)).onGloballyPositioned {
        placement.coordinates = it
        placement.attachment = endpoint.attachment
        update()
    }.drawWithContent {
        if (!host.hidesEndpoint(endpoint)) drawContent()
    }
}

private class PhotoEndpointPlacement {
    var attachment = -1
    var coordinates: LayoutCoordinates? = null
}

/** Report the frame of a uniformly rounded shell. Gate its paint with [SceneTransitionHost.hidesShell]. */
@Composable
fun Modifier.sceneShellEndpoint(
    key: Any?,
    shape: Shape,
    primary: Boolean = false,
    enabled: Boolean = true,
): Modifier {
    val host = LocalSceneTransitionHost.current ?: return this
    if (key == null || !enabled || !LocalGlassNavigationTarget.current) return this
    val direction = LocalLayoutDirection.current
    val density = LocalDensity.current
    val endpoint = remember(host, key, shape, primary) { SceneEndpoint(key, SceneKind.Shell) }
    return then(SceneRegistration(host, endpoint)).onGloballyPositioned { coordinates ->
        val rect = coordinates.visibleSceneRect()
        val radius = rect?.let { shape.uniformRadius(it.size, direction, density) }
        host.update(endpoint, if (rect != null && radius != null) SceneAnchor.Shell(rect, radius, primary) else null)
    }.drawWithContent {
        if (!host.holdsEndpoint(endpoint)) {
            if (!host.hidesShell(key)) endpoint.presented = true
            drawContent()
        }
    }
}

/**
 * Keep the real card contents above its moving fill. Apply to the content slot inside the shell,
 * with its normal layout and input. Only that slot's drawing is recorded during the takeover.
 */
@Composable
fun Modifier.sceneShellContent(key: Any?): Modifier {
    val host = LocalSceneTransitionHost.current ?: return this
    if (key == null) return this
    val layer = rememberGraphicsLayer()
    val content = remember(host, key, layer) { SceneShellContent(layer) }
    DisposableEffect(host, content) { onDispose { host.releaseShellContent(content) } }
    return onGloballyPositioned { content.rect = it.visibleSceneRect() }.drawWithContent {
        // A destination card stays blank while the request that will fill it is still waiting.
        if (host.holdsDestination(SceneKind.Shell, key, returning = false)) return@drawWithContent
        val scene = host.drawableScene()
        val rect = content.rect
        if (scene?.kind == SceneKind.Shell && scene.key == key && rect != null && scene.to.covers(rect)) {
            layer.record { this@drawWithContent.drawContent() }
            scene.shellContent = content
        } else {
            if (layer.size != IntSize.Zero) layer.record(size = IntSize.Zero) {}
            drawContent()
        }
    }
}

internal class SceneShellContent(private val layer: GraphicsLayer) {
    var rect: Rect? = null

    fun draw(scope: DrawScope, progress: Float, origin: Offset) {
        val where = rect?.topLeft?.minus(origin) ?: return
        layer.alpha = ((progress - ShellContentStart) / (1f - ShellContentStart)).coerceAtLeast(0f)
        layer.compositingStrategy = LayerCompositingStrategy.ModulateAlpha
        with(scope) { translate(where.x, where.y) { drawLayer(layer) } }
    }
}

private data class SceneRegistration(
    val host: SceneTransitionHost,
    val endpoint: SceneEndpoint,
) : ModifierNodeElement<SceneRegistrationNode>() {
    override fun create() = SceneRegistrationNode(host, endpoint)
    override fun update(node: SceneRegistrationNode) = node.update(host, endpoint)
    override fun InspectorInfo.inspectableProperties() {
        name = "sceneEndpoint"
    }
}

private class SceneRegistrationNode(
    private var host: SceneTransitionHost,
    private var endpoint: SceneEndpoint,
) : Modifier.Node() {
    override fun onAttach() = host.register(endpoint)
    override fun onDetach() = host.unregister(endpoint)

    fun update(host: SceneTransitionHost, endpoint: SceneEndpoint) {
        if (this.host === host && this.endpoint === endpoint) return
        if (isAttached) this.host.unregister(this.endpoint)
        this.host = host
        this.endpoint = endpoint
        if (isAttached) host.register(endpoint)
    }
}

/** Call on non-shared scene content. The settled layout and all input exist from the first frame. */
@Composable
fun Modifier.sceneBodySettle(key: Any?, entering: Boolean, kind: SceneKind = SceneKind.Title): Modifier {
    val host = LocalSceneTransitionHost.current ?: return this
    if (key == null) return this
    return graphicsLayer {
        if (host.holdsDestination(kind, key, returning = !entering)) {
            alpha = 0f
            translationY = 0f
            return@graphicsLayer
        }
        val p = host.bodyProgress(kind, key, entering)
        val shift = if (entering) MotionTokens.PanelShift else -MotionTokens.AnchorShift
        translationY = shift.toPx() * (1f - p)
        alpha = if (entering) (p / BodyEnterFadeEnd).coerceAtMost(1f) else lerp(BodyReturnStartAlpha, 1f, p)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

private fun SceneTransitionHost.bodyProgress(kind: SceneKind, key: Any, entering: Boolean): Float {
    val scene = drawableScene() ?: return 1f
    return if (scene.kind == kind && scene.key == key && scene.returning != entering) {
        scene.progress.value
    } else 1f
}

internal sealed interface SceneDrawing {
    val fromScale: Float get() = 1f
    val toScale: Float get() = 1f

    fun draw(scope: DrawScope, progress: Float, origin: Offset, material: GlassToken, accent: Color)

    class Photo(val bitmap: ImageBitmap, from: Rect, to: Rect) : SceneDrawing {
        private data class Segment(val from: Rect, val to: Rect, val start: Float)

        private var segment by mutableStateOf(Segment(from, to, 0f))
        val destination: Rect get() = segment.to

        fun rectAt(progress: Float): Rect {
            val (from, to, start) = segment
            // A segment that starts at the end of the curve has nothing left to interpolate.
            if (start >= 1f) return to
            return lerp(from, to, ((progress - start) / (1f - start)).coerceIn(0f, 1f))
        }

        /** Continues toward [to] from the rect shown at [progress]. No-op once the curve is done. */
        fun redirect(to: Rect, progress: Float) {
            // The easing can round to 1f one frame before its time ends; a segment started there
            // would divide by zero on the next draw.
            if (destination != to && progress < 1f) segment = Segment(rectAt(progress), to, progress)
        }

        override fun draw(scope: DrawScope, progress: Float, origin: Offset, material: GlassToken, accent: Color) {
            val rect = rectAt(progress).translate(-origin)
            with(scope) {
                withTransform({
                    translate(rect.left, rect.top)
                    scale(rect.width / bitmap.width, rect.height / bitmap.height, Offset.Zero)
                }) { drawImage(bitmap) }
            }
        }
    }

    class Title(from: SceneAnchor.Title, to: SceneAnchor.Title) : SceneDrawing {
        private val large = if (from.textSize > to.textSize) from else to
        private val start = from.rect.topLeft + from.lineStart
        private val end = to.rect.topLeft + to.lineStart
        override val fromScale = from.textSize / large.textSize
        override val toScale = to.textSize / large.textSize

        override fun draw(scope: DrawScope, progress: Float, origin: Offset, material: GlassToken, accent: Color) {
            val anchor = lerp(start, end, progress) - origin
            val factor = lerp(fromScale, toScale, progress)
            with(scope) {
                withTransform({
                    translate(anchor.x, anchor.y)
                    scale(factor, factor, Offset.Zero)
                    translate(-large.lineStart.x, -large.lineStart.y)
                }) { drawText(large.layout, color = large.color) }
            }
        }
    }

    class Shell(private val from: SceneAnchor.Shell, private val to: SceneAnchor.Shell) : SceneDrawing {
        override fun draw(scope: DrawScope, progress: Float, origin: Offset, material: GlassToken, accent: Color) {
            val rect = lerp(from.rect, to.rect, progress).translate(-origin)
            val radius = lerp(from.radius, to.radius, progress).coerceAtMost(rect.minDimension / 2f)
            val wash = when {
                from.primary -> 1f - progress / PrimaryWashEnd
                to.primary -> 1f - (1f - progress) / PrimaryWashEnd
                else -> 0f
            }.coerceIn(0f, 1f) * PrimaryWashAlpha
            with(scope) {
                inset(rect.left, rect.top, size.width - rect.right, size.height - rect.bottom) {
                    drawRoundRect(material.solidFill, cornerRadius = CornerRadius(radius))
                    if (wash > 0f) drawRoundRect(accent.copy(alpha = wash), cornerRadius = CornerRadius(radius))
                    val rim = material.rimWidth.toPx()
                    if (size.minDimension > rim) {
                        inset(rim / 2f) {
                            drawRoundRect(
                                glassRimBrush(material),
                                cornerRadius = CornerRadius((radius - rim / 2f).coerceAtLeast(0f)),
                                style = Stroke(rim),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun sceneDrawing(from: SceneAnchor, to: SceneAnchor, visibleHeight: Float): SceneDrawing? = when {
    from is SceneAnchor.Title && to is SceneAnchor.Title &&
        from.layout.layoutInput.text == to.layout.layoutInput.text -> SceneDrawing.Title(from, to)
    from is SceneAnchor.Shell && to is SceneAnchor.Shell &&
        sizeRatio(from.rect.width, to.rect.width) <= ShellWidthLimit &&
        sizeRatio(from.rect.height, to.rect.height) <= ShellHeightLimit &&
        (from.rect.center - to.rect.center).getDistance() <= visibleHeight * ShellTravelLimit ->
        SceneDrawing.Shell(from, to)
    from is SceneAnchor.Photo && to is SceneAnchor.Photo -> {
        val bitmap = from.thumbnail ?: from.image
        if (bitmap.hasSamePhotoAspect(from.image) && bitmap.hasSamePhotoAspect(to.image)) {
            SceneDrawing.Photo(bitmap, from.rect, to.rect)
        } else null
    }
    else -> null
}

private fun sizeRatio(a: Float, b: Float): Float = maxOf(a, b) / minOf(a, b)

private fun LayoutCoordinates.sceneRect(): Rect = Rect(positionInRoot(), size.toSize())

private fun LayoutCoordinates.visibleSceneRect(): Rect? {
    if (!isAttached) return null
    val rect = sceneRect()
    return rect.takeIf { !it.isEmpty && boundsInRoot().covers(it) }
}

private fun Rect.covers(other: Rect) =
    other.left >= left - BoundsTolerance && other.top >= top - BoundsTolerance &&
        other.right <= right + BoundsTolerance && other.bottom <= bottom + BoundsTolerance

private fun Shape.uniformRadius(
    size: Size,
    direction: LayoutDirection,
    density: Density,
): Float? = when (val outline = createOutline(size, direction, density)) {
    is Outline.Rectangle -> 0f
    is Outline.Rounded -> outline.roundRect.run {
        val corner = topLeftCornerRadius
        corner.x.takeIf {
            corner.x == corner.y && corner == topRightCornerRadius &&
                corner == bottomLeftCornerRadius && corner == bottomRightCornerRadius
        }
    }
    is Outline.Generic -> null
}

private const val NanosPerMillis = 1_000_000.0

private const val NanosPerMillisecond = 1_000_000L
private const val BoundsTolerance = 0.5f
private const val BodyEnterFadeEnd = 0.70f
private const val BodyReturnStartAlpha = 0.25f
private const val ShellWidthLimit = 1.6f
private const val ShellHeightLimit = 6f
private const val ShellTravelLimit = 0.7f
private const val PrimaryWashEnd = 0.5f
private const val PrimaryWashAlpha = 0.18f
private const val ShellContentStart = 0.20f
