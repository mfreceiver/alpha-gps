package com.saschl.cameragps.ui

import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Environment
import android.os.LocaleList
import android.provider.MediaStore
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import androidx.test.platform.app.InstrumentationRegistry
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.cancel_button
import cameragps.sharednew.generated.resources.continue_button
import cameragps.sharednew.generated.resources.enable_pairing_mode_title
import cameragps.sharednew.generated.resources.language_selection
import cameragps.sharednew.generated.resources.m2_list_section_paired
import cameragps.sharednew.generated.resources.m9_privacy_conclusion
import cameragps.sharednew.generated.resources.m9_privacy_full
import cameragps.sharednew.generated.resources.r_settings_group_general
import cameragps.sharednew.generated.resources.remote_ble_status_failed
import cameragps.sharednew.generated.resources.remote_chooser_title
import cameragps.sharednew.generated.resources.remote_focus_action
import cameragps.sharednew.generated.resources.remote_mode_wifi_title
import cameragps.sharednew.generated.resources.remote_switch_to_wifi
import cameragps.sharednew.generated.resources.review_back_to_connection
import cameragps.sharednew.generated.resources.settings
import cameragps.sharednew.generated.resources.welcome_next
import cameragps.sharednew.generated.resources.wifi_remote_automatic_heading
import cameragps.sharednew.generated.resources.wifi_remote_disconnect
import cameragps.sharednew.generated.resources.wifi_remote_manual_join_continue
import cameragps.sharednew.generated.resources.wifi_remote_manual_join_hint
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleShutterFailureReason
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleShutterPhase
import com.sasch.cameragps.sharednew.bluetooth.coordinator.BleShutterState
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BlePeripheralTransport
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.remote.wifi.CameraWifiCredentials
import com.sasch.cameragps.sharednew.remote.wifi.WifiCaptureStatus
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteFailure
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemotePhase
import com.sasch.cameragps.sharednew.remote.wifi.WifiRemoteState
import com.sasch.cameragps.sharednew.remote.wifi.WifiSessionPurpose
import com.sasch.cameragps.sharednew.remote.wifi.createAndroidWifiRemoteController
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBottomSheet
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassMenu
import com.sasch.cameragps.sharednew.ui.components.glass.GlassMenuItem
import com.sasch.cameragps.sharednew.ui.components.glass.glassAnchor
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassAnchor
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListItem
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import com.sasch.cameragps.sharednew.ui.permissions.SharedLocationPermissionContent
import com.sasch.cameragps.sharednew.ui.remote.BleShutterControls
import com.sasch.cameragps.sharednew.ui.remote.BleShutterScreen
import com.sasch.cameragps.sharednew.ui.remote.RemoteControlChooserScreen
import com.sasch.cameragps.sharednew.ui.remote.WifiRemoteControlScreen
import com.sasch.cameragps.sharednew.ui.welcome.SharedWelcomeScreen
import com.sasch.cameragps.sharednew.ui.settings.SharedLanguageSettingsCard
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsColumn
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsGroup
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsScreen
import com.sasch.cameragps.sharednew.ui.settings.SharedToggleRow
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.saschl.cameragps.ui.about.PrivacyScreen
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.jetbrains.compose.resources.stringResource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Automated emulator matrix for TODO #73:
 * 8 cells = language (`en` / `zh-CN`) × fontScale (`1f` / `2f`) × window (`W1` 320×480 / `W2` 640×360 dp)
 * across 3 categories (focusable lists, read-only articles, high panels with nested scroll).
 */
class ScrollableContentMatrixTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var previousLocale: Locale
    private lateinit var previousLocaleList: LocaleList
    private lateinit var focusManager: FocusManager
    private lateinit var inputModes: InputModeManager

    @Before
    fun saveLocale() {
        previousLocale = Locale.getDefault()
        previousLocaleList = LocaleList.getDefault()
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(previousLocale)
        LocaleList.setDefault(previousLocaleList)
    }

    /** What the composed viewport actually received (A2 self-proof), recorded from inside the provider. */
    private data class ViewportProof(
        val cell: MatrixCell,
        val fontScale: Float,
        val density: Float,
        val sizePx: IntSize,
    )

    private var viewportProof: ViewportProof? = null

    /**
     * A2 self-proof, independent of what each test asserts: the matrix configuration (font scale,
     * window size) reached the content of every cell, so a 2x / W2 cell cannot silently run as 1x / W1.
     */
    @After
    fun assertViewportConfigurationReachedTheContent() {
        val proof = checkNotNull(viewportProof) { "No matrix viewport was composed in this test" }
        viewportProof = null
        val cell = proof.cell
        assertEquals("Font scale reaching the viewport in ${cell.fileTag}", cell.fontScale, proof.fontScale, 0.0001f)
        val expected = with(Density(proof.density)) {
            IntSize(cell.window.widthDp.roundToPx(), cell.window.heightDp.roundToPx())
        }
        assertTrue(
            "Viewport size in ${cell.fileTag}: expected ${expected.width}x${expected.height} px " +
                "(${cell.window.widthDp} x ${cell.window.heightDp} dp at density ${proof.density}), " +
                "got ${proof.sizePx.width}x${proof.sizePx.height}",
            abs(proof.sizePx.width - expected.width) <= 1 && abs(proof.sizePx.height - expected.height) <= 1,
        )
    }

    enum class MatrixLang(
        val tag: String,
        val expectedGeneral: String,
        val expectedPaired: String,
        val expectedAutoHeading: String,
        val expectedPrivacy: String,
        val expectedPermissionTitle: String,
        val expectedCancel: String,
        val expectedLanguageRow: String,
        val expectedPairingTitle: String,
        val expectedBackToConn: String,
        val expectedJoinContinue: String,
    ) {
        EN(
            tag = "en",
            expectedGeneral = "General",
            expectedPaired = "Paired",
            expectedAutoHeading = "Guided connection",
            expectedPrivacy = "AlphaGPS does not collect or upload any data",
            expectedPermissionTitle = "AlphaGPS Permissions",
            expectedCancel = "Cancel",
            expectedLanguageRow = "Language Selection",
            expectedPairingTitle = "Enable Pairing Mode",
            expectedBackToConn = "Back to connection",
            expectedJoinContinue = "I’ve joined — connect",
        ),
        ZH_CN(
            tag = "zh-CN",
            expectedGeneral = "通用",
            expectedPaired = "已配对",
            expectedAutoHeading = "引导连接",
            expectedPrivacy = "AlphaGPS 不收集、不上传任何数据",
            expectedPermissionTitle = "AlphaGPS 权限",
            expectedCancel = "取消",
            expectedLanguageRow = "选择语言",
            expectedPairingTitle = "启用配对模式",
            expectedBackToConn = "返回连接",
            expectedJoinContinue = "已连接网络，继续连接相机",
        ),
    }

    enum class MatrixWindow(val widthDp: Dp, val heightDp: Dp, val label: String) {
        W1(320.dp, 480.dp, "W1"),
        W2(640.dp, 360.dp, "W2"),
    }

    data class MatrixCell(val lang: MatrixLang, val fontScale: Float, val window: MatrixWindow) {
        val fileTag: String
            get() = "${lang.tag}_${if (fontScale == 2f) "2x" else "1x"}_${window.label}"
    }

    private val shortestCell = MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2)

    @Composable
    private fun MatrixViewport(cell: MatrixCell, content: @Composable () -> Unit) {
        focusManager = LocalFocusManager.current
        inputModes = LocalInputModeManager.current
        val locale = Locale.forLanguageTag(cell.lang.tag)
        val localeList = LocaleList.forLanguageTags(cell.lang.tag)
        Locale.setDefault(locale)
        LocaleList.setDefault(localeList)
        val baseContext = LocalContext.current
        val baseConfig = LocalConfiguration.current
        val config = remember(baseConfig, cell.lang.tag) {
            Configuration(baseConfig).apply {
                setLocale(locale)
                setLocales(localeList)
            }
        }
        val localizedContext = remember(baseContext, config) {
            baseContext.createConfigurationContext(config)
        }
        val windowPx = LocalWindowInfo.current.containerSize
        val density = minOf(LocalDensity.current.density, windowPx.width / 660f, windowPx.height / 500f)
        CompositionLocalProvider(
            LocalConfiguration provides config,
            LocalContext provides localizedContext,
            LocalDensity provides Density(density, cell.fontScale),
        ) {
            val providedDensity = LocalDensity.current
            CameraGpsTheme {
                Box(
                    Modifier.size(cell.window.widthDp, cell.window.heightDp)
                        .testTag("matrix-viewport")
                        .onSizeChanged { size ->
                            viewportProof = ViewportProof(cell, providedDensity.fontScale, providedDensity.density, size)
                        },
                ) {
                    content()
                }
            }
        }
    }

    private fun pane(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)

    private fun assertVerticalScrollOverflows(cellLabel: String) {
        val scrollNodes = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertTrue("Expected at least one vertical scroll container in $cellLabel", scrollNodes.isNotEmpty())
        val maxScroll = scrollNodes.maxOf { it.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() }
        assertTrue("Expected content to overflow in $cellLabel, maxScroll=$maxScroll", maxScroll > 0f)
    }

    /**
     * "Nothing cut off" for a text: no line taller or wider than the box, no ellipsis.
     * [TextLayoutResult.hasVisualOverflow] is deliberately not used here (DECISIONS.md D-053): it
     * reports width overflow for every single-line text that is narrower than the width it was
     * measured with, whether or not anything is cut.
     */
    private fun assertNoVisualOverflow(node: SemanticsNodeInteraction, label: String) {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertTrue("Expected TextLayoutResult for $label", results.isNotEmpty())
        results.forEach { layout ->
            assertFalse(
                "Vertical overflow in $label: '${layout.layoutInput.text}'",
                layout.didOverflowHeight,
            )
            repeat(layout.lineCount) { line ->
                val left = layout.multiParagraph.getLineLeft(line)
                val right = layout.multiParagraph.getLineRight(line)
                val lineWidth = right - left
                assertTrue(
                    "Line $line runs past box in $label ($left..$right, width=$lineWidth in ${layout.size.width}): '${layout.layoutInput.text}'",
                    lineWidth <= layout.size.width + 1f,
                )
                assertFalse("Line $line ellipsized in $label: '${layout.layoutInput.text}'", layout.isLineEllipsized(line))
            }
            assertTrue(
                "Lines taller than box in $label (${layout.multiParagraph.height} in ${layout.size.height}): '${layout.layoutInput.text}'",
                layout.multiParagraph.height <= layout.size.height + 1f,
            )
        }
    }

    private fun saveScreenshot(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/alphagps-73-screens"
        val fileName = "$name.png"
        resolver.delete(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(fileName, "$relativePath/"),
        )
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
        try {
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
    }

    private fun runScrollableTextS1(
        targetName: String,
        cell: MatrixCell,
        langCheck: () -> Unit,
        lastItemTag: String,
        lastItemTextTag: String,
        content: @Composable (MatrixCell) -> Unit,
    ) {
        compose.setContent {
            MatrixViewport(cell) { content(cell) }
        }
        compose.waitForIdle()
        langCheck()
        assertVerticalScrollOverflows("$targetName/${cell.fileTag}")

        val lastItem = compose.onNodeWithTag(lastItemTag)
        lastItem.performScrollTo()
        compose.waitForIdle()
        lastItem.assertIsDisplayed()
        assertNoVisualOverflow(
            compose.onNodeWithTag(lastItemTextTag, useUnmergedTree = true),
            "$targetName/${cell.fileTag}",
        )
        saveScreenshot("${targetName}_${cell.fileTag}")
    }

    // ============================================================================================
    // Category 1 · Focusable lists: Target 1 — SettingsList (SharedSettingsScreen + SharedSettingsColumn)
    // ============================================================================================

    @Composable
    private fun SettingsMatrixContent(
        scrollState: ScrollState = rememberScrollState(),
        firstItemFocus: FocusRequester = remember { FocusRequester() },
    ) {
        GlassBackground {
            SharedSettingsScreen(
                title = stringResource(Res.string.settings),
                onBackClick = {},
                scrolled = scrollState.isScrolledUnderTopBar,
            ) { padding ->
            SharedSettingsColumn(
                modifier = Modifier.fillMaxSize(),
                state = scrollState,
                contentPadding = padding,
            ) {
                SharedSettingsGroup(title = stringResource(Res.string.r_settings_group_general)) {
                    repeat(6) { index ->
                        SharedToggleRow(
                            title = "Option $index",
                            description = "Description $index",
                            checked = index % 2 == 0,
                            onCheckedChange = {},
                            modifier = if (index == 0) Modifier.focusRequester(firstItemFocus) else Modifier,
                        )
                    }
                }
                SharedSettingsGroup(title = "Group 2") {
                    repeat(5) { index ->
                        SharedSettingsNavRow(
                            title = "Item ${index + 6}",
                            description = "Details ${index + 6}",
                            onClick = {},
                        )
                    }
                    SharedLanguageSettingsCard()
                }
                SharedSettingsGroup(title = "Group 3") {
                    SharedSettingsNavRow(
                        title = "Settings Last Entry",
                        description = "Final row",
                        onClick = {},
                        modifier = Modifier.testTag("settings-last"),
                    )
                }
            }
        }
        }
    }

    private fun runSettingsS1(cell: MatrixCell) {
        compose.setContent { MatrixViewport(cell) { SettingsMatrixContent() } }
        compose.waitForIdle()
        compose.onNodeWithText(cell.lang.expectedGeneral).assertExists()
        assertVerticalScrollOverflows("SettingsList/${cell.fileTag}")

        val lastRow = compose.onNodeWithTag("settings-last")
        lastRow.performScrollTo()
        compose.waitForIdle()
        lastRow.assertIsDisplayed()
        assertNoVisualOverflow(
            compose.onNodeWithText("Settings Last Entry", useUnmergedTree = true),
            "SettingsList/${cell.fileTag}",
        )
        saveScreenshot("SettingsList_${cell.fileTag}")
    }

    @Test fun s1_settingsList_en_1x_W1() = runSettingsS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_settingsList_en_1x_W2() = runSettingsS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_settingsList_en_2x_W1() = runSettingsS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_settingsList_en_2x_W2() = runSettingsS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_settingsList_zhCN_1x_W1() = runSettingsS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_settingsList_zhCN_1x_W2() = runSettingsS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_settingsList_zhCN_2x_W1() = runSettingsS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_settingsList_zhCN_2x_W2() = runSettingsS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    @Test
    fun s2_settingsList_keyboardReachesLastItemInShortestCell() {
        val firstFocus = FocusRequester()
        compose.setContent {
            MatrixViewport(shortestCell) {
                SettingsMatrixContent(firstItemFocus = firstFocus)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(shortestCell.lang.expectedGeneral).assertExists()

        compose.runOnIdle {
            inputModes.requestInputMode(InputMode.Keyboard)
            firstFocus.requestFocus()
        }
        compose.waitForIdle()

        val lastNode = compose.onNodeWithTag("settings-last")
        val stepLimit = 30 // strictly > 13 focusable items
        var reached = false
        for (step in 0 until stepLimit) {
            if (runCatching { lastNode.assertIsFocused() }.isSuccess) {
                reached = true
                break
            }
            compose.runOnIdle { focusManager.moveFocus(FocusDirection.Down) }
            compose.waitForIdle()
        }
        assertTrue("Keyboard focus did not reach settings-last within $stepLimit steps", reached)
        lastNode.assertIsFocused()
        lastNode.assertIsDisplayed()
    }

    @Test
    fun s3_settingsList_dialogCloseReturnsFocusAndKeepsScrollPosition() {
        lateinit var scrollState: ScrollState
        compose.setContent {
            MatrixViewport(shortestCell) {
                scrollState = rememberScrollState()
                SettingsMatrixContent(scrollState = scrollState)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(shortestCell.lang.expectedGeneral).assertExists()

        val langTitle = shortestCell.lang.expectedLanguageRow
        val langNode = compose.onNode(hasText(langTitle) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        langNode.performScrollTo()
        compose.waitForIdle()
        val scrollBefore = compose.runOnIdle { scrollState.value }
        assertTrue("Expected scrolled past top before opening dialog: $scrollBefore", scrollBefore > 0)

        compose.runOnIdle {
            inputModes.requestInputMode(InputMode.Keyboard)
        }
        langNode.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        langNode.assertIsFocused()

        langNode.performClick()
        compose.waitForIdle()
        compose.onNode(pane(langTitle)).assertExists()

        compose.onNodeWithText(shortestCell.lang.expectedCancel).performClick()
        compose.waitForIdle()
        compose.onNode(pane(langTitle)).assertDoesNotExist()

        langNode.assertIsFocused()
        langNode.assertIsDisplayed()
        assertEquals("List scroll position must not jump back after dialog close", scrollBefore, compose.runOnIdle { scrollState.value })
    }

    // ============================================================================================
    // Category 1 · Focusable lists: Target 2 — DeviceList (SharedDeviceList / ScrollbarLazyColumn)
    // ============================================================================================

    private fun sampleDevices(): Pair<List<BluetoothDeviceInfo>, Map<String, DeviceListItem>> {
        val saved = (1..12).map { i ->
            BluetoothDeviceInfo("AA:00:00:00:00:${i.toString(16).padStart(2, '0').uppercase()}", "Saved Camera $i", isConnected = false, isSaved = true)
        }
        val nearby = (1..4).map { i ->
            BluetoothDeviceInfo("BB:00:00:00:00:${i.toString(16).padStart(2, '0').uppercase()}", "Nearby Camera $i", isConnected = false, isSaved = false)
        }
        val items = saved.associate { d ->
            d.identifier to DeviceListItem(
                identifier = d.identifier,
                customName = null,
                isAlwaysOnEnabled = false,
                isTransmissionActive = false,
                isRemoteFeatureActive = false,
                isShutterActive = false,
            )
        }
        return (saved + nearby) to items
    }

    private fun runDeviceListS1(cell: MatrixCell) {
        val (devices, items) = sampleDevices()
        compose.setContent {
            MatrixViewport(cell) {
                GlassBackground {
                    SharedDeviceList(
                        devices = devices,
                        items = items,
                        onConnect = {},
                        onOpenInfo = {},
                        onOpenDetails = {},
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(cell.lang.expectedPaired).assertExists()
        assertTrue(
            "Expected DeviceList to overflow before scrolling in ${cell.fileTag}",
            compose.onAllNodesWithText("Nearby Camera 4").fetchSemanticsNodes().isEmpty(),
        )
        // Total items: 1 saved header + 12 saved + 1 nearby header + 4 nearby = 18 items (last index 17).
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(17)
        compose.waitForIdle()

        val lastCard = compose.onNode(hasText("Nearby Camera 4") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        lastCard.assertIsDisplayed()
        assertNoVisualOverflow(
            compose.onNodeWithText("Nearby Camera 4", useUnmergedTree = true),
            "DeviceList/${cell.fileTag}",
        )
        saveScreenshot("DeviceList_${cell.fileTag}")
    }

    @Test fun s1_deviceList_en_1x_W1() = runDeviceListS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_deviceList_en_1x_W2() = runDeviceListS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_deviceList_en_2x_W1() = runDeviceListS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_deviceList_en_2x_W2() = runDeviceListS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_deviceList_zhCN_1x_W1() = runDeviceListS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_deviceList_zhCN_1x_W2() = runDeviceListS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_deviceList_zhCN_2x_W1() = runDeviceListS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_deviceList_zhCN_2x_W2() = runDeviceListS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    @Test
    fun s2_deviceList_keyboardReachesLastItemInShortestCell() {
        val (devices, items) = sampleDevices()
        compose.setContent {
            MatrixViewport(shortestCell) {
                GlassBackground {
                    SharedDeviceList(
                        devices = devices,
                        items = items,
                        onConnect = {},
                        onOpenInfo = {},
                        onOpenDetails = {},
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(shortestCell.lang.expectedPaired).assertExists()

        val firstCard = compose.onNode(hasText("Saved Camera 1") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        firstCard.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()

        val stepLimit = 50 // strictly > 16 focusable cards (plus trailing info buttons)
        var reached = false
        for (step in 0 until stepLimit) {
            val found = compose.onAllNodesWithText("Nearby Camera 4").fetchSemanticsNodes()
            if (found.isNotEmpty()) {
                val card = compose.onNode(hasText("Nearby Camera 4") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
                if (runCatching { card.assertIsFocused() }.isSuccess) {
                    reached = true
                    break
                }
            }
            compose.runOnIdle { focusManager.moveFocus(FocusDirection.Down) }
            compose.waitForIdle()
        }
        assertTrue("Keyboard focus did not reach Nearby Camera 4 within $stepLimit steps", reached)
        val lastCard = compose.onNode(hasText("Nearby Camera 4") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        lastCard.assertIsFocused()
        lastCard.assertIsDisplayed()
    }

    @Test
    fun s3_deviceList_pairingDialogCloseReturnsFocusAndKeepsScrollPosition() {
        val (devices, items) = sampleDevices()
        lateinit var listState: LazyListState
        compose.setContent {
            MatrixViewport(shortestCell) {
                listState = rememberLazyListState()
                GlassBackground {
                    SharedDeviceList(
                        devices = devices,
                        items = items,
                        listState = listState,
                        onConnect = {},
                        onOpenInfo = {},
                        onOpenDetails = {},
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(shortestCell.lang.expectedPaired).assertExists()

        // Scroll to Nearby Camera 2 (index 15, well off first screen).
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
        compose.waitForIdle()
        val firstVisibleBefore = compose.runOnIdle { listState.firstVisibleItemIndex }
        assertTrue("Expected list scrolled past first screen: $firstVisibleBefore", firstVisibleBefore > 0)

        val nearbyCard = compose.onNode(hasText("Nearby Camera 2") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        nearbyCard.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        nearbyCard.assertIsFocused()

        nearbyCard.performClick()
        compose.waitForIdle()
        val dialogTitle = shortestCell.lang.expectedPairingTitle
        compose.onNode(pane(dialogTitle)).assertExists()

        compose.onNodeWithText(shortestCell.lang.expectedCancel).performClick()
        compose.waitForIdle()
        compose.onNode(pane(dialogTitle)).assertDoesNotExist()

        nearbyCard.assertIsFocused()
        nearbyCard.assertIsDisplayed()
        assertTrue(
            "List scroll position was pulled back after dialog close: before=$firstVisibleBefore after=${listState.firstVisibleItemIndex}",
            compose.runOnIdle { listState.firstVisibleItemIndex } > 0,
        )
    }

    // ============================================================================================
    // Category 1 · Focusable lists: Target 3 — WifiConnectFallback (NO verticalScrollbar on baseline!)
    // ============================================================================================

    @Composable
    private fun WifiConnectFallbackHost() {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val controller = remember {
            val orchestrator = CameraSessionOrchestrator(
                transport = StubBleTransport,
                locationSource = StubLocationSource,
                deviceDao = StubDeviceDao,
                scope = scope,
            )
            orchestrator.registry.upsert("CAMERA") {
                it.copy(
                    wifiRemote = WifiRemoteState(
                        phase = WifiRemotePhase.AwaitingManualNetwork,
                        purpose = WifiSessionPurpose.RemoteControl,
                        manualNetwork = CameraWifiCredentials("DIRECT-SONY-TEST", "12345678", null),
                    ),
                )
            }
            createAndroidWifiRemoteController(context, scope, orchestrator)
        }
        WifiRemoteControlScreen(
            identifier = "CAMERA",
            controller = controller,
            onConnect = {},
            onWifiSettings = {},
            onClose = {},
        )
    }

    private fun openFallbackFromOverlay(cell: MatrixCell) {
        compose.setContent { MatrixViewport(cell) { WifiConnectFallbackHost() } }
        compose.waitForIdle()
        compose.onNodeWithText(
            if (cell.lang == MatrixLang.EN) "Disconnect" else "断开连接",
        ).assertExists()
    }

    private fun runWifiFallbackS1(cell: MatrixCell) {
        openFallbackFromOverlay(cell)
        assertVerticalScrollOverflows("WifiConnectFallback/${cell.fileTag}")

        val lastButton = compose.onNode(
            hasText(cell.lang.expectedJoinContinue) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick),
        )
        lastButton.performScrollTo()
        compose.waitForIdle()
        lastButton.assertIsDisplayed()
        assertNoVisualOverflow(
            compose.onNodeWithText(cell.lang.expectedJoinContinue, useUnmergedTree = true),
            "WifiConnectFallback/${cell.fileTag}",
        )
        saveScreenshot("WifiConnectFallback_${cell.fileTag}")
    }

    @Test fun s1_wifiConnectFallback_en_1x_W1() = runWifiFallbackS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_wifiConnectFallback_en_1x_W2() = runWifiFallbackS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_wifiConnectFallback_en_2x_W1() = runWifiFallbackS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_wifiConnectFallback_en_2x_W2() = runWifiFallbackS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_wifiConnectFallback_zhCN_1x_W1() = runWifiFallbackS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_wifiConnectFallback_zhCN_1x_W2() = runWifiFallbackS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_wifiConnectFallback_zhCN_2x_W1() = runWifiFallbackS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_wifiConnectFallback_zhCN_2x_W2() = runWifiFallbackS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    @Test
    fun s2_wifiConnectFallback_keyboardReachesLastButtonInShortestCell() {
        openFallbackFromOverlay(shortestCell)
        val firstAction = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).onFirst()
        compose.runOnIdle { inputModes.requestInputMode(InputMode.Keyboard) }
        firstAction.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()

        val lastButton = compose.onNode(
            hasText(shortestCell.lang.expectedJoinContinue) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick),
        )
        val stepLimit = 30 // strictly > ~12 focusable elements
        var reached = false
        for (step in 0 until stepLimit) {
            if (runCatching { lastButton.assertIsFocused() }.isSuccess) {
                reached = true
                break
            }
            compose.runOnIdle { focusManager.moveFocus(FocusDirection.Down) }
            compose.waitForIdle()
        }
        assertTrue("Keyboard focus did not reach Continue button within $stepLimit steps", reached)
        lastButton.assertIsFocused()
        lastButton.assertIsDisplayed()
    }

    // ============================================================================================
    // Category 2 · Read-only articles: Target 4 — PrivacyArticle (PrivacyScreen, HAS scrollbar)
    // ============================================================================================

    private fun runPrivacyS1(cell: MatrixCell) {
        compose.setContent { MatrixViewport(cell) { PrivacyScreen(onBackClick = {}) } }
        compose.waitForIdle()
        compose.onNodeWithText(cell.lang.expectedPrivacy).assertExists()
        assertVerticalScrollOverflows("PrivacyArticle/${cell.fileTag}")

        val lastLinkText = compose.onNodeWithText(
            if (cell.lang == MatrixLang.EN) "Read the full privacy policy" else "查看完整隐私政策",
            substring = true,
            useUnmergedTree = true,
        )
        lastLinkText.performScrollTo()
        compose.waitForIdle()
        lastLinkText.assertIsDisplayed()
        assertNoVisualOverflow(lastLinkText, "PrivacyArticle/${cell.fileTag}")
        saveScreenshot("PrivacyArticle_${cell.fileTag}")
    }

    @Test fun s1_privacyArticle_en_1x_W1() = runPrivacyS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_privacyArticle_en_1x_W2() = runPrivacyS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_privacyArticle_en_2x_W1() = runPrivacyS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_privacyArticle_en_2x_W2() = runPrivacyS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_privacyArticle_zhCN_1x_W1() = runPrivacyS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_privacyArticle_zhCN_1x_W2() = runPrivacyS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_privacyArticle_zhCN_2x_W1() = runPrivacyS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_privacyArticle_zhCN_2x_W2() = runPrivacyS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    // ============================================================================================
    // Category 2 · Read-only articles: Target 5 — PermissionArticle (NO verticalScrollbar on baseline!)
    // ============================================================================================

    @Composable
    private fun PermissionMatrixContent() {
        SharedLocationPermissionContent(
            foregroundGranted = true,
            backgroundGranted = false,
            denied = true,
            revokedDescriptions = listOf("Fine location", "Background location", "Bluetooth scan", "Bluetooth connect"),
            onGrantForeground = {},
            onGrantBackground = {},
            onOpenAppSettings = {},
            onContinueAnyway = {},
            rationale = {
                repeat(8) { idx ->
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text(
                            text = "Permission rationale paragraph $idx: background location allows continuous geotagging.",
                            style = AlphaType.Body,
                            color = AlphaTheme.colors.textSecondary,
                            modifier = Modifier.testTag("perm-para-$idx"),
                        )
                    }
                }
            },
        )
    }

    private fun runPermissionS1(cell: MatrixCell) {
        runScrollableTextS1(
            targetName = "PermissionArticle",
            cell = cell,
            langCheck = { compose.onNodeWithText(cell.lang.expectedPermissionTitle).assertExists() },
            lastItemTag = "perm-para-7",
            lastItemTextTag = "perm-para-7",
        ) { PermissionMatrixContent() }
    }

    @Test fun s1_permissionArticle_en_1x_W1() = runPermissionS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_permissionArticle_en_1x_W2() = runPermissionS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_permissionArticle_en_2x_W1() = runPermissionS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_permissionArticle_en_2x_W2() = runPermissionS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_permissionArticle_zhCN_1x_W1() = runPermissionS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_permissionArticle_zhCN_1x_W2() = runPermissionS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_permissionArticle_zhCN_2x_W1() = runPermissionS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_permissionArticle_zhCN_2x_W2() = runPermissionS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    // ============================================================================================
    // Category 3 · High panels with nested scrolling: Target 6 — CapsuleDialog (NO scrollbar on baseline!)
    // ============================================================================================

    @Composable
    private fun CapsuleDialogMatrixContent() {
        GlassBackground {
            CapsuleDialog(
                onDismissRequest = {},
                title = stringResource(Res.string.language_selection),
                confirm = DialogAction(stringResource(Res.string.continue_button), onClick = {}),
                dismiss = DialogAction(stringResource(Res.string.cancel_button), onClick = {}),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(16) { idx ->
                        Text(
                            text = "Dialog paragraph $idx: detailed explanation of camera synchronization.",
                            style = AlphaType.Body,
                            color = AlphaTheme.colors.textSecondary,
                            modifier = Modifier.testTag("dialog-para-$idx"),
                        )
                    }
                }
            }
        }
    }

    private fun runCapsuleDialogS1(cell: MatrixCell) {
        runScrollableTextS1(
            targetName = "CapsuleDialogPanel",
            cell = cell,
            langCheck = { compose.onNodeWithText(cell.lang.expectedCancel).assertExists() },
            lastItemTag = "dialog-para-15",
            lastItemTextTag = "dialog-para-15",
        ) { CapsuleDialogMatrixContent() }
    }

    @Test fun s1_capsuleDialog_en_1x_W1() = runCapsuleDialogS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_capsuleDialog_en_1x_W2() = runCapsuleDialogS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_capsuleDialog_en_2x_W1() = runCapsuleDialogS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_capsuleDialog_en_2x_W2() = runCapsuleDialogS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_capsuleDialog_zhCN_1x_W1() = runCapsuleDialogS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_capsuleDialog_zhCN_1x_W2() = runCapsuleDialogS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_capsuleDialog_zhCN_2x_W1() = runCapsuleDialogS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_capsuleDialog_zhCN_2x_W2() = runCapsuleDialogS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    // ============================================================================================
    // Category 3 · High panels with nested scrolling: Target 7 — GlassBottomSheet (opaque=false, NO scrollbar)
    // ============================================================================================

    @Composable
    private fun GlassBottomSheetMatrixContent() {
        GlassBackground {
            GlassBottomSheet(
                visible = true,
                onDismissRequest = {},
                title = stringResource(Res.string.settings),
                opaque = false,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(Res.string.cancel_button),
                        style = AlphaType.Heading,
                        color = AlphaTheme.colors.textPrimary,
                    )
                    repeat(16) { idx ->
                        Text(
                            text = "Sheet item $idx: camera configuration detail line.",
                            style = AlphaType.Body,
                            color = AlphaTheme.colors.textSecondary,
                            modifier = Modifier.testTag("sheet-item-$idx"),
                        )
                    }
                }
            }
        }
    }

    private fun runGlassBottomSheetS1(cell: MatrixCell) {
        runScrollableTextS1(
            targetName = "GlassBottomSheetPanel",
            cell = cell,
            langCheck = { compose.onNodeWithText(cell.lang.expectedCancel).assertExists() },
            lastItemTag = "sheet-item-15",
            lastItemTextTag = "sheet-item-15",
        ) { GlassBottomSheetMatrixContent() }
    }

    @Test fun s1_glassBottomSheet_en_1x_W1() = runGlassBottomSheetS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_glassBottomSheet_en_1x_W2() = runGlassBottomSheetS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_glassBottomSheet_en_2x_W1() = runGlassBottomSheetS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_glassBottomSheet_en_2x_W2() = runGlassBottomSheetS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_glassBottomSheet_zhCN_1x_W1() = runGlassBottomSheetS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_glassBottomSheet_zhCN_1x_W2() = runGlassBottomSheetS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_glassBottomSheet_zhCN_2x_W1() = runGlassBottomSheetS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_glassBottomSheet_zhCN_2x_W2() = runGlassBottomSheetS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    // ============================================================================================
    // Category 3 · High panels with nested scrolling: Target 8 — GlassMenu (GlassPopover, NO scrollbar)
    // ============================================================================================

    @Composable
    private fun GlassMenuMatrixContent() {
        GlassBackground {
            val anchor = rememberGlassAnchor()
            val cancelLabel = stringResource(Res.string.cancel_button)
            Box(Modifier.fillMaxSize().padding(16.dp)) {
                CapsuleButton(
                    text = "Open menu",
                    onClick = {},
                    modifier = Modifier.glassAnchor(anchor),
                )
                GlassMenu(
                    expanded = true,
                    onDismissRequest = {},
                    anchor = anchor,
                    items = listOf(GlassMenuItem(label = cancelLabel, onClick = {}, selected = true)) +
                        (1..15).map { idx ->
                            GlassMenuItem(
                                label = "Menu option $idx",
                                onClick = {},
                                selected = false,
                            )
                        },
                    paneTitle = "Menu options",
                )
            }
        }
    }

    private fun runGlassMenuS1(cell: MatrixCell) {
        compose.setContent { MatrixViewport(cell) { GlassMenuMatrixContent() } }
        compose.waitForIdle()
        compose.onNodeWithText(cell.lang.expectedCancel).assertExists()
        assertVerticalScrollOverflows("GlassMenuPanel/${cell.fileTag}")

        val lastItem = compose.onNodeWithText("Menu option 15", useUnmergedTree = true)
        lastItem.performScrollTo()
        compose.waitForIdle()
        lastItem.assertIsDisplayed()
        assertNoVisualOverflow(lastItem, "GlassMenuPanel/${cell.fileTag}")
        saveScreenshot("GlassMenuPanel_${cell.fileTag}")
    }

    @Test fun s1_glassMenu_en_1x_W1() = runGlassMenuS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W1))
    @Test fun s1_glassMenu_en_1x_W2() = runGlassMenuS1(MatrixCell(MatrixLang.EN, 1f, MatrixWindow.W2))
    @Test fun s1_glassMenu_en_2x_W1() = runGlassMenuS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W1))
    @Test fun s1_glassMenu_en_2x_W2() = runGlassMenuS1(MatrixCell(MatrixLang.EN, 2f, MatrixWindow.W2))
    @Test fun s1_glassMenu_zhCN_1x_W1() = runGlassMenuS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W1))
    @Test fun s1_glassMenu_zhCN_1x_W2() = runGlassMenuS1(MatrixCell(MatrixLang.ZH_CN, 1f, MatrixWindow.W2))
    @Test fun s1_glassMenu_zhCN_2x_W1() = runGlassMenuS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W1))
    @Test fun s1_glassMenu_zhCN_2x_W2() = runGlassMenuS1(MatrixCell(MatrixLang.ZH_CN, 2f, MatrixWindow.W2))

    // ============================================================================================
    // Additional shortest-cell (zh-CN 2x W2) checks on remaining non-scrollbar verticalScroll sites
    // ============================================================================================

    @Test
    fun probe_welcomeScreen_zhCN_2x_W2() {
        compose.setContent {
            MatrixViewport(shortestCell) {
                SharedWelcomeScreen(onGetStarted = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("下一步").assertExists()
        assertVerticalScrollOverflows("WelcomeScreen/${shortestCell.fileTag}")
        val body = compose.onNodeWithText("AlphaGPS 通过蓝牙将手机的位置信息发送到你的索尼相机", substring = true, useUnmergedTree = true)
        body.performScrollTo()
        compose.waitForIdle()
        body.assertIsDisplayed()
        assertNoVisualOverflow(body, "WelcomeScreen/${shortestCell.fileTag}")
        saveScreenshot("WelcomeScreen_${shortestCell.fileTag}")
    }

    @Test
    fun probe_remoteChooser_zhCN_2x_W2() {
        compose.setContent {
            MatrixViewport(shortestCell) {
                RemoteControlChooserScreen(
                    bluetoothReady = true,
                    onBle = {},
                    onWifi = {},
                    onBack = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("遥控拍摄").assertExists()
        assertVerticalScrollOverflows("RemoteChooser/${shortestCell.fileTag}")
        val lastBtn = compose.onNodeWithText("启动 Wi-Fi 取景", substring = true, useUnmergedTree = true)
        lastBtn.performScrollTo()
        compose.waitForIdle()
        lastBtn.assertIsDisplayed()
        assertNoVisualOverflow(lastBtn, "RemoteChooser/${shortestCell.fileTag}")
        saveScreenshot("RemoteChooser_${shortestCell.fileTag}")
    }

    @Test
    fun probe_bleShutter_zhCN_2x_W2() {
        val controls = object : BleShutterControls {
            override val states = MutableStateFlow(
                mapOf(
                    "CAMERA" to BleShutterState(
                        phase = BleShutterPhase.Failed,
                        failureReason = BleShutterFailureReason.CommandRejected,
                    ),
                ),
            )
            override fun acquire(identifier: String) = true
            override fun trigger(identifier: String) = true
            override fun releaseAsync(identifier: String) = Unit
        }
        compose.setContent {
            MatrixViewport(shortestCell) {
                BleShutterScreen(
                    identifier = "CAMERA",
                    deviceName = "ILCE-7M4",
                    isCustomName = false,
                    controls = controls,
                    live = null,
                    onClose = {},
                    onLeft = {},
                    onOpenGuide = {},
                    onSwitchToWifi = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("继续").performClick()
        compose.waitForIdle()
        assertVerticalScrollOverflows("BleShutter/${shortestCell.fileTag}")
        val lastBtn = compose.onNodeWithText("切换到 Wi-Fi 取景", substring = true, useUnmergedTree = true)
        lastBtn.performScrollTo()
        compose.waitForIdle()
        lastBtn.assertIsDisplayed()
        assertNoVisualOverflow(lastBtn, "BleShutter/${shortestCell.fileTag}")
        saveScreenshot("BleShutter_${shortestCell.fileTag}")
    }

    @Test
    fun probe_remoteCaptureControls_zhCN_2x_W2() {
        compose.setContent {
            MatrixViewport(shortestCell) {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val controller = remember {
                    val orchestrator = CameraSessionOrchestrator(
                        transport = StubBleTransport,
                        locationSource = StubLocationSource,
                        deviceDao = StubDeviceDao,
                        scope = scope,
                    )
                    orchestrator.registry.upsert("CAMERA") {
                        it.copy(
                            wifiRemote = WifiRemoteState(
                                phase = WifiRemotePhase.Ready,
                                purpose = WifiSessionPurpose.RemoteControl,
                                cameraName = "ILCE-7M4",
                                canCaptureStill = true,
                                canFocus = true,
                                canRecordMovie = true,
                                supportsLiveView = true,
                                capture = WifiCaptureStatus.Uncertain,
                            ),
                        )
                    }
                    createAndroidWifiRemoteController(context, scope, orchestrator)
                }
                WifiRemoteControlScreen(
                    identifier = "CAMERA",
                    controller = controller,
                    onConnect = {},
                    onWifiSettings = {},
                    onClose = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("AF").assertExists()
        saveScreenshot("RemoteCaptureControls_${shortestCell.fileTag}")
        val focusBtn = compose.onNodeWithText("AF", useUnmergedTree = true)
        focusBtn.performScrollTo()
        compose.waitForIdle()
        focusBtn.assertIsDisplayed()
        assertNoVisualOverflow(focusBtn, "RemoteCaptureControls/${shortestCell.fileTag}")
    }
}

private object StubBleTransport : BlePeripheralTransport {
    override val events: Flow<BleTransportEvent> = emptyFlow()
    override fun isConnected(identifier: String) = false
    override fun hasCharacteristic(identifier: String, characteristicUuid: String) = false
    override fun supportsWriteWithResponse(identifier: String, characteristicUuid: String) = false
    override suspend fun initiateOperation(
        identifier: String,
        operation: BleOperation,
        token: BleOperationToken,
        canRetry: () -> Boolean,
    ) = false
    override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) = Unit
}

private object StubLocationSource : LocationSource {
    override val locations: Flow<GeoLocation> = emptyFlow()
    override fun start() = false
    override fun stop() = Unit
    override fun hasPreciseAuthorization() = true
}

private object StubDeviceDao : CameraDeviceDAO {
    override suspend fun getAllCameraDevices(): List<CameraDevice> = emptyList()
    override fun observeAllDevices(): Flow<List<CameraDevice>> = MutableStateFlow(emptyList())
    override suspend fun insertDevice(device: CameraDevice) = Unit
    override suspend fun setDeviceName(deviceId: String, name: String, isCustom: Boolean) = Unit
    override suspend fun getDeviceName(address: String): String? = null
    override suspend fun deleteDevice(device: CameraDevice) = Unit
    override suspend fun findDevice(address: String): CameraDevice? = null
    override suspend fun setDeviceInfo(mac: String, model: String?, firmware: String?, readAtMillis: Long) = 0
    override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) = Unit
    override suspend fun enablePlaceholder(deviceId: String, placeholderName: String, expectedVersion: Long, owner: String) = 0
    override suspend fun withdrawPlaceholder(deviceId: String, expectedVersion: Long, owner: String) = 0
    override suspend fun clearDisabledPlaceholder(deviceId: String, owner: String) = 0
    override suspend fun isDeviceAlwaysOnEnabled(address: String) = false
    override suspend fun setAlwaysOnEnabled(deviceId: String, enabled: Boolean) = Unit
    override suspend fun isDeviceEnabled(address: String) = false
    override suspend fun getAlwaysOnEnabledDeviceCount() = 0
    override suspend fun getKeepActiveDeviceCount() = 0
    override suspend fun getEnabledDeviceCount() = 0
    override suspend fun setRemoteControlEnabled(deviceId: String, enabled: Boolean) = 0
    override suspend fun isRemoteControlEnabled(address: String) = false
}
