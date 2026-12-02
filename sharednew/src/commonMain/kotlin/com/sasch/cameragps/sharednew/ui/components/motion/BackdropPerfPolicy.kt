package com.sasch.cameragps.sharednew.ui.components.motion

/** Decides the backdrop tier using completed sampling windows and eligible, monotonic time. */
class BackdropPerfPolicy(val lowRam: Boolean) {
    enum class Tier(val fps: Int, val logValue: String) {
        Full(20, "20"),
        Reduced(12, "12"),
        Frozen(0, "0"),
        Trial(12, "probe12"),
    }

    enum class Reason(val logValue: String) {
        TwoBadWindows("two_bad_windows"),
        Stable("stable"),
        RetryOk("retry_ok"),
        RetryFailed("retry_failed"),
        NewForeground("new_foreground"),
    }

    data class Change(val from: Tier, val to: Tier, val reason: Reason)

    data class Window(
        val sampleCount: Int,
        val p95Ratio: Float?,
        val lateFraction: Double,
        val reliable: Boolean = true,
    )

    enum class Quality { Bad, Good, Neutral, Invalid }

    private val defaultTier = if (lowRam) Tier.Reduced else Tier.Full
    var tier: Tier = defaultTier
        private set

    private var badWindows = 0
    private var goodWindows = 0
    private var trialWindows = 0
    private var trialFailed = false

    /** [runningMillis] is cumulative time at the current cap, excluding pauses. */
    fun onWindow(window: Window, runningMillis: Long, endOfTrial: Boolean = false): Change? {
        if (tier == Tier.Frozen) return null
        val quality = classify(window)
        badWindows = if (quality == Quality.Bad) badWindows + 1 else 0
        goodWindows = if (quality == Quality.Good) goodWindows + 1 else 0
        return when (tier) {
            Tier.Full -> if (badWindows >= 2) changeTo(Tier.Reduced, Reason.TwoBadWindows) else null
            Tier.Reduced -> when {
                badWindows >= 2 -> changeTo(Tier.Frozen, Reason.TwoBadWindows)
                !lowRam && goodWindows >= 3 && runningMillis >= StableMillis -> changeTo(Tier.Full, Reason.Stable)
                else -> null
            }
            Tier.Trial -> {
                trialWindows++
                when {
                    goodWindows >= 2 -> changeTo(Tier.Reduced, Reason.RetryOk)
                    badWindows >= 2 || trialWindows >= 3 || endOfTrial -> failTrial()
                    else -> null
                }
            }
            Tier.Frozen -> null
        }
    }

    fun retryInMillis(eligibleMillis: Long): Long? =
        if (tier == Tier.Frozen && !trialFailed) (RetryMillis - eligibleMillis).coerceAtLeast(0) else null

    fun tryResume(eligibleMillis: Long): Change? =
        if (retryInMillis(eligibleMillis) == 0L) changeTo(Tier.Trial, Reason.Stable) else null

    internal fun failTrial(): Change {
        check(tier == Tier.Trial)
        trialFailed = true
        return changeTo(Tier.Frozen, Reason.RetryFailed)
    }

    /** A window cannot be carried across a pause, or bridge evidence from the two sessions. */
    fun interrupt() {
        badWindows = 0
        goodWindows = 0
    }

    fun newForeground(): Change? {
        trialFailed = false
        interrupt()
        return when (tier) {
            Tier.Frozen, Tier.Trial -> changeTo(defaultTier, Reason.NewForeground)
            else -> null
        }
    }

    private fun changeTo(next: Tier, reason: Reason): Change {
        val change = Change(tier, next, reason)
        tier = next
        trialWindows = 0
        interrupt()
        return change
    }

    companion object {
        const val WindowMillis = 6_000L
        const val WarmupMillis = 1_000L
        internal const val TrialMillis = 3 * WindowMillis
        private const val StableMillis = 30_000L
        private const val RetryMillis = 120_000L

        fun classify(window: Window): Quality {
            val p95 = window.p95Ratio
            return when {
                !window.reliable || window.sampleCount < 48 || p95 == null -> Quality.Invalid
                p95 >= 1.10f || window.lateFraction >= 0.08 -> Quality.Bad
                p95 <= 0.80f && window.lateFraction <= 0.02 -> Quality.Good
                else -> Quality.Neutral
            }
        }
    }
}
