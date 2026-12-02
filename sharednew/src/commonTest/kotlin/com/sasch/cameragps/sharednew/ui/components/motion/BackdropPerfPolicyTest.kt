package com.sasch.cameragps.sharednew.ui.components.motion

import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy.Quality
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy.Reason
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy.Tier
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropPerfPolicy.Window
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BackdropPerfPolicyTest {
    private val good = Window(60, 0.75f, 0.0)
    private val neutral = Window(60, 0.90f, 0.04)
    private val bad = Window(60, 1.20f, 0.1)
    private val invalid = bad.copy(sampleCount = 47)

    @Test
    fun qualityUsesInclusiveThresholdsAndMinimumSamples() {
        assertEquals(Quality.Good, BackdropPerfPolicy.classify(Window(48, 0.80f, 0.02)))
        assertEquals(Quality.Bad, BackdropPerfPolicy.classify(Window(48, 1.10f, 0.0)))
        assertEquals(Quality.Bad, BackdropPerfPolicy.classify(Window(48, 0.80f, 0.08)))
        assertEquals(Quality.Neutral, BackdropPerfPolicy.classify(Window(48, 0.80f, 0.021)))
        assertEquals(Quality.Neutral, BackdropPerfPolicy.classify(Window(48, 0.81f, 0.02)))
        assertEquals(Quality.Invalid, BackdropPerfPolicy.classify(invalid))
        assertEquals(Quality.Invalid, BackdropPerfPolicy.classify(bad.copy(reliable = false)))
        assertEquals(Quality.Invalid, BackdropPerfPolicy.classify(bad.copy(p95Ratio = null)))
    }

    @Test
    fun eachDropNeedsTwoNewConsecutiveBadWindows() {
        val policy = BackdropPerfPolicy(lowRam = false)
        assertNull(policy.onWindow(bad, 6_000))
        assertNull(policy.onWindow(neutral, 12_000))
        assertNull(policy.onWindow(bad, 18_000))
        assertEquals(Tier.Full, policy.tier)
        assertEquals(Reason.TwoBadWindows, policy.onWindow(bad, 24_000)?.reason)
        assertEquals(Tier.Reduced, policy.tier)
        assertNull(policy.onWindow(bad, 6_000))
        assertEquals(Tier.Frozen, policy.onWindow(bad, 12_000)?.to)
    }

    @Test
    fun invalidWindowsAndPausesBreakStreaks() {
        val policy = BackdropPerfPolicy(lowRam = false)
        assertNull(policy.onWindow(bad, 6_000))
        assertNull(policy.onWindow(invalid, 12_000))
        assertNull(policy.onWindow(bad, 18_000))
        policy.interrupt()
        assertNull(policy.onWindow(bad, 24_000))
        assertEquals(Tier.Reduced, policy.onWindow(bad, 30_000)?.to)
    }

    @Test
    fun recoveryNeedsEnoughTimeAndThreeConsecutiveGoodWindows() {
        val policy = BackdropPerfPolicy(lowRam = false)
        reduce(policy)
        assertNull(policy.onWindow(good, 6_000))
        assertNull(policy.onWindow(good, 12_000))
        assertNull(policy.onWindow(good, 18_000))
        assertNull(policy.onWindow(neutral, 24_000))
        assertNull(policy.onWindow(good, 30_000))
        assertNull(policy.onWindow(good, 36_000))
        assertEquals(Reason.Stable, policy.onWindow(good, 42_000)?.reason)
        assertEquals(Tier.Full, policy.tier)

        reduce(policy)
        assertNull(policy.onWindow(good, 18_000))
        assertNull(policy.onWindow(good, 24_000))
        assertEquals(Tier.Full, policy.onWindow(good, 30_000)?.to)
    }

    @Test
    fun trialWaitsForEligibleTimeThenTwoGoodWindowsConfirmReduced() {
        val policy = BackdropPerfPolicy(lowRam = false)
        freeze(policy)
        assertEquals(120_000L, policy.retryInMillis(0))
        assertEquals(1L, policy.retryInMillis(119_999))
        assertNull(policy.tryResume(119_999))
        assertEquals(Tier.Trial, policy.tryResume(120_000)?.to)
        assertNull(policy.onWindow(neutral, 6_000))
        assertNull(policy.onWindow(good, 12_000))
        assertEquals(Reason.RetryOk, policy.onWindow(good, 18_000, endOfTrial = true)?.reason)
        assertEquals(Tier.Reduced, policy.tier)
    }

    @Test
    fun failedTrialCannotRepeatUntilTheNextForeground() {
        val policy = BackdropPerfPolicy(lowRam = false)
        freeze(policy)
        policy.tryResume(120_000)
        assertNull(policy.onWindow(bad, 6_000))
        assertEquals(Reason.RetryFailed, policy.onWindow(bad, 12_000)?.reason)
        assertEquals(Tier.Frozen, policy.tier)
        assertNull(policy.retryInMillis(240_000))
        assertNull(policy.tryResume(240_000))
        assertEquals(Reason.NewForeground, policy.newForeground()?.reason)
        assertEquals(Tier.Full, policy.tier)
        freeze(policy)
        assertEquals(Tier.Trial, policy.tryResume(120_000)?.to)
    }

    @Test
    fun insufficientEvidenceEndsTrialIncludingAnIncompleteFinalWindow() {
        val policy = BackdropPerfPolicy(lowRam = false)
        freeze(policy)
        policy.tryResume(120_000)
        assertNull(policy.onWindow(good, 6_000))
        assertNull(policy.onWindow(invalid, 12_000))
        assertEquals(Reason.RetryFailed, policy.onWindow(good, 18_000)?.reason)

        policy.newForeground()
        freeze(policy)
        policy.tryResume(120_000)
        assertNull(policy.onWindow(good, 6_000))
        assertEquals(Reason.RetryFailed, policy.onWindow(invalid, 9_000, endOfTrial = true)?.reason)
    }

    @Test
    fun lowRamNeverExceedsReducedAndResetsToReducedInNewForeground() {
        val policy = BackdropPerfPolicy(lowRam = true)
        assertEquals(Tier.Reduced, policy.tier)
        repeat(6) { assertNull(policy.onWindow(good, 6_000L * (it + 1))) }
        freeze(policy)
        assertEquals(Reason.NewForeground, policy.newForeground()?.reason)
        assertEquals(Tier.Reduced, policy.tier)
        freeze(policy)
        assertEquals(Tier.Trial, policy.tryResume(120_000)?.to)
        assertEquals(Tier.Reduced, policy.newForeground()?.to)
    }

    private fun reduce(policy: BackdropPerfPolicy) {
        policy.onWindow(bad, 6_000)
        assertEquals(Tier.Reduced, policy.onWindow(bad, 12_000)?.to)
    }

    private fun freeze(policy: BackdropPerfPolicy) {
        if (policy.tier == Tier.Full) reduce(policy)
        policy.onWindow(bad, 6_000)
        assertEquals(Tier.Frozen, policy.onWindow(bad, 12_000)?.to)
    }
}
