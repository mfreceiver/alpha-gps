package com.saschl.cameragps.service.coordinator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Confined to the companion service's main dispatcher, including appearance and loss callbacks. */
internal class PresenceStartRequests(
    private val scope: CoroutineScope,
) {
    private val pending = mutableMapOf<Any, Job>()

    fun appeared(key: Any, startIfCurrent: suspend () -> Unit): Job {
        disappeared(key)
        return scope.launch(start = CoroutineStart.LAZY) {
            try {
                startIfCurrent()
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

    /** The request in flight for [key], or `null` when there is none. Observation only. */
    fun pending(key: Any): Job? = pending[key]
}
