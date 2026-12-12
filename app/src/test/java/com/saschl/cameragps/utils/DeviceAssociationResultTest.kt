package com.saschl.cameragps.utils

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.companion.AssociatedDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.net.MacAddress
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.AssociationResult
import com.saschl.cameragps.service.DisassociateFailureReason
import com.saschl.cameragps.service.DisassociateResult
import com.saschl.cameragps.service.DisassociateStage
import com.saschl.cameragps.service.HostAppRig
import com.saschl.cameragps.service.UNKNOWN_DEVICE_VALUE
import com.saschl.cameragps.service.isUsableDeviceAddress
import com.saschl.cameragps.service.normalizeUsableAddress
import com.saschl.cameragps.ui.device.ScanIssue
import com.saschl.cameragps.ui.device.handleAssociationOkResult
import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import com.saschl.cameragps.ui.pairing.PairingManager
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import com.saschl.cameragps.ui.pairing.PairingView
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowBluetoothDevice
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector

/**
 * Verifies association result parsing ([DeviceAssociationUtils.parseAssociationResult]),
 * `RESULT_OK` handling ([handleAssociationOkResult]),
 * and handoff to [PairingManager] when Bluetooth permission is missing.
 *
 * Runs offline on SDK 35 with explicit `sdkInt` injection and test-local shadows so API < 33
 * (`BluetoothDevice`, `ScanResult`), empty/malformed extras, and API 33+ (`AssociationInfo`)
 * branches are all exercised without requiring older Robolectric framework jars.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = CameraGpsApplication::class,
    shadows = [ControllableShadowBluetoothDevice::class, ControllableShadowAssociationInfo::class],
)
class DeviceAssociationResultTest {

    private lateinit var rig: HostAppRig
    private var page: ActivityController<ComponentActivity>? = null

    private val adapter: BluetoothAdapter
        get() = requireNotNull(BluetoothAdapter.getDefaultAdapter())

    @Before
    fun setUp() {
        ControllableShadowBluetoothDevice.reset()
        ControllableShadowAssociationInfo.reset()
        rig = HostAppRig()
        rig.grant(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(adapter).setEnabled(true)
    }

    @After
    fun tearDown() {
        ControllableShadowBluetoothDevice.reset()
        ControllableShadowAssociationInfo.reset()
        AutoCloseable { if (::rig.isInitialized) rig.close() }.use {
            page?.close()
            page = null
        }
    }

    // -------------------------------------------------------------------------
    // Category 1: API < 33 — BluetoothDevice
    // -------------------------------------------------------------------------

    @Test
    fun apiBelow33BluetoothDeviceNormalizesAddressAndKeepsName() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
        ControllableShadowBluetoothDevice.addressOverride = CAMERA_LOWER

        val intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, device)
        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = intent,
            adapter = adapter,
            hasBluetoothConnectPermission = true,
            sdkInt = Build.VERSION_CODES.S_V2,
        )

        val associated = parsed as AssociationResult.Associated
        assertEquals(-1, associated.device.id)
        assertEquals(CAMERA_UPPER, associated.device.address)
        assertEquals("ILCE-7M4", associated.device.name)
        assertEquals("ILCE-7M4", associated.device.bluetoothName)
        assertSame(device, associated.device.device)
    }

    @Test
    fun apiBelow33BluetoothDeviceNameSecurityExceptionPreservesIdentityAndFallback() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
        ControllableShadowBluetoothDevice.addressOverride = CAMERA_LOWER
        ControllableShadowBluetoothDevice.throwOnName = true

        val intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, device)
        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = intent,
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.S,
        )

        val associated = parsed as AssociationResult.Associated
        assertEquals(-1, associated.device.id)
        assertEquals(CAMERA_UPPER, associated.device.address)
        assertEquals(UNKNOWN_DEVICE_VALUE, associated.device.name)
        assertNull(associated.device.bluetoothName)
        assertSame(device, associated.device.device)

        val paired = mutableListOf<AssociatedDeviceCompat>()
        val disassociated = mutableListOf<AssociatedDeviceCompat>()
        val issue = handleAssociationOkResult(
            result = parsed,
            associatedDevices = emptyList(),
            sdkInt = Build.VERSION_CODES.S,
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
            onPairingRequested = { paired += it },
        )

        assertEquals(ScanIssue.None, issue)
        assertEquals(listOf(associated.device), paired)
        assertTrue(disassociated.isEmpty())
    }

    @Test
    fun apiBelow33BluetoothDeviceAddressSecurityExceptionReturnsPermissionMissingWithoutPairingOrDisassociate() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
        ControllableShadowBluetoothDevice.throwOnAddress = true

        val intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, device)
        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = intent,
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.S_V2,
        )

        assertEquals(AssociationResult.PermissionMissing, parsed)

        val paired = mutableListOf<AssociatedDeviceCompat>()
        val disassociated = mutableListOf<AssociatedDeviceCompat>()
        val issue = handleAssociationOkResult(
            result = parsed,
            associatedDevices = listOf(existingCamera(UNKNOWN_DEVICE_VALUE)),
            sdkInt = Build.VERSION_CODES.S_V2,
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
            onPairingRequested = { paired += it },
        )

        assertEquals(ScanIssue.PermissionMissing, issue)
        assertTrue(paired.isEmpty())
        assertTrue(disassociated.isEmpty())
    }

    @Test
    fun apiBelow33BluetoothDeviceUnusableAddressesReturnUnreadableIdentity() {
        val unusableAddresses = listOf(null, "", "   ", "N/A", "n/a", " N/A ")
        for (rawAddress in unusableAddresses) {
            ControllableShadowBluetoothDevice.reset()
            val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
            ControllableShadowBluetoothDevice.useExplicitAddressOverride = true
            ControllableShadowBluetoothDevice.addressOverride = rawAddress

            val intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, device)
            val parsed = DeviceAssociationUtils.parseAssociationResult(
                intent = intent,
                adapter = adapter,
                hasBluetoothConnectPermission = true,
                sdkInt = Build.VERSION_CODES.S_V2,
            )

            assertEquals("rawAddress=$rawAddress", AssociationResult.UnreadableIdentity, parsed)

            val paired = mutableListOf<AssociatedDeviceCompat>()
            val disassociated = mutableListOf<AssociatedDeviceCompat>()
            val issue = handleAssociationOkResult(
                result = parsed,
                associatedDevices = listOf(existingCamera(UNKNOWN_DEVICE_VALUE)),
                sdkInt = Build.VERSION_CODES.S_V2,
                duplicateAssociatedText = DUPLICATE_33,
                duplicateRemovedText = DUPLICATE_PRE_33,
                unreadableResultText = INTERNAL_ERROR,
                onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
                onPairingRequested = { paired += it },
            )

            assertEquals("rawAddress=$rawAddress", ScanIssue.Internal(INTERNAL_ERROR), issue)
            assertTrue("rawAddress=$rawAddress must never pair", paired.isEmpty())
            assertTrue("rawAddress=$rawAddress must never disassociate", disassociated.isEmpty())
        }
    }

    // -------------------------------------------------------------------------
    // Category 2: API < 33 — BLE ScanResult
    // -------------------------------------------------------------------------

    @Test
    fun apiBelow33ScanResultNormalizesAddressAndUsesDeviceOrAdvertisedName() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7CR")
        ControllableShadowBluetoothDevice.addressOverride = CAMERA_LOWER
        val scanResult = scanResultFor(device, scanRecord = scanRecordWithName("Advertised-7CR"))

        val intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, scanResult)
        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = intent,
            adapter = adapter,
            hasBluetoothConnectPermission = true,
            sdkInt = Build.VERSION_CODES.S_V2,
        )

        val associated = parsed as AssociationResult.Associated
        assertEquals(-1, associated.device.id)
        assertEquals(CAMERA_UPPER, associated.device.address)
        assertEquals("ILCE-7CR", associated.device.name)
        assertEquals("ILCE-7CR", associated.device.bluetoothName)
        assertSame(device, associated.device.device)
    }

    @Test
    fun apiBelow33ScanResultNameSecurityExceptionFallsBackToAdvertisedNameOrPlaceholder() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7CR")
        ControllableShadowBluetoothDevice.throwOnName = true

        // With advertised name in ScanRecord: keeps advertised display name without touching BT name.
        val withAdvertised = Intent().putExtra(
            CompanionDeviceManager.EXTRA_DEVICE,
            scanResultFor(device, scanRecord = scanRecordWithName("ILCE-7CR")),
        )
        val parsedAdvertised = DeviceAssociationUtils.parseAssociationResult(
            intent = withAdvertised,
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.S_V2,
        ) as AssociationResult.Associated
        assertEquals(CAMERA_UPPER, parsedAdvertised.device.address)
        assertEquals("ILCE-7CR", parsedAdvertised.device.name)
        assertNull(parsedAdvertised.device.bluetoothName)
        assertSame(device, parsedAdvertised.device.device)

        // Without ScanRecord name: falls back to "N/A" while preserving real identity.
        val withoutAdvertised = Intent().putExtra(
            CompanionDeviceManager.EXTRA_DEVICE,
            scanResultFor(device, scanRecord = null),
        )
        val parsedFallback = DeviceAssociationUtils.parseAssociationResult(
            intent = withoutAdvertised,
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.S_V2,
        ) as AssociationResult.Associated
        assertEquals(-1, parsedFallback.device.id)
        assertEquals(CAMERA_UPPER, parsedFallback.device.address)
        assertEquals(UNKNOWN_DEVICE_VALUE, parsedFallback.device.name)
        assertNull(parsedFallback.device.bluetoothName)
        assertSame(device, parsedFallback.device.device)
    }

    @Test
    fun apiBelow33ScanResultAddressSecurityExceptionAndPlaceholderNeverReachPairingOrDisassociate() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7CR")
        val scanResult = scanResultFor(device, scanRecord = null)
        val intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, scanResult)

        // Address read throws SecurityException.
        ControllableShadowBluetoothDevice.throwOnAddress = true
        val denied = DeviceAssociationUtils.parseAssociationResult(
            intent = intent,
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.S_V2,
        )
        assertEquals(AssociationResult.PermissionMissing, denied)

        // Address returns placeholder "N/A".
        ControllableShadowBluetoothDevice.reset()
        ControllableShadowBluetoothDevice.useExplicitAddressOverride = true
        ControllableShadowBluetoothDevice.addressOverride = UNKNOWN_DEVICE_VALUE
        val placeholder = DeviceAssociationUtils.parseAssociationResult(
            intent = intent,
            adapter = adapter,
            hasBluetoothConnectPermission = true,
            sdkInt = Build.VERSION_CODES.S_V2,
        )
        assertEquals(AssociationResult.UnreadableIdentity, placeholder)

        val paired = mutableListOf<AssociatedDeviceCompat>()
        val disassociated = mutableListOf<AssociatedDeviceCompat>()
        assertEquals(
            ScanIssue.PermissionMissing,
            handleAssociationOkResult(
                result = denied,
                associatedDevices = listOf(existingCamera(UNKNOWN_DEVICE_VALUE)),
                sdkInt = Build.VERSION_CODES.S_V2,
                duplicateAssociatedText = DUPLICATE_33,
                duplicateRemovedText = DUPLICATE_PRE_33,
                unreadableResultText = INTERNAL_ERROR,
                onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
                onPairingRequested = { paired += it },
            ),
        )
        assertEquals(
            ScanIssue.Internal(INTERNAL_ERROR),
            handleAssociationOkResult(
                result = placeholder,
                associatedDevices = listOf(existingCamera(UNKNOWN_DEVICE_VALUE)),
                sdkInt = Build.VERSION_CODES.S_V2,
                duplicateAssociatedText = DUPLICATE_33,
                duplicateRemovedText = DUPLICATE_PRE_33,
                unreadableResultText = INTERNAL_ERROR,
                onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
                onPairingRequested = { paired += it },
            ),
        )
        assertTrue(paired.isEmpty())
        assertTrue(disassociated.isEmpty())
    }

    @Test
    fun apiBelow33ScanResultWithNullDeviceReturnsUnreadableIdentity() {
        val scanResult = ScanResult(null, null, -60, 0L)
        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, scanResult),
            adapter = adapter,
            hasBluetoothConnectPermission = true,
            sdkInt = Build.VERSION_CODES.S_V2,
        )

        assertEquals(AssociationResult.UnreadableIdentity, parsed)
    }

    // -------------------------------------------------------------------------
    // Category 3: Empty extra / null intent / unsupported extra
    // -------------------------------------------------------------------------

    @Test
    fun emptyIntentMissingExtraAndUnsupportedParcelableDoNotThrowAndProduceInternalIssue() {
        val cases = listOf(
            // Null intent
            DeviceAssociationUtils.parseAssociationResult(
                intent = null,
                adapter = adapter,
                hasBluetoothConnectPermission = true,
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            ) to AssociationResult.Empty,
            // API 33+ missing EXTRA_ASSOCIATION
            DeviceAssociationUtils.parseAssociationResult(
                intent = Intent(),
                adapter = adapter,
                hasBluetoothConnectPermission = true,
                sdkInt = Build.VERSION_CODES.TIRAMISU,
            ) to AssociationResult.Empty,
            // API < 33 missing EXTRA_DEVICE
            DeviceAssociationUtils.parseAssociationResult(
                intent = Intent(),
                adapter = adapter,
                hasBluetoothConnectPermission = true,
                sdkInt = Build.VERSION_CODES.S_V2,
            ) to AssociationResult.Empty,
            // API < 33 unsupported Parcelable extra (previously threw uncaught ClassCastException)
            DeviceAssociationUtils.parseAssociationResult(
                intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, Bundle()),
                adapter = adapter,
                hasBluetoothConnectPermission = true,
                sdkInt = Build.VERSION_CODES.S_V2,
            ) to AssociationResult.UnreadableIdentity,
        )

        for ((actual, expected) in cases) {
            assertEquals(expected, actual)
            val paired = mutableListOf<AssociatedDeviceCompat>()
            val disassociated = mutableListOf<AssociatedDeviceCompat>()
            val issue = handleAssociationOkResult(
                result = actual,
                associatedDevices = emptyList(),
                duplicateAssociatedText = DUPLICATE_33,
                duplicateRemovedText = DUPLICATE_PRE_33,
                unreadableResultText = INTERNAL_ERROR,
                onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
                onPairingRequested = { paired += it },
            )
            assertEquals(ScanIssue.Internal(INTERNAL_ERROR), issue)
            assertTrue(paired.isEmpty())
            assertTrue(disassociated.isEmpty())
        }
    }

    // -------------------------------------------------------------------------
    // Category 4: API 33+ — AssociationInfo
    // -------------------------------------------------------------------------

    @Test
    fun api33PlusAssociationInfoNormalizesAddressAndFallsBackToCachedBluetoothName() {
        remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")

        // Blank displayName falls back to cached Bluetooth name.
        val blankDisplayName = associationInfo(
            id = 40,
            macAddress = MacAddress.fromString(CAMERA_LOWER),
            displayName = "   ",
        )
        val parsedCached = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, blankDisplayName),
            adapter = adapter,
            context = rig.app,
        ) as AssociationResult.Associated
        assertEquals(40, parsedCached.device.id)
        assertEquals(CAMERA_UPPER, parsedCached.device.address)
        assertEquals("ILCE-7M4", parsedCached.device.name)
        assertEquals("ILCE-7M4", parsedCached.device.bluetoothName)

        // Explicit displayName wins for display while bluetoothName keeps the stack name.
        val customDisplayName = associationInfo(
            id = 41,
            macAddress = MacAddress.fromString(CAMERA_LOWER),
            displayName = "Studio A7",
        )
        val parsedDisplay = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, customDisplayName),
            adapter = adapter,
            context = rig.app,
        ) as AssociationResult.Associated
        assertEquals(41, parsedDisplay.device.id)
        assertEquals(CAMERA_UPPER, parsedDisplay.device.address)
        assertEquals("Studio A7", parsedDisplay.device.name)
        assertEquals("ILCE-7M4", parsedDisplay.device.bluetoothName)
    }

    @Test
    fun api33PlusAssociationInfoKeepsIdentityAndFallsBackWhenBluetoothNameThrows() {
        remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
        ControllableShadowBluetoothDevice.throwOnName = true

        // With displayName: keeps displayName and identity even when BT name throws SecurityException.
        val withDisplayName = associationInfo(
            id = 42,
            macAddress = MacAddress.fromString(CAMERA_LOWER),
            displayName = "ILCE-7M4",
        )
        val parsedWithDisplayName = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, withDisplayName),
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        ) as AssociationResult.Associated
        assertEquals(42, parsedWithDisplayName.device.id)
        assertEquals(CAMERA_UPPER, parsedWithDisplayName.device.address)
        assertEquals("ILCE-7M4", parsedWithDisplayName.device.name)
        assertNull(parsedWithDisplayName.device.bluetoothName)
        assertNull(parsedWithDisplayName.device.device)

        // Without displayName (Android 13 chooser): falls back to "N/A", preserving id & address.
        val withoutDisplayName = associationInfo(
            id = 43,
            macAddress = MacAddress.fromString(CAMERA_LOWER),
            displayName = null,
        )
        val parsedFallback = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, withoutDisplayName),
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        ) as AssociationResult.Associated
        assertEquals(43, parsedFallback.device.id)
        assertEquals(CAMERA_UPPER, parsedFallback.device.address)
        assertEquals(UNKNOWN_DEVICE_VALUE, parsedFallback.device.name)
        assertNull(parsedFallback.device.bluetoothName)
    }

    @Test
    fun api34PlusDeniedDisplayNameFallsBackToCachedBluetoothNameAndKeepsIdentity() {
        remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
        ControllableShadowAssociationInfo.throwOnDisplayName = true

        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(
                CompanionDeviceManager.EXTRA_ASSOCIATION,
                associationInfo(
                    id = 60,
                    macAddress = MacAddress.fromString(CAMERA_LOWER),
                    displayName = "Studio A7",
                ),
            ),
            adapter = adapter,
            context = rig.app,
        ) as AssociationResult.Associated

        assertEquals(60, parsed.device.id)
        assertEquals(CAMERA_UPPER, parsed.device.address)
        assertEquals("ILCE-7M4", parsed.device.name)
        assertEquals("ILCE-7M4", parsed.device.bluetoothName)
    }

    @Test
    fun api34PlusDeniedAssociatedBluetoothHandleKeepsIdentityWithoutBluetoothDevice() {
        ControllableShadowAssociationInfo.throwOnAssociatedDevice = true

        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(
                CompanionDeviceManager.EXTRA_ASSOCIATION,
                associationInfo(
                    id = 61,
                    macAddress = MacAddress.fromString(CAMERA_LOWER),
                    displayName = "ILCE-7M4",
                ),
            ),
            adapter = adapter,
            context = rig.app,
        ) as AssociationResult.Associated

        // The Bluetooth handle is a convenience, not the identity: id and address stay usable.
        assertEquals(61, parsed.device.id)
        assertEquals(CAMERA_UPPER, parsed.device.address)
        assertEquals("ILCE-7M4", parsed.device.name)
        assertNull(parsed.device.device)
    }

    @Test
    fun api33PlusAssociationInfoAddressSecurityExceptionAndNullAddressNeverReturnPlaceholder() {
        // Case A: deviceMacAddress throws SecurityException.
        val infoWithMac = associationInfo(
            id = 51,
            macAddress = MacAddress.fromString(CAMERA_UPPER),
            displayName = "ILCE-7M4",
        )
        ControllableShadowAssociationInfo.throwOnAddress = true
        val intentWithMac = Intent().putExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, infoWithMac)

        assertEquals(
            AssociationResult.PermissionMissing,
            DeviceAssociationUtils.parseAssociationResult(
                intent = intentWithMac,
                adapter = adapter,
                hasBluetoothConnectPermission = true,
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            ),
        )

        // Case B: deviceMacAddress is null without BLUETOOTH_CONNECT -> PermissionMissing.
        ControllableShadowAssociationInfo.reset()
        val infoWithoutMac = associationInfo(id = 52, macAddress = null, displayName = "ILCE-7M4")
        val intentWithoutMac = Intent().putExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, infoWithoutMac)

        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)
        val missingWithNoPermission = DeviceAssociationUtils.parseAssociationResult(
            intent = intentWithoutMac,
            adapter = adapter,
            context = rig.app,
        )
        assertEquals(AssociationResult.PermissionMissing, missingWithNoPermission)

        // Case C: deviceMacAddress is null with BLUETOOTH_CONNECT granted -> UnreadableIdentity.
        rig.grant(Manifest.permission.BLUETOOTH_CONNECT)
        val missingWithPermission = DeviceAssociationUtils.parseAssociationResult(
            intent = intentWithoutMac,
            adapter = adapter,
            context = rig.app,
        )
        assertEquals(AssociationResult.UnreadableIdentity, missingWithPermission)

        val paired = mutableListOf<AssociatedDeviceCompat>()
        val disassociated = mutableListOf<AssociatedDeviceCompat>()
        assertEquals(
            ScanIssue.PermissionMissing,
            handleAssociationOkResult(
                result = missingWithNoPermission,
                associatedDevices = listOf(existingCamera(UNKNOWN_DEVICE_VALUE)),
                duplicateAssociatedText = DUPLICATE_33,
                duplicateRemovedText = DUPLICATE_PRE_33,
                unreadableResultText = INTERNAL_ERROR,
                onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
                onPairingRequested = { paired += it },
            ),
        )
        assertEquals(
            ScanIssue.Internal(INTERNAL_ERROR),
            handleAssociationOkResult(
                result = missingWithPermission,
                associatedDevices = listOf(existingCamera(UNKNOWN_DEVICE_VALUE)),
                duplicateAssociatedText = DUPLICATE_33,
                duplicateRemovedText = DUPLICATE_PRE_33,
                unreadableResultText = INTERNAL_ERROR,
                onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
                onPairingRequested = { paired += it },
            ),
        )
        assertTrue(paired.isEmpty())
        assertTrue(disassociated.isEmpty())
    }

    // -------------------------------------------------------------------------
    // Callback handler guards & duplicate detection
    // -------------------------------------------------------------------------

    @Test
    fun handleAssociationOkResultRefusesPlaceholderAddressEvenIfInjectedDirectly() {
        assertNull(normalizeUsableAddress(null))
        assertNull(normalizeUsableAddress(""))
        assertNull(normalizeUsableAddress("   "))
        assertNull(normalizeUsableAddress("N/A"))
        assertNull(normalizeUsableAddress("n/a"))
        assertEquals(CAMERA_UPPER, normalizeUsableAddress(" $CAMERA_LOWER "))
        assertFalse(isUsableDeviceAddress(UNKNOWN_DEVICE_VALUE))
        assertTrue(isUsableDeviceAddress(CAMERA_LOWER))

        val paired = mutableListOf<AssociatedDeviceCompat>()
        val disassociated = mutableListOf<AssociatedDeviceCompat>()
        val issue = handleAssociationOkResult(
            result = AssociationResult.Associated(existingCamera(UNKNOWN_DEVICE_VALUE)),
            associatedDevices = listOf(existingCamera(UNKNOWN_DEVICE_VALUE)),
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
            onPairingRequested = { paired += it },
        )

        assertEquals(ScanIssue.Internal(INTERNAL_ERROR), issue)
        assertTrue("placeholder address must never trigger duplicate disassociate", disassociated.isEmpty())
        assertTrue("placeholder address must never trigger pairing", paired.isEmpty())
    }

    @Test
    fun handleAssociationOkResultDetectsDuplicateCaseInsensitivelyForValidAddress() {
        val duplicate = existingCamera(CAMERA_UPPER)
        val disassociated = mutableListOf<AssociatedDeviceCompat>()
        val paired = mutableListOf<AssociatedDeviceCompat>()

        val issue33 = handleAssociationOkResult(
            result = AssociationResult.Associated(duplicate),
            associatedDevices = listOf(existingCamera(CAMERA_LOWER)),
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
            onPairingRequested = { paired += it },
        )
        assertEquals(ScanIssue.Notice(DUPLICATE_33), issue33)

        val issuePre33 = handleAssociationOkResult(
            result = AssociationResult.Associated(duplicate),
            associatedDevices = listOf(existingCamera(CAMERA_LOWER)),
            sdkInt = Build.VERSION_CODES.S_V2,
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
            onPairingRequested = { paired += it },
        )
        assertEquals(ScanIssue.Notice(DUPLICATE_PRE_33), issuePre33)
        assertEquals(listOf(duplicate, duplicate), disassociated)
        assertTrue(paired.isEmpty())
    }

    @Test
    fun handleAssociationOkResultDuplicateCleanupRejectedReturnsActionableIssueWithoutNotice() {
        val duplicate = existingCamera(CAMERA_UPPER)
        val paired = mutableListOf<AssociatedDeviceCompat>()
        val disassociated = mutableListOf<AssociatedDeviceCompat>()

        val permissionIssue = handleAssociationOkResult(
            result = AssociationResult.Associated(duplicate),
            associatedDevices = listOf(existingCamera(CAMERA_LOWER)),
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PermissionMissing,
                    presenceStopped = false,
                    message = "missing BLUETOOTH_CONNECT",
                )
            },
            onPairingRequested = { paired += it },
        )
        assertEquals(ScanIssue.PermissionMissing, permissionIssue)

        val platformIssueWithMessage = handleAssociationOkResult(
            result = AssociationResult.Associated(duplicate),
            associatedDevices = listOf(existingCamera(CAMERA_LOWER)),
            sdkInt = Build.VERSION_CODES.S_V2,
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceStopped = false,
                    message = "association id not found",
                )
            },
            onPairingRequested = { paired += it },
        )
        assertEquals(ScanIssue.Internal("association id not found"), platformIssueWithMessage)

        val platformIssueBlankFallback = handleAssociationOkResult(
            result = AssociationResult.Associated(duplicate),
            associatedDevices = listOf(existingCamera(CAMERA_LOWER)),
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Rejected(
                    stage = DisassociateStage.Disassociate,
                    reason = DisassociateFailureReason.PlatformRejected,
                    presenceStopped = false,
                    message = null,
                )
            },
            onPairingRequested = { paired += it },
        )
        assertEquals(ScanIssue.Internal(INTERNAL_ERROR), platformIssueBlankFallback)
        assertEquals(3, disassociated.size)
        assertTrue(paired.isEmpty())
    }

    // -------------------------------------------------------------------------
    // End-to-end linkage: valid identity + denied name -> PairingManager PermissionMissing
    // -------------------------------------------------------------------------

    @Test
    fun apiBelow33ValidIdentityWithDeniedNameStillShowsPermissionMissingAtBondCheck() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)
        ControllableShadowBluetoothDevice.throwOnName = true

        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, device),
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.S_V2,
        )
        assertValidIdentityReachesPairingPermissionMissing(parsed, expectedAddress = CAMERA_UPPER)
    }

    @Test
    fun apiBelow33ScanResultValidIdentityWithDeniedNameStillShowsPermissionMissingAtBondCheck() {
        val device = remoteDevice(CAMERA_UPPER, name = "ILCE-7CR")
        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)
        ControllableShadowBluetoothDevice.throwOnName = true

        val scanResult = scanResultFor(device, scanRecord = scanRecordWithName("ILCE-7CR"))
        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_DEVICE, scanResult),
            adapter = adapter,
            hasBluetoothConnectPermission = false,
            sdkInt = Build.VERSION_CODES.S_V2,
        )
        assertValidIdentityReachesPairingPermissionMissing(
            parsed = parsed,
            expectedAddress = CAMERA_UPPER,
            expectedName = "ILCE-7CR",
        )
    }

    @Test
    fun api33PlusValidIdentityWithDeniedNameStillShowsPermissionMissingAtBondCheck() {
        remoteDevice(CAMERA_UPPER, name = "ILCE-7M4")
        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)
        ControllableShadowBluetoothDevice.throwOnName = true

        val info = associationInfo(
            id = 88,
            macAddress = MacAddress.fromString(CAMERA_LOWER),
            displayName = null,
        )
        val parsed = DeviceAssociationUtils.parseAssociationResult(
            intent = Intent().putExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, info),
            adapter = adapter,
            context = rig.app,
        )
        assertValidIdentityReachesPairingPermissionMissing(parsed, expectedAddress = CAMERA_UPPER)
    }

    private fun assertValidIdentityReachesPairingPermissionMissing(
        parsed: AssociationResult,
        expectedAddress: String,
        expectedName: String = UNKNOWN_DEVICE_VALUE,
    ) {
        val paired = mutableListOf<AssociatedDeviceCompat>()
        val disassociated = mutableListOf<AssociatedDeviceCompat>()
        val issue = handleAssociationOkResult(
            result = parsed,
            associatedDevices = emptyList(),
            duplicateAssociatedText = DUPLICATE_33,
            duplicateRemovedText = DUPLICATE_PRE_33,
            unreadableResultText = INTERNAL_ERROR,
            onDisassociateDuplicate = {
                disassociated += it
                DisassociateResult.Success
            },
            onPairingRequested = { paired += it },
        )

        assertEquals(ScanIssue.None, issue)
        assertTrue(disassociated.isEmpty())
        assertEquals(1, paired.size)
        val associated = paired.single()
        assertEquals(expectedAddress, associated.address)
        assertEquals(expectedName, associated.name)

        val views = mutableListOf<PairingView?>()
        var handoffs = 0
        var closed = 0
        val request = PendingPairingRequest(
            address = associated.address,
            source = PairingRequestSource.NewAssociation,
            attempt = 1,
            associationId = associated.id,
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        page = controller
        controller.get().setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    PairingManager(
                        request = request,
                        deviceName = associated.name,
                        onBonded = {
                            handoffs++
                            PairingHandoffResult.Completed
                        },
                        onClosed = { closed++ },
                        onViewChanged = { views += it },
                    )
                }
            }
        }

        assertTrue(
            "PairingManager should report PermissionMissing when BLUETOOTH_CONNECT is missing; saw $views",
            rig.await { views.lastOrNull() == PairingView.PermissionMissing },
        )
        assertEquals(0, handoffs)
        assertEquals(0, closed)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun remoteDevice(address: String, name: String?): BluetoothDevice =
        requireNotNull(adapter.getRemoteDevice(address)).also { device ->
            shadowOf(device).setName(name)
        }

    private fun existingCamera(address: String): AssociatedDeviceCompat =
        AssociatedDeviceCompat(id = 1, address = address, name = "Camera", device = null)

    @Suppress("DEPRECATION")
    private fun scanResultFor(device: BluetoothDevice, scanRecord: ScanRecord?): ScanResult =
        ScanResult(device, scanRecord, -55, 0L)

    private fun scanRecordWithName(name: String): ScanRecord {
        val utf8 = name.toByteArray(Charsets.UTF_8)
        val raw = ByteArray(2 + utf8.size).apply {
            this[0] = (utf8.size + 1).toByte()
            this[1] = 0x09 // Complete Local Name AD type
            System.arraycopy(utf8, 0, this, 2, utf8.size)
        }
        val parse = ScanRecord::class.java.getDeclaredMethod("parseFromBytes", ByteArray::class.java)
        parse.isAccessible = true
        return requireNotNull(parse.invoke(null, raw) as? ScanRecord)
    }

    private fun associationInfo(
        id: Int,
        macAddress: MacAddress?,
        displayName: CharSequence?,
    ): AssociationInfo {
        val constructor = AssociationInfo::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
            MacAddress::class.java,
            CharSequence::class.java,
            String::class.java,
            AssociatedDevice::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        return constructor.newInstance(
            id,
            0,
            rig.app.packageName,
            null,
            macAddress,
            displayName,
            null,
            null,
            false,
            false,
            false,
            false,
            0L,
            -1L,
            0,
        )
    }

    private companion object {
        const val CAMERA_UPPER = "AA:BB:CC:DD:EE:01"
        const val CAMERA_LOWER = "aa:bb:cc:dd:ee:01"
        const val DUPLICATE_33 = "The device is already associated."
        const val DUPLICATE_PRE_33 = "Duplicate association removed. Try again."
        const val INTERNAL_ERROR = "An internal error occurred"
    }
}

@Implements(BluetoothDevice::class)
class ControllableShadowBluetoothDevice : ShadowBluetoothDevice() {

    @RealObject
    private lateinit var realDevice: BluetoothDevice

    @Implementation
    fun getAddress(): String? {
        if (throwOnAddress) {
            throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to read address")
        }
        if (useExplicitAddressOverride) {
            return addressOverride
        }
        return addressOverride ?: reflector(BluetoothDeviceReflector::class.java, realDevice).getAddress()
    }

    @Implementation
    override fun getName(): String? {
        if (throwOnName) {
            throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to read name")
        }
        return super.getName()
    }

    @ForType(BluetoothDevice::class)
    interface BluetoothDeviceReflector {
        @Direct
        fun getAddress(): String?
    }

    companion object {
        @JvmStatic
        var throwOnAddress: Boolean = false

        @JvmStatic
        var throwOnName: Boolean = false

        @JvmStatic
        var useExplicitAddressOverride: Boolean = false

        @JvmStatic
        var addressOverride: String? = null

        fun reset() {
            throwOnAddress = false
            throwOnName = false
            useExplicitAddressOverride = false
            addressOverride = null
        }
    }
}

@Implements(AssociationInfo::class)
class ControllableShadowAssociationInfo {

    @RealObject
    private lateinit var realInfo: AssociationInfo

    @Implementation
    fun getDeviceMacAddress(): MacAddress? {
        if (throwOnAddress) {
            throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to read association address")
        }
        return reflector(AssociationInfoReflector::class.java, realInfo).getDeviceMacAddress()
    }

    @Implementation
    fun getDisplayName(): CharSequence? {
        if (throwOnDisplayName) {
            throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to read association display name")
        }
        return reflector(AssociationInfoReflector::class.java, realInfo).getDisplayName()
    }

    @Implementation
    fun getAssociatedDevice(): AssociatedDevice? {
        if (throwOnAssociatedDevice) {
            throw SecurityException("Need android.permission.BLUETOOTH_CONNECT to read the associated Bluetooth device")
        }
        return reflector(AssociationInfoReflector::class.java, realInfo).getAssociatedDevice()
    }

    @ForType(AssociationInfo::class)
    interface AssociationInfoReflector {
        @Direct
        fun getDeviceMacAddress(): MacAddress?

        @Direct
        fun getDisplayName(): CharSequence?

        @Direct
        fun getAssociatedDevice(): AssociatedDevice?
    }

    companion object {
        @JvmStatic
        var throwOnAddress: Boolean = false

        @JvmStatic
        var throwOnDisplayName: Boolean = false

        @JvmStatic
        var throwOnAssociatedDevice: Boolean = false

        fun reset() {
            throwOnAddress = false
            throwOnDisplayName = false
            throwOnAssociatedDevice = false
        }
    }
}
