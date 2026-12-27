package com.sasch.cameragps.sharednew.ui.device

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListItem
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
        delivery = LocationDeliveryState.Written,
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

    /**
     * Advances the virtual clock to an exact millisecond. The default `advanceTimeBy` rounds the
     * delta up to whole frames (16 ms), which hides a wake that is a few milliseconds late.
     */
    private fun advanceTo(targetVirtualMillis: Long) {
        val current = compose.mainClock.currentTime
        if (targetVirtualMillis > current) {
            compose.mainClock.advanceTimeBy(
                targetVirtualMillis - current,
                ignoreFrameDuration = true,
            )
        }
        assertEquals(targetVirtualMillis, compose.mainClock.currentTime, "virtual clock target")
    }

    /**
     * Advances to 1 ms before [targetVirtualMillis], confirms the clock has not read at the
     * boundary yet, steps exactly 1 ms to verify the wake sample, and checks the next frame's text.
     */
    private fun assertAgeChangesExactlyAt(
        targetVirtualMillis: Long,
        samples: List<Long>,
        beforeLabel: String,
        afterLabel: String,
    ) {
        advanceTo(targetVirtualMillis - 1L)
        compose.onNodeWithText(beforeLabel).assertExists()
        compose.onNodeWithText(afterLabel).assertDoesNotExist()
        assertFalse(
            targetVirtualMillis in samples,
            "clock read $targetVirtualMillis ms before reaching it: $samples",
        )

        val beforeBoundary = samples.size
        compose.mainClock.advanceTimeBy(1L, ignoreFrameDuration = true)
        assertEquals(targetVirtualMillis, compose.mainClock.currentTime)
        assertEquals(
            listOf(targetVirtualMillis),
            samples.drop(beforeBoundary),
            "clock must read exactly at $targetVirtualMillis ms: $samples",
        )

        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(afterLabel).assertExists()
    }

    @Test
    fun clockWakesAtBoundaryThatTurnsJustNowIntoOneMinuteAgo() {
        val base = 1_000_000_000_000L
        val start = base - 59_000L
        val samples = mutableListOf<Long>()
        compose.mainClock.autoAdvance = false
        showConnectedList(
            item = { item(start) },
            wallClock = { compose.mainClock.currentTime.also(samples::add) + base },
        )

        compose.onNodeWithText("Sending location · Just now").assertExists()
        assertAgeChangesExactlyAt(
            targetVirtualMillis = 1_000L,
            samples = samples,
            beforeLabel = "Sending location · Just now",
            afterLabel = "Sending location · 1 min ago",
        )
        assertTrue(
            compose.mainClock.currentTime < 30_000L,
            "expected the boundary wake well before 30s, was ${compose.mainClock.currentTime}",
        )
    }

    @Test
    fun newerWriteDoesNotWaitForTheOldBoundaryOrAFixedTick() {
        val base = 1_000_000_000_000L
        var lastWriteAt by mutableStateOf(base - 100_000L)
        val samples = mutableListOf<Long>()
        compose.mainClock.autoAdvance = false
        showConnectedList(
            item = { item(lastWriteAt) },
            wallClock = { compose.mainClock.currentTime.also(samples::add) + base },
        )

        compose.onNodeWithText("Sending location · 1 min ago").assertExists()
        advanceTo(25_000L)
        compose.runOnIdle {
            lastWriteAt = base - 10_000L
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · Just now").assertExists()

        assertAgeChangesExactlyAt(
            targetVirtualMillis = 50_000L,
            samples = samples,
            beforeLabel = "Sending location · Just now",
            afterLabel = "Sending location · 1 min ago",
        )

        advanceTo(55_000L)
        compose.runOnIdle {
            lastWriteAt = base - 20_000L
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Sending location · 1 min ago").assertExists()

        assertAgeChangesExactlyAt(
            targetVirtualMillis = 100_000L,
            samples = samples,
            beforeLabel = "Sending location · 1 min ago",
            afterLabel = "Sending location · 2 min ago",
        )
    }

    @Test
    fun largeClockJumpIsPickedUpWithinThirtySeconds() {
        val base = 1_000_000_000_000L
        var clockJump = 0L
        val samples = mutableListOf<Long>()
        compose.mainClock.autoAdvance = false
        showConnectedList(
            item = { item(base - 60_000L) },
            wallClock = { compose.mainClock.currentTime.also(samples::add) + base + clockJump },
        )

        compose.onNodeWithText("Sending location · 1 min ago").assertExists()
        advanceTo(5_000L)
        clockJump = 3_600_000L
        val lastReadBeforeJump = samples.last()
        val firstCappedRead = lastReadBeforeJump + 30_000L

        assertAgeChangesExactlyAt(
            targetVirtualMillis = firstCappedRead,
            samples = samples,
            beforeLabel = "Sending location · 1 min ago",
            afterLabel = "Sending location · 1 h ago",
        )
        assertEquals(
            30_000L,
            samples.last() - lastReadBeforeJump,
            "first capped read must be 30,000 ms after the previous read: $samples",
        )
        samples.zipWithNext().forEach { (previous, next) ->
            assertTrue(
                next - previous <= 30_000L,
                "clock reads ${next - previous} ms apart, expected at most 30,000 ms: $samples",
            )
        }
    }
}
