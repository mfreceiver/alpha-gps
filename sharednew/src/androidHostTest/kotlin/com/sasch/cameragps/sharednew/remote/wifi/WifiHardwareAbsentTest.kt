package com.sasch.cameragps.sharednew.remote.wifi

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Wi-Fi hardware is optional (manifest: `android.hardware.wifi` is not required). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WifiHardwareAbsentTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Without the Wi-Fi feature there is no WifiManager to configure, exactly like on such devices. */
    @Suppress("DEPRECATION")
    private fun device(wifiHardware: Boolean, wifiEnabled: Boolean = true) {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_WIFI, wifiHardware)
        context.getSystemService(WifiManager::class.java)?.setWifiEnabled(wifiEnabled)
    }

    @Test
    fun deviceWithoutWifiHardwareIsReportedAsWifiDisabled() = runBlocking {
        device(wifiHardware = false, wifiEnabled = true)
        val request = assertFailsWith<WifiRemoteConnectException> {
            AndroidCameraNetworkRequest(context, CameraWifiCredentials("camera", "password", null))
        }
        assertEquals(WifiRemoteFailure.WifiDisabled, request.failure)
        assertFalse(AndroidWifiPreconditions(context).isWifiEnabled())
    }

    @Test
    fun deviceWithWifiHardwareFollowsTheRadioState() = runBlocking {
        device(wifiHardware = true, wifiEnabled = true)
        val preconditions = AndroidWifiPreconditions(context)
        assertTrue(preconditions.isWifiEnabled())
        AndroidCameraNetworkRequest(context, CameraWifiCredentials("camera", "password", null)).close()

        device(wifiHardware = true, wifiEnabled = false)
        assertFalse(preconditions.isWifiEnabled())
        assertEquals(WifiRemoteFailure.WifiDisabled, assertFailsWith<WifiRemoteConnectException> {
            AndroidCameraNetworkRequest(context, CameraWifiCredentials("camera", "password", null))
        }.failure)
    }
}
