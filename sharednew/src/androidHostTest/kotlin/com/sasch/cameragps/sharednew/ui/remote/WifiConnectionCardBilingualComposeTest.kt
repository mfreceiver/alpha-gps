package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.c1_open_wifi_settings
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.mw_connect_closing
import cameragps.sharednew.generated.resources.mw_connect_closing_hint
import cameragps.sharednew.generated.resources.mw_connect_failed
import cameragps.sharednew.generated.resources.mw_connect_grant
import cameragps.sharednew.generated.resources.mw_connect_ready
import cameragps.sharednew.generated.resources.mw_connect_ready_hint
import cameragps.sharednew.generated.resources.mw_connect_step_approve
import cameragps.sharednew.generated.resources.mw_connect_step_approve_hint
import cameragps.sharednew.generated.resources.mw_connect_step_catalog
import cameragps.sharednew.generated.resources.mw_connect_step_catalog_hint
import cameragps.sharednew.generated.resources.mw_connect_step_join
import cameragps.sharednew.generated.resources.mw_connect_step_join_hint
import cameragps.sharednew.generated.resources.mw_connect_step_prepare
import cameragps.sharednew.generated.resources.mw_connect_step_prepare_hint
import cameragps.sharednew.generated.resources.mw_connect_tap_to_return
import cameragps.sharednew.generated.resources.mw_connect_unsupported
import cameragps.sharednew.generated.resources.remote_mode_wifi_title
import cameragps.sharednew.generated.resources.remote_wifi_fallback_ble
import cameragps.sharednew.generated.resources.remote_wifi_live_unsupported
import cameragps.sharednew.generated.resources.remote_wifi_ready_hint
import cameragps.sharednew.generated.resources.review_back_to_camera
import cameragps.sharednew.generated.resources.review_back_to_connection
import cameragps.sharednew.generated.resources.review_edit_address_retry
import cameragps.sharednew.generated.resources.wifi_entry_interrupted
import cameragps.sharednew.generated.resources.wifi_remote_browse_unsupported
import cameragps.sharednew.generated.resources.wifi_remote_invalid_ip
import cameragps.sharednew.generated.resources.wifi_remote_permission
import cameragps.sharednew.generated.resources.wifi_remote_vpn_blocked
import cameragps.sharednew.generated.resources.wifi_remote_vpn_hint
import cameragps.sharednew.generated.resources.wifi_remote_vpn_settings
import cameragps.sharednew.generated.resources.wifi_remote_wifi_disabled
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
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

/** The page a connection card is shown on. The two pages wire the overlay differently. */
private enum class Page(val totalSteps: Int) { Browse(4), Tool(3) }

/** What a card is expected to show: its title and hint, its actions in reading order, the rest. */
private class Shown(
    val title: StringResource,
    val hint: StringResource,
    /** All listed card actions are enabled. */
    val actions: List<StringResource>,
    /** The transparent area outside the card dismisses it and says this. */
    val outside: StringResource?,
    /** The card names the way back in a sentence instead of an action. */
    val tapToReturn: Boolean = false,
)

/**
 * Every connection card of [WifiConnectionOverlay] in English and in Simplified Chinese, wired the
 * way its page wires it. Both languages assert the same things: each action's touch target is at
 * least 48 dp on every side and lies inside the card, the title and every action text show their
 * whole string, the card never grows past the height the window offers, and a screen reader meets
 * the card's actions under one name each, with no unnamed action beside them. Each card prints one
 * `T70-CARD` line with the measured sizes and the resolved strings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiConnectionCardBilingualComposeTest {
    @get:Rule val compose = createComposeRule()

    private var frame: WifiConnectionFrame by mutableStateOf<WifiConnectionFrame>(WifiConnectionFrame.Closing)

    /** The strings of the test's locale, read in the composition that shows the card. */
    private val strings = mutableMapOf<StringResource, String>()
    private val callbacks = mutableListOf<StringResource>()

    /** The overlay with the callbacks and labels its page passes in production. */
    private fun show(page: Page, toolOffersFallback: Boolean = false, editAndRetry: Boolean = false) {
        strings.clear()
        compose.setContent {
            CameraGpsTheme {
                GlassBackground {
                    val resolved = CardKeys.map { it to stringResource(it) }
                    val fallback = page == Page.Tool && toolOffersFallback
                    val current = frame
                    SideEffect { strings.putAll(resolved) }
                    val dismiss = if (page == Page.Tool && current is WifiConnectionFrame.Failed) {
                        Res.string.review_back_to_connection
                    } else {
                        Res.string.review_back_to_camera
                    }
                    WifiConnectionOverlay(
                        frame = current,
                        networkPermissionMessage = stringResource(Res.string.wifi_remote_permission),
                        onCancel = { callbacks += Res.string.cancel },
                        onDismiss = { callbacks += dismiss },
                        onAppSettings = { callbacks += Res.string.mw_connect_grant },
                        onWifiSettings = { callbacks += Res.string.c1_open_wifi_settings },
                        onVpnSettings = { callbacks += Res.string.wifi_remote_vpn_settings },
                        onRetry = if (editAndRetry) ({ callbacks += Res.string.review_edit_address_retry }) else null,
                        retryLabel = if (editAndRetry) stringResource(Res.string.review_edit_address_retry) else null,
                        onFallbackAction = if (fallback) ({ callbacks += Res.string.remote_wifi_fallback_ble }) else null,
                        fallbackActionLabel = if (fallback) stringResource(Res.string.remote_wifi_fallback_ble) else null,
                        dismissLabel = stringResource(dismiss),
                        totalSteps = page.totalSteps,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    // ---- Progress ---------------------------------------------------------------------------------------

    @Test fun browseProgressCardInEnglish() = browseProgressCard()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun browseProgressCardInChinese() = browseProgressCard()

    private fun browseProgressCard() {
        show(Page.Browse)
        for (step in WifiConnectStep.entries) {
            frame = WifiConnectionFrame.Progress(step)
            checkCard("progress/$step", Shown(step.title, step.hint, listOf(Res.string.cancel), outside = null))
        }
    }

    @Test fun toolProgressCardInEnglish() = toolProgressCard()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun toolProgressCardInChinese() = toolProgressCard()

    private fun toolProgressCard() {
        show(Page.Tool)
        for (step in WifiConnectStep.entries) {
            // The tool page has no catalog step: a late catalog progress reads as joining.
            frame = WifiConnectionFrame.Progress(step)
            val shown = if (step == WifiConnectStep.ReadCatalog) WifiConnectStep.JoinCamera else step
            checkCard("tool-progress/$step", Shown(shown.title, shown.hint, listOf(Res.string.cancel), outside = null))
        }
    }

    // ---- Ready and Closing: no action, nothing outside ---------------------------------------------------

    @Test fun readyAndClosingCardsInEnglish() = readyAndClosingCards()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun readyAndClosingCardsInChinese() = readyAndClosingCards()

    private fun readyAndClosingCards() {
        show(Page.Browse)
        frame = WifiConnectionFrame.Ready
        checkCard("ready", Shown(Res.string.mw_connect_ready, Res.string.mw_connect_ready_hint, emptyList(), null))
        frame = WifiConnectionFrame.Closing
        checkCard("closing", Shown(Res.string.mw_connect_closing, Res.string.mw_connect_closing_hint, emptyList(), null))
    }

    @Test fun toolReadyAndClosingCardsInEnglish() = toolReadyAndClosingCards()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun toolReadyAndClosingCardsInChinese() = toolReadyAndClosingCards()

    private fun toolReadyAndClosingCards() {
        show(Page.Tool)
        frame = WifiConnectionFrame.Ready
        checkCard("tool-ready", Shown(Res.string.mw_connect_ready, Res.string.remote_wifi_ready_hint, emptyList(), null))
        frame = WifiConnectionFrame.Closing
        checkCard(
            "tool-closing",
            Shown(Res.string.mw_connect_closing, Res.string.mw_connect_closing_hint, emptyList(), null),
        )
    }

    // ---- Failed -----------------------------------------------------------------------------------------

    @Test fun permissionCardInEnglish() = permissionCard()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun permissionCardInChinese() = permissionCard()

    private fun permissionCard() {
        show(Page.Browse)
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkPermissionDenied)
        checkCard(
            "permission",
            Shown(Res.string.mw_connect_failed, Res.string.wifi_remote_permission, listOf(Res.string.mw_connect_grant), Res.string.review_back_to_camera),
        )
    }

    @Test fun wifiDisabledCardInEnglish() = wifiDisabledCard()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun wifiDisabledCardInChinese() = wifiDisabledCard()

    private fun wifiDisabledCard() {
        show(Page.Browse)
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.WifiDisabled)
        checkCard(
            "wifi-disabled",
            Shown(
                Res.string.mw_connect_failed, Res.string.wifi_remote_wifi_disabled,
                listOf(Res.string.c1_open_wifi_settings), Res.string.review_back_to_camera,
            ),
        )
    }

    @Test fun vpnCardOnTheBrowsePageInEnglish() = vpnCardOnTheBrowsePage()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun vpnCardOnTheBrowsePageInChinese() = vpnCardOnTheBrowsePage()

    private fun vpnCardOnTheBrowsePage() {
        show(Page.Browse)
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkBlockedByVpn)
        checkCard(
            "vpn-browse",
            Shown(
                Res.string.wifi_remote_vpn_blocked, Res.string.wifi_remote_vpn_hint,
                listOf(Res.string.wifi_remote_vpn_settings), Res.string.review_back_to_camera, tapToReturn = true,
            ),
        )
    }

    @Test fun vpnCardOnTheToolPageInEnglish() = vpnCardOnTheToolPage()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun vpnCardOnTheToolPageInChinese() = vpnCardOnTheToolPage()

    private fun vpnCardOnTheToolPage() {
        show(Page.Tool, toolOffersFallback = true)
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkBlockedByVpn)
        checkCard(
            "vpn-tool",
            Shown(
                Res.string.wifi_remote_vpn_blocked, Res.string.wifi_remote_vpn_hint,
                listOf(
                    Res.string.wifi_remote_vpn_settings, Res.string.remote_wifi_fallback_ble,
                    Res.string.review_back_to_connection,
                ),
                Res.string.review_back_to_connection,
            ),
        )
    }

    @Test fun interruptedCardOnTheBrowsePageInEnglish() = interruptedCardOnTheBrowsePage()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun interruptedCardOnTheBrowsePageInChinese() = interruptedCardOnTheBrowsePage()

    private fun interruptedCardOnTheBrowsePage() {
        show(Page.Browse)
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.EntryInterrupted)
        checkCard(
            "interrupted",
            Shown(
                Res.string.mw_connect_failed, Res.string.wifi_entry_interrupted, emptyList(),
                Res.string.review_back_to_camera, tapToReturn = true,
            ),
        )
    }

    @Test fun manualAttemptCardInEnglish() = manualAttemptCard()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun manualAttemptCardInChinese() = manualAttemptCard()

    /** An address submitted by hand was refused: the card offers to edit it and retry. */
    private fun manualAttemptCard() {
        show(Page.Browse, editAndRetry = true)
        frame = WifiConnectionFrame.Failed(WifiRemoteFailure.InvalidAddress)
        checkCard(
            "manual-retry",
            Shown(
                Res.string.mw_connect_failed, Res.string.wifi_remote_invalid_ip,
                listOf(Res.string.review_edit_address_retry), Res.string.review_back_to_camera,
            ),
        )
    }

    // ---- Unsupported ------------------------------------------------------------------------------------

    @Test fun unsupportedCardOnTheBrowsePageInEnglish() = unsupportedCardOnTheBrowsePage()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun unsupportedCardOnTheBrowsePageInChinese() = unsupportedCardOnTheBrowsePage()

    private fun unsupportedCardOnTheBrowsePage() {
        show(Page.Browse)
        frame = WifiConnectionFrame.Unsupported
        checkCard(
            "unsupported-browse",
            Shown(
                Res.string.mw_connect_unsupported, Res.string.wifi_remote_browse_unsupported, emptyList(),
                Res.string.review_back_to_camera, tapToReturn = true,
            ),
        )
    }

    @Test fun unsupportedCardOnTheToolPageInEnglish() = unsupportedCardOnTheToolPage()

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun unsupportedCardOnTheToolPageInChinese() = unsupportedCardOnTheToolPage()

    private fun unsupportedCardOnTheToolPage() {
        show(Page.Tool, toolOffersFallback = true)
        frame = WifiConnectionFrame.Unsupported
        checkCard(
            "unsupported-tool",
            Shown(
                Res.string.remote_mode_wifi_title, Res.string.remote_wifi_live_unsupported,
                listOf(Res.string.remote_wifi_fallback_ble, Res.string.review_back_to_camera),
                Res.string.review_back_to_camera,
            ),
        )
    }

    // ---- A short window ---------------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w600dp-h240dp")
    fun shortWindowKeepsEveryActionReachableInEnglish() = shortWindowKeepsEveryActionReachable()

    @Test
    @Config(qualifiers = "zh-rCN-w600dp-h240dp")
    fun shortWindowKeepsEveryActionReachableInChinese() = shortWindowKeepsEveryActionReachable()

    /** The tallest cards in a 240 dp high window: the card scrolls, and each action can be reached whole. */
    private fun shortWindowKeepsEveryActionReachable() {
        show(Page.Tool, toolOffersFallback = true)
        val cancel = listOf(Res.string.cancel)
        val back = Res.string.review_back_to_camera
        // The tool page with its Bluetooth fallback: a failure ends with that way back and a way out.
        val afterFailure = listOf(Res.string.remote_wifi_fallback_ble, Res.string.review_back_to_connection)
        val backToConnection = Res.string.review_back_to_connection
        val cards = listOf(
            WifiConnectionFrame.Progress(WifiConnectStep.JoinCamera) to Shown(
                WifiConnectStep.JoinCamera.title, WifiConnectStep.JoinCamera.hint, cancel, null,
            ),
            WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkPermissionDenied) to Shown(
                Res.string.mw_connect_failed, Res.string.wifi_remote_permission,
                listOf(Res.string.mw_connect_grant) + afterFailure, backToConnection,
            ),
            WifiConnectionFrame.Failed(WifiRemoteFailure.WifiDisabled) to Shown(
                Res.string.mw_connect_failed, Res.string.wifi_remote_wifi_disabled,
                listOf(Res.string.c1_open_wifi_settings) + afterFailure, backToConnection,
            ),
            WifiConnectionFrame.Failed(WifiRemoteFailure.NetworkBlockedByVpn) to Shown(
                Res.string.wifi_remote_vpn_blocked, Res.string.wifi_remote_vpn_hint,
                listOf(
                    Res.string.wifi_remote_vpn_settings, Res.string.remote_wifi_fallback_ble,
                    Res.string.review_back_to_connection,
                ),
                Res.string.review_back_to_connection,
            ),
            WifiConnectionFrame.Unsupported to Shown(
                Res.string.remote_mode_wifi_title, Res.string.remote_wifi_live_unsupported,
                listOf(Res.string.remote_wifi_fallback_ble, back), back,
            ),
        )
        for ((cardFrame, shown) in cards) {
            frame = cardFrame
            val state = if (cardFrame is WifiConnectionFrame.Failed) cardFrame.failure else cardFrame::class.simpleName
            checkCard("short/$state", shown)
        }
    }

    // ---- The shared assertions --------------------------------------------------------------------------

    /** The card's scroll viewport: its bounds are the card's visible height. */
    private val viewport = SemanticsMatcher("card scroll viewport") { it.config.contains(SemanticsActions.ScrollBy) }

    private fun checkCard(name: String, shown: Shown) {
        compose.waitForIdle()
        val language = Locale.getDefault().toLanguageTag()
        val density = compose.density.density
        fun Rect.widthDp() = width / density
        fun Rect.heightDp() = height / density

        val title = strings.getValue(shown.title)
        val hint = strings.getValue(shown.hint)
        val expected = shown.actions.map(strings::getValue)
        val actions = expected.map { label -> compose.onNode(hasClickAction() and hasText(label)) }
        val outside = shown.outside?.let(strings::getValue)

        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val cardNode = compose.onNode(viewport, useUnmergedTree = true)
        val card = cardNode.fetchSemanticsNode()
        val cardBounds = card.boundsInRoot
        val cardSize = cardNode.getUnclippedBoundsInRoot()
        val cardHeight = (cardSize.bottom - cardSize.top).value
        val cardWidth = (cardSize.right - cardSize.left).value
        assertTrue(
            "$name: the card is $cardHeight dp high, the window offers ${root.heightDp()}",
            cardHeight <= root.heightDp() + 0.5f && cardHeight <= cardBounds.heightDp() + 0.5f,
        )
        assertTrue(
            "$name: the card is $cardWidth dp wide, the window offers ${root.widthDp()}",
            cardWidth <= root.widthDp() + 0.5f && cardWidth <= cardBounds.widthDp() + 0.5f,
        )

        // Every clickable of the window is either the transparent area or one action of the card.
        val clickables = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        val outsideNodes = clickables.filter { covers(it.boundsInRoot, root) }
        assertEquals("$name: areas outside the card", if (shown.outside == null) 0 else 1, outsideNodes.size)
        assertEquals("$name: what the area outside the card says", outside, outsideNodes.singleOrNull()?.name())
        val names = clickables.filterNot { covers(it.boundsInRoot, root) }.map { it.name() }
        // Each expected action once, and no action without a name beside them.
        assertEquals("$name: the card's actions", expected.sorted(), names.sorted())
        val tops = actions.map { it.getUnclippedBoundsInRoot().top.value }
        assertEquals("$name: actions in reading order, top to bottom", tops.sorted(), tops)
        val measured = mutableListOf<String>()
        for ((index, action) in actions.withIndex()) {
            val label = expected[index]
            // Brought into the viewport first: a short window scrolls the card to reach it.
            action.performScrollTo().assertIsEnabled()
            val node = action.fetchSemanticsNode()
            val bounds = node.boundsInRoot
            val width = bounds.widthDp()
            val height = bounds.heightDp()
            val target = min(min(width, height), min(node.size.width / density, node.size.height / density))
            assertTrue(
                "$name: '$label' has a ${width.round()} x ${height.round()} dp target",
                target >= 48f,
            )
            assertTrue(
                "$name: '$label' clipped to ${bounds.size} inside the card after scrolling (layout ${node.size} px)",
                inside(bounds, cardBounds) &&
                    abs(bounds.width - node.size.width) <= 1f && abs(bounds.height - node.size.height) <= 1f,
            )
            measured += "$label ${width.round()}x${height.round()}"

            compose.runOnIdle { callbacks.clear() }
            compose.onRoot().performTouchInput { click(bounds.center - root.topLeft) }
            compose.runOnIdle {
                assertEquals(
                    "$name: touching '$label' invokes exactly its callback",
                    listOf(label),
                    callbacks.map(strings::getValue),
                )
            }
        }

        // The texts show their whole string, and each fits the viewport once scrolled to it.
        val texts = mutableListOf("title $title ${textFits(name, title, card)}")
        for (label in expected) texts += "action $label ${textFits(name, label, card)}"
        texts += "hint $hint ${textFits(name, hint, card)}"
        if (shown.tapToReturn) {
            val tap = strings.getValue(Res.string.mw_connect_tap_to_return)
            texts += "way-back $tap ${textFits(name, tap, card)}"
        }
        println(
            "T70-CARD language=$language window=${root.widthDp().round()}x${root.heightDp().round()}dp card=$name " +
                "card=${cardBounds.widthDp().round()}x${cardBounds.heightDp().round()}dp actions=$measured " +
                "outside=[$outside] texts=$texts",
        )
    }

    /**
     * Lays out the one text node of the card that shows [text]: it reports the text's line count and
     * height in dp, and fails when a line was cut for lack of room or runs past the text's box.
     */
    private fun textFits(name: String, string: String, card: SemanticsNode): String {
        val nodes = compose.onAllNodesWithText(string, useUnmergedTree = true)
            .filter(SemanticsMatcher("inside the card") { it.isInside(card) })
        nodes.assertCountEquals(1)
        val text = nodes[0]
        val results = mutableListOf<TextLayoutResult>()
        // Brought into the viewport first: a short window scrolls the card to read it whole.
        text.performScrollTo()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val node = text.fetchSemanticsNode()
        val bounds = node.boundsInRoot
        assertTrue(
            "$name: '$string' at $bounds is not whole inside the card once scrolled to",
            inside(bounds, card.boundsInRoot) &&
                bounds.width >= node.size.width - 1f && bounds.height >= node.size.height - 1f,
        )
        val layout = results.single()
        val last = layout.lineCount - 1
        val visibleEnd = layout.getLineEnd(last, visibleEnd = true)
        assertTrue(
            "$name: '$string' is cut: ${layout.lineCount} lines, the last shows up to $visibleEnd of ${string.length}",
            !layout.multiParagraph.didExceedMaxLines &&
                !layout.isLineEllipsized(last) &&
                visibleEnd >= string.trimEnd().length,
        )
        for (line in 0..last) {
            assertTrue(
                "$name: '$string' line $line is wider than its box: " +
                    "${layout.getLineRight(line) - layout.getLineLeft(line)} > ${layout.size.width}",
                layout.getLineRight(line) - layout.getLineLeft(line) <= layout.size.width + 1f,
            )
        }
        assertTrue(
            "$name: '$string' is taller than its box: ${layout.getLineBottom(last)} > ${layout.size.height}",
            layout.getLineBottom(last) <= layout.size.height + 1f,
        )
        return "${layout.lineCount} lines, ${(bounds.height / compose.density.density).round()} dp"
    }

    private fun SemanticsNode.isInside(card: SemanticsNode): Boolean {
        var node: SemanticsNode? = this
        while (node != null) {
            if (node.id == card.id) return true
            node = node.parent
        }
        return false
    }

    /** What a screen reader announces for a clickable: its text, or the name of its click. */
    private fun SemanticsNode.name(): String =
        config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }
            ?: config.getOrNull(SemanticsActions.OnClick)?.label.orEmpty()

    private fun covers(inner: Rect, outer: Rect): Boolean =
        inner.width >= outer.width - 1f && inner.height >= outer.height - 1f

    private fun inside(inner: Rect, outer: Rect): Boolean =
        inner.left >= outer.left - 1f && inner.top >= outer.top - 1f &&
            inner.right <= outer.right + 1f && inner.bottom <= outer.bottom + 1f

    private fun Float.round(): String = String.format(Locale.ROOT, "%.1f", this)

    private val WifiConnectStep.title: StringResource
        get() = when (this) {
            WifiConnectStep.PrepareCamera -> Res.string.mw_connect_step_prepare
            WifiConnectStep.ApproveNetwork -> Res.string.mw_connect_step_approve
            WifiConnectStep.JoinCamera -> Res.string.mw_connect_step_join
            WifiConnectStep.ReadCatalog -> Res.string.mw_connect_step_catalog
        }

    private val WifiConnectStep.hint: StringResource
        get() = when (this) {
            WifiConnectStep.PrepareCamera -> Res.string.mw_connect_step_prepare_hint
            WifiConnectStep.ApproveNetwork -> Res.string.mw_connect_step_approve_hint
            WifiConnectStep.JoinCamera -> Res.string.mw_connect_step_join_hint
            WifiConnectStep.ReadCatalog -> Res.string.mw_connect_step_catalog_hint
        }

    /** Every string a card or its expectation names; resolved once per composition. */
    private val CardKeys = listOf(
        Res.string.cancel, Res.string.mw_connect_grant, Res.string.c1_open_wifi_settings,
        Res.string.wifi_remote_vpn_settings, Res.string.review_edit_address_retry, Res.string.remote_wifi_fallback_ble,
        Res.string.review_back_to_connection, Res.string.review_back_to_camera, Res.string.mw_connect_tap_to_return,
        Res.string.mw_connect_failed, Res.string.wifi_remote_permission, Res.string.wifi_remote_wifi_disabled,
        Res.string.wifi_remote_vpn_blocked, Res.string.wifi_remote_vpn_hint, Res.string.wifi_entry_interrupted,
        Res.string.wifi_remote_invalid_ip, Res.string.mw_connect_unsupported, Res.string.wifi_remote_browse_unsupported,
        Res.string.remote_mode_wifi_title, Res.string.remote_wifi_live_unsupported, Res.string.mw_connect_ready,
        Res.string.mw_connect_ready_hint, Res.string.remote_wifi_ready_hint, Res.string.mw_connect_closing,
        Res.string.mw_connect_closing_hint,
    ) + WifiConnectStep.entries.flatMap { listOf(it.title, it.hint) }
}
