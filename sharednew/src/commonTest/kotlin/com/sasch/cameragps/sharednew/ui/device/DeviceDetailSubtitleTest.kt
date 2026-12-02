package com.sasch.cameragps.sharednew.ui.device

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeviceDetailSubtitleTest {
    @Test
    fun cachedModelAndFirmwareTakePriority() {
        assertEquals("ILCE-7M4 · 固件 1.32", deviceDetailSubtitle("ILCE-7M4", "1.32", "Alpha 7 IV", "My camera", "固件"))
    }

    @Test
    fun fallsBackToBluetoothNameWhenItDiffersFromTitle() {
        assertEquals("Alpha 7 IV", deviceDetailSubtitle(null, null, "Alpha 7 IV", "My camera", "Firmware"))
    }

    @Test
    fun skipsBluetoothNameWhenItRepeatsTitle() {
        assertNull(deviceDetailSubtitle(null, null, "Alpha 7 IV", "Alpha 7 IV", "Firmware"))
    }

    @Test
    fun showsModelWithoutFirmware() {
        assertEquals("ILCE-7M4", deviceDetailSubtitle("ILCE-7M4", null, "Alpha 7 IV", "My camera", "Firmware"))
    }

    @Test
    fun showsFirmwareWithoutModel() {
        assertEquals("Firmware 1.32", deviceDetailSubtitle(null, "1.32", "Alpha 7 IV", "My camera", "Firmware"))
    }
}
