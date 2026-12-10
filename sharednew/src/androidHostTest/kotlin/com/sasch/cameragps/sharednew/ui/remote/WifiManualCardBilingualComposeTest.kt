package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.mw_connect_failed
import cameragps.sharednew.generated.resources.mw_connect_grant
import cameragps.sharednew.generated.resources.review_show_wifi_password
import cameragps.sharednew.generated.resources.wifi_entry_interrupted
import cameragps.sharednew.generated.resources.wifi_remote_auto_connect
import cameragps.sharednew.generated.resources.wifi_remote_auto_setup
import cameragps.sharednew.generated.resources.wifi_remote_automatic_heading
import cameragps.sharednew.generated.resources.wifi_remote_connect
import cameragps.sharednew.generated.resources.wifi_remote_copy_password
import cameragps.sharednew.generated.resources.wifi_remote_copy_ssid
import cameragps.sharednew.generated.resources.wifi_remote_disconnect
import cameragps.sharednew.generated.resources.wifi_remote_invalid_ip
import cameragps.sharednew.generated.resources.wifi_remote_ip
import cameragps.sharednew.generated.resources.wifi_remote_joining
import cameragps.sharednew.generated.resources.wifi_remote_manual
import cameragps.sharednew.generated.resources.wifi_remote_manual_hide
import cameragps.sharednew.generated.resources.wifi_remote_manual_join_continue
import cameragps.sharednew.generated.resources.wifi_remote_manual_join_hint
import cameragps.sharednew.generated.resources.wifi_remote_permission
import cameragps.sharednew.generated.resources.wifi_remote_settings
import cameragps.sharednew.generated.resources.wifi_remote_setup
import cameragps.sharednew.generated.resources.wifi_remote_vpn_hint
import cameragps.sharednew.generated.resources.wifi_remote_vpn_settings
import cameragps.sharednew.generated.resources.wifi_remote_wifi_disabled
import com.sasch.cameragps.sharednew.remote.wifi.CameraWifiCredentials
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The failure card at the top of the page. */
private class ManualFailure(val message: StringResource, val fix: StringResource?)

/** What the manual connection page is expected to show for one state. */
private class ManualState(val name: String, val state: WifiRemoteState, val failure: ManualFailure?)

/** Every string the manual connection page can show in the states below. */
private val ManualKeys = listOf(
    Res.string.mw_connect_failed,
    Res.string.mw_connect_grant,
    Res.string.wifi_remote_permission,
    Res.string.wifi_remote_wifi_disabled,
    Res.string.wifi_remote_vpn_hint,
    Res.string.wifi_remote_vpn_settings,
    Res.string.wifi_entry_interrupted,
    Res.string.wifi_remote_automatic_heading,
    Res.string.wifi_remote_auto_setup,
    Res.string.wifi_remote_auto_connect,
    Res.string.wifi_remote_manual_hide,
    Res.string.wifi_remote_manual,
    Res.string.wifi_remote_settings,
    Res.string.wifi_remote_setup,
    Res.string.wifi_remote_invalid_ip,
    Res.string.wifi_remote_ip,
    Res.string.wifi_remote_connect,
    Res.string.wifi_remote_disconnect,
    Res.string.wifi_remote_joining,
    Res.string.review_show_wifi_password,
    Res.string.wifi_remote_copy_password,
    Res.string.wifi_remote_copy_ssid,
    Res.string.wifi_remote_manual_join_continue,
    Res.string.wifi_remote_manual_join_hint,
)

/**
 * The manual connection page with its failure card, in English and in Simplified Chinese. Both
 * languages assert the same things: the page's actions follow one another top to bottom, every
 * action is at least 48 dp on every side, the page can scroll the last one into view whole, and
 * no text of the page is cut for lack of room. Each state prints one `T70-MANUAL` line with the
 * measured sizes and the resolved strings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiManualCardBilingualComposeTest {
    @get:Rule val compose = createComposeRule()

    private var state by mutableStateOf(WifiRemoteState())

    /** The strings of the test's locale, read in the composition that shows the page. */
    private val strings = mutableMapOf<StringResource, String>()

    // ---- Failures with the address fields unfolded ------------------------------------------------------

    @Test fun permissionFailureInEnglish() = check(permissionFailure())

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun permissionFailureInChinese() = check(permissionFailure())

    private fun permissionFailure() = ManualState(
        "permission",
        failed(WifiRemoteFailure.NetworkPermissionDenied),
        ManualFailure(Res.string.wifi_remote_permission, Res.string.mw_connect_grant),
    )

    @Test fun wifiDisabledFailureInEnglish() = check(wifiDisabledFailure())

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun wifiDisabledFailureInChinese() = check(wifiDisabledFailure())

    private fun wifiDisabledFailure() = ManualState(
        "wifi-disabled",
        failed(WifiRemoteFailure.WifiDisabled),
        ManualFailure(Res.string.wifi_remote_wifi_disabled, Res.string.wifi_remote_settings),
    )

    @Test fun vpnFailureInEnglish() = check(vpnFailure())

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun vpnFailureInChinese() = check(vpnFailure())

    private fun vpnFailure() = ManualState(
        "vpn",
        failed(WifiRemoteFailure.NetworkBlockedByVpn),
        ManualFailure(Res.string.wifi_remote_vpn_hint, Res.string.wifi_remote_vpn_settings),
    )

    @Test fun interruptedFailureInEnglish() = check(interruptedFailure())

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun interruptedFailureInChinese() = check(interruptedFailure())

    private fun interruptedFailure() = ManualState(
        "interrupted",
        failed(WifiRemoteFailure.EntryInterrupted),
        // Nothing to send the user to: the page itself retries.
        ManualFailure(Res.string.wifi_entry_interrupted, fix = null),
    )

    // ---- The tallest page in a short window: every control is still reached whole ---------------------------

    @Test
    @Config(qualifiers = "w411dp-h420dp")
    fun permissionFailureInAShortWindowInEnglish() = check(permissionFailure(), scrolls = true)

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h420dp")
    fun permissionFailureInAShortWindowInChinese() = check(permissionFailure(), scrolls = true)

    // ---- Connecting -------------------------------------------------------------------------------------

    @Test fun connectingInEnglish() = check(connecting())

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun connectingInChinese() = check(connecting())

    private fun connecting() = ManualState(
        "connecting",
        WifiRemoteState(phase = WifiRemotePhase.JoiningNetwork),
        failure = null,
    )

    @Test fun manualJoinInEnglish() = check(manualJoin())

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun manualJoinInChinese() = check(manualJoin())

    private fun manualJoin() = ManualState(
        "manual-join",
        WifiRemoteState(
            phase = WifiRemotePhase.AwaitingManualNetwork,
            manualNetwork = CameraWifiCredentials("Test camera", "test-password", null),
        ),
        failure = null,
    )

    // ---- The shared assertions --------------------------------------------------------------------------

    private fun show() {
        strings.clear()
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    // Read in the composition: the resources follow the test's locale.
                    val resolved = ManualKeys.associateWith { stringResource(it) }
                    SideEffect { strings.putAll(resolved) }
                    WifiConnectFallbackContent(
                        state = state,
                        supportsAutomaticConnection = true,
                        supportsManualSetup = false,
                        supportsAddressDiscovery = false,
                        host = "",
                        onHostChange = {},
                        manual = true,
                        onToggleManual = {},
                        onAutoConnect = {},
                        onManualConnect = {},
                        onWifiSettings = {},
                        onContinueManualJoin = {},
                        onDisconnect = {},
                        networkPermissionMessage = stringResource(Res.string.wifi_remote_permission),
                        onAppSettings = {},
                        onVpnSettings = {},
                    )
                }
            }
        }
    }

    private fun check(expected: ManualState, scrolls: Boolean = false) {
        state = expected.state
        show()
        compose.waitForIdle()
        val name = expected.name
        val failure = expected.failure
        val density = compose.density.density
        fun Float.dp() = String.format(Locale.ROOT, "%.1f", this / density)
        fun Size.dp() = "${width.dp()}x${height.dp()}"
        fun IntSize.dp() = Size(width.toFloat(), height.toFloat()).dp()

        // The page is one scrollable column; its content is taller than the window or it is not.
        val page = SemanticsMatcher("page scroll") { it.config.contains(SemanticsActions.ScrollBy) }
        val viewport = compose.onAllNodes(page, useUnmergedTree = true).fetchSemanticsNodes()
            .maxBy { it.size.width * it.size.height }
        val scrollMax = viewport.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()
        if (scrolls) assertTrue("$name: the page does not scroll in a short window", scrollMax > 0f)
        val availablePageHeight = viewport.size.height + scrollMax
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot

        val titleText = strings.getValue(Res.string.mw_connect_failed)
        val titleNode = compose.onAllNodesWithText(titleText, useUnmergedTree = true)
        val cardHeights = mutableListOf<String>()
        if (failure == null) {
            titleNode.assertCountEquals(0)
        } else {
            val title = titleNode.assertCountEquals(1).fetchSemanticsNodes().single().whole
            val message = compose.onNodeWithText(strings.getValue(failure.message), useUnmergedTree = true).fetchSemanticsNode().whole
            assertTrue("$name: the failure's message starts below its title", message.top >= title.bottom - 1f)
            val card = compose.onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and hasAnyDescendant(hasText(titleText)),
                useUnmergedTree = true,
            ).getUnclippedBoundsInRoot()
            val height = (card.bottom - card.top).value
            assertTrue("$name: the failure card is $height dp high", height > 0 && height <= root.height / density)
            cardHeights += "failure=${height.dp()}"
        }

        // Every control of the page in reading order. Each one is scrolled into view and its
        // touch target, the area a finger or a screen reader can hit, is at least 48 dp a side
        // and lies whole inside the window.
        val control = hasClickAction() and SemanticsMatcher("button or editable field") {
            it.config.getOrNull(SemanticsProperties.Role) == Role.Button ||
                it.config.contains(SemanticsActions.SetText)
        }
        val actions = compose.onAllNodes(control).fetchSemanticsNodes().sortedBy { it.whole.top }
        val expectedNames = expectedActions(expected).map { strings.getValue(it) }
        assertEquals("$name: the page's controls, top to bottom", expectedNames, actions.map { it.name() })
        val measured = mutableListOf<String>()
        for (action in actions) {
            val shown = scrolledWholeIntoView(action.id, viewport.id, root)
            val target = shown.touchBoundsInRoot
            assertTrue(
                "$name: '${action.name()}' has a ${target.width.dp()}x${target.height.dp()} dp touch target at $target (window $root)",
                target.width / density >= 48f && target.height / density >= 48f &&
                    target.left >= root.left - 1f && target.top >= root.top - 1f &&
                    target.right <= root.right + 1f && target.bottom <= root.bottom + 1f,
            )
            val interaction = compose.onNode(SemanticsMatcher("control") { it.id == action.id })
            if (failure == null) interaction.assertIsEnabled()
            val whole = interaction.getUnclippedBoundsInRoot()
            val visible = interaction.getBoundsInRoot()
            val wholeWidth = whole.right - whole.left
            val wholeHeight = whole.bottom - whole.top
            val width = (visible.right - visible.left).value
            val height = (visible.bottom - visible.top).value
            // Buttons must have full-size layout bounds as well as touch bounds. Compose
            // extends the address field's touch bounds beyond its text layout.
            if (!shown.config.contains(SemanticsActions.SetText)) {
                assertTrue(
                    "$name: '${action.name()}' has a ${wholeWidth.value.dp()} x ${wholeHeight.value.dp()} dp target",
                    min(wholeWidth.value, wholeHeight.value) >= 48f,
                )
                assertTrue(
                    "$name: '${action.name()}' is clipped to ${width.dp()}x${height.dp()} dp",
                    min(width, height) >= 48f,
                )
            }
            measured += "${action.name()} ${width.dp()}x${height.dp()} touch ${target.width.dp()}x${target.height.dp()}"
        }
        if (failure != null) {
            val height = contentHeight(name, Res.string.wifi_remote_automatic_heading, Res.string.wifi_remote_connect, availablePageHeight)
            cardHeights += "form-content=${height.dp()}"
        }
        if (expected.state.manualNetwork != null) {
            val height = contentHeight(name, Res.string.wifi_remote_manual_join_hint, Res.string.wifi_remote_manual_join_continue, root.height)
            cardHeights += "join-content=${height.dp()}"
        }
        if (expected.state.phase == WifiRemotePhase.JoiningNetwork) {
            val progress = compose.onNode(
                hasText(strings.getValue(Res.string.wifi_remote_joining)) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion),
            ).getUnclippedBoundsInRoot()
            val height = (progress.bottom - progress.top).value
            assertTrue("$name: progress height is $height dp", height > 0 && height <= root.height / density)
            cardHeights += "progress-content=${height.dp()}"
        }
        for (index in 1 until actions.size) {
            assertTrue(
                "$name: '${actions[index].name()}' starts before '${actions[index - 1].name()}' ends",
                actions[index].whole.top >= actions[index - 1].whole.bottom - 1f,
            )
        }

        // No text of the page is cut: none loses its end to an ellipsis or a line limit, and no
        // line is wider or taller than the box it was laid out in.
        val texts = mutableListOf<String>()
        val laidOut = SemanticsMatcher("has a text layout") { it.config.contains(SemanticsActions.GetTextLayoutResult) }
        for (node in compose.onAllNodes(laidOut, useUnmergedTree = true).fetchSemanticsNodes()) {
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            val layout = results.lastOrNull() ?: continue
            val string = layout.layoutInput.text.text
            val lastLine = layout.lineCount - 1
            val visibleEnd = layout.getLineEnd(lastLine, visibleEnd = true)
            assertTrue(
                "$name: '$string' is cut: ${layout.lineCount} lines, the last shows up to $visibleEnd of ${string.length}",
                !layout.multiParagraph.didExceedMaxLines && !layout.isLineEllipsized(lastLine) &&
                    visibleEnd >= string.trimEnd().length,
            )
            for (line in 0..lastLine) {
                assertTrue(
                    "$name: '$string' line $line is wider than its box: " +
                        "${layout.getLineRight(line) - layout.getLineLeft(line)} > ${layout.size.width}",
                    layout.getLineRight(line) - layout.getLineLeft(line) <= layout.size.width + 1f,
                )
            }
            assertTrue(
                "$name: '$string' is taller than its box: ${layout.getLineBottom(lastLine)} > ${layout.size.height}",
                layout.getLineBottom(lastLine) <= layout.size.height + 1f,
            )
            texts += "'$string' ${layout.lineCount} lines/${(layout.size.height / density).dp()} dp"
        }

        println(
            "T70-MANUAL language=${Locale.getDefault().toLanguageTag()} window=${root.width.dp()}x${root.height.dp()}dp " +
                "state=$name page=${availablePageHeight.dp()} dp (scrolls ${scrollMax.dp()}) " +
                "cards=$cardHeights actions=$measured texts=$texts",
        )
    }

    private fun contentHeight(name: String, first: StringResource, last: StringResource, availableHeight: Float): Float {
        fun bounds(key: StringResource) =
            compose.onNodeWithText(strings.getValue(key), useUnmergedTree = true).fetchSemanticsNode().whole
        val height = bounds(last).bottom - bounds(first).top
        assertTrue("$name: card content is $height px high (available $availableHeight px)", height > 0 && height <= availableHeight)
        return height / compose.density.density
    }

    /**
     * Brings a control into view as a user would scroll to it: the page scrolls to the control,
     * then as far again as its touch target needs to lie whole inside the window, as far as the
     * page scrolls. Returns the control as it is shown then.
     */
    private fun scrolledWholeIntoView(controlId: Int, pageId: Int, root: Rect): SemanticsNode {
        val control = SemanticsMatcher("control") { it.id == controlId }
        compose.onNode(control).performScrollTo()
        val page = SemanticsMatcher("page") { it.id == pageId }
        fun shown() = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().single { it.id == controlId }.touchBoundsInRoot
        val target = shown()
        val extra = (target.bottom - root.bottom).coerceAtLeast(0f) + (target.top - root.top).coerceAtMost(0f)
        if (abs(extra) > 1f) scrollPageBy(page, extra)
        return compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().single { it.id == controlId }
    }

    /** Scrolls the page down by [dy] pixels (up when negative), as far as the page scrolls. */
    private fun scrollPageBy(page: SemanticsMatcher, dy: Float) {
        compose.onNode(page).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dy) }
        compose.waitForIdle()
    }

    private fun failed(failure: WifiRemoteFailure) = WifiRemoteState(phase = WifiRemotePhase.Failed, failure = failure)

    /** The page's controls in reading order, the address field where the page places it. */
    private fun expectedActions(expected: ManualState): List<StringResource> = buildList {
        val failure = expected.failure
        failure?.fix?.let { add(it) }
        if (failure == null) {
            if (expected.state.manualNetwork != null) {
                add(Res.string.wifi_remote_copy_ssid)
                add(Res.string.wifi_remote_copy_password)
                add(Res.string.review_show_wifi_password)
                add(Res.string.wifi_remote_settings)
                add(Res.string.wifi_remote_manual_join_continue)
            }
            add(Res.string.wifi_remote_disconnect)
            return@buildList
        }
        add(Res.string.wifi_remote_auto_connect)
        add(Res.string.wifi_remote_manual_hide)
        add(Res.string.wifi_remote_settings)
        add(Res.string.wifi_remote_ip)
        add(Res.string.wifi_remote_connect)
    }

    private val SemanticsNode.whole: Rect
        get() = Rect(positionInRoot, Size(size.width.toFloat(), size.height.toFloat()))

    /** What a screen reader announces for a clickable: its text, its click's name, or its description. */
    private fun SemanticsNode.name(): String =
        config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }
            ?: config.getOrNull(SemanticsActions.OnClick)?.label?.takeIf { it.isNotBlank() }
            ?: config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: ""
}
