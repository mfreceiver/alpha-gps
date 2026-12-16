package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListItem
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The device list's minute clock has to wake at the moment the displayed age changes, not on a
 * fixed 30-second tick: a write just inside the minute boundary turns into "1 min ago" one second
 * after composition; a newer write gets its own next boundary; and a large clock jump must still
 * be noticed within 30 seconds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceListClockComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val camera = BluetoothDeviceInfo(
        identifier = "AA:BB:CC:DD:EE:FF",
        name = "ILCE-7M4",
        isConnected = true,
        isSaved = true,
    )

    private fun item(lastWriteAtMillis: Long) = DeviceListItem(
        identifier = camera.identifier,
        customName = null,
        isAlwaysOnEnabled = false,
        isTransmissionActive = true,
        isRemoteFeatureActive = false,
        isShutterActive = false,
        lastWriteAtMillis = lastWriteAtMillis,
    )

    private fun showConnectedList(
        item: () -> DeviceListItem,
        wallClock: () -> Long,
    ) {
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    SharedDeviceList(
                        devices = listOf(camera),
                        items = mapOf(camera.identifier.uppercase() to item()),
                        onConnect = {},
                        onOpenInfo = {},
                        onOpenDetails = {},
                        onOpenTroubleshooting = {},
                        wallClock = wallClock,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun advanceTo(targetVirtualMillis: Long) {
        val current = compose.mainClock.currentTime
        if (targetVirtualMillis > current) {
            compose.mainClock.advanceTimeBy(targetVirtualMillis - current)
        }
    }

    @Test
    fun clockWakesAtBoundaryThatTurnsJustNowIntoOneMinuteAgo() {
        val base = 1_000_000_000_000L
        val start = base - 59_000L
        compose.mainClock.autoAdvance = false
        showConnectedList(
            item = { item(start) },
            wallClock = { base + compose.mainClock.currentTime },
        )

        compose.onNodeWithText("Sending location · Just now").assertExists()
        advanceTo(999L)
        compose.onNodeWithText("Sending location · Just now").assertExists()
        compose.onNodeWithText("Sending location · 1 min ago").assertDoesNotExist()

        compose.mainClock.advanceTimeBy(1L)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · 1 min ago").assertExists()
        assert(compose.mainClock.currentTime < 30_000L) {
            "expected the boundary wake well before 30s, was ${compose.mainClock.currentTime}"
        }
    }

    @Test
    fun newerWriteDoesNotWaitForTheOldBoundaryOrAFixedTick() {
        val base = 1_000_000_000_000L
        var lastWriteAt by mutableStateOf(base - 100_000L)
        compose.mainClock.autoAdvance = false
        showConnectedList(
            item = { item(lastWriteAt) },
            wallClock = { base + compose.mainClock.currentTime },
        )

        compose.onNodeWithText("Sending location · 1 min ago").assertExists()
        advanceTo(25_000L)
        compose.runOnIdle {
            lastWriteAt = base - 10_000L
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · Just now").assertExists()

        advanceTo(50_000L)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · 1 min ago").assertExists()

        advanceTo(55_000L)
        compose.runOnIdle {
            lastWriteAt = base - 20_000L
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · 1 min ago").assertExists()
        advanceTo(100_000L)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · 2 min ago").assertExists()
    }

    @Test
    fun largeClockJumpIsPickedUpWithinThirtySeconds() {
        val base = 1_000_000_000_000L
        var clockJump = 0L
        compose.mainClock.autoAdvance = false
        showConnectedList(
            item = { item(base - 60_000L) },
            wallClock = { base + compose.mainClock.currentTime + clockJump },
        )

        compose.onNodeWithText("Sending location · 1 min ago").assertExists()
        advanceTo(5_000L)
        clockJump = 3_600_000L
        advanceTo(35_000L)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · 1 h ago").assertExists()
    }
}
