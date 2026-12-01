package com.saschl.cameragps.service.coordinator

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Confined to the companion service's main dispatcher, including appearance and loss callbacks. */
internal class PresenceStartRequests(
    private val scope: CoroutineScope,
    private val findEnabled: suspend (String) -> Boolean?,
    private val onLookupFailure: (Exception) -> Unit,
) {
    private val pending = mutableMapOf<Any, Job>()

    fun appeared(key: Any, address: String?, startIfCurrent: suspend () -> Unit): Job {
        disappeared(key)
        return scope.launch(start = CoroutineStart.LAZY) {
            try {
                val enabled = address?.let {
                    try {
                        withTimeoutOrNull(1_500L) {
                            // A suspended initial read can return a snapshot taken before a user
                            // disconnect. Check again before handing over to the foreground service.
                            if (findEnabled(it) == false) false else findEnabled(it)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onLookupFailure(e)
                        null
                    }
                }
                ensureActive()
                // Unknown/slow reads still reach the service, which checks again before GATT.
                if (isConnectAllowed(enabled)) startIfCurrent()
            } finally {
                if (pending[key] === coroutineContext.job) pending.remove(key)
            }
        }.also {
            pending[key] = it
            it.start()
        }
    }

    fun disappeared(key: Any) {
        pending.remove(key)?.cancel()
    }
}
