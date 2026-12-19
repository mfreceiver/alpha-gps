package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.max
import kotlin.math.min

/** Short-edge lower bound (dp) for optical refraction eligibility. */
const val OPTICAL_MIN_SHORT_EDGE_DP = 24f

/** Short-edge upper bound (dp) for optical refraction eligibility. */
const val OPTICAL_MAX_SHORT_EDGE_DP = 96f

/** Long-edge upper bound (dp) for optical refraction eligibility. */
const val OPTICAL_MAX_LONG_EDGE_DP = 520f

/** Per-surface area upper bound (dp²) for optical refraction eligibility. */
const val OPTICAL_MAX_AREA_DP2 = 40_000f

/** Maximum number of simultaneously refracted surfaces in one window/backdrop. */
const val OPTICAL_MAX_COUNT_PER_WINDOW = 6

/** Total area budget (dp²) shared across all simultaneously refracted surfaces. */
const val OPTICAL_MAX_TOTAL_AREA_DP2 = 100_000f

/** Returns whether a surface of [widthDp] × [heightDp] is eligible for optical refraction. */
fun isEligibleOpticalSize(widthDp: Float, heightDp: Float): Boolean {
    if (!widthDp.isFinite() || !heightDp.isFinite() || widthDp <= 0f || heightDp <= 0f) {
        return false
    }
    val shortEdge = min(widthDp, heightDp)
    val longEdge = max(widthDp, heightDp)
    val area = widthDp * heightDp
    return shortEdge in OPTICAL_MIN_SHORT_EDGE_DP..OPTICAL_MAX_SHORT_EDGE_DP &&
        longEdge <= OPTICAL_MAX_LONG_EDGE_DP &&
        area <= OPTICAL_MAX_AREA_DP2
}

/**
 * Deterministic per-window admission controller for API 33+ refracted glass surfaces.
 * Preserves registration order so admitted surfaces stay stable and freed slots promote waiting ones.
 */
@Stable
class GlassOpticalBudget {
    private val entries = LinkedHashMap<Any, Float>()
    private var admittedKeys by mutableStateOf<Set<Any>>(emptySet())

    val activeCount: Int
        get() = admittedKeys.size

    val activeAreaDp2: Float
        get() {
            var total = 0.0
            for ((key, area) in entries) {
                if (key in admittedKeys) total += area
            }
            return total.toFloat()
        }

    /** Registers or updates [key] with its measured dp size and returns whether it is admitted. */
    fun update(key: Any, widthDp: Float, heightDp: Float): Boolean {
        if (!isEligibleOpticalSize(widthDp, heightDp)) {
            if (entries.remove(key) != null) recompute()
            return false
        }
        entries[key] = widthDp * heightDp
        recompute()
        return key in admittedKeys
    }

    /** Removes [key] from the budget and promotes waiting eligible entries if space opens up. */
    fun release(key: Any) {
        if (entries.remove(key) != null) {
            recompute()
        }
    }

    /** Returns whether [key] currently holds an admitted refraction slot (observable by Compose). */
    fun isAdmitted(key: Any): Boolean = key in admittedKeys

    private fun recompute() {
        val next = LinkedHashSet<Any>()
        var totalArea = 0f
        for ((key, area) in entries) {
            if (next.size >= OPTICAL_MAX_COUNT_PER_WINDOW) continue
            if (totalArea + area > OPTICAL_MAX_TOTAL_AREA_DP2) continue
            next.add(key)
            totalArea += area
        }
        if (next != admittedKeys) {
            admittedKeys = next
        }
    }
}
