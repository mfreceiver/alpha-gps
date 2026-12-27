package com.sasch.cameragps.sharednew.remote.wifi

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

}
