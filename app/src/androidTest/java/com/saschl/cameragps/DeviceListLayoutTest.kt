package com.saschl.cameragps

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.add_camera
import cameragps.sharednew.generated.resources.device_list_need_help
import cameragps.sharednew.generated.resources.guide_open_button
import cameragps.sharednew.generated.resources.location_linking_disabled_by_camera
import com.sasch.cameragps.sharednew.bluetooth.BluetoothDeviceInfo
import com.sasch.cameragps.sharednew.ui.devicelist.AddCameraButton
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListItem
import com.sasch.cameragps.sharednew.ui.devicelist.DeviceListLayout
import com.sasch.cameragps.sharednew.ui.devicelist.EmptyStateCard
import com.sasch.cameragps.sharednew.ui.devicelist.SharedDeviceList
import org.jetbrains.compose.resources.stringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DeviceListLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyListKeepsAddCameraAndHelpAvailable() {
        var additions = 0
        var helpRequests = 0
        lateinit var addLabel: String
        lateinit var helpLabel: String
        compose.setContent {
            MaterialTheme {
                addLabel = stringResource(Res.string.add_camera)
                helpLabel = stringResource(Res.string.device_list_need_help)
                DeviceListLayout(
                    onNeedHelp = { helpRequests++ },
                    header = { AddCameraButton { additions++ } },
                ) {
                    EmptyStateCard(title = "No cameras", message = "Pair a camera to begin.")
                }
            }
        }

        compose.onNodeWithText("No cameras").assertIsDisplayed()
        compose.onNodeWithText(addLabel).assertIsDisplayed().performClick()
        compose.onNodeWithText(helpLabel).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, additions)
            assertEquals(1, helpRequests)
        }
    }

    @Test
    fun largeTextAndLongListKeepFooterVisibleAndLastCameraReachable() {
        lateinit var helpLabel: String
        val devices = (1..30).map {
            BluetoothDeviceInfo("CAMERA-$it", "Camera $it", isConnected = false, isSaved = true)
        }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(
                    density.density,
                    fontScale = 2f
                )
            ) {
                MaterialTheme {
                    helpLabel = stringResource(Res.string.device_list_need_help)
                    DeviceListLayout(
                        onNeedHelp = {},
                        header = { AddCameraButton {} },
                    ) {
                        SharedDeviceList(
                            devices = devices,
                            items = emptyMap(),
                            onConnect = {},
                            onOpenInfo = {},
                            onOpenDetails = {},
                            onOpenTroubleshooting = {},
                        )
                    }
                }
            }
        }

        compose.onNodeWithText(helpLabel).assertIsDisplayed()
        // One section header followed by 30 saved cameras.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(30)
        compose.onNodeWithText("Camera 30").assertIsDisplayed()
        compose.onNodeWithText(helpLabel).assertIsDisplayed()
    }

    @Test
    fun savedCameraOpensDetailsWithoutConnecting() {
        val device = BluetoothDeviceInfo("CAMERA", "My Sony", isConnected = true, isSaved = true)
        var details: BluetoothDeviceInfo? = null
        var connections = 0
        compose.setContent {
            MaterialTheme {
                DeviceListLayout(onNeedHelp = {}) {
                    SharedDeviceList(
                        devices = listOf(device),
                        items = mapOf(
                            device.identifier to DeviceListItem(
                                identifier = device.identifier,
                                customName = null,
                                isAlwaysOnEnabled = true,
                                isTransmissionActive = true,
                                isRemoteFeatureActive = true,
                                isShutterActive = false,
                            )
                        ),
                        onConnect = { connections++ },
                        onOpenInfo = {},
                        onOpenDetails = { details = it },
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }

        compose.onNodeWithText(device.name).performClick()
        compose.runOnIdle {
            assertEquals(device, details)
            assertEquals(0, connections)
        }
    }

    @Test
    fun footerOpensTroubleshootingOnce() {
        var helpRequests = 0
        lateinit var helpLabel: String
        compose.setContent {
            MaterialTheme {
                helpLabel = stringResource(Res.string.device_list_need_help)
                DeviceListLayout(onNeedHelp = { helpRequests++ }, header = { AddCameraButton {} }) {
                    SharedDeviceList(
                        devices = emptyList(),
                        items = emptyMap(),
                        onConnect = {},
                        onOpenInfo = {},
                        onOpenDetails = {},
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }
        // The footer is a plain capsule button: a full touch target, not a text link.
        val footer = compose.onNodeWithText(helpLabel).assertHasClickAction().fetchSemanticsNode().boundsInRoot
        assertTrue("footer $footer", footer.height >= 48f && footer.width >= 48f)
        compose.onNodeWithText(helpLabel).performClick()
        compose.runOnIdle { assertEquals(1, helpRequests) }
    }

    @Test
    fun theWholeCardOpensThePageWithoutConnecting() {
        val device = BluetoothDeviceInfo("CAMERA", "My Sony", isConnected = true, isSaved = true)
        var details: BluetoothDeviceInfo? = null
        var connections = 0
        compose.setContent {
            MaterialTheme {
                DeviceListLayout(onNeedHelp = {}) {
                    SharedDeviceList(
                        devices = listOf(device),
                        items = mapOf(
                            device.identifier to DeviceListItem(
                                identifier = device.identifier,
                                customName = null,
                                isAlwaysOnEnabled = true,
                                isTransmissionActive = true,
                                isRemoteFeatureActive = false,
                                isShutterActive = false,
                            )
                        ),
                        onConnect = { connections++ },
                        onOpenInfo = {},
                        onOpenDetails = { details = it },
                        onOpenTroubleshooting = {},
                    )
                }
            }
        }
        // The status line under the name is part of the card, not a control of its own.
        compose.onNodeWithText("Sending location").performClick()
        compose.runOnIdle {
            assertEquals(device, details)
            assertEquals(0, connections)
        }
    }

    @Test
    fun cameraLocationWarningOffersHelpWithoutOpeningDetailsAndClearsWhenResolved() {
        val device = BluetoothDeviceInfo("CAMERA", "My Sony", isConnected = true, isSaved = true)
        val locationDisabled = mutableStateOf(true)
        var helpRequests = 0
        var detailsRequests = 0
        lateinit var helpLabel: String
        lateinit var warning: String
        compose.setContent {
            MaterialTheme {
                helpLabel = stringResource(Res.string.guide_open_button)
                warning = stringResource(Res.string.location_linking_disabled_by_camera)
                DeviceListLayout(onNeedHelp = {}) {
                    SharedDeviceList(
                        devices = listOf(device),
                        items = mapOf(
                            device.identifier to DeviceListItem(
                                identifier = device.identifier,
                                customName = null,
                                isAlwaysOnEnabled = true,
                                isTransmissionActive = false,
                                isRemoteFeatureActive = false,
                                isShutterActive = false,
                                locationDisabledByCamera = locationDisabled.value,
                            )
                        ),
                        onConnect = {},
                        onOpenInfo = {},
                        onOpenDetails = { detailsRequests++ },
                        onOpenTroubleshooting = { helpRequests++ },
                    )
                }
            }
        }

        compose.onNodeWithText(warning).assertIsDisplayed()
        compose.onNodeWithText(helpLabel).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, helpRequests)
            assertEquals(0, detailsRequests)
            locationDisabled.value = false
        }
        compose.onNodeWithText(warning).assertDoesNotExist()
        compose.onNodeWithText(helpLabel).assertDoesNotExist()
        compose.onNodeWithText(device.name).performClick()
        compose.runOnIdle { assertEquals(1, detailsRequests) }
    }
}
