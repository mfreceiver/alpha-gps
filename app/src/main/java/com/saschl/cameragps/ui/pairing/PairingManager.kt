package com.saschl.cameragps.ui.pairing

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresPermission
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.saschl.cameragps.debug.DebugHooks
import com.saschl.cameragps.service.AssociatedDeviceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * The real bond state of [address] right now: the permission, the adapter, Bluetooth power, then
 * the bond itself. It is the only thing a decision is ever made on. A list may show a snapshot of
 * it; a camera that was paired stays paired only until someone removes the pairing.
 */
@SuppressLint("MissingPermission") // the permission is the first thing this reads
internal fun readBondState(context: Context, address: String): PairingBondState {
    val overrides = DebugHooks.overrides
    if (overrides?.isVirtual(address) == true) {
        return if (overrides.isBonded(address)) PairingBondState.Bonded else PairingBondState.Unbonded
    }
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
        PackageManager.PERMISSION_GRANTED
    ) {
        return PairingBondState.PermissionMissing
    }
    val adapter = context.getSystemService<BluetoothManager>()?.adapter
        ?: return PairingBondState.Unavailable
    if (!adapter.isEnabled) return PairingBondState.BluetoothOff
    return try {
        when (adapter.getRemoteDevice(address).bondState) {
            BluetoothDevice.BOND_BONDED -> PairingBondState.Bonded
            BluetoothDevice.BOND_BONDING -> PairingBondState.Bonding
            else -> PairingBondState.Unbonded
        }
    } catch (e: SecurityException) {
        // Revoked between the check above and the call.
        PairingBondState.PermissionMissing
    } catch (e: IllegalArgumentException) {
        // Not a Bluetooth address.
        PairingBondState.Unavailable
    }
}

/** The bond reads, the pairing call and the bond broadcasts of one address, as Android has them. */
private class AndroidPairingPlatform(
    private val context: Context,
    private val address: String,
) : PairingPlatform {
    override fun readBondState(): PairingBondState = readBondState(context, address)

    // The permission is read by readBondState() first; a revocation under the call is caught there.
    @SuppressLint("MissingPermission")
    override fun createBond(): Boolean {
        val adapter = context.getSystemService<BluetoothManager>()?.adapter ?: return false
        if (!adapter.isEnabled) return false
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            return false
        }
        return try {
            device.createBond()
        } catch (e: SecurityException) {
            Timber.w(e, "The Bluetooth permission went away before the pairing could start")
            false
        } catch (e: Exception) {
            Timber.w(e, "The system did not start the pairing")
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun registerSignalListener(onSignal: (PairingBondSignal) -> Unit): (() -> Unit)? {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val address = try {
                    IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        ?.address.orEmpty()
                } catch (e: SecurityException) {
                    Timber.w(e, "A bond broadcast arrived without the Bluetooth permission")
                    return
                }
                onSignal(
                    PairingBondSignal(
                        address = address,
                        state = intent.bondBroadcast(BluetoothDevice.EXTRA_BOND_STATE),
                        previous = intent.bondBroadcast(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE),
                    ),
                )
            }
        }
        try {
            // Only the system sends this broadcast. The bond store, not the broadcast, decides
            // anything, so a broadcast that is not about this camera changes nothing either.
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (e: RuntimeException) {
            // Reported to the request as "no listener": it fails in a way the user can retry,
            // instead of starting a pairing whose broadcasts nobody would hear.
            Timber.w(e, "Could not listen for the bond state")
            return null
        }
        return {
            runCatching { context.unregisterReceiver(receiver) }
                .onFailure { Timber.w(it, "Could not unregister the bond state receiver") }
        }
    }

    private fun Intent.bondBroadcast(extra: String): PairingBondBroadcast =
        when (getIntExtra(extra, Int.MIN_VALUE)) {
            BluetoothDevice.BOND_NONE -> PairingBondBroadcast.None
            BluetoothDevice.BOND_BONDING -> PairingBondBroadcast.Bonding
            BluetoothDevice.BOND_BONDED -> PairingBondBroadcast.Bonded
            else -> PairingBondBroadcast.Other
        }
}

/** Deadlines run on the composition's own scope: leaving the composition cancels them with it. */
private class CompositionPairingScheduler(private val scope: CoroutineScope) : PairingScheduler {
    override fun schedule(delayMillis: Long, block: () -> Unit): () -> Unit {
        val job = scope.launch {
            delay(delayMillis)
            block()
        }
        return { job.cancel() }
    }
}

/** What the host did once the bond of a request was confirmed. */
internal sealed interface PairingHandoff {
    /** The host is still working; the dialog keeps waiting. */
    data object Running : PairingHandoff

    data class Done(val result: PairingHandoffResult) : PairingHandoff
}

@Stable
private class PairingDialogState {
    var stage by mutableStateOf<PairingStage>(PairingStage.Reading)
        private set
    var handoff by mutableStateOf<PairingHandoff?>(null)
        private set

    /** A step of this request has been shown; a camera that was already paired keeps this false. */
    var shown by mutableStateOf(false)
        private set

    fun onStage(stage: PairingStage) {
        this.stage = stage
        if (stage.isDialogStage) shown = true
    }

    /** The bond is confirmed and the host takes over. */
    fun handingOver() {
        handoff = PairingHandoff.Running
    }

    /** The host finished its part. */
    fun handedOver(result: PairingHandoffResult) {
        handoff = PairingHandoff.Done(result)
    }
}

/**
 * Runs one pairing [request] for the camera called [deviceName] and shows its dialog as an in-page
 * overlay.
 *
 * The request is owned by this composition: a new owner starts a new attempt, and leaving the
 * composition retires the attempt (listener gone, deadline cancelled, nothing reported). The
 * attempt is started by an effect of the composition itself; the bond check is never handed to
 * another scope.
 *
 * - [onBonded] is the success exit. It runs once per request, after the bond store confirmed the
 *   bond for this address; the dialog keeps waiting until it returns.
 * - [onClosed] is the cancel exit: the user left the request, or closed its result. A camera that
 *   was already paired asks nothing of the user, so nothing is shown and nothing stays open. The
 *   same goes for a request a Connect button asked for once it succeeded: its page shows the
 *   connection that was started, so the request closes without a result to dismiss.
 *
 * A request that was already taken when this composition found it (restored after a process
 * death) is never handed over again: only a result the user still has to act on is shown.
 *
 * A request that could do nothing (Bluetooth off, permission missing) reads the bond again when the
 * user comes back to the app and whenever [surroundingsChanged] changes (the host passes its
 * Bluetooth state and whether the association list can still be read): that is how the user gets on
 * after fixing it. Like the first read, it only asks for a confirmation and never starts a pairing
 * by itself. The same change makes a running wait notice that the bond cannot be read any more, so
 * the dialog keeps that reason (and its way to fix it) instead of timing out.
 */
@Composable
internal fun PairingManager(
    request: PendingPairingRequest,
    deviceName: String,
    onBonded: suspend () -> PairingHandoffResult,
    onClosed: () -> Unit,
    /**
     * A different value means something outside the request changed, e.g. Bluetooth came back or
     * the association list can no longer be read.
     */
    surroundingsChanged: Any? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = request.owner
    val currentOnBonded by rememberUpdatedState(onBonded)
    val currentOnClosed by rememberUpdatedState(onClosed)

    val state = remember(owner) {
        PairingDialogState().also { dialog ->
            if (request.consumed) {
                dialog.handedOver(request.result ?: PairingHandoffResult.ConnectManually)
            }
        }
    }
    val attempt = remember(owner) {
        PairingAttempt(
            owner = owner,
            platform = AndroidPairingPlatform(context.applicationContext, owner.address),
            scheduler = CompositionPairingScheduler(scope),
            onStageChanged = state::onStage,
            onFinished = { outcome ->
                when (outcome) {
                    PairingOutcome.Bonded -> {
                        state.handingOver()
                        // The host's part runs in the composition's scope: it ends with the request.
                        scope.launch {
                            val result = try {
                                currentOnBonded()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // The camera is paired; only the host's part failed. End the wait and
                                // point at Connect instead of leaving the dialog spinning.
                                Timber.e(e, "Pairing handoff failed")
                                PairingHandoffResult.ConnectManually
                            }
                            state.handedOver(result)
                        }
                    }

                    PairingOutcome.Cancelled -> currentOnClosed()
                }
            },
            log = { Timber.i(it) },
        )
    }

    DisposableEffect(owner) {
        if (!request.consumed) attempt.start()
        onDispose { attempt.retire() }
    }

    // Coming back from the system Bluetooth or permission settings, or Bluetooth coming back on
    // its own: a request that could do nothing reads the bond again. Nothing else is re-read
    // without the user asking.
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(owner, lifecycleState, surroundingsChanged) {
        if (lifecycleState == Lifecycle.State.RESUMED) attempt.resume()
    }

    val view = pairingView(state.stage, state.handoff)
    // A success closes by itself where there is nothing left for the user; everything else that
    // is shown is a step the user has seen, or the one result they have to act on.
    val closesByItself = closesByItself(view, state.shown, request.source)
    val visible = when {
        view == null -> false
        closesByItself -> false
        else -> view == PairingView.ConnectManually || state.shown
    }
    if (visible && view != null) {
        PairingDialog(
            deviceName = deviceName,
            view = view,
            onConfirm = attempt::confirm,
            // Once the bond is confirmed the attempt is over; only the host's part may still run.
            onCancel = if (state.handoff == null) attempt::cancel else null,
            onClose = onClosed,
        )
    }
    // A camera that was paired already, and a Connect request whose camera is being connected
    // now: the request closes itself instead of staying open where nobody needs it.
    if (closesByItself) {
        LaunchedEffect(owner) { currentOnClosed() }
    }
}

@RequiresPermission(allOf = [Manifest.permission.BLUETOOTH_CONNECT])
fun startDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    device: AssociatedDeviceCompat
) {
    startDevicePresenceObservation(deviceManager, device.address, device.id)
}

/**
 * Same, for an association read from the system at the time of the call. [associationId] is the
 * companion association id where the platform has one (API 33+); before that only [address]
 * identifies the camera.
 */
internal fun startDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    address: String,
    associationId: Int,
) {
    if (DebugHooks.overrides?.isVirtual(address) == true) return
    Timber.i("Starting device presence observation")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        deviceManager.startObservingDevicePresence(
            ObservingDevicePresenceRequest.Builder().setAssociationId(associationId).build()
        )
    } else {
        @Suppress("DEPRECATION")
        deviceManager.startObservingDevicePresence(address)
    }
}

/**
 * Stops the presence observation of a camera the user manually disconnected, so the system no
 * longer starts the service when it appears. [startDevicePresenceObservation] restores it.
 */
fun stopDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    device: AssociatedDeviceCompat
) {
    Timber.i("Stopping device presence observation for ${device.name}")
    stopDevicePresenceObservation(deviceManager, device.address, device.id)
}

/**
 * Same, for an association resolved at the time of the call. A page's ViewModel can outlive the
 * association it was created for, so its presence changes must not use an object captured earlier.
 */
internal fun stopDevicePresenceObservation(
    deviceManager: CompanionDeviceManager,
    address: String,
    associationId: Int,
) {
    if (DebugHooks.overrides?.isVirtual(address) == true) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        deviceManager.stopObservingDevicePresence(
            ObservingDevicePresenceRequest.Builder().setAssociationId(associationId).build()
        )
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        @Suppress("DEPRECATION")
        deviceManager.stopObservingDevicePresence(address)
    }
}
