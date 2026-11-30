package com.sasch.cameragps.sharednew.ui.device

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeviceDetailRenameTest {
    @Test
    fun renamePersistsTheTrimmedNameAndShowsItImmediately() = runTest {
        val source = FakeDataSource()
        val store = DeviceDetailStateStore(source)

        store.setDeviceName("aa:bb", "  Travel camera  ")

        assertEquals("Travel camera", source.names["AA:BB"])
        assertEquals("Travel camera", store.uiState.value.deviceName)
    }

    /** A blank name would leave the row with no identity in the device list. */
    @Test
    fun blankRenameIsIgnored() = runTest {
        val source = FakeDataSource(names = mutableMapOf("AA:BB" to "ILCE-6700"))
        val store = DeviceDetailStateStore(source)
        store.load("AA:BB")

        for (blank in listOf("", "   ", "\n")) {
            store.setDeviceName("AA:BB", blank)
            assertEquals("ILCE-6700", source.names["AA:BB"])
            assertEquals("ILCE-6700", store.uiState.value.deviceName)
        }
    }

    /** Renaming a camera the platform never inserted must still create its row. */
    @Test
    fun renameEnsuresTheDeviceRowExists() = runTest {
        val source = FakeDataSource()
        DeviceDetailStateStore(source).setDeviceName("AA:BB", "Beach camera")

        assertTrue(source.ensured.contains("AA:BB"), "Rename must ensure the row exists first")
    }

    @Test
    fun loadFallsBackToThePlatformNameWhenNothingIsStored() = runTest {
        val source = FakeDataSource()
        val store = DeviceDetailStateStore(source)

        store.load("AA:BB", deviceName = "ILCE-6700")

        assertEquals("ILCE-6700", store.uiState.value.deviceName)
    }

    /**
     * A row a setting made may still carry the database's placeholder name. That is not a name the
     * user chose, so the page shows the association's name instead (e.g. keep-active was turned on
     * before the page was opened).
     */
    @Test
    fun loadFallsBackToThePlatformNameForAnUnnamedPlaceholder() = runTest {
        val source = FakeDataSource(names = mutableMapOf("AA:BB" to "N/A"))
        val store = DeviceDetailStateStore(source)

        store.load("AA:BB", deviceName = "ILCE-6700")

        assertEquals("ILCE-6700", store.uiState.value.deviceName)
    }

    /**
     * "N/A" is filtered only while nobody chose it: a camera renamed to "N/A" is called "N/A", when
     * it is renamed and again after the page is closed and reopened (a fresh load).
     */
    @Test
    fun aCameraRenamedToNaKeepsThatNameWhenThePageIsLoadedAgain() = runTest {
        val source = FakeDataSource()
        val store = DeviceDetailStateStore(source)

        store.setDeviceName("AA:BB", "N/A")
        assertEquals("N/A", store.uiState.value.deviceName)

        val reopened = DeviceDetailStateStore(source)
        reopened.load("AA:BB", deviceName = "ILCE-6700")
        assertEquals("N/A", reopened.uiState.value.deviceName)

        // The platform placeholder of a row made for a setting is still not a name to show.
        val unnamed = FakeDataSource(names = mutableMapOf("AA:CC" to "N/A"))
        val unnamedStore = DeviceDetailStateStore(unnamed)
        unnamedStore.load("AA:CC", deviceName = "ILCE-6700")
        assertEquals("ILCE-6700", unnamedStore.uiState.value.deviceName)
    }

    /**
     * Opening a camera's page is not what gives the camera its record. A camera that was associated
     * but never paired has none; the page shows it with the association's name, nothing on, and
     * reads it as not enabled, however often it is opened.
     */
    @Test
    fun loadNeverMakesARow() = runTest {
        val source = FakeDataSource()
        val store = DeviceDetailStateStore(source)

        store.load("AA:BB", deviceName = "ILCE-7M4")
        store.load("AA:BB", deviceName = "ILCE-7M4") // e.g. again after a rotation

        assertTrue(source.ensured.isEmpty(), "the page must not create the row: ${source.ensured}")
        val state = store.uiState.value
        assertEquals("ILCE-7M4", state.deviceName)
        assertFalse(state.isAlwaysOnEnabled)
        assertFalse(state.isDeviceEnabled, "a camera without a row is not enabled")
    }

    /** A setting makes the row a camera without one needs, and leaves that row not enabled. */
    @Test
    fun settingsMakeARowWithoutEnablingIt() = runTest {
        val source = FakeDataSource()
        val store = DeviceDetailStateStore(source)

        store.setDeviceName("aa:bb", "Beach camera")
        store.setAlwaysOnEnabled("aa:bb", true)
        store.load("AA:BB")

        assertTrue(source.ensured.containsAll(listOf("AA:BB")))
        assertTrue(source.enabledWrites.isEmpty(), "a setting must not enable the camera: ${source.enabledWrites}")
        assertFalse(store.uiState.value.isDeviceEnabled)
        assertTrue(store.uiState.value.isAlwaysOnEnabled)
        assertEquals("Beach camera", store.uiState.value.deviceName)

        // Only an explicit enable does (the page's Connect button).
        store.setDeviceEnabled("AA:BB", true)
        assertEquals(listOf(true), source.enabledWrites)
        assertTrue(store.uiState.value.isDeviceEnabled)
    }

    /**
     * A camera's rows as the contract has them: a setting makes one through ensureDeviceExists,
     * and nothing but setDeviceEnabled(true) ever enables it. [names] is the name of a row made for
     * a setting (never chosen by a person), [customNames] one the user gave.
     */
    private class FakeDataSource(
        val names: MutableMap<String, String> = mutableMapOf(),
        val customNames: MutableSet<String> = mutableSetOf(),
    ) : DeviceDetailDataSource {
        val ensured = mutableListOf<String>()
        val enabledWrites = mutableListOf<Boolean>()
        private val enabledRows = mutableSetOf<String>()
        private val alwaysOnRows = mutableSetOf<String>()

        override suspend fun ensureDeviceExists(deviceId: String, deviceName: String?) {
            ensured += deviceId
        }

        override suspend fun isDeviceEnabled(deviceId: String) = deviceId in enabledRows
        override suspend fun isAlwaysOnEnabled(deviceId: String) = deviceId in alwaysOnRows
        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) {
            enabledWrites += enabled
            if (enabled) enabledRows += deviceId else enabledRows -= deviceId
        }

        override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) {
            if (enabled) alwaysOnRows += deviceId else alwaysOnRows -= deviceId
        }

        override suspend fun getStoredDeviceName(deviceId: String) =
            names[deviceId]?.let { StoredDeviceName(it, isCustom = deviceId in customNames) }

        override suspend fun setDeviceName(deviceId: String, name: String) {
            names[deviceId] = name
            customNames += deviceId
        }
    }
}
