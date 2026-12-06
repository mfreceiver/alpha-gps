package com.sasch.cameragps.sharednew.ui.device

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionControls
import com.sasch.cameragps.sharednew.bluetooth.session.CameraAutoCorrectionSetting
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.BackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.LocalBackdropClock
import com.sasch.cameragps.sharednew.ui.components.motion.ProvideAlphaMotion
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The page shows the link of the camera it is open for, and nothing else: a camera that is
 * already transmitting is "connected" from the first frame, and switching cameras never shows
 * the previous camera's link while the page settles on the new one. The clock is paused, so every
 * assertion looks at exactly one frame after the change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceDetailSessionComposeTest {
    private class Controls : CameraAutoCorrectionControls {
        override val sessions = MutableStateFlow<Map<String, CameraSession>>(emptyMap())
        override fun refreshAutoCorrectionSettings(identifier: String) = Unit
        override fun setAutoCorrectionSetting(
            identifier: String,
            setting: CameraAutoCorrectionSetting,
            enabled: Boolean,
        ) = Unit
    }

    private val controls = Controls()
    private val model = DeviceDetailViewModel(
        object : DeviceDetailDataSource {
            override suspend fun ensureDeviceExists(deviceId: String, deviceName: String?) = Unit
            override suspend fun isDeviceEnabled(deviceId: String) = true
            override suspend fun isAlwaysOnEnabled(deviceId: String) = false
            override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) = Unit
            override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
            override suspend fun getStoredDeviceName(deviceId: String): StoredDeviceName? = null
            override suspend fun setDeviceName(deviceId: String, name: String) = Unit
        },
        object : DeviceDetailServiceActions {
            override fun startAlwaysOn(deviceAddress: String) = Unit
            override fun requestShutdown(deviceAddress: String) = Unit
        },
        controls,
    )
    private var deviceId by mutableStateOf(CAMERA)

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aPageOpenedForACameraThatAlreadyTransmitsStartsOnConnected() {
        transmitting(OTHER, CAMERA)
        open(CAMERA)

        showsConnected()
    }

    @Test
    fun switchingToACameraThatTransmitsShowsItConnectedInTheFirstFrame() {
        transmitting(CAMERA)
        open(OTHER)
        showsNotConnected()

        switchTo(CAMERA)

        showsConnected()
    }

    @Test
    fun switchingAwayFromATransmittingCameraDropsItsLinkInTheFirstFrame() {
        transmitting(CAMERA)
        open(CAMERA)
        showsConnected()

        switchTo(OTHER)

        showsNotConnected()
    }

    @Test
    fun removingTheSessionOfTheOpenCameraShowsItNotConnected() {
        transmitting(CAMERA)
        open(CAMERA)
        showsConnected()

        commit { controls.sessions.value = emptyMap() }

        showsNotConnected()
    }

    /** Opens the page for [camera] and renders one frame of it. */
    private fun open(camera: String) {
        deviceId = camera
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalBackdropClock provides BackdropClock()) {
                CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                    ProvideAlphaMotion(visible = true, platformScale = 1f) {
                        GlassBackground(contentIsBackdropSource = false) {
                            DeviceDetailContent(model, deviceId, deviceName = "Camera")
                        }
                    }
                }
            }
        }
        frame()
    }

    /** Changes the camera the page is open for and renders exactly one frame of the new page. */
    private fun switchTo(camera: String) {
        compose.runOnIdle {
            deviceId = camera
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun commit(action: () -> Unit) {
        compose.runOnIdle {
            action()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun transmitting(vararg cameras: String) {
        controls.sessions.value = cameras.associateWith { CameraSession(it, BleSessionPhase.Transmitting) }
    }

    private fun showsConnected() {
        compose.onNodeWithText("Bluetooth connected").assertIsDisplayed()
        compose.onNodeWithText("Bluetooth not connected").assertDoesNotExist()
    }

    private fun showsNotConnected() {
        compose.onNodeWithText("Bluetooth not connected").assertIsDisplayed()
        compose.onNodeWithText("Bluetooth connected").assertDoesNotExist()
    }

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:31"
        const val OTHER = "AA:BB:CC:DD:EE:32"
    }
}
