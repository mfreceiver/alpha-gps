package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.motion.SceneKey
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

    @Test
    fun showsTheCaptionOnlyAfterTheRecordWasRead() {
        var loaded by mutableStateOf(false)
        var model by mutableStateOf<String?>(null)
        var firmware by mutableStateOf<String?>(null)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    DeviceDetailTopBar(
                        sceneKey = SceneKey.DeviceTitle("camera"),
                        title = "My camera",
                        bluetoothName = "Alpha 7 IV",
                        model = model,
                        firmware = firmware,
                        scrolled = false,
                        identityLoaded = loaded,
                        onBack = {},
                        onInfo = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Alpha 7 IV").assertDoesNotExist()

        compose.runOnIdle { loaded = true }
        compose.onNodeWithText("Alpha 7 IV").assertIsDisplayed()

        compose.runOnIdle {
            model = "ILCE-7M4"
            firmware = "1.32"
        }
        compose.onNodeWithText("ILCE-7M4 · Firmware 1.32").assertIsDisplayed()
        compose.onNodeWithText("Alpha 7 IV").assertDoesNotExist()
    }

    @Test
    fun keepsTheTitleEndpointAndBackTargetWhenTheIdentityCaptionCollapses() {
        var collapsed by mutableStateOf(false)
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    DeviceDetailTopBar(
                        title = "My camera",
                        bluetoothName = "Saved camera",
                        model = null,
                        firmware = null,
                        scrolled = collapsed,
                        onBack = {},
                        onInfo = {},
                        titleModifier = Modifier.testTag("device-title"),
                    )
                }
            }
        }
        val title = compose.onNodeWithTag("device-title").assertIsDisplayed()
        val titleId = title.fetchSemanticsNode().id
        val back = compose.onNodeWithContentDescription("Back")
        val target = back.fetchSemanticsNode().size
        compose.onNodeWithText("Saved camera").assertIsDisplayed()

        compose.runOnIdle { collapsed = true }
        compose.onNodeWithText("Saved camera").assertDoesNotExist()
        title.assertIsDisplayed()
        assertEquals(titleId, title.fetchSemanticsNode().id)
        assertEquals(48, target.width)
        assertEquals(48, target.height)
        assertEquals(target, back.fetchSemanticsNode().size)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading), useUnmergedTree = true)
            .assertCountEquals(1)
    }
}
