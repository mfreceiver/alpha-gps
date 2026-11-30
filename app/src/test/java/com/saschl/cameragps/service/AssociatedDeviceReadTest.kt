package com.saschl.cameragps.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the device list says about a camera's pairing when it reads the associations. */
class AssociatedDeviceReadTest {

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:FF"
        const val OTHER = "11:22:33:44:55:66"
    }

    @Test
    fun aPermissionBlockedReadKeepsTheListWhileAnEmptyReadEmptiesIt() {
        val camera = AssociatedDeviceCompat(id = 1, address = CAMERA, name = "Camera", device = null)

        assertEquals(
            "a blocked read is not an empty system",
            listOf(camera),
            AssociatedDevicesRead.PermissionMissing.keepPrevious(listOf(camera)),
        )
        assertEquals(
            emptyList<AssociatedDeviceCompat>(),
            AssociatedDevicesRead.Loaded(emptyList()).keepPrevious(listOf(camera)),
        )
        assertEquals(
            emptyList<AssociatedDeviceCompat>(),
            AssociatedDevicesRead.PermissionMissing.keepPrevious(emptyList()),
        )
    }

    @Test
    fun aPairingThatCannotBeReadIsNotReportedAsMissing() {
        // Paired or not, as the system says (the address is matched whatever its case).
        assertTrue(listIsPaired(CAMERA, listOf(CAMERA), bluetoothOn = true))
        assertTrue(listIsPaired(CAMERA, listOf("aa:bb:cc:dd:ee:ff"), bluetoothOn = true))
        assertFalse(listIsPaired(CAMERA, listOf(OTHER), bluetoothOn = true))
        assertFalse(listIsPaired(CAMERA, emptyList(), bluetoothOn = true))

        // Not known (the paired devices cannot be read, e.g. without the Nearby devices permission)
        // is not "not paired": the list must not send the user to pair a camera that may well be.
        assertTrue(listIsPaired(CAMERA, bonded = null, bluetoothOn = true))

        // Bluetooth off: the same, as before.
        assertTrue(listIsPaired(CAMERA, listOf(OTHER), bluetoothOn = false))
        assertTrue(listIsPaired(CAMERA, bonded = null, bluetoothOn = false))
    }
}
