package com.sasch.cameragps.sharednew.ui.device

import com.sasch.cameragps.sharednew.bluetooth.BleFailureReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi

enum class DeviceConnectionAction { Connect, Disconnect, Photo }

enum class DeviceConnectionAcceptance { NewAttempt, JoinedAttempt }

sealed interface DeviceConnectionRejection {
    data object NeedsConnect : DeviceConnectionRejection
    data object AssociationChanged : DeviceConnectionRejection
    data class Unavailable(val reason: BleFailureReason) : DeviceConnectionRejection
}

sealed interface DeviceConnectionOutcome {
    data object Connected : DeviceConnectionOutcome
    data object Disconnected : DeviceConnectionOutcome
    data class Failed(val reason: BleFailureReason) : DeviceConnectionOutcome
    data object Cancelled : DeviceConnectionOutcome
}

data class DeviceConnectionTerminal(val requestId: String, val outcome: DeviceConnectionOutcome)

/** In-process receipt. Cancelling an await only abandons that caller's wait. */
sealed interface DeviceConnectionReceipt {
    val requestId: String
    suspend fun awaitTerminal(): DeviceConnectionTerminal
    fun abandon() = Unit

    @OptIn(ExperimentalCoroutinesApi::class)
    class Accepted(
        override val requestId: String,
        val acceptance: DeviceConnectionAcceptance,
        attempt: Deferred<DeviceConnectionOutcome>,
    ) : DeviceConnectionReceipt {
        private val terminal = CompletableDeferred<DeviceConnectionTerminal>()
        private val subscription = attempt.invokeOnCompletion { cause ->
            val outcome = if (cause == null) attempt.getCompleted() else DeviceConnectionOutcome.Cancelled
            terminal.complete(DeviceConnectionTerminal(requestId, outcome))
        }

        override suspend fun awaitTerminal() = terminal.await()

        override fun abandon() {
            if (terminal.complete(DeviceConnectionTerminal(requestId, DeviceConnectionOutcome.Cancelled))) {
                subscription.dispose()
            }
        }
    }

    data class Rejected(
        override val requestId: String,
        val reason: DeviceConnectionRejection,
    ) : DeviceConnectionReceipt {
        override suspend fun awaitTerminal() = DeviceConnectionTerminal(
            requestId,
            when (reason) {
                is DeviceConnectionRejection.Unavailable -> DeviceConnectionOutcome.Failed(reason.reason)
                DeviceConnectionRejection.NeedsConnect, DeviceConnectionRejection.AssociationChanged ->
                    DeviceConnectionOutcome.Cancelled
            },
        )
    }
}
