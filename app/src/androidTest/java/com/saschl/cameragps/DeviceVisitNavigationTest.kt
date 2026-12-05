package com.saschl.cameragps

import android.Manifest
import android.companion.CompanionDeviceManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewmodel.compose.viewModel
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.back
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.m0_dialog_close
import cameragps.sharednew.generated.resources.q_list_info_a11y
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.device.DeviceDetailViewModel
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.bootConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequest
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.service.putBootConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.ui.AssociatedDevicesList
import com.saschl.cameragps.ui.EnhancedLocationPermissionBox
import com.saschl.cameragps.ui.device.AndroidDeviceDetailServiceActions
import com.saschl.cameragps.ui.device.AndroidDeviceDetailScreen
import com.saschl.cameragps.ui.device.deviceDetailDataSource
import com.saschl.cameragps.ui.pairing.PairingBondState
import com.saschl.cameragps.utils.PreferencesManager
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DeviceVisitNavigationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val device = AssociatedDeviceCompat(1729, "02:00:00:00:17:29", "Visit test camera", null)
    private val original = CameraDevice(device.address, intentVersion = 12)
    private val services get() = AppServices.from(compose.activity)
    @Volatile private var starts = 0
    @Volatile private var deniedLocationChecks = 0
    private lateinit var content: @Composable () -> Unit
    private var presenceWrites = 0
    private var previousIgnore = false

    @Before
    fun prepareCamera() {
        val activity = compose.activity
        previousIgnore = PreferencesManager.isPermissionsIgnored(activity)
        // Restore the choice made by "Continue anyway", as on the real entry path.
        PreferencesManager.setPermissionsIgnored(activity, true)
        runBlocking { services.deviceDao.insertDevice(original) }
        compose.runOnIdle {
            services.orchestrator.registry.upsert(device.address) {
                it.copy(phase = BleSessionPhase.Connecting)
            }
        }
    }

    @After
    fun removeCamera() {
        PreferencesManager.setPermissionsIgnored(compose.activity, previousIgnore)
        compose.runOnIdle { services.orchestrator.registry.remove(device.address) }
        runBlocking { services.deviceDao.deleteDevice(original) }
    }

    @Test
    fun cancelThenBackAndReenterTheSameDetailInOneActivity() {
        mount(locationGranted = true)
        openDetail()
        awaitStarts(1)
        cancel()
        closeDetail()
        openDetail()
        awaitStarts(2)
        assertIntentAndCounts(2)
    }

    @Test
    fun cancelThenCloseAndReopenTheSameListInfoInOneActivity() {
        mount(locationGranted = true)
        openInfo()
        awaitStarts(1)
        cancel()
        closeInfo()
        openInfo()
        awaitStarts(2)
        assertIntentAndCounts(2)
    }

    @Test
    fun rotatingKeepsTheCancelledListInfoVisitUntilExplicitClose() {
        mount(locationGranted = true)
        openInfo()
        awaitStarts(1)
        cancel()
        compose.activityRule.scenario.recreate()
        installContent()
        compose.onNodeWithContentDescription(runBlocking { getString(Res.string.m0_dialog_close) }).assertExists()
        assertIntentAndCounts(1)
        closeInfo()
        openInfo()
        awaitStarts(2)
        assertIntentAndCounts(2)
    }

    @Test
    fun bootIntentPreservesTheSendersVisitAndCancellationGeneration() {
        val request = DeviceConnectionRequest(
            device.address, device.id, DeviceConnectionSource.Boot,
            visitId = "sender-visit", visitGeneration = 7L,
        )
        val sent = Intent().apply { putBootConnectionRequests(mapOf(device.address to request)) }
        assertEquals(mapOf(device.address to request), Intent(sent).bootConnectionRequests())
        assertEquals(emptyMap<String, DeviceConnectionRequest>(),
            Intent().apply { putBootConnectionRequests(emptyMap()) }.bootConnectionRequests())
    }

    @Test
    fun continueAnywayWithLocationRevokedStartsNeitherDetailNorInfoService() {
        mount(locationGranted = false)
        openDetail()
        compose.waitUntil { deniedLocationChecks == 1 }
        closeDetail()
        openInfo()
        compose.waitUntil { deniedLocationChecks == 2 }
        assertIntentAndCounts(0)
    }

    private fun mount(locationGranted: Boolean) {
        val activity = compose.activity
        val cdm = checkNotNull(activity.applicationContext.getSystemService(CompanionDeviceManager::class.java))
        val dao = services.deviceDao
        val context = object : ContextWrapper(activity.applicationContext) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                when (permission) {
                    Manifest.permission.ACCESS_FINE_LOCATION ->
                        if (locationGranted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
                    Manifest.permission.ACCESS_COARSE_LOCATION -> {
                        if (!locationGranted) deniedLocationChecks++
                        if (locationGranted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
                    }
                    else -> super.checkPermission(permission, pid, uid)
                }

            override fun startForegroundService(service: Intent): ComponentName? {
                starts++
                return service.component
            }
        }
        val requests = DeviceConnectionRequests(
            dao, { mapOf(device.address to device.id) },
            { PairingBondState.Bonded },
            { true },
        )
        val actions = AndroidDeviceDetailServiceActions(
            context, requests, bluetoothReady = { false },
            observePresence = { _, _ -> presenceWrites++ },
            scope = services.scope,
        )

        content = {
            // The production hosts obtain the same camera VM from this Activity store.
            viewModel<DeviceDetailViewModel>(key = "${device.address}/${device.id}") {
                DeviceDetailViewModel(deviceDetailDataSource(dao, requests), actions, services.orchestrator)
            }
            var detail by rememberSaveable { mutableStateOf(false) }
            var info by rememberSaveable { mutableStateOf<String?>(null) }
            val photoAttempted = remember { mutableStateOf(false) }
            CameraGpsTheme {
                EnhancedLocationPermissionBox {
                    if (detail) {
                        AndroidDeviceDetailScreen(
                            device, cdm, onDisassociate = {}, associationId = device.id,
                            isCurrentAssociation = { true },
                            onClose = { detail = false }, photoTransferOpen = false,
                            photoEntryAttempted = photoAttempted, onPhotoTransferOpenChange = {},
                        )
                    } else {
                        GlassBackground {
                            AssociatedDevicesList(
                                listOf(device), cdm, onConnect = { detail = true },
                                onDisassociate = {}, onOpenTroubleshooting = {},
                                infoAddress = info, onInfoAddressChange = { info = it },
                            )
                        }
                    }
                }
            }
        }
        installContent()
    }

    private fun installContent() {
        compose.activityRule.scenario.onActivity { it.setContent(content = content) }
        compose.waitForIdle()
    }

    private fun openDetail() = compose.onNodeWithText(device.name).performClick()
    private fun openInfo() = compose.onNodeWithContentDescription(
        runBlocking { getString(Res.string.q_list_info_a11y, device.name) },
    ).performClick()
    private fun cancel() = compose.onNodeWithText(runBlocking { getString(Res.string.cancel) }).performClick()
    private fun closeDetail() =
        compose.onNodeWithContentDescription(runBlocking { getString(Res.string.back) }).performClick()
    private fun closeInfo() =
        compose.onNodeWithContentDescription(runBlocking { getString(Res.string.m0_dialog_close) }).performClick()

    private fun awaitStarts(count: Int) = compose.waitUntil { starts >= count }

    private fun assertIntentAndCounts(expectedStarts: Int) {
        compose.runOnIdle {
            assertEquals(expectedStarts, starts)
            assertEquals(0, presenceWrites)
        }
        assertEquals(original, runBlocking { services.deviceDao.findDevice(device.address) })
    }
}
