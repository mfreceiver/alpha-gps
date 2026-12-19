package com.sasch.cameragps.sharednew.ui.components.glass

import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPauseReason
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.components.motion.OverlayMotion
import com.sasch.cameragps.sharednew.ui.components.motion.OverlayPanelMotion
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import kotlin.math.roundToInt

/**
 * Registry of in-tree overlays (dialogs, popovers, sheets). Overlays are composed by
 * [GlassOverlayLayer] above the page content of the same [GlassBackground], so their glass can blur
 * that content — a platform `Dialog` window cannot. Last shown = top-most.
 */
@Stable
class GlassOverlayHost internal constructor() {
    internal val entries = mutableStateListOf<GlassOverlayEntry>()

    /** True while at least one **modal** overlay (dialog, sheet, popover) is shown. */
    val hasOverlay: Boolean get() = entries.any { it.modal }

    /** Focus group of the page content below the overlays (see GlassOverlayFocus.kt). */
    internal val pageFocus = OverlayFocusHandle()

    /** Active navigation transitions reported from inside navigation entries. */
    private val activeNavigationTransitions = mutableStateListOf<Any>()

    internal val hasActiveNavigationTransition: Boolean get() = activeNavigationTransitions.isNotEmpty()

    internal fun setNavigationTransitionActive(owner: Any, active: Boolean) {
        if (active) {
            if (owner !in activeNavigationTransitions) activeNavigationTransitions.add(owner)
        } else {
            activeNavigationTransitions.remove(owner)
        }
    }

    /** Active page owners that opted into modal depth blur (e.g. [GlassPageScaffold]). */
    private val depthEligiblePages = mutableStateListOf<Any>()

    /** True while at least one active navigation-target page opts into modal depth blur. */
    internal val hasDepthEligiblePage: Boolean get() = depthEligiblePages.isNotEmpty()

    /** True when the given page [owner] currently opts into modal depth blur. */
    internal fun isPageDepthEligible(owner: Any?): Boolean =
        owner != null && owner in depthEligiblePages

    internal fun setPageDepthEligible(owner: Any, eligible: Boolean) {
        if (eligible) {
            if (owner !in depthEligiblePages) depthEligiblePages.add(owner)
        } else {
            depthEligiblePages.remove(owner)
        }
    }

    /** Layer-by-layer focus returns of the modal overlays. */
    internal val focusMemory = OverlayFocusMemory()

    /** The modal overlays, bottom → top. */
    internal fun modalEntries(): List<GlassOverlayEntry> = entries.filter { it.modal }

    /** Whether [entry] (null = the page) has a modal overlay above it: no focus, no semantics. */
    internal fun isCovered(entry: GlassOverlayEntry?): Boolean =
        layerCovered(if (entry == null) -1 else entries.indexOf(entry), entries.map { it.modal })

    internal fun register(entry: GlassOverlayEntry) {
        entry.phase = OverlayPhase.Showing
        entries.add(entry)
    }

    internal fun show(
        key: Any,
        lease: Any,
        modal: Boolean,
        tall: Boolean,
        animate: Boolean,
        scrim: Color,
        returnFocus: OverlayFocusHandle?,
        locals: CompositionLocalContext,
        content: @Composable (GlassOverlayEntry) -> Unit,
        shellFill: Color? = null,
        anchor: IntRect? = null,
        exitWithContent: Boolean = false,
        pause: OverlayPauseTicket? = null,
        depthRole: OverlayDepthRole = OverlayDepthRole.None,
    ): GlassOverlayEntry {
        val retired = entries.lastOrNull { it.key == key && it.phase == OverlayPhase.Exiting }
        val entry = retired ?: GlassOverlayEntry(
            content, locals, modal, returnFocus, key, tall, animate, scrim, depthRole,
        ).also(::register)
        entry.lease = lease
        entry.update(content, locals, scrim, returnFocus, shellFill, exitWithContent, pause, depthRole)
        if (retired != null) {
            // The recorded shell belongs to the panel that was next to the previous anchor. Reusing
            // it would both keep the old exit frame on screen and seed the new entrance with the old
            // position/shape/pivot; drop it so the re-composed panel measures itself again.
            if (retired.shell != null && retired.shell?.anchor != anchor) retired.shell = null
            entry.phase = OverlayPhase.Showing
            entry.motion.open()
        }
        return entry
    }

    internal fun beginClose(entry: GlassOverlayEntry) {
        if (entry.phase != OverlayPhase.Showing) return
        entry.phase = OverlayPhase.Exiting
        // A bar that leaves with its words keeps them composed for the length of the exit. Its
        // action has to refuse on its own: the entry takes no input once it is exiting.
        if (!entry.exitWithContent) {
            entry.content = null
            entry.locals = null
        }
        if (entry.shell == null) {
            finishClose(entry)
        } else {
            entry.motion.close()
        }
    }

    internal fun finishClose(entry: GlassOverlayEntry) {
        if (entry.phase != OverlayPhase.Exiting) return
        remove(entry)
        focusMemory.onLayerClosed(entry)
    }

    internal fun retirePage(owner: Any) {
        depthEligiblePages.remove(owner)
        entries.filter { it.pageOwner === owner }.asReversed().forEach { entry ->
            remove(entry)
            focusMemory.onLayerClosed(entry)
        }
    }

    internal fun dispose() {
        activeNavigationTransitions.clear()
        depthEligiblePages.clear()
        entries.toList().forEach(::remove)
        focusMemory.clear()
    }

    private fun remove(entry: GlassOverlayEntry) {
        entry.phase = OverlayPhase.Removed
        entries.remove(entry)
        entry.content = null
        entry.locals = null
        entry.panelFocus = null
        entry.shell = null
        entry.shellFill = null
        // The one release of an opt-in backdrop pause: an entry holds it from registration until it
        // is really removed, so the exiting shell keeps the page still for its whole exit.
        entry.syncPause(null)
    }

    internal fun acceptsInput(entry: GlassOverlayEntry): Boolean =
        entry.phase == OverlayPhase.Showing && !isCovered(entry)

    internal fun guardAction(entry: GlassOverlayEntry, action: () -> Unit): () -> Unit {
        val lease = entry.lease
        return {
            if (entry.lease === lease && acceptsInput(entry) && !entry.actionClaimed) {
                entry.actionClaimed = true
                action()
            }
        }
    }

    /** The top-most modal overlay below [entry], or null when the page is directly below. */
    private fun modalBelow(entry: GlassOverlayEntry): GlassOverlayEntry? {
        val index = entries.indexOf(entry)
        if (index <= 0) return null
        return entries.subList(0, index).lastOrNull { it.modal }
    }

    /**
     * [entry]'s panel (focus target [panel]) is shown: store where its close returns focus to and
     * move focus onto the panel. Refused — no stored return, no focus request — once [entry] left
     * the host: a panel effect that runs after the overlay closed must not bring the layer back.
     * Returns whether focus moved onto the panel.
     */
    internal fun showModalPanel(entry: GlassOverlayEntry, panel: OverlayFocusHandle): Boolean {
        if (!onModalPanelShown(entry, panel)) return false
        return !isCovered(entry) && panel.moveFocusHere()
    }

    /** Bookkeeping half of [showModalPanel]; false when [entry] is not live any more. */
    internal fun onModalPanelShown(entry: GlassOverlayEntry, panel: OverlayFocusHandle): Boolean {
        if (entry.phase != OverlayPhase.Showing) return false
        entry.panelFocus = panel
        val below = modalBelow(entry)
        // The saved path starts at the panel of the overlay below (not its gate, whose restore
        // would stop on the focusable panel container and pass for the saved child).
        val belowRoot = if (below == null) pageFocus else below.panelFocus ?: below.focusGroup
        // A popover can reopen on a new trigger while reusing its saved path.
        val anchor = FocusAttempt(FocusReturn.Anchor) { entry.returnFocus?.moveFocusHere() == true }
        var saved: OverlayFocusPath? = null
        val restoreBelow = buildList {
            add(FocusAttempt(FocusReturn.Saved) { saved?.restore() ?: false })
            if (below != null) {
                add(FocusAttempt(FocusReturn.Container) { below.panelFocus?.moveFocusHere() ?: false })
            }
        }
        return focusMemory.onLayerShown(entry, anchor, { belowRoot.captureFocusPath().also { saved = it } != null }, restoreBelow)
    }

    /**
     * [entry]'s panel left the composition (with its overlay, or on its own): its stored return
     * goes with it — same as closing the layer; a no-op when the entry already closed it.
     */
    internal fun onModalPanelGone(entry: GlassOverlayEntry, panel: OverlayFocusHandle) {
        if (entry.phase != OverlayPhase.Showing || entry.panelFocus !== panel) return
        entry.panelFocus = null
        focusMemory.onLayerClosed(entry)
    }
}

internal enum class OverlayPhase { Showing, Exiting, Removed }

internal class GlassOverlayEntry(
    content: @Composable (GlassOverlayEntry) -> Unit,
    locals: CompositionLocalContext?,
    val modal: Boolean,
    returnFocus: OverlayFocusHandle?,
    val key: Any = Any(),
    val tall: Boolean = false,
    animate: Boolean = false,
    scrim: Color = Color.Transparent,
    depthRole: OverlayDepthRole = OverlayDepthRole.None,
) {
    var content by mutableStateOf<(@Composable (GlassOverlayEntry) -> Unit)?>(content)
    var locals by mutableStateOf(locals)
    var scrim by mutableStateOf(scrim)
    var depthRole by mutableStateOf(depthRole)
    var phase by mutableStateOf(OverlayPhase.Removed)
    var pageOwner: Any? = null
    var lease by mutableStateOf<Any?>(null)
    var actionClaimed by mutableStateOf(false)
    val motion = OverlayMotion(animate)

    /** Last measured shell in root coordinates, without the draw-layer translation. */
    var shell: OverlayShell? = null
    var shellFill: Color? = null

    /** Non-modal only: the content stays composed through the exit and fades with its panel. */
    var exitWithContent by mutableStateOf(false)
    var layerOrigin = IntOffset.Zero
    val height: Int get() = shell?.bounds?.height ?: 0

    /** First focus return target, followed by the path saved in the layer below. */
    var returnFocus: OverlayFocusHandle? = returnFocus
        private set
    val focusGroup = OverlayFocusHandle()
    var panelFocus: OverlayFocusHandle? = null

    /**
     * Opt-in backdrop pause of this overlay (see [LocalOverlayBackdropPauseReason]). Held from
     * registration until [GlassOverlayHost.remove]; [GlassOverlayHost.beginClose] deliberately keeps
     * it so the exiting shell is still drawn over a still backdrop.
     */
    private var pause: OverlayPauseTicket? = null

    /** Balances the pause ticket this entry holds against [next]; no-op for the same ticket. */
    fun syncPause(next: OverlayPauseTicket?) {
        val held = pause
        if (held == next) return
        held?.let { it.clock.resume(it.reason) }
        next?.let { it.clock.pause(it.reason) }
        pause = next
    }

    fun update(
        content: @Composable (GlassOverlayEntry) -> Unit,
        locals: CompositionLocalContext,
        scrim: Color,
        returnFocus: OverlayFocusHandle?,
        shellFill: Color? = null,
        exitWithContent: Boolean = false,
        pause: OverlayPauseTicket? = null,
        depthRole: OverlayDepthRole = this.depthRole,
    ) {
        this.content = content
        this.locals = locals
        this.scrim = scrim
        this.returnFocus = returnFocus
        this.shellFill = shellFill
        this.exitWithContent = exitWithContent
        this.depthRole = depthRole
        syncPause(pause)
    }
}

internal data class OverlayPauseTicket(val clock: BackdropClock, val reason: BackdropPauseReason)

internal data class OverlayShell(
    val bounds: IntRect,
    val shape: Shape,
    val motion: OverlayPanelMotion,
    /** Trigger the panel was measured against; the shell is dropped when a re-show moves it. */
    val anchor: IntRect? = null,
) {
    constructor(bounds: IntRect, shape: Shape, shift: Float) :
        this(bounds, shape, OverlayPanelMotion(enterOffset = Offset(0f, shift)))
}

private data class OverlayKey(val slot: Long, val modal: Boolean, val tall: Boolean)

/** Overlay host of the nearest [GlassBackground]. */
val LocalGlassOverlayHost = staticCompositionLocalOf<GlassOverlayHost?> { null }

internal val LocalOverlayPageOwner = staticCompositionLocalOf<Any?> { null }

/** Scopes overlays to a page even though their visuals live in the window layer. */
@Composable
internal fun OverlayPageScope(content: @Composable () -> Unit) {
    val host = LocalGlassOverlayHost.current
    val owner = remember { Any() }
    val target = LocalGlassNavigationTarget.current
    DisposableEffect(host, owner, target) {
        onDispose { if (target) host?.retirePage(owner) }
    }
    CompositionLocalProvider(LocalOverlayPageOwner provides owner, content = content)
}

internal val LocalDialogOverlayKey = staticCompositionLocalOf<Any?> { null }

/** The overlay entry whose content is being composed. */
internal val LocalGlassOverlayEntry = staticCompositionLocalOf<GlassOverlayEntry?> { null }

/**
 * Opt-in backdrop pause of an overlay, read where the overlay is declared: when non-null and a
 * [BackdropClock] is provided, the host holds `clock.pause(reason)` from the moment the entry is
 * registered until it is really removed — including through its exit shell — and releases it
 * exactly once. The default (null) keeps every overlay side-effect free. Overlay content is
 * composed with the default again, so a nested overlay or popover declares its own reason instead
 * of inheriting this one.
 */
internal val LocalOverlayBackdropPauseReason = staticCompositionLocalOf<BackdropPauseReason?> { null }

/**
 * Registers the active content at the call site and lets the host finish its visual lifetime.
 *
 * [exitWithContent] (non-modal only) keeps the last composed content on screen through the exit:
 * the panel leaves with what it was showing, along the shell's exit motion, instead of an empty
 * shell. Such content must not act while exiting — the host takes no input for it any more — and
 * must read nothing that changes after its call site is gone.
 */
@Composable
internal fun GlassOverlay(
    host: GlassOverlayHost,
    modal: Boolean = true,
    returnFocus: OverlayFocusHandle? = null,
    tall: Boolean = false,
    scrim: Color = Color.Transparent,
    replacementKey: Any? = null,
    shellFill: Color? = null,
    anchor: IntRect? = null,
    exitWithContent: Boolean = false,
    depthRole: OverlayDepthRole = OverlayDepthRole.None,
    content: @Composable (GlassOverlayEntry) -> Unit,
) {
    if (!LocalGlassNavigationTarget.current) return
    val pageOwner = LocalOverlayPageOwner.current
    require(!modal || !exitWithContent) { "exitWithContent is for non-modal overlays" }
    val overlayKey = replacementKey ?: OverlayKey(currentCompositeKeyHashCode, modal, tall)
    val locals = currentCompositionLocalContext
    val animate = LocalMotionPolicy.current.animate
    val pauseReason = LocalOverlayBackdropPauseReason.current
    val pause = if (pauseReason == null) {
        null
    } else {
        LocalBackdropClock.current?.let { OverlayPauseTicket(it, pauseReason) }
    }
    val lease = remember(host, overlayKey) { Any() }
    DisposableEffect(host, lease) {
        val entry = host.show(
            overlayKey, lease, modal, tall, animate, scrim, returnFocus, locals, content, shellFill, anchor, exitWithContent,
            pause, depthRole,
        )
        entry.pageOwner = pageOwner
        onDispose {
            if (entry.lease === lease) host.beginClose(entry)
        }
    }
    SideEffect {
        host.entries.firstOrNull { it.lease === lease && it.phase == OverlayPhase.Showing }
            ?.update(content, locals, scrim, returnFocus, shellFill, exitWithContent, pause, depthRole)
    }
}

/** Measures the untransformed shell separately from the panel's graphics layer. */
@Composable
internal fun OverlayPanel(
    entry: GlassOverlayEntry,
    shape: Shape,
    modifier: Modifier = Modifier,
    anchorDirection: (() -> Float)? = null,
    panelMotion: (Density.(IntRect) -> OverlayPanelMotion?)? = null,
    anchor: IntRect? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val density = LocalDensity.current
    val animate = LocalMotionPolicy.current.animate
    var bounds by remember { mutableStateOf<IntRect?>(null) }
    fun Density.defaultMotion(height: Float): OverlayPanelMotion {
        val shift = when {
            entry.tall -> height
            anchorDirection != null -> MotionTokens.AnchorShift.toPx() * anchorDirection()
            else -> MotionTokens.PanelShift.toPx()
        }
        return OverlayPanelMotion(enterOffset = Offset(0f, shift))
    }
    val resolveShell = rememberUpdatedState { measured: IntRect ->
        val motion = panelMotion?.invoke(density, measured) ?: with(density) { defaultMotion(measured.height.toFloat()) }
        OverlayShell(measured, shape, motion, anchor)
    }
    val shell by remember { derivedStateOf { bounds?.let(resolveShell.value) } }
    Box(
        modifier.onGloballyPositioned { coordinates ->
            if (entry.phase == OverlayPhase.Showing && coordinates.size.width > 0 && coordinates.size.height > 0) {
                val position = coordinates.positionInRoot()
                val origin = IntOffset(position.x.roundToInt(), position.y.roundToInt())
                val measured = IntRect(origin, coordinates.size)
                bounds = measured
                entry.shell = shell
            }
        },
        propagateMinConstraints = true,
    ) {
        content(Modifier.graphicsLayer {
            if (animate) {
                val placed = shell
                // Keep the last drawn pivot, even if a clamped panel's anchor moved without
                // changing its measured bounds.
                if (placed != null && entry.phase == OverlayPhase.Showing) entry.shell = placed
                val geometry = placed?.motion ?: defaultMotion(size.height)
                // An overlay that leaves with its content takes the shell's exit motion.
                geometry.applyTo(this, entry.motion, exiting = entry.phase == OverlayPhase.Exiting)
            } else {
                transformOrigin = TransformOrigin.Center
                translationX = 0f
                translationY = 0f
                scaleX = 1f
                scaleY = 1f
                alpha = 1f
            }
        })
    }
}

/** Renders the active overlay or its empty exiting shell in the original stacking order. */
@Composable
internal fun GlassOverlayLayer(host: GlassOverlayHost, modifier: Modifier = Modifier) {
    DisposableEffect(host) {
        onDispose { host.dispose() }
    }
    if (host.entries.isEmpty()) return
    Box(modifier.fillMaxSize()) {
        host.entries.forEach { entry ->
            key(entry) {
                OverlayLayer(host, entry)
            }
        }
    }
}

@Composable
private fun OverlayLayer(host: GlassOverlayHost, entry: GlassOverlayEntry) {
    val closing = entry.phase == OverlayPhase.Exiting
    // A dismissal accepted this frame cannot fire again before its state is committed.
    if (entry.actionClaimed) SideEffect { entry.actionClaimed = false }
    val hostAnimate = LocalMotionPolicy.current.animate
    val locals = entry.locals
    val content = entry.content
    if (locals == null) {
        entry.motion.Run(hostAnimate, entry.tall) { host.finishClose(entry) }
    } else {
        CompositionLocalProvider(locals) {
            entry.motion.Run(LocalMotionPolicy.current.animate, entry.tall) { host.finishClose(entry) }
        }
    }
    // Consume Back at the modal boundary while its panel has no enabled handler.
    if (entry.modal) {
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = !host.isCovered(entry),
            onBackCompleted = {},
        )
    }
    Box(
        Modifier.fillMaxSize()
            .overlayLayerGate(entry.focusGroup) { host.isCovered(entry) }
            .onGloballyPositioned {
                val position = it.positionInRoot()
                entry.layerOrigin = IntOffset(position.x.roundToInt(), position.y.roundToInt())
            },
    ) {
        val scrim = entry.scrim
        if (entry.modal || scrim != Color.Transparent) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = entry.motion.progress }
                    .background(scrim)
                    .then(if (closing && entry.modal) Modifier.pointerInput(Unit) { detectTapGestures {} } else Modifier),
            )
        }
        // One call site for the live content and for a content kept through its exit, so the
        // panel is not re-composed at the moment it starts leaving.
        val withContent = locals != null && content != null && (!closing || entry.exitWithContent)
        if (withContent) {
            CompositionLocalProvider(locals) {
                // A call site may be inside another glass surface or overlay.
                CompositionLocalProvider(
                    LocalGlassDepth provides 0,
                    LocalGlassOverlayEntry provides entry,
                    LocalOverlayBackdropPauseReason provides null,
                ) {
                    key(entry.lease) { content(entry) }
                }
            }
        } else if (closing && hostAnimate) {
            CompositionLocalProvider(LocalGlassDepth provides 0) { ExitingOverlayShell(host, entry) }
        }
    }
}

@Composable
private fun ExitingOverlayShell(host: GlassOverlayHost, entry: GlassOverlayEntry) {
    val shell = entry.shell ?: return
    val panel = entry.panelFocus
    val shellFill = entry.shellFill
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            val motion = Modifier.graphicsLayer {
                // A panel re-shown at another trigger drops its old shell before this frame draws:
                // never paint the previous anchor's exit frame, the new content measures itself.
                if (entry.shell !== shell) alpha = 0f
                else shell.motion.applyTo(this, entry.motion, exiting = true, fadeShell = shellFill == null)
            }
            val surface = if (shellFill != null) {
                motion.background(shellFill, shell.shape)
            } else {
                motion.glass(GlassLevel.Modal, shell.shape)
            }
            Box(
                surface
                    .modalPanelFocus(panel)
                    .semantics {
                        isTraversalGroup = true
                        hideFromAccessibility()
                    },
            )
        },
    ) { measurables, constraints ->
        val panelPlaceable = measurables.single().measure(Constraints.fixed(shell.bounds.width, shell.bounds.height))
        layout(constraints.maxWidth, constraints.maxHeight) {
            panelPlaceable.place(shell.bounds.topLeft - entry.layerOrigin)
        }
    }
    LaunchedEffect(panel, host.isCovered(entry)) {
        // The shell was invalidation-dropped by a re-show: the live panel owns focus now.
        if (entry.shell === shell && !host.isCovered(entry)) panel?.moveFocusHere()
    }
}
