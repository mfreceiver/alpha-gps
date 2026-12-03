package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.camera_24px
import cameragps.sharednew.generated.resources.info_24px
import cameragps.sharednew.generated.resources.refresh_24px
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import org.jetbrains.compose.resources.painterResource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The bar keeps at most two direct buttons; the rest live behind More. Pages hand their actions in
 * as data so the bar never has to guess what a composable slot contains.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
class TopBarActionsComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val taps = mutableListOf<String>()

    @Composable
    private fun sampleActions(count: Int): List<TopBarAction> = buildList {
        if (count >= 1) add(TopBarAction("Refresh", painterResource(Res.drawable.refresh_24px)) { taps += "refresh" })
        if (count >= 2) add(TopBarAction("Camera info", painterResource(Res.drawable.info_24px)) { taps += "info" })
        if (count >= 3) add(TopBarAction("Photo library", painterResource(Res.drawable.camera_24px)) { taps += "library" })
    }

    private fun show(count: Int) {
        compose.setContent {
            CameraGpsTheme(darkTheme = false, glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground(modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().padding(8.dp)) {
                        TopBarActions(sampleActions(count))
                    }
                }
            }
        }
    }

    @Test
    fun twoActionsStayOnTheBar() {
        show(2)
        compose.onNodeWithContentDescription("Refresh").assertIsDisplayed()
        compose.onNodeWithContentDescription("Camera info").assertIsDisplayed()
        compose.onNodeWithContentDescription("More").assertDoesNotExist()
    }

    @Test
    fun extraActionsMoveIntoTheMoreMenu() {
        show(3)
        compose.onNodeWithContentDescription("Refresh").assertIsDisplayed()
        compose.onNodeWithContentDescription("Camera info").assertDoesNotExist()
        compose.onNodeWithContentDescription("Photo library").assertDoesNotExist()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Camera info").assertIsDisplayed()
        compose.onNodeWithText("Photo library").performClick()
        assertEquals(listOf("library"), taps)
        compose.onNodeWithText("Camera info").assertDoesNotExist()
    }
}
