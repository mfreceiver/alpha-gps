package com.saschl.cameragps.debug

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.saschl.cameragps.R
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VirtualCameraPanelTest {
    @Test
    fun distinguishesLinkPhaseAndFailureLabels() {
        assertEquals(R.string.debug_virtual_link_parked, VirtualLink.Parked.label)
        assertEquals(R.string.debug_virtual_phase_idle, phaseLabel(null))
        assertEquals(R.string.debug_virtual_phase_transmitting, phaseLabel(BleSessionPhase.Transmitting))
        assertEquals(R.string.debug_virtual_error_timeout, BleFailureReason.Timeout.label)
        assertEquals(R.string.debug_virtual_mode_timeout, VirtualFailure.HandshakeTimeout.label)

        val camera = VirtualCamera(1, "02:A1:FA:00:00:01", "Virtual 1")
        assertFalse(camera.canDisconnect)
        assertTrue(camera.copy(link = VirtualLink.Connecting).canDisconnect)
        assertTrue(camera.copy(link = VirtualLink.Connected).canDisconnect)
        assertFalse(camera.copy(link = VirtualLink.Parked).canDisconnect)
    }

    @Test
    fun acceptsAllPresetsAndKeepsValidAdbValuesSelectable() = runTest {
        val controller = VirtualCameraController(backgroundScope, MemoryStore())
        val camera = controller.add("Camera")
        for (latency in latencyPresets) {
            assertEquals(latency, controller.set(camera.mac, latency, null, null).latencyMs)
        }
        for (battery in batteryPresets) {
            assertEquals(battery, controller.set(camera.mac, null, battery, null).battery)
        }

        val custom = controller.set(camera.mac, 60_000, 67, null)
        assertEquals(latencyPresets + 60_000, presetOptions(latencyPresets, custom.latencyMs))
        assertEquals(listOf(0, 5, 20, 67, 80, 100), presetOptions(batteryPresets, custom.battery))
        assertEquals(batteryPresets, presetOptions(batteryPresets, 80))
        assertThrows(IllegalArgumentException::class.java) { controller.set(camera.mac, 60_001, null, null) }
        assertThrows(IllegalArgumentException::class.java) { controller.set(camera.mac, null, -1, null) }
        assertEquals(custom, controller.find(camera.mac))
    }

    @Test
    fun addsNamedAndDefaultCamerasAndRemovesOnlyTheConfirmedTarget() = runTest {
        val store = MemoryStore()
        val controller = VirtualCameraController(backgroundScope, store)
        val first = controller.add("  Two Words  ") { error("Named camera must keep its name") }
        val second = controller.add(" ") { "Virtual $it" }
        runCurrent()
        assertEquals(listOf("Two Words", "Virtual 2"), controller.cameras.value.map { it.name })

        assertTrue(controller.remove(first.mac))
        assertFalse(controller.remove(first.mac))
        assertNull(controller.find(first.mac))
        runCurrent()
        assertEquals(listOf(second), controller.cameras.value)

        val restored = VirtualCameraController(backgroundScope, store)
        assertEquals(listOf(second), restored.cameras.value)
        assertEquals("Virtual 3", restored.add("") { "Virtual $it" }.name)
        assertThrows(IllegalArgumentException::class.java) { restored.add(" ") }
    }

    private class MemoryStore : VirtualCameraController.Store {
        private var values = emptyMap<String, String>()
        override fun load() = values
        override fun save(values: Map<String, String>) {
            this.values = values
        }
    }
}
