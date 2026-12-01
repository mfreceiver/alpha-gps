package com.saschl.cameragps.service.coordinator

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceStartRequestsTest {
    @Test
    fun `a slow enabled snapshot is rechecked after a manual disconnect`() = runBlocking {
        val captured = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var enabled = true
        var reads = 0
        var starts = 0
        val requests = PresenceStartRequests(this, findEnabled = {
            val snapshot = enabled
            if (reads++ == 0) {
                captured.complete(Unit)
                resume.await()
            }
            snapshot
        }, onLookupFailure = { throw it })

        val pending = requests.appeared(1, "AA:BB") { starts++ }
        captured.await()
        enabled = false
        resume.complete(Unit)
        pending.join()

        assertEquals(2, reads)
        assertEquals(0, starts)
    }

    @Test
    fun `disappearance and repeated appearance retire slow results for the same association`() = runBlocking {
        val resume = CompletableDeferred<Unit>()
        var reads = 0
        val started = mutableListOf<String>()
        val requests = PresenceStartRequests(this, findEnabled = {
            if (reads++ == 0) {
                // Model a DAO call that returns even after its caller is cancelled.
                withContext(NonCancellable) { resume.await() }
            }
            null
        }, onLookupFailure = { throw it })

        val stale = requests.appeared(1, "AA:BB") { started += "old" }
        yield()
        requests.disappeared(1)
        val current = requests.appeared(1, "AA:BB") { started += "current" }
        val other = requests.appeared(2, "CC:DD") { started += "other" }
        val repeated = requests.appeared(1, "AA:BB") { started += "repeat" }
        resume.complete(Unit)

        listOf(stale, current, other, repeated).forEach { it.join() }
        assertEquals(listOf("other", "repeat"), started)
    }
}
