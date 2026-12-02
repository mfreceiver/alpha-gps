package com.sasch.cameragps.sharednew.ui.device

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceHeroMetricsTest {
    @Test
    fun onlyAWideShortWindowSplitsIntoTwoPanes() {
        assertFalse(DeviceHeroMetrics.sideBySide(shortWindow = false, widthDp = 844f))
        assertFalse(DeviceHeroMetrics.sideBySide(shortWindow = true, widthDp = 360f))
        assertFalse(DeviceHeroMetrics.sideBySide(shortWindow = true, widthDp = 559f))
        assertTrue(DeviceHeroMetrics.sideBySide(shortWindow = true, widthDp = 560f))
        assertTrue(DeviceHeroMetrics.sideBySide(shortWindow = true, widthDp = 844f))
    }

    @Test
    fun aBodyViewportTooShortToShowTheStatusCardScrollsTheWholePage() {
        // 360x500 split: the body keeps enough room, so only the body scrolls.
        assertFalse(DeviceHeroMetrics.wholePageScroll(bodyHeightDp = 358f, topInsetDp = 88f))
        // A 290 dp tall window leaves a 148 dp body, which is only a slit under the inset.
        assertTrue(DeviceHeroMetrics.wholePageScroll(bodyHeightDp = 148f, topInsetDp = 88f))
        // A 180 dp tall window has no body left at all.
        assertTrue(DeviceHeroMetrics.wholePageScroll(bodyHeightDp = 38f, topInsetDp = 88f))
        // 844x390 landscape keeps its right column at 100% and 200% text.
        assertFalse(DeviceHeroMetrics.wholePageScroll(bodyHeightDp = 248f, topInsetDp = 28f))
        assertFalse(DeviceHeroMetrics.wholePageScroll(bodyHeightDp = 178f, topInsetDp = 28f))
        // The exact threshold: topInset + 8 + 120 keeps a body viewport, one dp less does not.
        assertTrue(DeviceHeroMetrics.wholePageScroll(bodyHeightDp = 216f, topInsetDp = 88f))
        assertFalse(DeviceHeroMetrics.wholePageScroll(bodyHeightDp = 217f, topInsetDp = 88f))
    }
}
