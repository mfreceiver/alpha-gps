package com.saschl.cameragps

import com.sasch.cameragps.sharednew.ui.components.motion.BackdropFrameBudget
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BackdropWindowSamplesTest {
    @Test
    fun boundedBufferKeepsExactP95AndCountsEveryLateFrameAtHighRefresh() {
        val budget = BackdropFrameBudget.fromRefreshRate(100f)
        val buffer = BackdropWindowSamples(budget)
        val durations = (1..600).map { it * 20_000L }
        durations.shuffled(Random(1)).forEach { buffer.add(it, 0) }

        val report = buffer.finishWindow()
        assertEquals(budget, report.budget)
        assertEquals(600, report.window.sampleCount)
        assertEquals(1.14f, report.window.p95Ratio)
        assertEquals(101.0 / 600, report.window.lateFraction, 0.0)
        assertTrue(report.window.reliable)
        assertEquals(0, buffer.finishWindow().window.sampleCount)
    }

    @Test
    fun excessiveDroppedReportsBreakTheWindowButFivePercentIsValid() {
        val buffer = BackdropWindowSamples(BackdropFrameBudget.fromRefreshRate(60f))
        repeat(95) { buffer.add(10_000_000L, if (it == 0) 5 else 0) }
        assertTrue(buffer.finishWindow().window.reliable)
        repeat(94) { buffer.add(10_000_000L, if (it == 0) 6 else 0) }
        assertFalse(buffer.finishWindow().window.reliable)
    }

    @Test
    fun refreshChangeInvalidatesOnlyTheCurrentWindow() {
        val fallback = BackdropFrameBudget.fromRefreshRate(null)
        val display = BackdropFrameBudget.fromRefreshRate(120f)
        val buffer = BackdropWindowSamples(fallback)
        assertFalse(fallback.fromDisplay)
        assertEquals(60f, fallback.refreshHz)
        assertEquals(1000.0 / 60.0, fallback.millis, 0.00001)

        repeat(60) { buffer.add(5_000_000L, 0) }
        buffer.updateBudget(display, warmingUp = false)
        repeat(60) { buffer.add(5_000_000L, 0) }
        val changed = buffer.finishWindow()
        assertEquals(display, changed.budget)
        assertEquals(BackdropPerfPolicy.Quality.Invalid, BackdropPerfPolicy.classify(changed.window))

        repeat(60) { buffer.add(5_000_000L, 0) }
        assertEquals(BackdropPerfPolicy.Quality.Good, BackdropPerfPolicy.classify(buffer.finishWindow().window))
    }

    @Test
    fun shortTerminalWindowCannotConfirmATrial() {
        val buffer = BackdropWindowSamples(BackdropFrameBudget.fromRefreshRate(120f))
        repeat(60) { buffer.add(5_000_000L, 0) }
        val report = buffer.finishWindow(complete = false, endOfTrial = true)
        assertTrue(report.endOfTrial)
        assertEquals(BackdropPerfPolicy.Quality.Invalid, BackdropPerfPolicy.classify(report.window))
    }
}
