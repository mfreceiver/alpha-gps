package com.saschl.cameragps

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.ui.NavDisplay
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.saschl.cameragps.ui.device.PhotoTransferMissingCameraNotice
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PhotoTransferRouteTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var associated = mutableStateOf(true)
    private lateinit var navigate: (String?) -> Unit
    private var autoEntries = 0

    private fun install() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val route = rememberSaveable { mutableStateOf<String?>(null) }
                val backStack = remember { listOf<NavKey>(object : NavKey {}) }
                CameraGpsTheme {
                    GlassBackground {
                        NavDisplay(backStack = backStack, onBack = {}) {
                            devicesNavEntry(route) { address, update ->
                                navigate = update
                                // Like the device page, keep the entry latch above the camera's
                                // availability branch so losing the association doesn't reset it.
                                val attempted = rememberSaveable(address) { mutableStateOf(false) }
                                when {
                                    address == null -> BasicText("Device")
                                    !associated.value -> PhotoTransferMissingCameraNotice { update(null) }
                                    else -> {
                                        BasicText(address)
                                        LaunchedEffect(address) {
                                            if (!attempted.value) {
                                                attempted.value = true
                                                autoEntries++
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun devicesEntryObservesPhotoRouteWithAnUnchangedBackStack() {
        install()
        compose.onNodeWithText("Device").assertExists()
        compose.runOnIdle { navigate("Camera") }
        compose.onNodeWithText("Camera").assertExists()
        compose.runOnIdle { navigate(null) }
        compose.onNodeWithText("Device").assertExists()
        compose.runOnIdle { assertEquals(1, autoEntries) }
    }

    @Test
    fun recreationAndMissingAssociationPreserveTheRouteAndDoNotReplayEntry() {
        install()
        compose.runOnIdle { navigate("Camera") }
        compose.onNodeWithText("Camera").assertExists()
        compose.runOnIdle { associated.value = false }
        compose.onNodeWithText("Wi-Fi connection unavailable").assertExists()
        compose.activityRule.scenario.recreate()
        install()
        compose.onNodeWithText("Wi-Fi connection unavailable").assertExists()
        compose.runOnIdle { associated.value = true }
        compose.onNodeWithText("Camera").assertExists()
        compose.runOnIdle { assertEquals(1, autoEntries) }
    }
}
