package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleShutterFailureReason
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleShutterPhase
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleShutterState
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteController
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private class FakeScrollEdgeBleControls : BleShutterControls {
    override val states: StateFlow<Map<String, BleShutterState>> = MutableStateFlow(
        mapOf(
            "AA:BB" to BleShutterState(
                phase = BleShutterPhase.Failed,
                failureReason = BleShutterFailureReason.CommandRejected,
            ),
        ),
    )
    override fun acquire(identifier: String): Boolean = true
    override fun trigger(identifier: String): Boolean = true
    override fun releaseAsync(identifier: String) = Unit
}

/**
 * The remote screens put their body below the top bar, so scrolling must not tint the window's top
 * edge: the background ribbons stay untouched while the title island collapses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoteTopBarScrollEdgeComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun scrollingTheBluetoothShutterLeavesTheBackdropUndimmed() {
        compose.setContent {
            // At the mandated phone size this page fits without scrolling; a large font makes it
            // scrollable so the collapsed top bar and its missing scroll edge can be observed.
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 3f)) {
                CameraGpsTheme(darkTheme = true) {
                    BleShutterScreen(
                        identifier = "AA:BB",
                        deviceName = "ILCE-6400",
                        isCustomName = false,
                        controls = FakeScrollEdgeBleControls(),
                        live = null,
                        hapticsEnabled = false,
                        onClose = {},
                        onLeft = {},
                        onOpenGuide = {},
                        onSwitchToWifi = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Continue").performClick()
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f, 1000f)
        }
        compose.waitForIdle()

        // Centred title island: the bar really did collapse while the content scrolled.
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("Bluetooth shutter").fetchSemanticsNode().boundsInRoot
        assertEquals(root.center.x, title.center.x, 2f)
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()
    }

    @Test
    fun remoteConnectionBarUsesHysteresis() {
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(
            CoroutineScope(EmptyCoroutineContext), registry,
            connector = { _, _ -> error("Unexpected connection") },
            claimControls = {}, releaseControls = {},
        )
        compose.setContent {
            // A large font makes the page taller than the window, so the bar can be scrolled.
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 3f)) {
                CameraGpsTheme(darkTheme = true) {
                    WifiRemoteControlScreen(
                        identifier = "AA:BB:CC:DD:EE:FF",
                        controller = controller,
                        hapticsEnabled = false,
                        onConnect = {},
                        onWifiSettings = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        // One density-independent pixel per point here; the bar collapses at 16 and expands at 4.
        fun scrollBy(points: Float) {
            compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) {
                it(0f, points)
            }
            compose.waitForIdle()
        }
        fun islandCentred(): Boolean {
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val title = compose.onAllNodesWithText("Wi-Fi live view").onFirst().fetchSemanticsNode().boundsInRoot
            return kotlin.math.abs(title.center.x - root.center.x) < 2f
        }

        assertFalse(islandCentred())
        scrollBy(8f)
        assertFalse(islandCentred())
        scrollBy(8f)
        assertTrue(islandCentred())
        // Back inside the band the bar keeps its last state; only the lower edge expands it.
        scrollBy(-8f)
        assertTrue(islandCentred())
        scrollBy(-4f)
        assertFalse(islandCentred())
        compose.onNodeWithTag("top_bar_scroll_edge").assertDoesNotExist()
    }
}
