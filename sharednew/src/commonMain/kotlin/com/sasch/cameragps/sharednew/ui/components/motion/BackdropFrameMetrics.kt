package com.sasch.cameragps.sharednew.ui.components.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

data class BackdropFrameBudget(val refreshHz: Float, val fromDisplay: Boolean) {
    val nanos: Double get() = 1_000_000_000.0 / refreshHz
    val millis: Double get() = nanos / 1_000_000.0

    companion object {
        fun fromRefreshRate(refreshHz: Float?): BackdropFrameBudget =
            if (refreshHz != null && refreshHz.isFinite() && refreshHz > 0f) {
                BackdropFrameBudget(refreshHz, fromDisplay = true)
            } else {
                BackdropFrameBudget(60f, fromDisplay = false)
            }
    }
}

data class BackdropFrameReport(
    val window: BackdropPerfPolicy.Window,
    val budget: BackdropFrameBudget,
    val endOfTrial: Boolean = false,
    /** Samples whose ratio used the per-frame system deadline instead of the display refresh budget. */
    val deadlineFrames: Int = 0,
    /** Deadline the system gave the latest frame that reported one; 0 when none did. */
    val deadlineNanos: Long = 0L,
)

/** One registration, including warm-up and timed windows. Callbacks arrive on the UI dispatcher. */
interface BackdropFrameSource {
    fun currentBudget(): BackdropFrameBudget

    /** [samplingLimitMillis] excludes warm-up. Report the last window even if incomplete. */
    fun start(samplingLimitMillis: Long?, onWindow: (BackdropFrameReport) -> Unit): AutoCloseable
}

/** Process-local performance state. Each window binding owns its listener and retry timer. */
class BackdropPerfMonitor(
    private val clock: BackdropClock,
    lowRam: Boolean,
    private val nowMillis: () -> Long,
    /** Every playback change, for callers that keep a play / pause trail in the run log. */
    private val onPlaybackChange: ((BackdropPlayback) -> Unit)? = null,
    private val onTierChange: (BackdropPerfPolicy.Change, BackdropFrameReport?, BackdropFrameBudget) -> Unit,
) {
    private val policy = BackdropPerfPolicy(lowRam)
    private var elapsedAtCap = 0L
    private var trialSampledMillis = 0L
    private var newForegroundPending = false
    private var binding: Binding? = null

    init {
        clock.setCap(policy.tier.fps)
    }

    /** Called on a real Activity stop, excluding configuration changes. */
    fun markBackground() {
        newForegroundPending = true
    }

    internal fun bind(scope: CoroutineScope, source: BackdropFrameSource): AutoCloseable {
        binding?.close()
        val next = Binding(scope, source)
        binding = next
        next.sync(clock.playback.value)
        return next
    }

    private inner class Binding(
        private val scope: CoroutineScope,
        private val source: BackdropFrameSource,
    ) : AutoCloseable {
        private var activeCap: Int? = null
        private var samplingTrial = false
        private var startedAt = 0L
        private var listener: AutoCloseable? = null
        private var retry: Job? = null
        private var start: Job? = null
        private var generation = 0
        private val observer = clock.observePlayback(::sync)

        fun sync(playback: BackdropPlayback) {
            onPlaybackChange?.invoke(playback)
            val cap = playback.fpsCap.takeIf { playback.eligible }
            if (activeCap != cap) stop()
            if (cap == null) {
                start?.cancel()
                start = null
                return
            }
            if (cap == 0 && !newForegroundPending && policy.retryInMillis(elapsedAtCap) == null) return
            if (activeCap == cap || start?.isActive == true) return
            start = scope.launch {
                // Starts wait for the composition commit so an entering resident page can pause first.
                yield()
                start = null
                startIfEligible()
            }
        }

        private fun startIfEligible() {
            val playback = clock.playback.value
            if (binding !== this || !playback.eligible) return
            if (newForegroundPending) {
                newForegroundPending = false
                val change = policy.newForeground()
                if (change != null) {
                    apply(change)
                    if (change.from.fps != change.to.fps) return
                }
            }

            val cap = clock.playback.value.fpsCap
            val remaining = policy.retryInMillis(elapsedAtCap)
            if (cap == 0 && remaining == null) return
            val trialLimit = if (policy.tier == BackdropPerfPolicy.Tier.Trial) {
                (BackdropPerfPolicy.TrialMillis - trialSampledMillis).coerceAtLeast(0)
            } else {
                null
            }
            if (trialLimit == 0L) {
                apply(policy.failTrial())
                return
            }

            activeCap = cap
            samplingTrial = trialLimit != null
            startedAt = nowMillis()
            val sessionGeneration = ++generation
            if (cap > 0) {
                listener = source.start(trialLimit) { report ->
                    if (generation == sessionGeneration) {
                        policy.onWindow(report.window, elapsed(), report.endOfTrial)?.let { change ->
                            apply(change, report)
                        }
                    }
                }
            } else if (remaining != null) {
                retry = scope.launch {
                    var waitMillis: Long = remaining
                    while (true) {
                        delay(waitMillis)
                        val change = policy.tryResume(elapsed())
                        if (change != null) {
                            apply(change)
                            break
                        }
                        waitMillis = policy.retryInMillis(elapsed()) ?: break
                    }
                }
            }
        }

        private fun apply(change: BackdropPerfPolicy.Change, report: BackdropFrameReport? = null) {
            if (change.from.fps != change.to.fps) {
                stop()
                elapsedAtCap = 0
                trialSampledMillis = 0
                clock.setCap(change.to.fps)
            } else if (change.reason == BackdropPerfPolicy.Reason.RetryOk) {
                stop()
                sync(clock.playback.value)
            }
            onTierChange(change, report, report?.budget ?: source.currentBudget())
        }

        private fun elapsed() = elapsedAtCap + (nowMillis() - startedAt).coerceAtLeast(0)

        private fun stop() {
            if (activeCap == null) return
            val sessionMillis = (nowMillis() - startedAt).coerceAtLeast(0)
            elapsedAtCap += sessionMillis
            if (samplingTrial) {
                trialSampledMillis += (sessionMillis - BackdropPerfPolicy.WarmupMillis).coerceAtLeast(0)
            }
            activeCap = null
            generation++
            policy.interrupt()
            listener?.close()
            listener = null
            retry?.cancel()
            retry = null
        }

        override fun close() {
            if (binding !== this) return
            binding = null
            observer.close()
            start?.cancel()
            stop()
        }
    }
}

@Composable
fun BindBackdropFrameMetrics(monitor: BackdropPerfMonitor, source: BackdropFrameSource) {
    val scope = rememberCoroutineScope()
    DisposableEffect(monitor, source) {
        val binding = monitor.bind(scope, source)
        onDispose { binding.close() }
    }
}
