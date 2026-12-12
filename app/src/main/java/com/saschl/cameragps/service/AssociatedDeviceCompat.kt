package com.saschl.cameragps.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.saschl.cameragps.debug.DebugHooks
import com.saschl.cameragps.debug.VirtualAssociation
import timber.log.Timber
import java.util.Locale

/**
 * Wrapper for the different type of classes the CDM returns
 */
data class AssociatedDeviceCompat(
    val id: Int,
    val address: String,
    var name: String,
    val device: BluetoothDevice?,
    var isPaired: Boolean = true,
    val bluetoothName: String? = null,
)

/**
 * An association as the companion manager keeps it: the identity of a camera ([id] on API 33+, its
 * [address]) and the name the system stored for it, if any. Reading this asks the companion
 * manager only, never Bluetooth.
 */
internal data class CompanionAssociation(
    val id: Int,
    val address: String,
    val displayName: String?,
    /** The Bluetooth device on API 34+, where the system hands it out; null before that. */
    val device: BluetoothDevice? = null,
)

/**
 * The associations the companion manager has for this app.
 *
 * An association the system gives no address for is left out: there is nothing to show or reach
 * for it (it is not a Bluetooth device, or the system withholds the address because the Nearby
 * devices permission is missing). A companion manager that refuses to answer for the same reason
 * gives an empty list, so nothing here ever takes the screen down; the missing permission is
 * reported where the user can act on it, by the pairing request's own bond read.
 */
/**
 * What a read of the associated cameras gave: the cameras, or a reason there are none to show.
 * A missing permission is not the same as a system that has no association: the screen must not
 * treat the cameras it cannot see right now as removed.
 */
internal sealed interface AssociatedDevicesRead {
    /**
     * The system's own associations could not be read (the Nearby devices permission is missing),
     * whatever this read still has to show: a debug build may list virtual cameras next to them.
     */
    val systemUnreadable: Boolean

    data class Loaded(
        val devices: List<AssociatedDeviceCompat>,
        val systemReadable: Boolean = true,
    ) : AssociatedDevicesRead {
        override val systemUnreadable: Boolean get() = !systemReadable
    }

    /** The Nearby devices permission is missing (or went away under the read). */
    data object PermissionMissing : AssociatedDevicesRead {
        override val systemUnreadable: Boolean = true
    }
}

/** The list to show after a read: a blocked read keeps what was on screen before it. */
internal fun AssociatedDevicesRead.keepPrevious(
    previous: List<AssociatedDeviceCompat>,
): List<AssociatedDeviceCompat> = when (this) {
    is AssociatedDevicesRead.Loaded -> if (systemReadable) devices else {
        previous.filter { DebugHooks.overrides?.isVirtual(it.address) != true } + devices
    }
    AssociatedDevicesRead.PermissionMissing -> previous
}

@SuppressLint("MissingPermission") // the one permission-protected read is caught and reported, not assumed
private fun CompanionDeviceManager.readCompanionAssociations(): List<CompanionAssociation>? = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        myAssociations.mapNotNull { info ->
            CompanionAssociation(
                id = info.id,
                address = info.deviceMacAddress?.toString()?.uppercase(Locale.getDefault())
                    ?: return@mapNotNull null,
                displayName = info.displayName?.toString()?.takeIf { it.isNotBlank() },
                device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    info.associatedDevice?.bleDevice?.device
                } else {
                    null
                },
            )
        }
    } else {
        // Before Android 34 we can only get the MAC.
        @Suppress("DEPRECATION")
        associations.map {
            CompanionAssociation(id = -1, address = it.uppercase(Locale.getDefault()), displayName = null)
        }
    }
} catch (e: SecurityException) {
    Timber.w(e, "The associations cannot be read without the Bluetooth permission")
    null
}

internal fun mergeCompanionAssociations(
    system: List<CompanionAssociation>,
    virtual: List<VirtualAssociation>,
): List<CompanionAssociation> {
    if (virtual.isEmpty()) return system
    val virtualByAddress = virtual.associateBy { it.address.uppercase(Locale.ROOT) }
    return system.filterNot { it.address.uppercase(Locale.ROOT) in virtualByAddress } +
        virtualByAddress.map { (address, entry) -> CompanionAssociation(entry.id, address, entry.displayName) }
}

internal fun CompanionDeviceManager?.getCompanionAssociations(): List<CompanionAssociation> =
    mergeCompanionAssociations(this?.readCompanionAssociations().orEmpty(), virtualAssociations())

private fun virtualAssociations() = DebugHooks.overrides?.virtualAssociations().orEmpty()

internal fun hasBluetoothConnectPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

/**
 * Point-in-time status of one target association relative to the companion manager.
 */
internal enum class AssociationStatus {
    /** Associations are readable and this exact (address, associationId) is the sole association at this address. */
    Current,

    /** Associations are readable and this exact (address, associationId) exists alongside another association at the same address. */
    CurrentWithOther,

    /** Associations are readable, the expected association is gone, and another association now owns this address. */
    Replaced,

    /** Associations are readable and no association exists for this address. */
    Missing,

    /** System associations could not be read (missing Nearby devices permission or CDM SecurityException). */
    Unreadable,
}

/** Stage of [com.saschl.cameragps.utils.DeviceAssociationUtils.disassociate] where a platform refusal occurred. */
enum class DisassociateStage {
    StopPresence,
    Disassociate,
}

/** Categorized reason why CompanionDeviceManager refused a disassociate step. */
enum class DisassociateFailureReason {
    /** Missing BLUETOOTH_CONNECT or another platform security refusal (`SecurityException`). */
    PermissionMissing,

    /** Platform refused with another runtime exception (`IllegalArgumentException`, `IllegalStateException`, etc.). */
    PlatformRejected,
}

/** Result of stopping presence observation (when requested) and disassociating a camera. */
sealed interface DisassociateResult {
    /** The association was removed (virtual or system). */
    data object Success : DisassociateResult

    /**
     * The platform refused either stopping presence observation or removing the association.
     *
     * @property stage Which step threw the platform exception.
     * @property reason Whether the refusal was a `SecurityException` or another platform rejection.
     * @property presenceStopped True only when a real system `stopObservingDevicePresence` call
     *   succeeded before [DisassociateStage.Disassociate] failed.
     * @property message Non-blank exception message, if any.
     */
    data class Rejected(
        val stage: DisassociateStage,
        val reason: DisassociateFailureReason,
        val presenceStopped: Boolean,
        val message: String? = null,
    ) : DisassociateResult
}

internal fun CompanionDeviceManager?.inspectAssociation(
    context: Context,
    address: String,
    expectedAssociationId: Int,
    idsIdentify: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
): AssociationStatus = inspectAssociation(
    address = address,
    expectedAssociationId = expectedAssociationId,
    idsIdentify = idsIdentify,
    virtualAssociations = virtualAssociations(),
    isVirtual = { DebugHooks.overrides?.isVirtual(it) == true },
    hasBluetoothConnectPermission = hasBluetoothConnectPermission(context),
    readSystemAssociations = { this?.readCompanionAssociations() },
)

internal fun inspectAssociation(
    address: String,
    expectedAssociationId: Int,
    idsIdentify: Boolean,
    virtualAssociations: List<VirtualAssociation>,
    isVirtual: (String) -> Boolean,
    hasBluetoothConnectPermission: Boolean,
    readSystemAssociations: () -> List<CompanionAssociation>?,
): AssociationStatus {
    val normalized = address.uppercase(Locale.ROOT)
    if (isVirtual(normalized)) {
        val matches = virtualAssociations.filter { it.address.equals(normalized, ignoreCase = true) }
        return classifyAssociationMatches(matches.map { it.id }, expectedAssociationId, idsIdentify)
    }
    if (!hasBluetoothConnectPermission) return AssociationStatus.Unreadable
    val system = readSystemAssociations() ?: return AssociationStatus.Unreadable
    val matches = system.filter { it.address.equals(normalized, ignoreCase = true) }
    return classifyAssociationMatches(matches.map { it.id }, expectedAssociationId, idsIdentify)
}

internal fun classifyAssociationMatches(
    matchingIds: List<Int>,
    expectedAssociationId: Int,
    idsIdentify: Boolean,
): AssociationStatus = when {
    matchingIds.isEmpty() -> AssociationStatus.Missing
    !idsIdentify -> AssociationStatus.Current
    matchingIds.none { it == expectedAssociationId } -> AssociationStatus.Replaced
    matchingIds.any { it != expectedAssociationId } -> AssociationStatus.CurrentWithOther
    else -> AssociationStatus.Current
}

/**
 * The associated cameras as the device list shows them: their identity from the companion manager
 * ([getCompanionAssociations]), and from the Bluetooth adapter how they are called and whether
 * they are paired.
 *
 * The Bluetooth part needs the Nearby devices permission, so each of its reads is guarded on its
 * own ([bluetoothName], [bondedAddresses]): a name or a pairing that cannot be read right now
 * never costs a camera its row, and never throws into the caller.
 */
@SuppressLint("MissingPermission")
internal fun CompanionDeviceManager.getAssociatedDevices(
    context: Context,
    adapter: BluetoothAdapter,
): AssociatedDevicesRead {
    // Checked up front: without it the system may hand out an empty list (or no address per
    // association), which must not read as "no camera is associated any more".
    val virtual = virtualAssociations()
    val hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED
    val system = if (hasPermission) readCompanionAssociations() else null
    if (system == null && virtual.isEmpty()) return AssociatedDevicesRead.PermissionMissing
    val associatedDevice = mergeCompanionAssociations(system.orEmpty(), virtual)
    if (associatedDevice.isEmpty()) return AssociatedDevicesRead.Loaded(emptyList())

    val isBluetoothOn = system != null && adapter.isEnabled
    val bonded = if (system != null) bondedAddresses(adapter) else null
    val overrides = DebugHooks.overrides
    return AssociatedDevicesRead.Loaded(
        associatedDevice.map { association ->
            val isVirtual = overrides?.isVirtual(association.address) == true
            val cachedName = if (isVirtual) null else bluetoothName(adapter, association.address)
            AssociatedDeviceCompat(
                id = association.id,
                address = association.address,
                // Android 13 stores no displayName for chooser-based associations (only
                // self-managed ones get it; Android 14+ persists the chooser name), so fall
                // back to the Bluetooth stack's cached name for the bonded device.
                name = association.displayName
                    ?: cachedName
                    ?: "N/A",
                device = association.device,
                isPaired = if (isVirtual) overrides?.isBonded(association.address) == true
                else listIsPaired(association.address, bonded, isBluetoothOn),
                bluetoothName = cachedName,
            )
        },
        systemReadable = system != null,
    )
}

/**
 * Whether the device list counts [address] as paired. Not known (the paired devices cannot be
 * read, or Bluetooth is off) is not the same as not paired, so it is not reported as that: the
 * pairing is decided for real by the bond read of a pairing request, never by this.
 */
internal fun listIsPaired(address: String, bonded: List<String>?, bluetoothOn: Boolean): Boolean =
    bonded == null || !bluetoothOn || bonded.any { it.equals(address, ignoreCase = true) }

/** The addresses of the paired devices, or null when they cannot be read right now. */
private fun bondedAddresses(adapter: BluetoothAdapter): List<String>? = try {
    adapter.bondedDevices?.map { it.address }
} catch (e: SecurityException) {
    Timber.w(e, "The paired devices cannot be read without the Bluetooth permission")
    null
}

/** Placeholder displayed when the system cannot supply a camera name; never a valid address. */
internal const val UNKNOWN_DEVICE_VALUE = "N/A"

/**
 * Normalizes a Bluetooth address reported by the platform, or returns null when it is missing,
 * blank, or the `"N/A"` placeholder so a placeholder can never be treated as a camera identity.
 */
internal fun normalizeUsableAddress(raw: String?): String? {
    val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return null
    return normalized.takeIf { it.isNotEmpty() && it != UNKNOWN_DEVICE_VALUE }
}

/** Whether [address] names a real camera rather than a blank or `"N/A"` placeholder. */
internal fun isUsableDeviceAddress(address: String?): Boolean =
    normalizeUsableAddress(address) != null

/**
 * Outcome of reading a camera returned by CompanionDeviceManager's `RESULT_OK` chooser callback.
 */
sealed interface AssociationResult {
    /** A camera with a usable normalized identity ([AssociatedDeviceCompat.address]). */
    data class Associated(val device: AssociatedDeviceCompat) : AssociationResult

    /** The callback intent carried no association or device extra. */
    data object Empty : AssociationResult

    /** Reading the camera's identity was rejected or withheld without Bluetooth permission. */
    data object PermissionMissing : AssociationResult

    /**
     * An association payload was present, but its identity could not be read or normalized
     * (missing, blank, placeholder `"N/A"`, or an unexpected extra type).
     */
    data object UnreadableIdentity : AssociationResult
}

/** The name the Bluetooth stack cached for a device; null when there is none or it cannot be read. */
internal fun bluetoothName(adapter: BluetoothAdapter, address: String): String? = try {
    adapter.getRemoteDevice(address).name?.takeIf { it.isNotBlank() }
} catch (e: SecurityException) {
    Timber.w(e, "The name of a camera cannot be read without the Bluetooth permission")
    null
} catch (e: IllegalArgumentException) {
    // Not a Bluetooth address.
    null
}

@SuppressLint("MissingPermission")
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun AssociationInfo.toAssociationResult(
    adapter: BluetoothAdapter?,
    hasBluetoothConnectPermission: Boolean = true,
    sdkInt: Int = Build.VERSION.SDK_INT,
): AssociationResult {
    val rawAddress = try {
        deviceMacAddress?.toString()
    } catch (e: SecurityException) {
        Timber.w(e, "The address of the associated camera cannot be read without the Bluetooth permission")
        return AssociationResult.PermissionMissing
    }
    val address = normalizeUsableAddress(rawAddress)
    if (address == null) {
        return if (rawAddress == null && !hasBluetoothConnectPermission) {
            Timber.w("The address of the associated camera was withheld without the Bluetooth permission")
            AssociationResult.PermissionMissing
        } else {
            Timber.w("The associated camera returned no usable address")
            AssociationResult.UnreadableIdentity
        }
    }

    val displayNameText = try {
        displayName?.toString()?.takeIf { it.isNotBlank() }
    } catch (e: SecurityException) {
        Timber.w(e, "The display name of the associated camera cannot be read without the Bluetooth permission")
        null
    }
    // Android 13 stores no displayName for chooser-based associations (only
    // self-managed ones get it; Android 14+ persists the chooser name), so fall
    // back to the Bluetooth stack's cached name for the bonded device.
    val cachedName = adapter?.let { bluetoothName(it, address) }
    val bluetoothDevice = if (
        sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    ) {
        try {
            associatedDevice?.bleDevice?.device
        } catch (e: SecurityException) {
            Timber.w(e, "The Bluetooth device of the associated camera cannot be read without the Bluetooth permission")
            null
        }
    } else {
        null
    }
    return AssociationResult.Associated(
        AssociatedDeviceCompat(
            id = id,
            address = address,
            name = displayNameText ?: cachedName ?: UNKNOWN_DEVICE_VALUE,
            device = bluetoothDevice,
            bluetoothName = cachedName,
        ),
    )
}
