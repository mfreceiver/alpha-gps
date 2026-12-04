package com.saschl.cameragps.service.coordinator

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationQueue
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionReplayTest {
    @Before
    fun silenceReplayLogs() {
        KmLogging.setLoggers()
    }

    @After
    fun restoreLogging() {
        KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
    }

    // Use :app:testDebugUnitTest --rerun --tests '*ConnectionReplayTest.seededConnectionReplay'
    // with ALPHAGPS_REPLAY_SEEDS=0..199 ALPHAGPS_REPLAY_LENGTHS=48,96 for a larger sweep.
    // ALPHAGPS_REPLAY_SHRINK=fast skips the exhaustive search after finding a reduced failure.
    @Test
    fun seededConnectionReplay() {
        System.getenv("ALPHAGPS_REPLAY_EVENTS")?.let {
            val checks = System.getenv("ALPHAGPS_REPLAY_CHECKS")?.let(Checks::valueOf) ?: Checks.Invariants
            replay("explicit events", ReplayEvent.parse(it), checks)
            return
        }
        val seeds = System.getenv("ALPHAGPS_REPLAY_SEEDS")?.let {
            val (first, last) = it.split("..").also { parts -> require(parts.size == 2) }
            (first.toInt()..last.toInt()).toList().also { range -> require(range.isNotEmpty()) }
        } ?: listOf(0x59, 0x135, 0x2026)
        val lengths = System.getenv("ALPHAGPS_REPLAY_LENGTHS")?.split(',')?.map(String::toInt) ?: listOf(48, 96)
        for (seed in seeds) {
            for (length in lengths) replay("seed=$seed length=$length", seededEvents(seed, length))
        }
    }

    @Test
    fun overlappingStartsTimeoutAndPageExitExerciseTheWholeChain() {
        val events = ReplayEvent.parse(
            """
            PauseServiceRead:A Photo:A ReplaceStart:A ResumeRead:A
            HoldConfig:B Appear:B Photo:B Abandon:B Tick:A Photo:A Navigate:A
            Timeout:B Appear:B Answer:B Answer:B LateReply:B Tick:B Photo:B Navigate:B
            Disappear:A Deny:A PauseRead:A Appear:A Grant:A ResumeRead:A Tick:A
            Disappear:B PauseRead:B Photo:B Reassociate:B ResumeRead:B Appear:B Tick:B
            Disappear:A PauseRead:A Appear:A Disconnect:A ResumeRead:A Tick:A
            PauseInsert:A Connect:A Reassociate:A ResumeInsert:A
            """,
        )
        replay("ownership and release schedule", events, Checks.Coverage)
    }

    @Test
    fun linkLossSettlesTheReceiptBeforeWatchingAParkedHandle() {
        // Related generated failure: seed 4031, length 48. This schedule also exposes the stuck page receipt.
        replay(
            "parked-handle receipt after link loss",
            ReplayEvent.parse("Appear:B Connect:A PauseServiceRead:A Tick:B Connect:A Disappear:A"),
        )
    }

    @Test
    fun retiringAParkedHandleEndsTheBackgroundWaitItLeavesBehind() {
        replay(
            "parked-handle retirement after background resume",
            ReplayEvent.parse("PauseServiceRead:A ReplaceStart:B Appear:A ReplaceStart:B Disappear:B"),
        )
    }

    @Test
    fun handshakeMeasuresItsStepsAgainstThe135SecondShadowBudget() {
        val shadowBudgetMs = BleOperationQueue.DEFAULT_DISCOVERY_TIMEOUT_MS +
            7 * BleOperationQueue.DEFAULT_OPERATION_TIMEOUT_MS
        assertEquals(135_000L, shadowBudgetMs)

        replay("virtual handshake measurement", ReplayEvent.parse("Appear:A Tick:A"), Checks.Budget)
    }

    @Test
    fun minimizerFindsTheShortestOfSeveralFailingSubsequences() {
        val events = "ABCDEFG".toList()
        val fails: (List<Char>) -> Boolean = { it.containsAll("ADG".toList()) || it.containsAll("BE".toList()) }
        assertEquals("BE".toList(), shortestFailingSubsequence(events, events, fails))
    }

    @Test
    fun cancellingBeforeDeliveryKeepsThePersistedIntentAndRejectsTheQueuedStart() =
        scenario("cancel before delivery") { rig ->
            val before = rig.device(ReplayCamera.A)
            rig.beginVisit(ReplayCamera.A, "visit-1")
            val queued = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)

            assertTrue(rig.cancelVisit(ReplayCamera.A, "visit-1"))
            rig.dispatch(queued)
            rig.settleNow()

            assertEquals(before, rig.device(ReplayCamera.A))
            assertEquals(0, rig.dispatchCount())
            assertTrue(rig.deviceEvents(ReplayCamera.A).none { it.startsWith("enable:") })
        }

    @Test
    fun aCancelledVisitsQueuedDeliveryCannotStartAfterANewVisit() =
        scenario("stale delivery after a new visit") { rig ->
            rig.beginVisit(ReplayCamera.A, "visit-1")
            val stale = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            assertTrue(rig.cancelVisit(ReplayCamera.A, "visit-1"))
            rig.endVisit(ReplayCamera.A, "visit-1")
            rig.beginVisit(ReplayCamera.A, "visit-2")

            rig.dispatch(stale)
            rig.settleNow()
            assertEquals(0, rig.dispatchCount())

            val fresh = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            rig.dispatch(fresh)
            rig.settleNow()
            assertEquals(1, rig.dispatchCount())
            assertTrue(rig.lastDispatchAuthorized())
            assertTrue(rig.cancelVisit(ReplayCamera.A, "visit-2"))
            rig.settleNow()
        }

    @Test
    fun staleProcessResumeAndBootCannotRunInTheGapAfterCancelAndExit() =
        scenario("queued automatic work across an empty visit") { rig ->
            val before = rig.device(ReplayCamera.A)
            val oldResume = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            val oldBoot = rig.bootRequests().filterKeys { it == oldResume.address }
            val oldKeepActive = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.KeepActive)
            rig.beginVisit(ReplayCamera.A, "visit-1")
            val pageResume = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            assertTrue(rig.cancelVisit(ReplayCamera.A, "visit-1"))
            rig.endVisit(ReplayCamera.A, "visit-1")
            rig.dispatch(oldResume)
            rig.dispatch(pageResume)
            rig.dispatch(oldKeepActive)
            rig.dispatchBoot(oldBoot)
            rig.settleNow()

            assertEquals(0, rig.dispatchCount())
            assertEquals(0, rig.handleCount())
            assertEquals(before, rig.device(ReplayCamera.A))
            rig.beginVisit(ReplayCamera.A, "visit-2")
            val fresh = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            rig.dispatch(fresh)
            rig.dispatch(oldResume) // Later startId, older authorization.
            rig.settleNow()
            assertEquals(1, rig.dispatchCount())
            assertEquals(1, rig.handleCount())
        }

    @Test
    fun lateBootStartIdCannotSupersedeTheFreshBootForTheSameCamera() =
        scenario("stale delivered boot batch cannot claim a newer visit") { rig ->
            val camera = ReplayCamera.A
            val stale = rig.bootRequests().filterKeys { it == camera.name }
            rig.beginVisit(camera, "visit-1")
            assertTrue(rig.cancelVisit(camera, "visit-1"))
            rig.endVisit(camera, "visit-1")
            rig.beginVisit(camera, "visit-2")
            val fresh = rig.bootRequests().filterKeys { it == camera.name }

            rig.dispatchBoot(fresh)
            rig.dispatchBoot(stale)
            rig.settleNow()

            assertEquals(1, rig.dispatchCount())
            assertEquals(1, rig.handleCount())
        }

    @Test
    fun leavingWithoutCancellingStillRejectsThatVisitsQueuedCommand() =
        scenario("expired page request after normal exit") { rig ->
            val camera = ReplayCamera.A
            rig.beginVisit(camera, "visit-1")
            val ended = rig.newRequest(camera, DeviceConnectionSource.Resume)
            rig.endVisit(camera, "visit-1")
            rig.dispatch(ended)
            rig.settleNow()
            assertEquals(0, rig.dispatchCount())

            rig.dispatch(rig.newRequest(camera, DeviceConnectionSource.Resume))
            rig.settleNow()
            assertEquals(1, rig.dispatchCount())
        }

    @Test
    fun newVisitDoesNotJoinTheCancelledReceiptWhileCancelWaitsForIntentLock() =
        scenario("old cancel waits while new visit starts") { rig ->
            val before = rig.device(ReplayCamera.A)
            rig.beginVisit(ReplayCamera.A, "visit-1")
            val old = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            val first = rig.deliver(old)
            rig.settleNow()
            assertEquals(1, rig.handleCount())

            val read = rig.pauseFinalReadOf(ReplayCamera.A)
            rig.dispatch(rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume))
            rig.settleNow()
            val cancel = backgroundScope.async { rig.cancelVisit(ReplayCamera.A, "visit-1") }
            rig.settleNow()
            assertTrue(!cancel.isCompleted)

            rig.endVisit(ReplayCamera.A, "visit-1")
            rig.beginVisit(ReplayCamera.A, "visit-2")
            val next = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            assertEquals(null, rig.join(next))
            val second = rig.deliver(next)
            rig.dispatch(old.copy(id = "late-old-start"))
            read.complete(Unit)
            rig.resumeReads()
            rig.settleNow()

            assertTrue(cancel.await())
            assertEquals(DeviceConnectionOutcome.Cancelled, first.awaitTerminal().outcome)
            assertTrue(rig.join(next) != null)
            assertEquals(2, rig.dispatchCount())
            assertEquals(1, rig.handleCount())
            assertEquals(before, rig.device(ReplayCamera.A))
            ReplayEvent.parse("Tick:A").forEach(rig::step)
            assertEquals(DeviceConnectionOutcome.Connected, second.awaitTerminal().outcome)
        }

    @Test
    fun readyWhileCancelWaitsPreservesTheVisitAndItsRequests() =
        scenario("handshake finishes before cancellation gets the intent lock") { rig ->
            val camera = ReplayCamera.A
            val before = rig.device(camera)
            rig.beginVisit(camera, "visit-1")
            val resume = rig.newRequest(camera, DeviceConnectionSource.Resume)
            val receipt = rig.deliver(resume)
            rig.settleNow()

            val read = rig.pauseFinalReadOf(camera)
            rig.dispatch(rig.newRequest(camera, DeviceConnectionSource.Resume))
            rig.settleNow()
            val cancel = backgroundScope.async { rig.cancelVisit(camera, "visit-1") }
            rig.settleNow()
            assertTrue(!cancel.isCompleted)
            ReplayEvent.parse("Tick:A").forEach(rig::step)

            read.complete(Unit)
            rig.resumeReads()
            rig.settleNow()

            assertEquals(false, cancel.await())
            assertEquals(DeviceConnectionOutcome.Connected, receipt.awaitTerminal().outcome)
            assertEquals(resume.visitGeneration, rig.newRequest(camera, DeviceConnectionSource.Resume).visitGeneration)
            rig.dispatch(resume)
            rig.settleNow()
            assertTrue(rig.lastDispatchAuthorized())
            assertEquals(2, rig.dispatchCount())
            assertEquals(1, rig.handleCount())
            assertEquals(before, rig.device(camera))
        }

    @Test
    fun cancellingDuringTheRoomReadWinsOverTheQueuedStart() =
        scenario("cancel during the Room read") { rig ->
            rig.beginVisit(ReplayCamera.A, "visit-1")
            val queued = rig.newRequest(ReplayCamera.A, DeviceConnectionSource.Resume)
            val gate = rig.pauseReadsOf(ReplayCamera.A)

            rig.dispatch(queued)
            rig.settleNow()
            val cancelled = backgroundScope.async { rig.cancelVisit(ReplayCamera.A, "visit-1") }
            rig.settleNow()
            gate.complete(Unit)
            rig.resumeReads()
            rig.settleNow()

            assertTrue(cancelled.await())
            assertEquals(0, rig.dispatchCount())
            assertTrue(rig.device(ReplayCamera.A).deviceEnabled)
        }

    @Test
    fun cancellingOneCameraLeavesAnotherCamerasConnectionAlone() =
        scenario("visit-scoped cancel next to another camera") { rig ->
            rig.beginVisit(ReplayCamera.B, "visit-b")
            val other = rig.newRequest(ReplayCamera.B, DeviceConnectionSource.Resume)
            rig.dispatch(other)
            rig.settleNow()
            assertEquals(1, rig.handleCount())

            rig.beginVisit(ReplayCamera.A, "visit-a")
            assertTrue(rig.cancelVisit(ReplayCamera.A, "visit-a"))
            rig.settleNow()
            assertEquals(1, rig.handleCount())

            assertTrue(rig.cancelVisit(ReplayCamera.B, "visit-b"))
            rig.settleNow()
            assertEquals(0, rig.handleCount())
        }

    private fun scenario(
        label: String,
        block: suspend TestScope.(ConnectionReplayRig) -> Unit,
    ) {
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            try {
                val rig = ConnectionReplayRig(this)
                try {
                    rig.start()
                    block(this, rig)
                    rig.finish()
                } finally {
                    rig.close()
                }
            } finally {
                Dispatchers.resetMain()
            }
        }
    }

    private enum class Checks {
        Invariants, Coverage, Budget;

        fun run(rig: ConnectionReplayRig) {
            when (this) {
                Invariants -> Unit
                Coverage -> rig.assertCoverage()
                Budget -> checkBudgetMeasurements(rig.handshakeSummaries())
            }
        }

        private fun checkBudgetMeasurements(summaries: List<String>) {
            val fields = summaries.single().split(' ').drop(2).associate {
                val (key, value) = it.split('=')
                key to value
            }
            assertEquals("ready", fields.getValue("end"))
            val steps = listOf("discovery", "dd01", "dd21", "dd30", "dd31", "cc0d", "cc0e", "cc13")
            val offsets = steps.map { fields.getValue(it).substringBefore("ms/").toLong() }
            val totalMs = fields.getValue("total").removeSuffix("ms").toLong()
            assertTrue(offsets.first() > 0 && offsets.zipWithNext().all { (a, b) -> a < b })
            assertEquals(offsets.last(), totalMs)
        }
    }

    private fun seededEvents(seed: Int, length: Int): List<ReplayEvent> {
        require(length >= 0)
        val random = Random(seed)
        return List(length) {
            ReplayEvent(ReplayAction.entries.random(random), ReplayCamera.entries.random(random))
        }
    }

    private fun replay(
        label: String,
        events: List<ReplayEvent>,
        checks: Checks = Checks.Invariants,
    ) {
        val failure = execute(events, checks) ?: return
        // Keep the failure identity when shrinking. A different invariant can fail if a prerequisite is removed.
        val fails: (List<ReplayEvent>) -> Boolean = { candidate ->
            execute(candidate, checks)?.identity == failure.identity
        }
        val failingEvents = events.take(failure.prefixLength)
        val shortPrefix = if (failure.prefixLength == events.size) {
            // End-of-scenario assertions may also fail after a much earlier prefix.
            failingEvents.indices.firstOrNull { fails(failingEvents.take(it)) }?.let(failingEvents::take)
                ?: failingEvents
        } else failingEvents
        val reduced = minimizeFailingSubsequence(shortPrefix, fails)
        val exact = System.getenv("ALPHAGPS_REPLAY_SHRINK") != "fast"
        val smallest = if (exact) shortestFailingSubsequence(failingEvents, reduced, fails) else reduced
        val description = if (exact) "Shortest replay" else "Reduced replay"
        val checkProfile = if (checks == Checks.Invariants) "" else "ALPHAGPS_REPLAY_CHECKS=${checks.name} "
        throw AssertionError(
            "$label\n" +
                "$description of this invariant (${smallest.size} events from a ${failingEvents.size}-event prefix)\n" +
                "${checkProfile}ALPHAGPS_REPLAY_EVENTS='${smallest.joinToString(" ")}' " +
                "./gradlew --no-daemon --offline --max-workers=2 :app:testDebugUnitTest --rerun " +
                "--tests '*ConnectionReplayTest.seededConnectionReplay'\n" +
                "Full input: ${events.joinToString(" ")}",
            failure.error,
        )
    }

    private fun execute(
        events: List<ReplayEvent>,
        checks: Checks,
    ): Failure? {
        var prefixLength = 0
        return try {
            runTest {
                Dispatchers.setMain(StandardTestDispatcher(testScheduler))
                try {
                    val rig = ConnectionReplayRig(this)
                    try {
                        rig.start()
                        for (event in events) {
                            prefixLength++
                            rig.step(event)
                        }
                        rig.finish()
                        checks.run(rig)
                    } finally {
                        rig.close()
                    }
                } finally {
                    Dispatchers.resetMain()
                }
            }
            null
        } catch (failure: AssertionError) {
            Failure(prefixLength, failure)
        } catch (failure: Exception) {
            Failure(prefixLength, failure)
        }
    }

    private data class Failure(val prefixLength: Int, val error: Throwable) {
        val identity = (error as? ReplayViolation)?.invariant ?: listOf(error::class, error.stackTrace.firstOrNull())
    }
}

/** Finds an exact minimum by trying ordered subsequences by length, only after a failure. */
private fun <T> shortestFailingSubsequence(
    events: List<T>,
    upperBound: List<T>,
    fails: (List<T>) -> Boolean,
): List<T> {
    val candidate = mutableListOf<T>()
    fun find(start: Int, remaining: Int): List<T>? {
        if (remaining == 0) return candidate.toList().takeIf(fails)
        val tried = mutableSetOf<T>()
        for (index in start..events.size - remaining) {
            val event = events[index]
            if (!tried.add(event)) continue // An earlier identical event permits every suffix this one does.
            candidate.add(event)
            val smallest = find(index + 1, remaining - 1)
            candidate.removeAt(candidate.lastIndex)
            if (smallest != null) return smallest
        }
        return null
    }
    for (length in upperBound.indices) find(0, length)?.let { return it }
    return upperBound
}

private fun <T> minimizeFailingSubsequence(events: List<T>, fails: (List<T>) -> Boolean): List<T> {
    var kept = events
    var partitions = 2
    while (kept.isNotEmpty()) {
        val chunkSize = (kept.size + partitions - 1) / partitions
        val reduced = kept.indices.step(chunkSize).firstNotNullOfOrNull { from ->
            (kept.take(from) + kept.drop(from + chunkSize)).takeIf(fails)
        }
        if (reduced != null) {
            kept = reduced
            partitions = (partitions - 1).coerceAtLeast(2)
        } else {
            if (chunkSize == 1) break
            partitions *= 2
        }
    }
    return kept
}
