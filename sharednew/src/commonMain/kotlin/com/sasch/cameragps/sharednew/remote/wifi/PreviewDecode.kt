package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// A native decoder may ignore cancellation until it returns. Keep its worker independent of the
// caller so cancellation releases the viewer immediately, but never run two such decodes at once.
@OptIn(ExperimentalCoroutinesApi::class)
private val previewDecodeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

internal suspend fun <T> decodeScreenPreview(decode: (() -> Boolean) -> T): T {
    val caller = currentCoroutineContext()[Job] ?: error("Preview requires a job")
    caller.ensureActive()
    val work = previewDecodeScope.async {
        caller.ensureActive()
        decode { !caller.isActive }
    }
    return try {
        work.await()
    } finally {
        work.cancel()
    }
}
