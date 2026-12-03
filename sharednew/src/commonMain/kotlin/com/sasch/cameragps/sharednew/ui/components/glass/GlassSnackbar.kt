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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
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

    fun show(
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        duration: GlassSnackbarDuration = GlassSnackbarDuration.Short,
    ) {
        queue.enqueue(GlassSnackbarData(nextId++, message, actionLabel, onAction, duration))
        current = queue.current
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
 */
@Composable
fun GlassSnackbarHost(
    state: GlassSnackbarHostState,
    modifier: Modifier = Modifier,
    bottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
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
    GlassOverlay(host, modal = false) { entry ->
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp + bottomPadding),
            contentAlignment = Alignment.BottomCenter,
        ) {
            OverlayPanel(
                entry, AlphaShapes.row, modifier.widthIn(max = 560.dp).fillMaxWidth(), anchorDirection = { 1f },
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
                    var measured by remember { mutableStateOf(IntSize.Zero) }
                    if (item.id == state.current?.id) {
                        GlassSnackbar(item, Modifier.onSizeChanged { measured = it }) {
                            state.performAction(item)
                        }
                    } else if (animate && measured != IntSize.Zero) {
                        val density = LocalDensity.current
                        val (width, height) = with(density) { measured.width.toDp() to measured.height.toDp() }
                        Box(Modifier.size(width, height).glass(GlassLevel.Modal, AlphaShapes.row))
                    }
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
