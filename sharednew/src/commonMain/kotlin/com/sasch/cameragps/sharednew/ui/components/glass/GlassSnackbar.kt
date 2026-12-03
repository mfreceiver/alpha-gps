package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.components.motion.LocalMotionPolicy
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens
import com.sasch.cameragps.sharednew.ui.theme.MotionTokens.Pace
import kotlinx.coroutines.delay

/** How long a snackbar stays up. */
enum class GlassSnackbarDuration { Short, Long, Indefinite }

/**
 * Pure auto-dismiss timeout (ms), null = stays until dismissed. Short is 3 s (N9); a Short message
 * with an action gets 5 s so the action can be reached; Long is 6 s.
 */
fun snackbarTimeoutMillis(duration: GlassSnackbarDuration, hasAction: Boolean): Long? = when (duration) {
    GlassSnackbarDuration.Short -> if (hasAction) 5_000L else 3_000L
    GlassSnackbarDuration.Long -> 6_000L
    GlassSnackbarDuration.Indefinite -> null
}

/** One queued snackbar message. [id] is unique per host so a stale timer cannot dismiss a newer one. */
@Immutable
data class GlassSnackbarData(
    val id: Long,
    val message: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val duration: GlassSnackbarDuration = GlassSnackbarDuration.Short,
)

/**
 * Pure FIFO queue behind [GlassSnackbarHostState]: one message is [current], the rest wait.
 * [dismiss] only advances when it names the current item — a late timer of an already replaced
 * message is ignored. Duplicates of the message currently shown or already waiting are dropped.
 */
class SnackbarQueue<T>(private val sameMessage: (T, T) -> Boolean = { a, b -> a == b }) {
    private val waiting = ArrayDeque<T>()
    var current: T? = null
        private set

    val size: Int get() = waiting.size + if (current != null) 1 else 0

    /** Adds [item]; returns false when an equal message is already shown or queued. */
    fun enqueue(item: T): Boolean {
        val cur = current
        if ((cur != null && sameMessage(cur, item)) || waiting.any { sameMessage(it, item) }) return false
        if (cur == null) current = item else waiting.addLast(item)
        return true
    }

    /** Dismisses [item] if it is current and promotes the next one; returns whether it did. */
    fun dismiss(item: T): Boolean {
        if (current != item) return false
        current = waiting.removeFirstOrNull()
        return true
    }

    /** Puts [item] on screen in place of the current message; the waiting ones keep their turn. */
    fun replace(item: T) {
        current = item
    }

    fun clear() {
        waiting.clear()
        current = null
    }
}

/**
 * State of a [GlassSnackbarHost]: call [show] from event handlers (non-suspending). Messages are
 * shown one at a time in order.
 */
@Stable
class GlassSnackbarHostState {
    private var nextId = 0L
    private val queue = SnackbarQueue<GlassSnackbarData> { a, b -> a.message == b.message && a.actionLabel == b.actionLabel }

    /** The message on screen, or null. */
    var current: GlassSnackbarData? by mutableStateOf(null)
        private set

    /** Queues [message] behind the one on screen; returns the data to hand to [dismiss]. */
    fun show(
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        duration: GlassSnackbarDuration = GlassSnackbarDuration.Short,
    ): GlassSnackbarData {
        val data = GlassSnackbarData(nextId++, message, actionLabel, onAction, duration)
        queue.enqueue(data)
        current = queue.current
        return data
    }

    /**
     * Puts [message] up at once in the place of the one on screen — for a status that must not
     * wait behind a timed message (a tool waiting on Bluetooth offers its Cancel right away).
     * Messages already waiting keep their turn. Returns the data to hand to [dismiss].
     */
    fun replace(
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        duration: GlassSnackbarDuration = GlassSnackbarDuration.Short,
    ): GlassSnackbarData {
        val data = GlassSnackbarData(nextId++, message, actionLabel, onAction, duration)
        queue.replace(data)
        current = queue.current
        return data
    }

    /** Dismisses [data] if it is the current message (swipe, action, timeout). */
    fun dismiss(data: GlassSnackbarData) {
        queue.dismiss(data)
        current = queue.current
    }

    internal fun performAction(data: GlassSnackbarData) {
        if (current?.id != data.id) return
        dismiss(data)
        data.onAction?.invoke()
    }

    fun clear() {
        queue.clear()
        current = null
    }
}

@Composable
fun rememberGlassSnackbarHostState(): GlassSnackbarHostState = remember { GlassSnackbarHostState() }

/**
 * Hosts snackbars of [state] (N9): a G3 glass bar at the bottom (above the navigation bar), Body
 * message + optional accent action, auto-dismissed per [snackbarTimeoutMillis]. Drawn **in-page**
 * as a non-modal overlay of the nearest [GlassBackground] (the page stays interactive and visible
 * to TalkBack); the message is a polite live region so it is announced. Place it once per screen,
 * anywhere inside the [GlassBackground]. Renders nothing without one.
 *
 * The words leave with the frame, both when a message replaces another and when the bar closes:
 * an outgoing message once had only its glass left, which read as an empty bubble.
 *
 * [bottomPadding] lifts the bar above a band at the bottom of the host's area. [above] instead
 * names the top edge (in window coordinates) of something the bar must clear — the tool buttons of
 * a page — and the bar's bottom is kept [gap] above it wherever that edge ends up.
 */
@Composable
fun GlassSnackbarHost(
    state: GlassSnackbarHostState,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = 0.dp,
    above: Dp? = null,
    gap: Dp = 0.dp,
) {
    val host = LocalGlassOverlayHost.current ?: return
    val data = state.current
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(data?.id, accessibility) {
        val active = data ?: return@LaunchedEffect
        val hasAction = active.actionLabel != null
        val base = snackbarTimeoutMillis(active.duration, hasAction) ?: return@LaunchedEffect
        val timeout = accessibility?.calculateRecommendedTimeoutMillis(
            base, containsIcons = false, containsText = true, containsControls = hasAction,
        ) ?: base
        delay(timeout)
        state.dismiss(active)
    }
    val active = data ?: return
    val slide = with(LocalDensity.current) { MotionTokens.AnchorShift.roundToPx() }
    val animate = LocalMotionPolicy.current.animate
    val density = LocalDensity.current
    // Bottom edge of the area this host owns (the window without the navigation bar), in window
    // coordinates like [above], so the two can be compared whatever the page insets are.
    var areaBottom by remember { mutableStateOf(0.dp) }
    // The message on screen outlives its host for the length of the exit: the bar fades with its
    // words instead of handing an empty shell to the overlay layer.
    GlassOverlay(host, modal = false, exitWithContent = true) { entry ->
        // On its way out the bar is still on screen for a moment, with nothing to announce or tap.
        val exiting = entry.phase == OverlayPhase.Exiting
        // The bar's bottom edge is `gap` above `above`; the padding also carries the host's own
        // bottom inset.
        val lift = if (above != null) (areaBottom - above + gap - 16.dp).coerceAtLeast(0.dp) else bottomPadding
        Box(
            Modifier
                .fillMaxSize()
                .then(if (exiting) Modifier.clearAndSetSemantics { } else Modifier)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .onGloballyPositioned { coordinates ->
                    areaBottom = with(density) { coordinates.boundsInWindow().bottom.toDp() }
                }
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp + lift),
            contentAlignment = Alignment.BottomCenter,
        ) {
            OverlayPanel(
                entry, AlphaShapes.row,
                modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("glass_snackbar"),
                anchorDirection = { 1f },
            ) { motion ->
                AnimatedContent(
                    targetState = active,
                    modifier = motion,
                    contentAlignment = Alignment.BottomCenter,
                    transitionSpec = {
                        if (animate) {
                            val enter = slideInVertically(MotionTokens.spec(Pace.Medium)) { slide }
                            val exit = fadeOut(MotionTokens.spec(Pace.Short, MotionTokens.Leaving)) +
                                slideOutVertically(MotionTokens.spec(Pace.Short, MotionTokens.Leaving)) { slide }
                            (enter togetherWith exit).using(null)
                        } else {
                            (EnterTransition.None togetherWith ExitTransition.None).using(null)
                        }
                    },
                    contentKey = { it.id },
                ) { item ->
                    // A message on its way out keeps its words and fades with the bar. Against the
                    // captured target, never the live queue: this content stays composed through
                    // the exit, when the queue is already empty.
                    GlassSnackbar(item, Modifier) { state.performAction(item) }
                }
            }
        }
    }
}

@Composable
private fun GlassSnackbar(
    data: GlassSnackbarData,
    modifier: Modifier,
    onAction: () -> Unit,
) {
    val colors = AlphaTheme.colors
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        level = GlassLevel.Modal,
        shape = AlphaShapes.row,
        contentPadding = PaddingValues(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                data.message,
                style = AlphaType.Body,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).padding(vertical = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (data.actionLabel != null) {
                CapsuleButton(
                    text = data.actionLabel,
                    onClick = onAction,
                    role = CapsuleRole.Secondary,
                    size = CapsuleSize.Small,
                )
            }
        }
    }
}
