package com.sasch.cameragps.sharednew.database.logging

import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals

class AttemptSummaryTest {
    private enum class End { ready, cancelled }

    @Test
    fun finishEmitsOnceAndIgnoresEverythingAfterTheSeal() {
        val lines = mutableListOf<String>()
        var now = 0L
        val attempt = AttemptSummary.begin("Seal test", nowMs = { now }, emit = { lines += it })
        attempt.put("step", "pending")
        now = 250
        attempt.put("step", "250ms/ok")
        attempt.finish(End.ready)

        // The cleanup that follows a normal result (a coroutine's finally, a disconnect) reaches
        // the same attempt again: it may neither add a field nor emit a second line.
        now = 300
        attempt.put("late", "dropped")
        attempt.finish(End.cancelled)

        assertEquals(listOf("Seal test summary attempt=${attempt.number} end=ready step=250ms/ok"), lines)
    }

    @Test
    fun numbersIncreasePerKindAndTheLineHoldsOnlyWhatWasPut() {
        val lines = mutableListOf<String>()
        var now = 0L
        fun begin(kind: String) = AttemptSummary.begin(kind, nowMs = { now }, emit = { lines += it })

        val first = begin("Number test")
        begin("Other kind")
        val second = begin("Number test")
        now = 40
        second.put("total", "${second.elapsedMs()}ms")
        second.finish(End.ready)

        assertEquals(first.number + 1, second.number)
        assertEquals(listOf("Number test summary attempt=${second.number} end=ready total=40ms"), lines)
    }

    @Test
    fun aFailingSinkNeverReachesTheAttemptItDescribes() {
        var calls = 0
        val attempt = AttemptSummary.begin("Failing sink", nowMs = { 0L }, emit = { calls++; error("sink is broken") })

        attempt.finish(End.ready)
        // Already sealed: the sink is not consulted again, so the caller's cleanup path stays untouched too.
        attempt.finish(End.cancelled)

        assertEquals(1, calls)
    }

    @Test
    fun aSinkThatThrowsACancellationExceptionDoesNotCancelTheAttemptThatEmits() {
        var calls = 0
        val attempt = AttemptSummary.begin(
            "Cancelling sink", nowMs = { 0L },
            emit = { calls++; throw CancellationException("the sink cancelled") },
        )

        // Emitting the line must not throw: the sink's exception is not a cancellation of the
        // protocol path that seals the attempt.
        attempt.finish(End.ready)

        // Sealed all the same, so the cleanup path that follows is not sent through the sink again.
        attempt.finish(End.cancelled)
        assertEquals(1, calls)
    }
}
