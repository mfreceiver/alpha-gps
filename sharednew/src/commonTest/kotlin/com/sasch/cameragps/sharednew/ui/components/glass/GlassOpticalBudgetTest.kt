package com.sasch.cameragps.sharednew.ui.components.glass

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlassOpticalBudgetTest {
    @Test
    fun sizeEligibilityEnforcesBounds() {
        assertTrue(isEligibleOpticalSize(48f, 48f))
        assertTrue(isEligibleOpticalSize(360f, 64f))
        assertTrue(isEligibleOpticalSize(24f, 520f))
        // Short edge bounds: 24..96 dp.
        assertFalse(isEligibleOpticalSize(23.9f, 64f))
        assertFalse(isEligibleOpticalSize(96.1f, 200f))
        // Long edge bound: <= 520 dp.
        assertFalse(isEligibleOpticalSize(48f, 521f))
        // Area bound: <= 40,000 dp².
        assertTrue(isEligibleOpticalSize(96f, 416f)) // 39,936
        assertFalse(isEligibleOpticalSize(96f, 417f)) // 40,032
        // Invalid sizes.
        assertFalse(isEligibleOpticalSize(0f, 48f))
        assertFalse(isEligibleOpticalSize(Float.NaN, 48f))
    }

    @Test
    fun countLimitIsSixPerWindowAndPromotesOnRelease() {
        val budget = GlassOpticalBudget()
        val keys = (1..7).map { "bar_$it" }
        for (i in 0 until 6) {
            assertTrue(budget.update(keys[i], 48f, 48f), "slot $i should be admitted")
        }
        assertEquals(6, budget.activeCount)
        assertFalse(budget.update(keys[6], 48f, 48f), "7th slot must be denied")
        assertFalse(budget.isAdmitted(keys[6]))

        budget.release(keys[0])
        assertEquals(6, budget.activeCount)
        assertFalse(budget.isAdmitted(keys[0]))
        assertTrue(budget.isAdmitted(keys[6]), "waiting slot should be promoted deterministically")
    }

    @Test
    fun totalAreaBudgetCapsAtOneHundredThousandDp2() {
        val budget = GlassOpticalBudget()
        // Each eligible bar: 80 x 480 = 38,400 dp² (<= 40,000).
        assertTrue(budget.update("a", 80f, 480f))
        assertTrue(budget.update("b", 80f, 480f)) // total 76,800
        assertFalse(budget.update("c", 80f, 480f)) // would reach 115,200 > 100,000
        assertEquals(2, budget.activeCount)
        assertEquals(76_800f, budget.activeAreaDp2, 0.1f)

        // Smaller bar still fits inside the remaining 23,200 dp².
        assertTrue(budget.update("d", 48f, 400f)) // 19,200 -> total 96,000
        assertEquals(3, budget.activeCount)
        assertEquals(96_000f, budget.activeAreaDp2, 0.1f)

        // Updating an admitted entry to an ineligible size releases its budget immediately.
        assertFalse(budget.update("a", 120f, 480f))
        assertTrue(budget.isAdmitted("c"))
    }
}
