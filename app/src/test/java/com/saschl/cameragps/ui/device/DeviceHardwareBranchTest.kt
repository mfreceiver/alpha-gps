package com.saschl.cameragps.ui.device

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.service.HostAppRig
import com.saschl.cameragps.utils.PreferencesManager
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "en-w390dp-h844dp-port-mdpi",
    application = CameraGpsApplication::class,
    shadows = [InteractiveShadowCompanionDeviceManager::class],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceHardwareBranchTest {
    private lateinit var rig: HostAppRig
    private val compose = createComposeRule()

    private val rigRule = object : ExternalResource() {
        override fun before() {
            InteractiveShadowCompanionDeviceManager.reset()
            rig = HostAppRig(withDatabase = true)
        }

        override fun after() {
            if (::rig.isInitialized) rig.close()
            InteractiveShadowCompanionDeviceManager.reset()
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(rigRule).around(compose)

    @Before
    fun setUp() {
        rig.grant(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    @After
    fun tearDown() {
        // rigRule cleans up after the Compose rule.
    }

    private fun grantAllPermissions() {
        rig.grant(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private fun denyRequiredPermissions() {
        rig.deny(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private fun renderCameraManager(missingService: String? = null) {
        compose.setContent {
            val base = LocalContext.current
            val context = androidx.compose.runtime.remember(base, missingService) {
                if (missingService == null) {
                    base
                } else {
                    object : ContextWrapper(base) {
                        override fun getSystemService(name: String): Any? {
                            if (name == missingService) return null
                            return super.getSystemService(name)
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides context) {
                CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                    GlassBackground {
                        CameraDeviceManager()
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /**
     * The real page host around [DevicesScreen]: its inner permission box would otherwise cover
     * the list with the first-run permission guide, while the user's "continue anyway" choice lets
     * the list draw its own missing-permission card.
     */
    private fun renderCameraManagerWithMissingPermissions() {
        denyRequiredPermissions()
        val previousIgnored = PreferencesManager.isPermissionsIgnored(rig.app)
        PreferencesManager.setPermissionsIgnored(rig.app, true)
        try {
            renderCameraManager()
        } finally {
            PreferencesManager.setPermissionsIgnored(rig.app, previousIgnored)
        }
    }

    @Test
    fun missingCompanionDeviceManagerShowsUnavailableWithoutPermissionsCard() {
        grantAllPermissions()
        renderCameraManager(missingService = Context.COMPANION_DEVICE_SERVICE)
        compose.onNodeWithText("Camera pairing is unavailable on this device.").assertExists()
        compose.onAllNodesWithText("Permissions missing").assertCountEquals(0)
    }

    @Test
    fun missingBluetoothAdapterShowsUnavailableWithoutPermissionsCard() {
        grantAllPermissions()
        renderCameraManager(missingService = Context.BLUETOOTH_SERVICE)
        compose.onNodeWithText("Camera pairing is unavailable on this device.").assertExists()
        compose.onAllNodesWithText("Permissions missing").assertCountEquals(0)
    }

    @Test
    fun presentHardwareWithMissingPermissionsShowsPermissionsCardNotUnavailable() {
        renderCameraManagerWithMissingPermissions()
        compose.onNodeWithText("Permissions missing").assertExists()
        compose.onAllNodesWithText("Camera pairing is unavailable on this device.").assertCountEquals(0)
    }
}
