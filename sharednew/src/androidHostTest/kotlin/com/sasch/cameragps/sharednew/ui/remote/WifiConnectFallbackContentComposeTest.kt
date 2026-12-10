package com.sasch.cameragps.sharednew.ui.remote

import android.content.ClipDescription
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sasch.cameragps.sharednew.remote.wifi.CameraWifiCredentials
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.theme.AlphaColors
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiConnectFallbackContentComposeTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var colors: AlphaColors
    private var offerAppSettings by mutableStateOf(true)
    private var state by mutableStateOf(WifiRemoteState())
    private var blocked by mutableStateOf(false)
    private var manual by mutableStateOf(false)
    private var host by mutableStateOf("")
    private var manualConnects = 0
    private var autoConnects = 0
    private var toggles = 0
    private var settingsOpened = 0
    private var continued = 0
    private var navigationTarget by mutableStateOf(true)
    private var keyboardInput by mutableStateOf(false)
    private var pageMounted by mutableStateOf(true)

    /** The page's one message queue; the page, not the manual join card, renders it. */
    private val messages = GlassSnackbarHostState()

    /** A real lifecycle, so ON_PAUSE/ON_STOP can arrive without the activity leaving the test. */
    private val lifecycleOwner = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }.apply { registry.currentState = Lifecycle.State.RESUMED }

    @Composable
    private fun Wrapped(supportsAutomaticConnection: Boolean, supportsAddressDiscovery: Boolean) {
        CompositionLocalProvider(
            LocalLifecycleOwner provides lifecycleOwner,
            LocalGlassNavigationTarget provides navigationTarget,
        ) {
            CameraGpsTheme {
                colors = AlphaTheme.colors
                if (pageMounted) {
                    GlassBackground {
                        if (keyboardInput) {
                            val inputMode = LocalInputModeManager.current
                            DisposableEffect(inputMode) {
                                inputMode.requestInputMode(InputMode.Keyboard)
                                onDispose {}
                            }
                        }
                        WifiConnectFallbackContent(
                            state = state,
                            supportsAutomaticConnection = supportsAutomaticConnection,
                            supportsManualSetup = false,
                            supportsAddressDiscovery = supportsAddressDiscovery,
                            host = host,
                            onHostChange = { host = it },
                            manual = manual,
                            onToggleManual = { toggles++; manual = !manual },
                            onAutoConnect = { autoConnects++ },
                            onManualConnect = { manualConnects++ },
                            onWifiSettings = {},
                            onContinueManualJoin = { continued++ },
                            onDisconnect = {},
                            networkPermissionMessage = "Nearby devices permission is needed.",
                            onCopied = { messages.show(it) },
                            notice = if (blocked) "Another camera is connected." else null,
                            connectionBlocked = blocked,
                            onAppSettings = if (offerAppSettings) ({ settingsOpened++ }) else null,
                        )
                        GlassSnackbarHost(messages)
                    }
                }
            }
        }
    }

    private fun show(supportsAutomaticConnection: Boolean = true, supportsAddressDiscovery: Boolean = false) {
        compose.setContent { Wrapped(supportsAutomaticConnection, supportsAddressDiscovery) }
    }

    private fun manualJoin(password: String) {
        state = WifiRemoteState(
            phase = WifiRemotePhase.AwaitingManualNetwork,
            manualNetwork = CameraWifiCredentials("Test camera", password, null),
        )
    }

    // Unmerged: a leaving page can fold the field into a parent, but the field's own state is
    // what these tests are about.
    private val passwordField get() = compose.onNodeWithContentDescription("Wi-Fi password", useUnmergedTree = true)
    private val ssidField get() = compose.onNodeWithContentDescription("Wi-Fi network", useUnmergedTree = true)

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun masked(text: String) = SemanticsMatcher.expectValue(
        SemanticsProperties.EditableText,
        AnnotatedString("•".repeat(text.length)),
    )

    private fun plain(text: String) = SemanticsMatcher.expectValue(
        SemanticsProperties.EditableText,
        AnnotatedString(text),
    )

    private val addressField
        get() = compose.onNode(hasContentDescription("Camera IP address"))

    @Test
    fun copyAndEntryFailuresShareOneQueue() {
        state = WifiRemoteState(
            phase = WifiRemotePhase.AwaitingManualNetwork,
            manualNetwork = CameraWifiCredentials("Test camera", "test-password", null),
        )
        compose.mainClock.autoAdvance = false
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000) // the page's entrance is over
        // An entry result that has no usable action is said without a button.
        compose.runOnIdle {
            messages.show("Nearby devices permission is needed.", actionLabel = null, onAction = null)
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onNodeWithText("Nearby devices permission is needed.").assertExists()
        compose.onAllNodes(hasText("Grant permission") and hasClickAction()).assertCountEquals(0)
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)

        compose.onNodeWithContentDescription("Copy Wi-Fi password").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        // The copy confirmation waits behind the entry message: never two bars.
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)
        compose.onNodeWithText("Nearby devices permission is needed.").assertExists()
        compose.onNodeWithText("Wi-Fi password copied").assertDoesNotExist()

        // The entry message leaves after its short timeout; the copy confirmation follows in order.
        compose.mainClock.advanceTimeBy(3_500)
        compose.waitForIdle()
        compose.onAllNodesWithText("Nearby devices permission is needed.").assertCountEquals(0)
        compose.onNodeWithText("Wi-Fi password copied").assertExists()
        compose.onAllNodesWithTag("glass_snackbar").assertCountEquals(1)
        compose.runOnIdle { assertEquals("Wi-Fi password copied", messages.current?.message) }
    }

    @Test
    fun invalidAddressIsFlaggedAtOnceAndBlocksSubmit() {
        show()
        compose.onNodeWithText("Manual connection").performClick()
        val connect = compose.onNodeWithText("Connect")
        connect.assertIsNotEnabled()
        addressField.performScrollTo().performTextReplacement("192.168.1.999")
        addressField.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        connect.assertIsNotEnabled() // said at once, while the field still has focus
        addressField.performTextReplacement("camera.local")
        addressField.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        connect.assertIsNotEnabled()
        addressField.performTextReplacement("192.168.1.1")
        addressField.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        connect.assertIsEnabled()
        // Clearing the field on the way to a new address is not an error, but sends nothing.
        addressField.performTextClearance()
        addressField.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        connect.assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, manualConnects) }
    }

    @Test
    fun blankAddressSubmitsOnlyWithAddressDiscovery() {
        show(supportsAddressDiscovery = true)
        compose.onNodeWithText("Manual connection").performClick()
        val connect = compose.onNodeWithText("Connect")
        connect.assertIsEnabled()
        connect.performScrollTo().performClick()
        compose.runOnIdle { assertEquals("", host); assertEquals(1, manualConnects) }
        addressField.performScrollTo().performTextInput("192.168.01.1")
        connect.assertIsNotEnabled()
    }

    @Test
    fun manualConnectionFollowsInputAndBlock() {
        show()
        compose.onNodeWithText("Manual connection").performClick()
        compose.onNodeWithText("Connect").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Camera IP address").performScrollTo().performTextInput("192.168.1.1")
        compose.onNodeWithText("Connect").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("192.168.1.1", host)
            assertEquals(1, manualConnects)
            blocked = true
        }
        compose.onNodeWithText("Another camera is connected.").assertExists()
        compose.onNodeWithText("Connect automatically").assertIsNotEnabled()
        compose.onNodeWithText("Connect").assertIsNotEnabled()
    }

    @Test
    fun progressIsLiveAndPermissionFailureOffersSettings() {
        state = WifiRemoteState(phase = WifiRemotePhase.OpeningSession)
        show()
        compose.onNodeWithText("Connecting to camera…").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        )
        compose.runOnIdle {
            state = WifiRemoteState(phase = WifiRemotePhase.Failed, failure = WifiRemoteFailure.NetworkPermissionDenied)
        }
        compose.onNodeWithText("Nearby devices permission is needed.").assertExists()
        compose.onNodeWithText("Grant permission").performClick()
        compose.runOnIdle { assertEquals(1, settingsOpened) }
    }

    @Test
    fun automaticRetryYieldsToVisibleFixButStaysPrimaryWithoutIt() {
        state = WifiRemoteState(phase = WifiRemotePhase.Failed, failure = WifiRemoteFailure.NetworkPermissionDenied)
        show()

        compose.waitForIdle()
        assertLabelColor("Grant permission", colors.onAccentFill)
        assertLabelColor("Connect automatically", colors.textPrimary)

        compose.runOnIdle { offerAppSettings = false }
        compose.onNodeWithText("Grant permission").assertDoesNotExist()
        assertLabelColor("Connect automatically", colors.onAccentFill)
    }

    @Test
    fun manualRetryYieldsToVisibleFixWhenItIsTheOnlyConnectOption() {
        state = WifiRemoteState(phase = WifiRemotePhase.Failed, failure = WifiRemoteFailure.NetworkPermissionDenied)
        show(supportsAutomaticConnection = false, supportsAddressDiscovery = true)

        compose.waitForIdle()
        assertLabelColor("Connect", colors.textPrimary)

        compose.runOnIdle { offerAppSettings = false }
        assertLabelColor("Connect", colors.onAccentFill)
    }

    /** Everything the page can start, in a fixed order: settings, manual connect, continue, retry, toggle. */
    private val calls get() = listOf(settingsOpened, manualConnects, continued, autoConnects, toggles)

    private fun tapAt(spot: Offset) {
        compose.onRoot().performTouchInput { click(spot) }
    }

    @Test
    fun blankSpotsOfAFailedCardAndOfThePageAroundItAreNotAWayOut() {
        // A failed card that shows its fix is left by that fix, or by a retry on purpose. A finger
        // that lands on no control — on the card's own blank spots or on the page next to it —
        // neither leaves nor starts anything.
        state = WifiRemoteState(phase = WifiRemotePhase.Failed, failure = WifiRemoteFailure.NetworkPermissionDenied)
        show()
        compose.onNodeWithText("Manual connection").performClick()
        compose.onNodeWithText("Grant permission").performScrollTo()
        val pad = with(compose.density) { 8.dp.toPx() }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        fun bounds(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
        val message = bounds("Nearby devices permission is needed.")
        val grant = bounds("Grant permission")
        val field = compose.onNode(hasContentDescription("Camera IP address")).fetchSemanticsNode().boundsInRoot
        val blank = listOf(
            "the blank right of the failure message" to Offset((message.right + grant.right) / 2f, message.center.y),
            "the gap between the failure message and its fix" to
                Offset(root.center.x, (message.bottom + grant.top) / 2f),
            "the page above the card" to Offset(pad, root.top + pad),
            "the page beside the card" to Offset(pad, field.center.y),
            "the page below the card" to Offset(root.right - pad, root.bottom - pad),
        )
        val covering = compose.onAllNodes(hasClickAction() or SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes().map { it.boundsInRoot }
        for ((spot, where) in blank) {
            assertTrue("$spot is not blank: a control or a text covers it", covering.none { it.contains(where) })
        }
        // Opening the manual card above was the one deliberate toggle; nothing else has run.
        compose.runOnIdle { assertEquals(listOf(0, 0, 0, 0, 1), calls) }
        for ((spot, where) in blank) tapAt(where)
        compose.runOnIdle { assertEquals("a blank tap changed the calls", listOf(0, 0, 0, 0, 1), calls) }
        addressField.assertIsNotFocused()
        compose.onNodeWithText("Nearby devices permission is needed.").assertExists()
        compose.onNodeWithText("Grant permission").assertExists()

        // The same kind of tap does reach a control: the page's own retry.
        compose.onNodeWithText("Connect automatically").performScrollTo()
        val retry = bounds("Connect automatically")
        compose.onRoot().performTouchInput { click(retry.center) }
        compose.runOnIdle { assertEquals(listOf(0, 0, 0, 1, 1), calls) }
    }

    private fun assertLabelColor(label: String, color: Color) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(label, color, layouts.single().layoutInput.style.color)
    }

    @Test
    fun manualJoinHasReadOnlyCopyableCredentialsAndCopyFeedback() {
        state = WifiRemoteState(
            phase = WifiRemotePhase.AwaitingManualNetwork,
            manualNetwork = CameraWifiCredentials("Test camera", "test-password", null),
        )
        show(supportsAutomaticConnection = false)
        compose.onNodeWithContentDescription("Wi-Fi password").assert(
            SemanticsMatcher.keyNotDefined(SemanticsActions.SetText),
        )
        compose.onNodeWithContentDescription("Copy Wi-Fi password").performClick()
        compose.onNodeWithText("Wi-Fi password copied").assertExists()
        compose.onNodeWithText("I’ve joined — connect").performClick()
        compose.runOnIdle { assertEquals(1, continued) }
        val clip = wifiCredentialClip("test-password", sensitive = true).clipData
        assertEquals("test-password", clip.getItemAt(0).text)
        assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }

    // --- D0: the manual join password stays masked unless the user reveals it for this visit ---

    @Test
    fun manualJoinStartsMaskedAndKeepsTheNetworkNameReadable() {
        manualJoin("test-password")
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000)
        passwordField.assert(masked("test-password"))
        passwordField.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        ssidField.assert(plain("Test camera"))
        compose.onNodeWithText("Show password").assertExists()
        compose.onNodeWithText("Hide password").assertDoesNotExist()
    }

    @Test
    fun revealingSurvivesRecompositionAndCopyUntilTheUserHidesIt() {
        manualJoin("test-password")
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Show password").performClick()
        passwordField.assert(plain("test-password"))
        compose.onNodeWithText("Hide password").assertExists()

        compose.runOnIdle { blocked = true } // unrelated recomposition
        compose.onNodeWithText("Another camera is connected.").assertExists()
        passwordField.assert(plain("test-password"))

        compose.onNodeWithContentDescription("Copy Wi-Fi password").performClick()
        compose.onNodeWithText("Wi-Fi password copied").assertExists()
        passwordField.assert(plain("test-password"))

        compose.onNodeWithText("Hide password").performClick()
        passwordField.assert(masked("test-password"))
        compose.onNodeWithText("Show password").assertExists()
    }

    @Test
    fun pausingKeepsTheRevealButStoppingHidesIt() {
        manualJoin("test-password")
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Show password").performClick()
        passwordField.assert(plain("test-password"))

        compose.runOnIdle { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        passwordField.assert(plain("test-password"))

        compose.runOnIdle { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        passwordField.assert(masked("test-password"))
        compose.onNodeWithText("Show password").assertExists()
    }

    @Test
    fun aCredentialSwapAndLeavingThePageBothHideTheReveal() {
        manualJoin("test-password")
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Show password").performClick()
        passwordField.assert(plain("test-password"))

        compose.runOnIdle { manualJoin("second-password") }
        passwordField.assert(masked("second-password"))

        compose.onNodeWithText("Show password").performClick()
        passwordField.assert(plain("second-password"))
        compose.runOnIdle { navigationTarget = false }
        passwordField.assert(masked("second-password"))
        compose.runOnIdle { navigationTarget = true }
        passwordField.assert(masked("second-password"))
        compose.onNodeWithText("Show password").assertExists()
    }

    @Test
    fun touchRevealKeepsTheFieldsFocusAndSelection() {
        manualJoin("test-password")
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000)
        passwordField.requestFocus()
        passwordField.performSemanticsAction(SemanticsActions.SetSelection) { it(2, 6, true) }
        passwordField.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(2, 6)),
        )

        compose.onNodeWithText("Show password").performClick()
        passwordField.assert(plain("test-password"))
        passwordField.assertIsFocused()
        passwordField.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(2, 6)),
        )
    }

    @Test
    fun keyboardActivationLeavesFocusOnTheToggle() {
        manualJoin("test-password")
        keyboardInput = true
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Show password").requestFocus()
        compose.onNodeWithText("Show password").performKeyInput { pressKey(Key.Enter) }
        passwordField.assert(plain("test-password"))
        compose.onNodeWithText("Hide password").assertIsFocused()
    }

    @Test
    fun aRecreatedPageStartsMaskedAgain() {
        manualJoin("test-password")
        show(supportsAutomaticConnection = false)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Show password").performClick()
        passwordField.assert(plain("test-password"))

        // A new page composition (process recreation / re-entering) has no remembered reveal.
        compose.runOnIdle { pageMounted = false }
        frame()
        compose.runOnIdle { pageMounted = true }
        frame()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        passwordField.assert(masked("test-password"))
        compose.onNodeWithText("Show password").assertExists()
    }
}
