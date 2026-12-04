package com.sasch.cameragps.sharednew.bluetooth.status

import kotlin.test.Test
import kotlin.test.assertEquals

class CameraLiveStatusTest {
    @Test
    fun rssiMapsToFourLevelsWithInclusiveLowerBounds() {
        assertEquals(SignalLevel.Excellent, signalLevelFromRssi(-30))
        assertEquals(SignalLevel.Excellent, signalLevelFromRssi(-60))
        assertEquals(SignalLevel.Good, signalLevelFromRssi(-61))
        assertEquals(SignalLevel.Good, signalLevelFromRssi(-70))
        assertEquals(SignalLevel.Fair, signalLevelFromRssi(-71))
        assertEquals(SignalLevel.Fair, signalLevelFromRssi(-80))
        assertEquals(SignalLevel.Poor, signalLevelFromRssi(-81))
        assertEquals(SignalLevel.Poor, signalLevelFromRssi(-100))
        assertEquals(listOf(4, 3, 2, 1, 0), SignalLevel.entries.map { it.bars }.reversed())
    }

    @Test
    fun missingOrImplausibleRssiIsUnknown() {
        assertEquals(SignalLevel.Unknown, signalLevelFromRssi(null))
        assertEquals(SignalLevel.Unknown, signalLevelFromRssi(127)) // Android's "not available" marker
        assertEquals(SignalLevel.Unknown, signalLevelFromRssi(1))
        assertEquals(SignalLevel.Unknown, signalLevelFromRssi(-127))
    }
}
