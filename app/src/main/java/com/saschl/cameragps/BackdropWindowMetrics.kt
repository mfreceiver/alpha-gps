package com.saschl.cameragps

import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.core.content.getSystemService
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropFrameBudget
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropFrameReport
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropFrameSource
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy
import java.util.concurrent.atomic.AtomicBoolean

internal class BackdropWindowMetrics(private val window: Window) : BackdropFrameSource {
    override fun currentBudget(): BackdropFrameBudget =
        BackdropFrameBudget.fromRefreshRate(window.decorView.display?.mode?.refreshRate)

    override fun start(samplingLimitMillis: Long?, onWindow: (BackdropFrameReport) -> Unit): AutoCloseable {
        val main = Handler(Looper.getMainLooper())
        val thread = HandlerThread("AlphaBackdropFrames").apply { start() }
        val worker = Handler(thread.looper)
        val active = AtomicBoolean(true)
        val warmedUpAt = SystemClock.uptimeMillis() + BackdropPerfPolicy.WarmupMillis
        val warmedUpAtNanos = System.nanoTime() + BackdropPerfPolicy.WarmupMillis * 1_000_000
        val samples = BackdropWindowSamples(currentBudget())
        val callback = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            if (active.get() && SystemClock.uptimeMillis() >= warmedUpAt) {
                val intendedVsync = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
                val firstDraw = metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) != 0L
                if (!firstDraw && (intendedVsync <= 0 || intendedVsync >= warmedUpAtNanos)) {
                    // The deadline the system gave this frame is the honest budget on panels that
                    // switch refresh rate; it is zero on some devices, then the refresh rate stands in.
                    samples.add(
                        metrics.getMetric(FrameMetrics.TOTAL_DURATION),
                        dropped,
                        metrics.getMetric(FrameMetrics.DEADLINE),
                    )
                }
            }
        }

        val display = window.decorView.display
        val displays = window.context.getSystemService<DisplayManager>()
        val displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (active.get() && display?.displayId == displayId) {
                    samples.updateBudget(
                        BackdropFrameBudget.fromRefreshRate(display.mode.refreshRate),
                        warmingUp = SystemClock.uptimeMillis() < warmedUpAt,
                    )
                }
            }

            override fun onDisplayRemoved(displayId: Int) {
                if (active.get() && display?.displayId == displayId) {
                    samples.updateBudget(
                        BackdropFrameBudget.fromRefreshRate(null),
                        warmingUp = SystemClock.uptimeMillis() < warmedUpAt,
                    )
                }
            }
        }

        val registered = try {
            window.addOnFrameMetricsAvailableListener(callback, worker)
            true
        } catch (_: RuntimeException) {
            // Some window backends do not expose metrics. Empty windows still bound a trial.
            false
        }
        val watchingDisplay = if (registered && displays != null) {
            try {
                displays.registerDisplayListener(displayListener, worker)
                true
            } catch (_: RuntimeException) {
                false
            }
        } else {
            false
        }

        val timer = object : Runnable {
            private val samplingEnd = samplingLimitMillis?.let { warmedUpAt + it } ?: Long.MAX_VALUE
            private var nextWindowEnd = warmedUpAt + BackdropPerfPolicy.WindowMillis

            override fun run() {
                if (!active.get()) return
                val report = samples.finishWindow(
                    complete = nextWindowEnd <= samplingEnd,
                    endOfTrial = nextWindowEnd >= samplingEnd,
                )
                if (!active.get()) return
                main.post { if (active.get()) onWindow(report) }
                if (!report.endOfTrial) {
                    nextWindowEnd += BackdropPerfPolicy.WindowMillis
                    schedule()
                }
            }

            fun schedule() {
                worker.postAtTime(this, minOf(nextWindowEnd, samplingEnd))
            }
        }
        timer.schedule()

        return AutoCloseable {
            active.set(false)
            if (registered) removeListener(callback)
            if (watchingDisplay) displays?.unregisterDisplayListener(displayListener)
            worker.removeCallbacksAndMessages(null)
            main.removeCallbacksAndMessages(null)
            thread.quit()
        }
    }

    private fun removeListener(callback: Window.OnFrameMetricsAvailableListener) {
        try {
            window.removeOnFrameMetricsAvailableListener(callback)
        } catch (_: RuntimeException) {
            // A detached window can have discarded the listener already.
        }
    }
}

/** Worker-thread buffer. Only the highest 400 ratios are needed for the nearest-rank p95. */
internal class BackdropWindowSamples(private var budget: BackdropFrameBudget) {
    private val ratios = FloatArray(400)
    private var count = 0
    private var late = 0
    private var received = 0
    private var dropped = 0
    private var budgetChanged = false
    private var budgetNanos = budget.nanos
    private var deadlineSamples = 0
    private var lastDeadlineNanos = 0L

    fun add(totalNanos: Long, droppedReports: Int, deadlineNanos: Long = 0L) {
        received++
        dropped += droppedReports
        if (totalNanos < 0) return
        val ratio = if (deadlineNanos > 0L) {
            deadlineSamples++
            lastDeadlineNanos = deadlineNanos
            totalNanos.toDouble() / deadlineNanos
        } else {
            totalNanos / budgetNanos
        }
        if (ratio >= 1.0) late++
        enqueue(ratio.toFloat())
        count++
    }

    fun updateBudget(next: BackdropFrameBudget, warmingUp: Boolean) {
        if (next == budget) return
        budget = next
        budgetNanos = next.nanos
        reset()
        budgetChanged = !warmingUp
    }

    fun finishWindow(complete: Boolean = true, endOfTrial: Boolean = false): BackdropFrameReport {
        val kept = minOf(count, ratios.size)
        // The p95 is floor(n / 20) places below the maximum. A larger population
        // than this heap can cover is discarded instead of estimating the rank.
        val rank = kept - 1 - count / 20
        val p95 = if (rank >= 0) {
            ratios.sort(0, kept)
            ratios[rank]
        } else {
            null
        }
        val report = BackdropFrameReport(
            BackdropPerfPolicy.Window(
                sampleCount = count,
                p95Ratio = p95,
                lateFraction = if (count > 0) late.toDouble() / count else 0.0,
                reliable = complete && !budgetChanged && dropped.toLong() * 20 <= received.toLong() + dropped,
            ),
            budget,
            endOfTrial,
            deadlineFrames = deadlineSamples,
            deadlineNanos = lastDeadlineNanos,
        )
        reset()
        return report
    }

    private fun reset() {
        count = 0
        late = 0
        received = 0
        dropped = 0
        deadlineSamples = 0
        lastDeadlineNanos = 0L
        budgetChanged = false
    }

    private fun enqueue(ratio: Float) {
        // Keep a min-heap so a fast display can replace only the lowest retained ratio.
        if (count < ratios.size) {
            var index = count
            while (index > 0) {
                val parent = (index - 1) / 2
                if (ratios[parent] <= ratio) break
                ratios[index] = ratios[parent]
                index = parent
            }
            ratios[index] = ratio
        } else if (ratio > ratios[0]) {
            var index = 0
            while (index < ratios.size / 2) {
                val left = index * 2 + 1
                val right = left + 1
                val child = if (right < ratios.size && ratios[right] < ratios[left]) right else left
                if (ratios[child] >= ratio) break
                ratios[index] = ratios[child]
                index = child
            }
            ratios[index] = ratio
        }
    }
}
