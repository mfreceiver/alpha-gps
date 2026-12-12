package com.saschl.cameragps

import android.companion.CompanionDeviceManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.add_camera
import cameragps.sharednew.generated.resources.app_settings
import cameragps.sharednew.generated.resources.bluetooth_connect_required_title
import cameragps.sharednew.generated.resources.device_hero_fix_permission
import cameragps.sharednew.generated.resources.dialog_ok
import cameragps.sharednew.generated.resources.internal_error_happened
import cameragps.sharednew.generated.resources.no_devices_title
import cameragps.sharednew.generated.resources.onboarding_pair_title
import cameragps.sharednew.generated.resources.pairing_target_unavailable
import cameragps.sharednew.generated.resources.pairing_with_device_please_wait
import cameragps.sharednew.generated.resources.scan_internal_error_log_hint
import cameragps.sharednew.generated.resources.scan_internal_error_retry
import cameragps.sharednew.generated.resources.scan_timeout_action
import cameragps.sharednew.generated.resources.scan_timeout_title
import cameragps.sharednew.generated.resources.try_again
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.device.SharedDevicesScreen
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.saschl.cameragps.ui.device.ScanForDevicesMenu
import com.saschl.cameragps.ui.device.ScanIssue
import com.saschl.cameragps.ui.device.ScanIssueResult
import com.saschl.cameragps.ui.device.rememberMissingPermissions
import com.saschl.cameragps.ui.pairing.PairingDialog
import com.saschl.cameragps.ui.pairing.PairingView
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * December 2026 UI review, device side (the composables live in the app module, which has no JVM
 * runner): every scan result offers exactly the recovery it has, an unreadable device list never
 * passes for "no cameras yet", permissions are re-read when the page comes back, an empty list
 * gives the top bar its expanded source again, and the pairing dialog announces one line per view.
 */
class DeviceReviewFeedbackTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun scanIssuesExposeOnlyTheirAvailableRecovery() {
        var retries = 0
        var guides = 0
        var settingsOpened = 0
        var issue by mutableStateOf<ScanIssue>(ScanIssue.Quiet("The request was canceled"))
        lateinit var retry: String
        lateinit var repair: String
        lateinit var internalTitle: String
        lateinit var logHint: String
        lateinit var timeoutTitle: String
        lateinit var permissionTitle: String
        lateinit var permissionMessage: String
        lateinit var appSettings: String
        compose.setContent {
            retry = stringResource(Res.string.scan_internal_error_retry)
            repair = stringResource(Res.string.scan_timeout_action)
            internalTitle = stringResource(Res.string.internal_error_happened)
            logHint = stringResource(Res.string.scan_internal_error_log_hint)
            timeoutTitle = stringResource(Res.string.scan_timeout_title)
            permissionTitle = stringResource(Res.string.bluetooth_connect_required_title)
            permissionMessage = stringResource(Res.string.device_hero_fix_permission)
            appSettings = stringResource(Res.string.app_settings)
            CameraGpsTheme {
                GlassBackground {
                    ScanIssueResult(
                        issue = issue,
                        onRetry = { retries++ },
                        onGuide = { guides++ },
                        onOpenSettings = { settingsOpened++ },
                    )
                }
            }
        }

        // The user backed out, or the camera is already associated: read once, nothing to press.
        compose.onNodeWithText("The request was canceled").assertIsDisplayed()
        compose.onAllNodesWithText(retry).assertCountEquals(0)
        compose.onAllNodesWithText(repair).assertCountEquals(0)
        compose.onAllNodesWithText(appSettings).assertCountEquals(0)
        compose.runOnIdle { issue = ScanIssue.Notice("Already associated") }
        compose.onNodeWithText("Already associated").assertIsDisplayed()
        compose.onAllNodesWithText(retry).assertCountEquals(0)

        // An internal error names what happened, next to the hint for the log, and offers one retry.
        compose.runOnIdle { issue = ScanIssue.Internal("No companion device service") }
        compose.onNodeWithText(internalTitle).assertIsDisplayed()
        compose.onNodeWithText("No companion device service\n$logHint").assertIsDisplayed()
        compose.onAllNodesWithText(retry).assertCountEquals(1)
        compose.onAllNodesWithText(repair).assertCountEquals(0)
        compose.onAllNodesWithText(appSettings).assertCountEquals(0)
        compose.onNodeWithText(retry).performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            assertEquals(0, guides)
            assertEquals(0, settingsOpened)
        }

        // Without a diagnosis of its own the title is not repeated as the message.
        compose.runOnIdle { issue = ScanIssue.Internal(internalTitle) }
        compose.onAllNodesWithText(internalTitle, substring = true).assertCountEquals(1)
        compose.onNodeWithText(logHint).assertIsDisplayed()

        // Missing Bluetooth permission directs the user straight to App settings.
        compose.runOnIdle { issue = ScanIssue.PermissionMissing }
        compose.onNodeWithText(permissionTitle).assertIsDisplayed()
        compose.onNodeWithText(permissionMessage).assertIsDisplayed()
        compose.onAllNodesWithText(retry).assertCountEquals(0)
        compose.onAllNodesWithText(repair).assertCountEquals(0)
        compose.onNodeWithText(appSettings).performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            assertEquals(0, guides)
            assertEquals(1, settingsOpened)
        }

        // A timeout opens the re-pairing steps instead of a retry that would time out again.
        compose.runOnIdle { issue = ScanIssue.Timeout }
        compose.onNodeWithText(timeoutTitle).assertIsDisplayed()
        compose.onAllNodesWithText(retry).assertCountEquals(0)
        compose.onNodeWithText(repair).performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            assertEquals(1, guides)
            assertEquals(1, settingsOpened)
        }
    }

    @Test
    fun zeroCamerasShowsOnlyTheGuideAndUnreadableShowsNoEmptyState() {
        var unreadable by mutableStateOf(false)
        lateinit var pairTitle: String
        lateinit var noDevices: String
        lateinit var add: String
        compose.setContent {
            val manager = requireNotNull(LocalContext.current.getSystemService(CompanionDeviceManager::class.java))
            pairTitle = stringResource(Res.string.onboarding_pair_title)
            noDevices = stringResource(Res.string.no_devices_title)
            add = stringResource(Res.string.add_camera)
            CameraGpsTheme {
                GlassBackground {
                    ScanForDevicesMenu(
                        deviceManager = manager,
                        isBluetoothEnabled = true,
                        isLocationEnabled = true,
                        associatedDevices = emptyList(),
                        associationsUnreadable = unreadable,
                        onPairingRequested = {},
                    )
                }
            }
        }

        // Read, and empty: the first-time pairing guide is the whole message.
        compose.onNodeWithText(pairTitle).assertIsDisplayed()
        compose.onNodeWithText(add).assertIsDisplayed()

        // Not readable (permission missing): no guide that says "no cameras yet", and no empty card.
        // The missing-permission notice above this menu carries the explanation.
        compose.runOnIdle { unreadable = true }
        compose.onAllNodesWithText(pairTitle).assertCountEquals(0)
        compose.onAllNodesWithText(noDevices).assertCountEquals(0)
        compose.onNodeWithText(add).assertIsDisplayed()
    }

    @Test
    fun resumeRefreshesMissingPermissions() {
        val granted = mutableSetOf<String>()
        compose.setContent {
            val missing = rememberMissingPermissions(listOf("nearby", "notifications")) { it in granted }
            Text(missing.joinToString(","), Modifier.testTag("missing"))
        }
        compose.onNodeWithTag("missing").assertTextEquals("nearby,notifications")

        // A grant given in the system settings is not polled for while the page stays on screen.
        granted += "nearby"
        compose.waitForIdle()
        compose.onNodeWithTag("missing").assertTextEquals("nearby,notifications")

        // Coming back to the page reads the permissions again.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        compose.onNodeWithTag("missing").assertTextEquals("notifications")
    }

    @Test
    fun emptyListExpandsPreviouslyScrolledToolbar() {
        val scrolled = LazyListState(firstVisibleItemIndex = 20)
        var cameras by mutableIntStateOf(40)
        compose.setContent {
            // The device list's rule: the real list state while there are cameras, a source that
            // never left the top once the list is empty.
            val emptySource = rememberLazyListState()
            LaunchedEffect(Unit) { scrolled.requestScrollToItem(20, 0) }
            CameraGpsTheme {
                GlassBackground {
                    SharedDevicesScreen(title = "Cameras", topBarActions = {}, listState = if (cameras > 0) scrolled else emptySource) {
                        if (cameras > 0) {
                            LazyColumn(state = scrolled, modifier = Modifier.fillMaxSize()) {
                                items(cameras) { Text("Camera $it", Modifier.fillMaxWidth().padding(16.dp)) }
                            }
                        } else {
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }

        // Scrolled: the title is the centred island. The bounds are in pixels, so the thresholds
        // are spelled in dp: 40 dp is 40 px on a 160 dpi screen and 105 px on a 420 dpi one.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        compose.waitForIdle()
        val islandInset = with(compose.density) { 40.dp.toPx() }
        val island = compose.onNode(heading).fetchSemanticsNode().boundsInRoot
        assertTrue("island $island", island.left > islandInset)

        // The last camera is removed: the offset of the old list must not keep the island. With
        // no navigation icon the expanded title starts at the bar's 16 dp inset.
        compose.runOnIdle { cameras = 0 }
        compose.waitForIdle()
        val expandedInset = with(compose.density) { 20.dp.toPx() }
        val expanded = compose.onNode(heading).fetchSemanticsNode().boundsInRoot
        assertTrue("expanded $expanded", expanded.left <= expandedInset)
        assertEquals(
            "expanded title start",
            with(compose.density) { 16.dp.roundToPx() }.toFloat(),
            expanded.left,
            1f,
        )
    }

    @Test
    fun pairingUnavailableHasOneActionAndOneAnnouncement() {
        var closes = 0
        var confirms = 0
        var cancels = 0
        lateinit var reason: String
        compose.setContent {
            reason = stringResource(Res.string.pairing_target_unavailable)
            PairingContent(PairingView.Unavailable, onConfirm = { confirms++ }, onCancel = { cancels++ }, onClose = { closes++ })
        }

        // One way out. OK ends the pairing for good, exactly once; there is no second button.
        compose.onNodeWithText("OK").assertIsDisplayed()
        compose.onAllNodesWithText("Cancel").assertCountEquals(0)
        compose.onAllNodes(polite).assertCountEquals(1)
        // The title is shared with a failed pairing, so the announced line is the reason.
        compose.onNode(polite).assertTextEquals(reason)
        compose.onNodeWithText("OK").performClick()
        compose.runOnIdle {
            assertEquals(1, cancels)
            assertEquals(0, closes)
            assertEquals(0, confirms)
        }
    }

    @Test
    fun waitingThenFailureReplacesTheStatus() {
        var view by mutableStateOf<PairingView>(PairingView.Waiting)
        var closes = 0
        var confirms = 0
        lateinit var waiting: String
        lateinit var tryAgain: String
        lateinit var ok: String
        lateinit var reason: String
        compose.setContent {
            waiting = stringResource(Res.string.pairing_with_device_please_wait, "ILCE-7M4")
            tryAgain = stringResource(Res.string.try_again)
            ok = stringResource(Res.string.dialog_ok)
            reason = stringResource(Res.string.pairing_target_unavailable)
            // No cancel callback: the pairing handoff is running and cannot be abandoned.
            PairingContent(view, onConfirm = { confirms++ }, onCancel = null, onClose = { closes++ })
        }

        // Waiting: one status line, no action at all, and back does not leave the dialog.
        compose.onNodeWithText(waiting).assertIsDisplayed()
        compose.onAllNodesWithText(tryAgain).assertCountEquals(0)
        compose.onAllNodesWithText(ok).assertCountEquals(0)
        compose.onAllNodesWithText("Cancel").assertCountEquals(0)
        compose.onAllNodes(polite).assertCountEquals(1)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, closes) }
        compose.onNodeWithText(waiting).assertIsDisplayed()

        // Failed: the waiting status is gone; one action, still no Cancel.
        compose.runOnIdle { view = PairingView.Failed }
        compose.onAllNodesWithText(waiting).assertCountEquals(0)
        compose.onNodeWithText(tryAgain).assertIsDisplayed()
        compose.onAllNodesWithText("Cancel").assertCountEquals(0)
        compose.onAllNodes(polite).assertCountEquals(1)

        // Unavailable: the reason replaces the failure text, and OK closes exactly once.
        compose.runOnIdle { view = PairingView.Unavailable }
        compose.onNodeWithText(ok).assertIsDisplayed()
        compose.onAllNodesWithText(tryAgain).assertCountEquals(0)
        compose.onAllNodes(polite).assertCountEquals(1)
        compose.onNode(polite).assertTextEquals(reason)
        compose.onNodeWithText(ok).performClick()
        compose.runOnIdle {
            assertEquals(1, closes)
            assertEquals(0, confirms)
        }
    }

    @Composable
    private fun PairingContent(view: PairingView, onConfirm: () -> Unit, onCancel: (() -> Unit)?, onClose: () -> Unit) {
        CameraGpsTheme {
            GlassBackground {
                PairingDialog(deviceName = "ILCE-7M4", view = view, onConfirm = onConfirm, onCancel = onCancel, onClose = onClose)
            }
        }
    }
}
