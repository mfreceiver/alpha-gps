package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore

internal class PreviewDecodeCoordinator(dispatcher: CoroutineDispatcher) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val permit = Semaphore(1)

    suspend fun <T> decode(decode: (() -> Boolean) -> T): T {
        val caller = currentCoroutineContext()[Job] ?: error("Preview requires a job")
        caller.ensureActive()
        // Waiting callers never submit their captured image to the worker queue.
        permit.acquire()
        val work = try {
            scope.async {
                caller.ensureActive()
                decode { !caller.isActive }
            }
        } catch (failure: Throwable) {
            permit.release()
            throw failure
        }
        // Completion also covers cancellation before the dispatched coroutine starts. If native
        // decoding is already running, completion waits until it really returns.
        work.invokeOnCompletion { permit.release() }
        return try {
            work.await()
        } finally {
            work.cancel()
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private val previewDecoder = PreviewDecodeCoordinator(Dispatchers.Default.limitedParallelism(1))

internal suspend fun <T> decodeScreenPreview(decode: (() -> Boolean) -> T): T =
    previewDecoder.decode(decode)
