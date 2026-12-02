package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceDetailTopBarComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun showsCachedIdentityBelowTheNicknameWhenItArrives() {
        var model by mutableStateOf<String?>(null)
        var firmware by mutableStateOf<String?>(null)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    DeviceDetailTopBar(
                        title = "My camera",
                        bluetoothName = "Alpha 7 IV",
                        model = model,
                        firmware = firmware,
                        scrolled = false,
                        onBack = {},
                        onInfo = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Alpha 7 IV").assertIsDisplayed()
        compose.runOnIdle {
            model = "ILCE-7M4"
            firmware = "1.32"
        }
        compose.onNodeWithText("My camera").assertIsDisplayed()
        compose.onNodeWithText("ILCE-7M4 · Firmware 1.32").assertIsDisplayed()
        compose.onNodeWithText("Alpha 7 IV").assertDoesNotExist()
    }
}
