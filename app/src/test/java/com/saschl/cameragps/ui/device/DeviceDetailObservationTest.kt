package com.saschl.cameragps.ui.device

import androidx.lifecycle.viewModelScope
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailServiceActions
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailViewModel
import com.saschl.cameragps.ui.pairing.PairingBondState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera page follows its row while it is open: when the enabled flag is changed somewhere
 * else (the device table changes under the page), the page's state has to change with it. The
 * real Android data source ([deviceDetailDataSource]) and the real view model are wired together
 * here. Only Room's "the table changed" notification is a stand-in the test changes by hand; the
 * rest of the database is the regular fake, which never emits on its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceDetailObservationTest {

    @Test
    fun enabledFlagFollowsTheRowChangedAfterThePageSubscribed() = runTest {
        val camera = "AA:BB:CC:DD:EE:FF"
        val other = "11:22:33:44:55:66"
        val plain = FakeCameraDeviceDao()
        plain.insertDevice(CameraDevice(mac = camera, deviceEnabled = false))
        // The table as Room would hand it to every observer, starting from what the fake holds.
        val table = MutableStateFlow(plain.table.toList())
        val dao = object : CameraDeviceDAO by plain {
            override fun observeAllDevices(): Flow<List<CameraDevice>> = table
        }
        val requests = DeviceConnectionRequests(dao, { emptyMap() }, { PairingBondState.Bonded }, { true })
        // The page's own scope is ViewModel + Main, so Main has to be this test's scheduler.
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val model = DeviceDetailViewModel(
            deviceDetailDataSource(dao, requests),
            object : DeviceDetailServiceActions {
                override fun startAlwaysOn(deviceAddress: String) = Unit
                override fun requestShutdown(deviceAddress: String) = Unit
            },
            NoControls,
            clock = testScheduler.timeSource,
        )
        try {
            model.load(camera)
            advanceUntilIdle()
            // What the page reads when it opens: the flag as it is stored right now (off).
            assertFalse("the page opens with the stored flag (switched off)", model.uiState.value.isDeviceEnabled)

            // Someone switches this camera on somewhere else while the page is open.
            table.value = table.value.map { if (it.mac == camera) it.copy(deviceEnabled = true) else it }
            advanceUntilIdle()
            assertTrue("the page must follow the flag switched on elsewhere", model.uiState.value.isDeviceEnabled)

            // A change to another camera's row is not this camera's flag.
            table.value = table.value.map { if (it.mac == camera) it.copy(deviceEnabled = false) else it } +
                CameraDevice(mac = other, deviceEnabled = true)
            advanceUntilIdle()
            assertFalse("another row must not stand in for this camera", model.uiState.value.isDeviceEnabled)

            // And off to on once more, so the page is not stuck on its first answer.
            table.value = table.value.map { if (it.mac == camera) it.copy(deviceEnabled = true) else it }
            advanceUntilIdle()
            assertTrue("the page must follow the flag switched on again", model.uiState.value.isDeviceEnabled)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    private object NoControls : CameraAutoCorrectionControls {
        override val sessions: StateFlow<Map<String, CameraSession>> = MutableStateFlow(emptyMap())
        override fun refreshAutoCorrectionSettings(identifier: String) = Unit
        override fun setAutoCorrectionSetting(
            identifier: String,
            setting: CameraAutoCorrectionSetting,
            enabled: Boolean,
        ) = Unit
    }
}
