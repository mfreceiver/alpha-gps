package com.sasch.cameragps.sharednew.remote.wifi

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PreviewDecodeTest {
    @Test
    fun cancellingBlockedDecodeDoesNotWaitForNativeReturn() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val old = async(start = CoroutineStart.UNDISPATCHED) {
                decodeScreenPreview {
                    started.countDown()
                    release.await()
                    1
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            withTimeout(1000) { old.cancelAndJoin() }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun swipesCancelQueuedWorkAndKeepNativeConcurrencyBounded() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val observedCancellation = AtomicBoolean()
        val queuedRan = AtomicBoolean()
        try {
            val old = async(start = CoroutineStart.UNDISPATCHED) {
                decodeScreenPreview { cancelled ->
                    val count = active.incrementAndGet()
                    maximum.updateAndGet { maxOf(it, count) }
                    started.countDown()
                    release.await()
                    observedCancellation.set(cancelled())
                    active.decrementAndGet()
                    finished.countDown()
                    1
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            withTimeout(1000) { old.cancelAndJoin() }
            val queued = async(start = CoroutineStart.UNDISPATCHED) {
                decodeScreenPreview { queuedRan.set(true); 2 }
            }
            withTimeout(1000) { queued.cancelAndJoin() }
            val latest = async(start = CoroutineStart.UNDISPATCHED) {
                decodeScreenPreview {
                    val count = active.incrementAndGet()
                    maximum.updateAndGet { maxOf(it, count) }
                    active.decrementAndGet()
                    3
                }
            }
            assertFalse(latest.isCompleted)
            release.countDown()
            assertEquals(3, withTimeout(5000) { latest.await() })
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertTrue(observedCancellation.get())
            assertFalse(queuedRan.get())
            assertEquals(1, maximum.get())
        } finally {
            release.countDown()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelledWaitersNeverSubmitTheirCapturedInputsToDecoderQueue() = runBlocking {
        val submitted = AtomicInteger()
        val worker = Dispatchers.Default.limitedParallelism(1)
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                submitted.incrementAndGet()
                worker.dispatch(context, block)
            }
        }
        val decoder = PreviewDecodeCoordinator(dispatcher)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                decoder.decode { started.countDown(); release.await(); 0 }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            first.cancelAndJoin()
            repeat(24) {
                val input = ByteArray(8 * 1024 * 1024)
                val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                    decoder.decode { input.size }
                }
                withTimeout(1000) { waiting.cancelAndJoin() }
            }
            assertEquals(1, submitted.get(), "cancelled inputs must never enter the worker queue")
        } finally {
            release.countDown()
        }
    }

    @Test
    fun cancellationBeforeWorkerStartsReleasesPermitWhenWorkerCompletes() = runBlocking {
        val tasks = ArrayDeque<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                tasks.addLast(block)
            }
        }
        val decoder = PreviewDecodeCoordinator(dispatcher)
        var oldRan = false
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            decoder.decode { oldRan = true; 1 }
        }
        assertEquals(1, tasks.size)
        withTimeout(1000) { old.cancelAndJoin() }
        val latest = async(start = CoroutineStart.UNDISPATCHED) { decoder.decode { 2 } }
        assertEquals(1, tasks.size)
        tasks.removeFirst().run()
        withTimeout(1000) { while (tasks.isEmpty()) yield() }
        assertFalse(oldRan)
        tasks.removeFirst().run()
        assertEquals(2, withTimeout(1000) { latest.await() })
    }

}
