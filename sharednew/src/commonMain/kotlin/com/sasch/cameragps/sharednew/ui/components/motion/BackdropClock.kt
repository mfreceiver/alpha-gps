package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import com.sasch.cameragps.sharednew.ui.theme.BackdropMotion
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class BackdropPauseReason(val tag: String) {
    PhotoBrowser("photo_browser"),
    Viewer("viewer"),
    LiveView("live_view"),
    MoreSettings("more_settings"),
    BleShutter("ble_shutter"),
    Logs("logs"),
    Help("help"),
    Troubleshooting("troubleshooting"),
}

data class BackdropPlayback(
    val fpsCap: Int,
    val foreground: Boolean,
    val focused: Boolean,
    val deniedBy: Set<String>,
    val pausedBy: Set<String>,
    val locked: Boolean,
) {
    internal val eligible: Boolean
        get() = foreground && focused && deniedBy.isEmpty() && pausedBy.isEmpty() && !locked
    val running: Boolean get() = eligible && fpsCap > 0
}

/** Owns the backdrop phase. Signals and frame callbacks use the same UI dispatcher. */
class BackdropClock(
    private val onPlaybackChange: (BackdropPlayback) -> Unit = {},
    internal val scaleFactor: () -> Float = { 1f },
    private val monotonicNanos: () -> Long = monotonicTimeSource(),
    private val withFrame: suspend ((Long) -> Unit) -> Unit = { withFrameNanos(it) },
) {
    private val phaseState = mutableDoubleStateOf(0.0)
    val phase: State<Double> get() = phaseState

    private val playbackState = mutableStateOf(
        BackdropPlayback(20, false, false, emptySet(), emptySet(), false),
    )
    val playback: State<BackdropPlayback> get() = playbackState

    private val denied = mutableSetOf<String>()
    private val pauses = mutableMapOf<BackdropPauseReason, Int>()
    private var locks = 0
    private var cap = 20
    private var lowRam = false
    private var playbackObserver: ((BackdropPlayback) -> Unit)? = null

    private val loopMutex = Mutex()
    private var loopJob: Job? = null
    private var lastFrameAt: Long? = null
    private val stopCount = mutableIntStateOf(0)

    // A stop and resume can both occur before the next recomposition.
    internal val stopGeneration: Int get() = stopCount.intValue

    internal fun observePlayback(observer: (BackdropPlayback) -> Unit): AutoCloseable {
        check(playbackObserver == null)
        playbackObserver = observer
        return AutoCloseable { playbackObserver = null }
    }

    fun setForeground(value: Boolean) = updatePlayback(foreground = value)

    fun setFocused(value: Boolean) = updatePlayback(focused = value)

    fun allow(key: String, allowed: Boolean) {
        val changed = if (allowed) denied.remove(key) else denied.add(key)
        if (changed) updatePlayback()
    }

    fun pause(reason: BackdropPauseReason) {
        pauses[reason] = (pauses[reason] ?: 0) + 1
        updatePlayback()
    }

    fun resume(reason: BackdropPauseReason) {
        val count = pauses[reason] ?: return
        if (count == 1) pauses.remove(reason) else pauses[reason] = count - 1
        updatePlayback()
    }

    fun lockPhase(): AutoCloseable {
        locks++
        updatePlayback()
        var closed = false
        return AutoCloseable {
            if (!closed) {
                closed = true
                locks--
                updatePlayback()
            }
        }
    }

    fun setLowRam(value: Boolean) {
        lowRam = value
        updatePlayback()
    }

    fun setCap(fps: Int) {
        require(fps == 0 || fps == 12 || fps == 20)
        cap = fps
        updatePlayback()
    }

    private fun updatePlayback(
        foreground: Boolean = playbackState.value.foreground,
        focused: Boolean = playbackState.value.focused,
    ) {
        val previous = playbackState.value
        val fps = if (lowRam) minOf(cap, 12) else cap
        val next = BackdropPlayback(fps, foreground, focused, denied.toSet(), pauses.keys.mapTo(mutableSetOf()) { it.tag }, locks > 0)
        if (next == previous) return
        if (previous.running && !next.running) {
            loopJob?.cancel()
            stopCount.intValue++
        }
        playbackState.value = next
        onPlaybackChange(next)
        playbackObserver?.invoke(next)
    }

    suspend fun runLoop() = runLoop(scaleFactor)

    internal suspend fun runLoop(readScale: () -> Float) = loopMutex.withLock {
        if (!playbackState.value.running) return@withLock
        if (readScale() <= 0f) {
            allow(AnimatorScalePermission, false)
            return@withLock
        }
        coroutineScope {
            val job = coroutineContext.job
            loopJob = job
            try {
                var previousFrame: Long? = null
                while (playbackState.value.running) {
                    val last = lastFrameAt
                    if (last != null) {
                        val interval = frameIntervalNanos(playbackState.value.fpsCap)
                        // Wake a little before the nominal interval. A panel that runs slightly
                        // faster than its rate ("60 Hz" frames 3 apart take 49.9 ms) would
                        // otherwise arrive just after the wake and be skipped every time.
                        val remaining = interval - interval / SlackDivisor - (monotonicNanos() - last)
                        if (remaining > 0) {
                            delay(remaining.nanoseconds)
                            continue
                        }
                    }
                    withFrame { frameNanos ->
                        job.ensureActive()
                        val scale = readScale()
                        if (scale <= 0f) {
                            allow(AnimatorScalePermission, false)
                            return@withFrame
                        }
                        val interval = frameIntervalNanos(playbackState.value.fpsCap)
                        val previous = previousFrame
                        if (previous == null || frameNanos - previous >= interval - interval / SlackDivisor) {
                            previousFrame = frameNanos
                            // Only a published frame starts the next interval. A skipped frame
                            // waits for the next vsync instead of sleeping another whole interval.
                            lastFrameAt = monotonicNanos()
                            if (previous != null) {
                                val current = phaseState.doubleValue
                                // A system scale below one keeps the nominal period; only a slower
                                // scale stretches it, and zero stops above.
                                val delta = (frameNanos - previous) / (PeriodNanos * scale.coerceAtLeast(1f))
                                val next = (current + delta) % 1.0
                                if (next != current) phaseState.doubleValue = next
                            }
                        }
                    }
                }
            } finally {
                loopJob = null
            }
        }
    }

    private fun frameIntervalNanos(fps: Int): Long = (NanosPerSecond + fps - 1) / fps

    companion object {
        internal const val AnimatorScalePermission = "animator_scale"
        private const val NanosPerSecond = 1_000_000_000L
        private const val PeriodNanos = BackdropMotion.PeriodSeconds * NanosPerSecond.toDouble()
        /** Early-wake margin as a fraction of the frame interval (5 %): at most that much over the cap. */
        private const val SlackDivisor = 20

        private fun monotonicTimeSource(): () -> Long {
            val origin = TimeSource.Monotonic.markNow()
            return { origin.elapsedNow().inWholeNanoseconds }
        }
    }
}
