package com.saschl.cameragps.utils

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.BadParcelableException
import android.os.Build
import android.os.Parcelable
import androidx.core.content.ContextCompat
import com.saschl.cameragps.debug.DebugHooks
import com.saschl.cameragps.debug.DebugOverrides
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.AssociationResult
import com.saschl.cameragps.service.DisassociateFailureReason
import com.saschl.cameragps.service.DisassociateResult
import com.saschl.cameragps.service.DisassociateStage
import com.saschl.cameragps.service.UNKNOWN_DEVICE_VALUE
import com.saschl.cameragps.service.bluetoothName
import com.saschl.cameragps.service.normalizeUsableAddress
import com.saschl.cameragps.service.stopDevicePresenceObservation
import com.saschl.cameragps.service.toAssociationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import timber.log.Timber
import java.util.concurrent.Executor

object DeviceAssociationUtils {

    @SuppressLint("MissingPermission")
    fun disassociate(
        manager: CompanionDeviceManager,
        device: AssociatedDeviceCompat,
        stopPresence: Boolean = false,
    ): DisassociateResult = disassociate(
        manager = manager,
        device = device,
        stopPresence = stopPresence,
        sdkInt = Build.VERSION.SDK_INT,
        virtualOverrides = DebugHooks.overrides,
    )

    @SuppressLint("MissingPermission")
    internal fun disassociate(
        manager: CompanionDeviceManager,
        device: AssociatedDeviceCompat,
        stopPresence: Boolean = false,
        sdkInt: Int = Build.VERSION.SDK_INT,
        virtualOverrides: DebugOverrides? = DebugHooks.overrides,
    ): DisassociateResult {
        if (virtualOverrides?.virtualAssociations()?.any {
                it.id == device.id && it.address.equals(device.address, ignoreCase = true)
            } == true
        ) {
            virtualOverrides.disassociateVirtual(device.address)
            return DisassociateResult.Success
        }

        var presenceStopped = false
        if (stopPresence) {
            try {
                presenceStopped = stopDevicePresenceObservation(
                    deviceManager = manager,
                    address = device.address,
                    associationId = device.id,
                    sdkInt = sdkInt,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Timber.w(e, "Failed to stop device presence observation for %s", device.address)
                return DisassociateResult.Rejected(
                    stage = DisassociateStage.StopPresence,
                    reason = classifyDisassociateFailure(e),
                    presenceStopped = false,
                    message = e.message?.takeIf { it.isNotBlank() },
                )
            }
        }

        return try {
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.disassociate(device.id)
            } else {
                @Suppress("DEPRECATION")
                manager.disassociate(device.address)
            }
            DisassociateResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Timber.w(e, "Failed to disassociate device %s (id=%d)", device.address, device.id)
            DisassociateResult.Rejected(
                stage = DisassociateStage.Disassociate,
                reason = classifyDisassociateFailure(e),
                presenceStopped = presenceStopped,
                message = e.message?.takeIf { it.isNotBlank() },
            )
        }
    }

    private fun classifyDisassociateFailure(e: RuntimeException): DisassociateFailureReason =
        if (e is SecurityException) {
            DisassociateFailureReason.PermissionMissing
        } else {
            DisassociateFailureReason.PlatformRejected
        }

    @SuppressLint("MissingPermission")
    fun parseAssociationResult(
        intent: Intent?,
        adapter: BluetoothAdapter?,
        context: Context? = null,
    ): AssociationResult = parseAssociationResult(
        intent = intent,
        adapter = adapter,
        hasBluetoothConnectPermission = context?.let {
            ContextCompat.checkSelfPermission(it, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } ?: true,
        sdkInt = Build.VERSION.SDK_INT,
    )

    @SuppressLint("MissingPermission")
    internal fun parseAssociationResult(
        intent: Intent?,
        adapter: BluetoothAdapter?,
        hasBluetoothConnectPermission: Boolean,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): AssociationResult {
        if (intent == null) {
            Timber.w("Companion device association returned RESULT_OK without an intent")
            return AssociationResult.Empty
        }

        if (sdkInt >= Build.VERSION_CODES.TIRAMISU && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val info = try {
                intent.getParcelableExtra(
                    CompanionDeviceManager.EXTRA_ASSOCIATION,
                    AssociationInfo::class.java,
                )
            } catch (e: SecurityException) {
                Timber.w(e, "The associated camera extra cannot be read without the Bluetooth permission")
                return AssociationResult.PermissionMissing
            } catch (e: BadParcelableException) {
                Timber.w(e, "The associated camera extra could not be unmarshalled")
                return AssociationResult.UnreadableIdentity
            } catch (e: ClassCastException) {
                Timber.w(e, "The associated camera extra had an unexpected type")
                return AssociationResult.UnreadableIdentity
            } ?: return AssociationResult.Empty

            return info.toAssociationResult(
                adapter = adapter,
                hasBluetoothConnectPermission = hasBluetoothConnectPermission,
                sdkInt = sdkInt,
            )
        }

        // Below Android 33, EXTRA_DEVICE may carry either a BluetoothDevice or a BLE ScanResult.
        @Suppress("DEPRECATION")
        val rawExtra = try {
            intent.getParcelableExtra<Parcelable>(CompanionDeviceManager.EXTRA_DEVICE)
        } catch (e: SecurityException) {
            Timber.w(e, "The associated camera extra cannot be read without the Bluetooth permission")
            return AssociationResult.PermissionMissing
        } catch (e: BadParcelableException) {
            Timber.w(e, "The associated camera extra could not be unmarshalled")
            return AssociationResult.UnreadableIdentity
        } catch (e: ClassCastException) {
            Timber.w(e, "The associated camera extra had an unexpected type")
            return AssociationResult.UnreadableIdentity
        }

        return when (rawExtra) {
            null -> AssociationResult.Empty
            is BluetoothDevice -> resolveBluetoothDevice(
                device = rawExtra,
                fallbackName = null,
                adapter = adapter,
            )
            is ScanResult -> {
                val device = rawExtra.device
                if (device == null) {
                    Timber.w("Associated ScanResult had no BluetoothDevice")
                    AssociationResult.UnreadableIdentity
                } else {
                    val advertisedName = rawExtra.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                    resolveBluetoothDevice(
                        device = device,
                        fallbackName = advertisedName,
                        adapter = adapter,
                    )
                }
            }
            else -> {
                Timber.w("Unexpected association extra type on API $sdkInt: ${rawExtra.javaClass.name}")
                AssociationResult.UnreadableIdentity
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveBluetoothDevice(
        device: BluetoothDevice,
        fallbackName: String?,
        adapter: BluetoothAdapter?,
    ): AssociationResult {
        val rawAddress = try {
            device.address
        } catch (e: SecurityException) {
            Timber.w(e, "The address of the associated camera cannot be read without the Bluetooth permission")
            return AssociationResult.PermissionMissing
        }
        val address = normalizeUsableAddress(rawAddress)
        if (address == null) {
            Timber.w("The associated BluetoothDevice returned no usable address")
            return AssociationResult.UnreadableIdentity
        }

        var nameDenied = false
        val directName = try {
            device.name?.takeIf { it.isNotBlank() }
        } catch (e: SecurityException) {
            nameDenied = true
            Timber.w(e, "The name of the associated camera cannot be read without the Bluetooth permission")
            null
        }
        val cachedName = directName
            ?: if (!nameDenied) adapter?.let { bluetoothName(it, address) } else null
        return AssociationResult.Associated(
            AssociatedDeviceCompat(
                id = -1,
                address = address,
                name = cachedName ?: fallbackName ?: UNKNOWN_DEVICE_VALUE,
                device = device,
                bluetoothName = cachedName,
            ),
        )
    }

    suspend fun requestDeviceAssociation(
        deviceManager: CompanionDeviceManager
    ): IntentSender {
        val deviceFilter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(ScanFilter.Builder().setManufacturerData(0x012D, byteArrayOf()).build())
            .build()

        val pairingRequest: AssociationRequest = AssociationRequest.Builder()
            .addDeviceFilter(deviceFilter)
            .build()

        val result = CompletableDeferred<IntentSender>()

        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                Timber.i("Association pending")
                result.complete(intentSender)
            }

            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Timber.i("Association created: ${associationInfo.displayName} (${associationInfo.id})")
                }
            }

            override fun onFailure(errorMessage: CharSequence?) {
                result.completeExceptionally(
                    IllegalStateException(
                        errorMessage?.toString().orEmpty()
                    )
                )
            }

            override fun onDeviceFound(intentSender: IntentSender) {
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                    Timber.i("Device found")
                    // On Android <= 12 we get the device found callback instead of association pending
                    result.complete(intentSender)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val executor = Executor { it.run() }
            deviceManager.associate(pairingRequest, executor, callback)
        } else {
            deviceManager.associate(pairingRequest, callback, null)
        }

        return result.await()
    }
}
