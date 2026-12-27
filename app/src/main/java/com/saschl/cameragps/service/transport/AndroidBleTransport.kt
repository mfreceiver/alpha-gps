package com.saschl.cameragps.service.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattConnectionSettings
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.saschl.cameragps.service.transport.GattConnectionRegistry.StartResult
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationStatus
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import timber.log.Timber
import java.util.UUID

// BluetoothStatusCodes.ERROR_DEVICE_NOT_CONNECTED is hidden from the public SDK.
private const val ERROR_DEVICE_NOT_CONNECTED = 4

internal fun gattWriteStartResult(
    status: Int,
    characteristic: UUID,
    descriptor: UUID?,
    required: Boolean,
    retry: Boolean,
): StartResult {
    if (status == BluetoothStatusCodes.SUCCESS) return StartResult.Started
    val busy = status == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY
    val message = when {
        retry -> "GATT write BUSY retry rejected"
        busy -> "GATT write BUSY"
        else -> "GATT write not initiated"
    }
    val detail = "%s: characteristic=%s descriptor=%s required=%b status=%d"
    if (status == ERROR_DEVICE_NOT_CONNECTED && !retry) {
        Timber.d(detail, message, characteristic, descriptor, required, status)
    } else {
        Timber.w(detail, message, characteristic, descriptor, required, status)
    }
    return if (busy) StartResult.Busy else StartResult.Rejected
}

internal fun wifiMtuRequestFor(cachedMtu: Int?): Int? {
    // The reported credential-read failure was logged without an MTU change.
    // A response that fills MTU - 1 bytes triggers a Read Blob. Leave room so the
    // longest password (3 header bytes + 63 password bytes) fits without a continuation.
    return if (cachedMtu == null || cachedMtu < 68) 517 else null
}

/**
 * Android implementation of [CameraBleTransport] over BluetoothGatt.
 *
 * Owns the GATT connection registry (bond check + `autoConnect = true`,
 * absorbed from the former `CameraConnectionManager`) and the GATT callback;
 * all sequencing/orchestration lives in the shared layer. GATT callbacks
 * feed the event channel only through [GattConnectionRegistry.update], whose
 * monitor serializes them with retirement/replacement and verifies the
 * callback's handle is still the address's current connection — a late
 * callback of a closed or superseded GATT is dropped instead of corrupting
 * the state (or events) of the connection that owns the address now.
 *
 * An ordinary disconnect parks the handle for autoConnect. Unanswered GPS setup
 * operations and unanswered location writes require a fresh handle so their callbacks cannot
 * answer a later operation.
 */
class AndroidBleTransport(
    private val context: Context,
    private val bluetoothManager: BluetoothManager,
) : CameraBleTransport {

    private companion object {
        const val GATT_BUSY_RETRY_DELAY_MS = 100L
    }

    private val eventChannel = Channel<BleTransportEvent>(Channel.UNLIMITED)
    private val registry = GattConnectionRegistry<BluetoothGatt>()
    override val events: Flow<BleTransportEvent> = eventChannel.receiveAsFlow().filter { event ->
        // The channel may still contain a Connected from a handle just retired by a timeout.
        event !is BleTransportEvent.Connected || registry.entry(event.identifier)?.let { !it.replacementPending && it.handle === event.handle } == true
    }

    fun connect(mac: String): Boolean = connectWithResult(mac) == ConnectStartResult.Started

    @SuppressLint("MissingPermission")
    override fun connectWithResult(mac: String): ConnectStartResult {
        val address = mac.uppercase()
        if (registry.has(address)) {
            return ConnectStartResult.Started
        }

        val adapter = bluetoothManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            Timber.w("Bluetooth adapter is disabled; cannot connect to %s", address)
            return ConnectStartResult.BluetoothOff
        }

        try {
            val device: BluetoothDevice = adapter.getRemoteDevice(address)
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                Timber.w("Device %s is not paired (bondState=%d). Cannot connect.", address, device.bondState)
                return ConnectStartResult.BondLost
            }
            val gatt = createGatt(device) ?: return ConnectStartResult.GattFailure
            if (!registry.register(address, gatt)) {
                // Lost a connect race for this address: the older handle keeps it.
                runCatching { gatt.close() }
            }
        } catch (e: SecurityException) {
            Timber.e("SecurityException while connecting to device $address: ${e.message}")
            return ConnectStartResult.PermissionMissing
        }

        return ConnectStartResult.Started
    }

    @SuppressLint("MissingPermission")
    private fun createGatt(device: BluetoothDevice): BluetoothGatt? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            device.connectGatt(
                BluetoothGattConnectionSettings.Builder()
                    .setAutoConnectEnabled(true)
                    .setTransport(BluetoothDevice.TRANSPORT_LE)
                    .setAutomaticMtuEnabled(true)
                    .build(),
                context.mainExecutor,
                gattCallback
            )
        } else {
            // Same serialization as the new API's main executor: a main-looper handler
            // keeps every legacy callback ordered with the registry's own monitor use.
            device.connectGatt(
                context,
                true,
                gattCallback,
                BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M,
                Handler(Looper.getMainLooper())
            )
        }
    }

    private fun replaceRetiredLocation(address: String, entry: GattConnectionRegistry.Entry<BluetoothGatt>) {
        closeGatt(entry.gatt)
        val replacement = try {
            createGatt(entry.gatt.device)
        } catch (e: RuntimeException) {
            Timber.w(e, "Unable to replace retired GATT for %s", address)
            null
        }
        if (!registry.finishReplacement(address, entry, replacement) && replacement != null) closeGatt(replacement)
    }

    /** `true` if a GATT handle exists for this device (connected or waiting for autoConnect). */
    override fun hasConnection(mac: String): Boolean = registry.has(mac.uppercase())

    override fun linkEpoch(mac: String): Long = registry.linkEpoch(mac.uppercase())

    override fun disconnectAll() {
        registry.retireAll().forEach { closeGatt(it.gatt) }
    }

    /**
     * The user disconnects exactly this camera: forget the handle, really close the GATT (no
     * autoConnect left behind) and tell the orchestrator the link is gone. Other cameras are
     * untouched, and late callbacks of the closed handle are dropped — the retire and every
     * still-running callback update serialize on the registry's monitor, so this synthetic
     * Disconnected can never end up ahead of an event the old handle had already begun emitting.
     *
     * @return true when a connection existed.
     */
    override fun disconnectDevice(mac: String): Boolean {
        val address = mac.uppercase()
        val connection = registry.retire(address) ?: return false
        closeGatt(connection.gatt)
        eventChannel.trySend(
            BleTransportEvent.Disconnected(
                address,
                statusCode = null,
                isManual = true,
                statusUnavailableReason = "local GATT close",
            ),
        )
        return true
    }

    /**
     * Mark a device inactive without closing the GATT (autoConnect keeps
     * listening for the camera). Emits a synthetic Disconnected event so the
     * orchestrator clears the session.
     */
    override fun pauseDevice(mac: String) {
        val address = mac.uppercase()
        val (tainted, wasActive) = registry.pauseForUser(address)
        if (tainted != null) closeGatt(tainted.gatt)
        if (wasActive) {
            eventChannel.trySend(
                BleTransportEvent.Disconnected(
                    address,
                    statusCode = null,
                    isManual = true,
                    statusUnavailableReason = "link paused locally",
                ),
            )
        }
    }

    /** Number of devices with a live (resumed) connection. */
    fun connectedCount(): Int = registry.activeCount()

    /** `true` when the device has a GATT handle whose link is inactive (parked on autoConnect). */
    override fun isHandleParked(mac: String): Boolean =
        registry.entry(mac.uppercase())?.isActive == false

    /**
     * Closes the parked handle of a camera that is gone and will not come back on its own
     * (absent, "keep active" off): removed from the registry so it stops counting as connection
     * demand, autoConnect cancelled, GATT really closed. A no-op while the link is active or the
     * handle is already gone.
     *
     * A handle that never got past its initial connect still has an upper-layer session stuck in
     * `Connecting` — no Disconnected was ever delivered for it — so retiring it emits a synthetic
     * [BleTransportEvent.Disconnected] to end that session (the camera is gone; a later manual
     * Connect starts fresh). A handle that already reported its disconnect (parked after a real
     * callback or a pause) needs no second event.
     *
     * @return true when a parked handle was retired.
     */
    override fun retireParkedHandle(mac: String): Boolean =
        registry.retireParkedConnection(mac, close = ::closeGatt, emit = { eventChannel.trySend(it) })

    /**
     * Cancels a page's connection attempt by retiring only the not-yet-ready handle of [mac]: a
     * pending connect, a handshake in flight, or a parked autoConnect. A handle that already became
     * ready is left alone (the late cancel is a no-op), and no other camera is touched.
     *
     * @return true when a not-ready handle was retired.
     */
    override fun retireConnectingHandle(mac: String, isReady: (String) -> Boolean): Boolean {
        val address = mac.uppercase()
        return registry.retireConnecting(
            address,
            isReady = { isReady(address) },
            close = ::closeGatt,
            onDisconnected = {
                eventChannel.trySend(
                    BleTransportEvent.Disconnected(
                        address,
                        statusCode = null,
                        statusUnavailableReason = "connection attempt cancelled",
                    ),
                )
            },
        )
    }

    /**
     * Number of registered GATT handles, whatever their state: active links, connects still
     * pending and handles parked on `autoConnect` waiting for the camera to reappear. This is
     * the number shutdown eligibility must look at — counting only active links would stop the
     * whole service (and kill every GATT) while another camera is still connecting.
     */
    override fun connectionCount(): Int = registry.size

    /**
     * Drop back to the default connection parameters once the handshake is done —
     * the periodic location writes do not need the short interval, and holding it
     * costs battery on both the phone and the camera.
     */
    @SuppressLint("MissingPermission")
    override fun relaxConnection(mac: String) {
        val connection = registry.entry(mac.uppercase()) ?: return
        if (!connection.isActive) return
        // The permission can be taken back between the handshake and this call. The interval
        // then stays short, which costs battery and nothing else. A later operation the stack
        // refuses fails through its own path; disconnect and retirement still follow the usual
        // callbacks, timeouts or the user.
        try {
            if (!connection.gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)) {
                Timber.w("Could not relax connection priority for %s", mac)
            }
        } catch (e: SecurityException) {
            Timber.w(e, "Bluetooth permission lost before the connection priority could be relaxed for %s", mac)
        }
    }

    // ---------------------------------------------------------------------------
    // BlePeripheralTransport
    // ---------------------------------------------------------------------------

    override fun isConnected(identifier: String): Boolean =
        registry.isActive(identifier.uppercase())

    override fun currentMtu(identifier: String): Int? = registry.entry(identifier.uppercase())?.mtu

    override fun wifiMtuRequest(identifier: String): Int? =
        wifiMtuRequestFor(currentMtu(identifier))

    @SuppressLint("MissingPermission")
    override fun initiateMtuRequest(identifier: String, mtu: Int): Boolean {
        val connection = registry.entry(identifier.uppercase()) ?: return false
        return connection.isActive && startGattOperation(false) { connection.gatt.requestMtu(mtu) }
    }

    @SuppressLint("MissingPermission")
    override fun initiateReadRssi(identifier: String): Boolean {
        val connection = registry.entry(identifier.uppercase()) ?: return false
        return connection.isActive && startGattOperation(false) { connection.gatt.readRemoteRssi() }
    }

    override fun hasCharacteristic(identifier: String, characteristicUuid: String): Boolean {
        val connection = registry.entry(identifier.uppercase()) ?: return false
        return findCharacteristic(connection.gatt, characteristicUuid) != null
    }

    override fun supportsWriteWithResponse(
        identifier: String,
        characteristicUuid: String
    ): Boolean {
        val connection = registry.entry(identifier.uppercase()) ?: return false
        val characteristic = findCharacteristic(connection.gatt, characteristicUuid) ?: return false
        return characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
    }

    @SuppressLint("MissingPermission")
    override suspend fun initiateOperation(
        identifier: String,
        operation: BleOperation,
        token: BleOperationToken,
        canRetry: () -> Boolean,
    ): Boolean =
        registry.startOperation(identifier.uppercase(), operation, token, awaitBusyRetry = {
            delay(GATT_BUSY_RETRY_DELAY_MS)
            canRetry()
        }) { gatt, retry ->
            startGattOperation(StartResult.Rejected) {
                when (operation) {
                    BleOperation.DiscoverServices -> gatt.discoverServices().toStartResult()
                    is BleOperation.Read -> {
                        val characteristic = findCharacteristic(gatt, operation.characteristicUuid)
                            ?: return@startGattOperation StartResult.Rejected
                        Timber.d("Issuing read of %s to the stack", operation.characteristicUuid)
                        gatt.readCharacteristic(characteristic).toStartResult()
                    }
                    is BleOperation.Write -> {
                        val characteristic = findCharacteristic(gatt, operation.characteristicUuid)
                            ?: return@startGattOperation StartResult.Rejected
                        writeCharacteristicCompat(gatt, characteristic, operation.value, token.isRequiredHandshakeStep, retry)
                    }
                    is BleOperation.Subscribe -> subscribe(gatt, operation, token.isRequiredHandshakeStep, retry)
                    is BleOperation.RequestMtu -> StartResult.Rejected // separately negotiated
                }
            }
        }

    @SuppressLint("MissingPermission")
    private fun subscribe(
        gatt: BluetoothGatt,
        operation: BleOperation.Subscribe,
        required: Boolean,
        retry: Boolean,
    ): StartResult {
        val characteristic = findCharacteristic(gatt, operation.characteristicUuid) ?: return StartResult.Rejected
        val descriptor = characteristic.getDescriptor(UUID.fromString(SonyBluetoothConstants.CCCD_UUID))
            ?: return StartResult.Rejected
        // Local notification routing was already configured before the first CCCD attempt.
        if (!retry && !gatt.setCharacteristicNotification(characteristic, operation.enable)) return StartResult.Rejected
        val value = if (operation.enable) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        }
        return writeDescriptorCompat(gatt, descriptor, value, required, retry)
    }

    override fun retireUnansweredOperation(identifier: String, token: BleOperationToken) {
        val address = identifier.uppercase()
        val connection = registry.retireOperation(address, token) {
            eventChannel.trySend(BleTransportEvent.Disconnected(address, statusCode = null,
                statusUnavailableReason = "unanswered location write"))
        } ?: return
        Timber.w("Retiring GATT after an unanswered GPS operation")
        if (connection.replacementPending) replaceRetiredLocation(address, connection) else closeGatt(connection.gatt)
    }

    /**
     * Releases a handle the registry has already given up: disconnect, then close, each asked for
     * on its own so a refused first step never keeps the second from being asked for. No permission
     * check stands in front of the calls on purpose: the system can take the connect permission back
     * between any check and the call, and a [SecurityException] from either call only means the
     * stack refused a handle this app has stopped counting. Each call deals with that where it is
     * made, logs it and moves on; a stack that fails for some other reason gets the same answer,
     * because the handle's owner has already been told that it is gone.
     */
    private fun closeGatt(gatt: BluetoothGatt) {
        try {
            gatt.disconnect()
        } catch (e: SecurityException) {
            Timber.w(e, "Bluetooth permission lost before the GATT could be disconnected")
        } catch (e: RuntimeException) {
            Timber.w(e, "Bluetooth stack failed before the GATT could be disconnected")
        }
        try {
            gatt.close()
        } catch (e: SecurityException) {
            Timber.w(e, "Bluetooth permission lost before the GATT could be closed")
        } catch (e: RuntimeException) {
            Timber.w(e, "Bluetooth stack failed before the GATT could be closed")
        }
    }

    // Android supplies the GATT and matching attribute but no request ID. The response slot accepts
    // one callback. A setup timeout must retire that GATT before another same-attribute request.
    private fun emitAttResponse(
        gatt: BluetoothGatt,
        response: BleTransportEvent.AttResponse,
        onMatched: (mtu: Int) -> Unit = {},
    ) {
        val delivered = registry.update(gatt, response.identifier) { entry ->
            val event = entry.operation?.complete(response) ?: return@update false
            onMatched(entry.mtu)
            eventChannel.trySend(event).isSuccess
        }
        if (delivered != true) Timber.d("Ignoring stale, duplicate or unmatched ATT response")
    }

    private inline fun <T> startGattOperation(rejected: T, start: () -> T): T = try {
        start()
    } catch (e: SecurityException) {
        Timber.w(e, "Bluetooth permission lost before GATT operation could start")
        rejected
    }

    // ---------------------------------------------------------------------------
    // GATT callback — feeds the event channel only, on the main thread (both connect branches)
    // ---------------------------------------------------------------------------

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val address = gatt.device.address.uppercase()

            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                // The event is emitted inside the registry's monitor: it can never land after
                // the synthetic Disconnected of a retire/reconnect that races this callback.
                val activated = registry.activate(gatt, address) {
                    eventChannel.trySend(BleTransportEvent.Connected(address, it.handle))
                }
                if (!activated) return
                Timber.i("Connected to device with status %d", status)
                // Discovery + handshake are dozens of sequential ATT round trips,
                // each costing one connection interval (~50ms at the default).
                // Request the short interval for setup; relaxConnection() drops
                // it again after the handshake to save battery. The permission may already be
                // gone here, between the check that let the connect through and this call: an
                // exception on the app's main thread would end the process, so the link keeps
                // the camera's interval. A later operation the stack refuses fails through its
                // own path; disconnect and retirement still follow the usual callbacks, timeouts
                // or the user.
                try {
                    if (!gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)) {
                        Timber.w("Could not request high connection priority for %s", address)
                    }
                } catch (e: SecurityException) {
                    Timber.w(e, "Bluetooth permission lost before the high connection priority could be requested for %s", address)
                }
                return
            }

            if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val retired = registry.disconnectLink(gatt, address) {
                    if (status == 19 || status == 8 || status == 0) {
                        Timber.i("Device disconnected in callback with status: $status")
                    } else {
                        Timber.e("An error happened: $status")
                    }
                    eventChannel.trySend(BleTransportEvent.Disconnected(address, status))
                }
                retired?.let { if (it.replacementPending) replaceRetiredLocation(address, it) else closeGatt(it.gatt) }
                return
            }

            Timber.d("Ignoring connection callback with status=$status and state=$newState")
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Timber.i("MTU changed for %s: mtu=%d status=%d", gatt.device.address, mtu, status)
            val address = gatt.device.address.uppercase()
            registry.update(gatt, address) {
                if (status == BluetoothGatt.GATT_SUCCESS) it.mtu = mtu
                eventChannel.trySend(BleTransportEvent.MtuChanged(address, mtu, statusOf(status)))
            }
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            val address = gatt.device.address.uppercase()
            registry.update(gatt, address) {
                eventChannel.trySend(BleTransportEvent.RssiRead(address, rssi, statusOf(status)))
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Timber.i("Services discovered for ${gatt.device.address} with status $status")
            emitAttResponse(
                gatt,
                BleTransportEvent.ServicesDiscovered(
                    gatt.device.address.uppercase(), status == BluetoothGatt.GATT_SUCCESS,
                ),
            )
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic?,
            status: Int,
        ) {
            val uuid = characteristic?.uuid?.toString() ?: return
            emitAttResponse(
                gatt,
                BleTransportEvent.CharacteristicWritten(gatt.device.address.uppercase(), uuid, statusOf(status)),
            )
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                emitCharacteristicRead(
                    gatt,
                    characteristic,
                    characteristic.value ?: ByteArray(0),
                    status
                )
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            emitCharacteristicRead(gatt, characteristic, value, status)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            Timber.d("Characteristic changed: %s, bytes=%d", characteristic.uuid, value.size)
            registry.update(gatt, gatt.device.address.uppercase()) {
                eventChannel.trySend(
                    BleTransportEvent.CharacteristicChanged(
                        gatt.device.address.uppercase(),
                        characteristic.uuid.toString(),
                        value,
                    )
                )
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            val address = gatt.device.address.uppercase()
            val characteristicUuid = descriptor.characteristic.uuid.toString()
            Timber.d("Descriptor write completed for ${gatt.device.address} with status $status")
            if (descriptor.uuid.toString() != SonyBluetoothConstants.CCCD_UUID) return
            val delivered = registry.update(gatt, address) { entry ->
                val subscription = entry.operation?.request as? BleOperation.Subscribe ?: return@update false
                val response = BleTransportEvent.SubscriptionChanged(address, characteristicUuid, subscription.enable, statusOf(status))
                val event = entry.operation?.complete(response) ?: return@update false
                eventChannel.trySend(event).isSuccess
            }
            if (delivered != true) Timber.d("Ignoring stale, duplicate or unmatched ATT subscription response")
        }

        private fun emitCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            Timber.d("Read response for %s with status %d", characteristic.uuid, status)
            val address = gatt.device.address.uppercase()
            emitAttResponse(
                gatt,
                BleTransportEvent.CharacteristicRead(address, characteristic.uuid.toString(), value, statusOf(status)),
            ) { mtu ->
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    Timber.w(
                        "BLE read failed: characteristic=%s status=%d mtu=%d",
                        characteristic.uuid, status, mtu,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------------------
    // Helpers (write compat absorbed from the former BluetoothGattUtils)
    // ---------------------------------------------------------------------------

    private fun statusOf(status: Int): BleOperationStatus = when (status) {
        BluetoothGatt.GATT_SUCCESS -> BleOperationStatus.Success

        SonyBluetoothConstants.ATT_ERROR_INSUFFICIENT_AUTHENTICATION,
        SonyBluetoothConstants.ATT_ERROR_INSUFFICIENT_ENCRYPTION,
            -> BleOperationStatus.AuthError

        else -> BleOperationStatus.Failure
    }

    private fun findCharacteristic(
        gatt: BluetoothGatt,
        uuid: String,
    ): BluetoothGattCharacteristic? {
        val target = UUID.fromString(uuid)
        return gatt.services?.flatMap { it.characteristics }?.find { it.uuid == target }
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        required: Boolean,
        retry: Boolean,
    ): StartResult {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val result = gatt.writeCharacteristic(characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            gattWriteStartResult(result, characteristic.uuid, null, required, retry)
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = value
            @Suppress("DEPRECATION")
            val result = gatt.writeCharacteristic(characteristic)
            if (!result) {
                Timber.e("Writing characteristic failed (legacy API)")
            }
            result.toStartResult()
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
        required: Boolean,
        retry: Boolean,
    ): StartResult {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val result = gatt.writeDescriptor(descriptor, value)
            gattWriteStartResult(result, descriptor.characteristic.uuid, descriptor.uuid, required, retry)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            val result = gatt.writeDescriptor(descriptor)
            if (!result) {
                Timber.e("Writing descriptor failed (legacy API)")
            }
            result.toStartResult()
        }
    }

    private fun Boolean.toStartResult() = if (this) StartResult.Started else StartResult.Rejected
}
