package com.sasch.cameragps.sharednew.ui.devicelist

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceListViewportTest {
    @Test
    fun scrollingModeRequiresDevicesAndNoBlockingNotices() {
        assertTrue(
            shouldUseScrollingDeviceList(
                hasDevices = true,
                missingPermissions = false,
                associationsUnreadable = false,
                isBluetoothEnabled = true,
                isLocationEnabled = true,
            ),
        )
        assertFalse(
            shouldUseScrollingDeviceList(
                hasDevices = false,
                missingPermissions = false,
                associationsUnreadable = false,
                isBluetoothEnabled = true,
                isLocationEnabled = true,
            ),
        )
        assertFalse(
            shouldUseScrollingDeviceList(
                hasDevices = true,
                missingPermissions = true,
                associationsUnreadable = false,
                isBluetoothEnabled = true,
                isLocationEnabled = true,
            ),
        )
        assertFalse(
            shouldUseScrollingDeviceList(
                hasDevices = true,
                missingPermissions = false,
                associationsUnreadable = true,
                isBluetoothEnabled = true,
                isLocationEnabled = true,
            ),
        )
        assertFalse(
            shouldUseScrollingDeviceList(
                hasDevices = true,
                missingPermissions = false,
                associationsUnreadable = false,
                isBluetoothEnabled = false,
                isLocationEnabled = true,
            ),
        )
        assertFalse(
            shouldUseScrollingDeviceList(
                hasDevices = true,
                missingPermissions = false,
                associationsUnreadable = false,
                isBluetoothEnabled = true,
                isLocationEnabled = false,
            ),
        )
    }

    @Test
    fun contentPaddingCombinesTopInsetMeasuredHeaderAndFooter() {
        val reserved = deviceListContentPadding(
            topInset = 88.dp,
            headerHeight = 72.dp,
            footerHeight = 56.dp,
            listTopGap = 8.dp,
            listBottomGap = 16.dp,
            reserveFooterInPadding = true,
        )
        assertEquals(168.dp, reserved.top)
        assertEquals(72.dp, reserved.bottom)

        val boundedAboveFooter = deviceListContentPadding(
            topInset = 88.dp,
            headerHeight = 72.dp,
            footerHeight = 56.dp,
            listTopGap = 8.dp,
            listBottomGap = 16.dp,
            reserveFooterInPadding = false,
        )
        assertEquals(168.dp, boundedAboveFooter.top)
        assertEquals(16.dp, boundedAboveFooter.bottom)
    }

    @Test
    fun contentPaddingClampsNegativeInputsAndTracksDynamicHeaderGrowth() {
        val clamped = deviceListContentPadding(
            topInset = (-12).dp,
            headerHeight = (-4).dp,
            footerHeight = (-8).dp,
            listTopGap = (-2).dp,
            listBottomGap = (-5).dp,
        )
        assertEquals(0.dp, clamped.top)
        assertEquals(0.dp, clamped.bottom)

        val compact = deviceListContentPadding(topInset = 64.dp, headerHeight = 64.dp, footerHeight = 56.dp)
        val withIssueCard = deviceListContentPadding(topInset = 64.dp, headerHeight = 160.dp, footerHeight = 56.dp)
        assertEquals(96.dp, withIssueCard.top - compact.top)
        assertEquals(compact.bottom, withIssueCard.bottom)
    }
}
