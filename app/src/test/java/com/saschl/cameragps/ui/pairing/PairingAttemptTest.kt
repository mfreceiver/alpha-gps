package com.saschl.cameragps.ui.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production [PairingAttempt] with a fake bond store, a fake listener and virtual time. The
 * store is the only source of truth: every decision re-reads it, a broadcast only prompts that.
 */
class PairingAttemptTest {

    /** One request with everything it says to the world recorded. */
    private class Rig(bond: PairingBondState) {
        val platform = FakePairingPlatform(bond)
        val scheduler = FakePairingScheduler()
        val stages = mutableListOf<PairingStage>()
        val outcomes = mutableListOf<PairingOutcome>()
        val logs = mutableListOf<String>()
        val attempt = PairingAttempt(
            owner = PairingOwner(CAMERA, attempt = 1),
            platform = platform,
            scheduler = scheduler,
            onStageChanged = { stages += it },
            onFinished = { outcome ->
                outcomes += outcome
                // The acceptance of the spec: a success is reported only after this attempt read
                // this camera as bonded.
                assertTrue(
                    "a success needs a bonded read of this camera first: ${platform.events}",
                    outcome != PairingOutcome.Bonded || "read:Bonded" in platform.events,
                )
            },
            log = { logs += it },
        )

        /** The lines that ended a wait or the request, as the run log shows them. */
        val endings: List<String> get() = logs.filter { it.contains("ended") }

        /** The user confirmed: an unbonded camera starts its pairing, a bonded one completes. */
        fun startAndConfirm() {
            attempt.start()
            attempt.confirm()
        }
    }

    @Test
    fun disabledOrDeniedNeverCompletes() {
        val blocked = mapOf(
            PairingBondState.BluetoothOff to PairingStage.BluetoothOff,
            PairingBondState.PermissionMissing to PairingStage.PermissionMissing,
            PairingBondState.Unavailable to PairingStage.Unavailable,
        )
        for ((state, stage) in blocked) {
            val rig = Rig(state)
            rig.attempt.start()
            assertEquals(stage, rig.attempt.stage)

            // Nothing the user, the system or time can do reaches an exit.
            rig.attempt.confirm()
            rig.attempt.resume()
            rig.platform.bond = PairingBondState.Bonded
            rig.platform.becomes(PairingBondState.Bonded)
            rig.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS * 2)
            rig.attempt.confirm()

            assertEquals(state.name, emptyList<PairingOutcome>(), rig.outcomes)
            assertEquals(state.name, 0, rig.platform.createBondCalls)
            assertEquals(state.name, stage, rig.attempt.stage)
        }
    }

    @Test
    fun comingBackAfterBluetoothWasTurnedOnReadsAgain() {
        val rig = Rig(PairingBondState.BluetoothOff)
        rig.attempt.start()
        assertEquals(PairingStage.BluetoothOff, rig.attempt.stage)

        // Still off: nothing changes, and coming back again is not another ending of a wait.
        rig.attempt.resume()
        assertEquals(PairingStage.BluetoothOff, rig.attempt.stage)
        assertEquals(listOf("Pairing attempt #1 wait ended: blocked (BluetoothOff)"), rig.endings)
        rig.platform.bond = PairingBondState.Unbonded
        rig.attempt.resume()
        assertEquals(PairingStage.Confirm, rig.attempt.stage)
        assertEquals(0, rig.platform.createBondCalls)

        // A confirmation is no longer a state nothing can be done in: coming back does not read.
        val reads = rig.platform.events.count { it.startsWith("read:") }
        rig.platform.bond = PairingBondState.Bonded
        rig.attempt.resume()
        assertEquals(PairingStage.Confirm, rig.attempt.stage)
        assertEquals(reads, rig.platform.events.count { it.startsWith("read:") })

        // Paired in the system settings meanwhile: the user's Continue completes it, once.
        rig.attempt.confirm()
        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
        rig.attempt.resume()
        rig.attempt.confirm()
        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
    }

    @Test
    fun listenerInstalledBeforeSynchronousBond() {
        val rig = Rig(PairingBondState.Unbonded)
        // The system finishes the pairing while createBond() is still running, and says so at once.
        rig.platform.onCreateBond = {
            rig.platform.bond = PairingBondState.Bonded
            rig.platform.broadcast(PairingBondBroadcast.Bonded, PairingBondBroadcast.Bonding)
            true
        }
        rig.startAndConfirm()

        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
        val events = rig.platform.events
        val listened = events.indexOfFirst { it == "listen" }
        // The listener is there before anything else: before the first read and before the pairing
        // call, so nothing that the first read or createBond() races is missed.
        assertEquals("the listener comes first: $events", 0, listened)
        assertTrue(
            "the listener must be there before the first read: $events",
            listened < events.indexOfFirst { it.startsWith("read:") },
        )
        assertTrue(
            "the listener must be there before the pairing call: $events",
            listened < events.indexOfFirst { it == "createBond" },
        )
        assertEquals(
            "first read, read at the confirm, read on the broadcast: $events",
            listOf("read:Unbonded", "read:Unbonded", "read:Bonded"),
            events.filter { it.startsWith("read:") },
        )
        // Consumed: nothing stays registered or armed.
        assertEquals(0, rig.platform.listenerCount)
        assertTrue(rig.scheduler.live.isEmpty())
        assertFalse(rig.attempt.isActive)
    }

    @Test
    fun aRequestThatCannotListenFailsAndTriesTheListenerAgainOnRetry() {
        val rig = Rig(PairingBondState.Unbonded)
        rig.platform.listenFails = true
        rig.attempt.start()

        // A failure the user can retry. Nothing was read, started or waited for.
        assertEquals(PairingStage.Failed, rig.attempt.stage)
        assertEquals(listOf("listen-refused"), rig.platform.events)
        assertEquals(0, rig.platform.createBondCalls)
        assertTrue(rig.scheduler.live.isEmpty())
        assertEquals(listOf("Pairing attempt #1 wait ended: failed (no-listener)"), rig.endings)
        assertTrue(rig.outcomes.isEmpty())

        // Still no listener: the retry fails the same way, and still reads nothing.
        rig.attempt.confirm()
        assertEquals(PairingStage.Failed, rig.attempt.stage)
        assertEquals(listOf("listen-refused", "listen-refused"), rig.platform.events)
        assertEquals(0, rig.platform.createBondCalls)
        assertTrue(rig.scheduler.live.isEmpty())

        // The platform can listen again: the retry registers it first, then reads, pairs and
        // completes like any other request.
        rig.platform.listenFails = false
        rig.attempt.confirm()
        assertEquals(PairingStage.Waiting, rig.attempt.stage)
        assertEquals(
            "the listener, then the read, then the pairing call: ${rig.platform.events}",
            listOf("listen-refused", "listen-refused", "listen", "read:Unbonded", "createBond"),
            rig.platform.events,
        )
        assertEquals(1, rig.platform.listenerCount)
        rig.platform.becomes(PairingBondState.Bonded)
        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
        assertEquals(0, rig.platform.listenerCount)

        // Leaving such a failure is the user's cancel, as from any other.
        val left = Rig(PairingBondState.Unbonded)
        left.platform.listenFails = true
        left.attempt.start()
        left.attempt.cancel()
        assertEquals(listOf(PairingOutcome.Cancelled), left.outcomes)
        assertEquals(listOf("Pairing attempt #1 wait ended: failed (no-listener)", "Pairing attempt #1 ended: cancelled (user)"), left.endings)
    }

    @Test
    fun aRefusedStartIsReadOnceMoreBeforeItFails() {
        // The system says no, but a pairing runs anyway: it is taken over, not started again.
        val takenOver = Rig(PairingBondState.Unbonded)
        takenOver.platform.onCreateBond = {
            takenOver.platform.bond = PairingBondState.Bonding
            false
        }
        takenOver.startAndConfirm()
        assertEquals(PairingStage.Waiting, takenOver.attempt.stage)
        assertEquals(1, takenOver.platform.createBondCalls)
        takenOver.platform.becomes(PairingBondState.Bonded)
        assertEquals(listOf(PairingOutcome.Bonded), takenOver.outcomes)
        assertEquals(1, takenOver.platform.createBondCalls)

        // The system says no and nothing runs: a failure the user can retry.
        val refused = Rig(PairingBondState.Unbonded)
        refused.platform.onCreateBond = { false }
        refused.startAndConfirm()
        assertEquals(PairingStage.Failed, refused.attempt.stage)
        assertTrue(refused.outcomes.isEmpty())
        assertTrue(refused.scheduler.live.isEmpty())
        assertEquals(
            "the first read, the read at the confirm and one more after the refusal: ${refused.platform.events}",
            3,
            refused.platform.events.count { it.startsWith("read:") },
        )
    }

    @Test
    fun existingBondingDoesNotCreateAgain() {
        val rig = Rig(PairingBondState.Bonding)
        rig.attempt.start()
        assertEquals(PairingStage.Waiting, rig.attempt.stage)

        // A tap, the system's own announcements and half of the wait change nothing.
        rig.attempt.confirm()
        rig.platform.broadcast(PairingBondBroadcast.Bonding, PairingBondBroadcast.None)
        rig.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS / 2)
        assertEquals(0, rig.platform.createBondCalls)
        assertTrue(rig.outcomes.isEmpty())

        rig.platform.becomes(PairingBondState.Bonded)
        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
        rig.platform.broadcast(PairingBondBroadcast.Bonded, PairingBondBroadcast.Bonding)
        assertEquals(1, rig.outcomes.size)
        assertEquals(0, rig.platform.createBondCalls)
    }

    @Test
    fun bondingThatStartedBeforeTheConfirmIsTakenOver() {
        val rig = Rig(PairingBondState.Unbonded)
        rig.attempt.start()
        assertEquals(PairingStage.Confirm, rig.attempt.stage)
        rig.platform.bond = PairingBondState.Bonding
        rig.attempt.confirm()
        assertEquals(PairingStage.Waiting, rig.attempt.stage)
        assertEquals(0, rig.platform.createBondCalls)
    }

    @Test
    fun anUnbondedCameraOnlyAsksUntilTheUserConfirms() {
        val rig = Rig(PairingBondState.Unbonded)
        rig.attempt.start()
        assertEquals(PairingStage.Confirm, rig.attempt.stage)
        // Waiting for the user has no deadline, and a broadcast does not read for them.
        rig.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS * 3)
        rig.platform.broadcast(PairingBondBroadcast.Bonding, PairingBondBroadcast.None)
        assertEquals(PairingStage.Confirm, rig.attempt.stage)
        assertEquals(1, rig.platform.events.count { it.startsWith("read:") })
        assertEquals(0, rig.platform.createBondCalls)
    }

    @Test
    fun deadlineRereadsBeforeFailure() {
        // The system never got further than "not paired": the wait ends as incomplete, nothing else.
        val unstarted = Rig(PairingBondState.Unbonded)
        unstarted.startAndConfirm()
        unstarted.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS - 1)
        assertEquals(PairingStage.Waiting, unstarted.attempt.stage)
        unstarted.scheduler.advanceBy(1)
        assertEquals(PairingStage.Incomplete, unstarted.attempt.stage)
        assertTrue(unstarted.outcomes.isEmpty())
        assertTrue("the wait can be left at its deadline", unstarted.scheduler.live.isEmpty())
        assertEquals(1, unstarted.platform.createBondCalls)

        // Still bonding in the system: the deadline does not call it failed either.
        val slow = Rig(PairingBondState.Bonding)
        slow.attempt.start()
        slow.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS)
        assertEquals(PairingStage.Incomplete, slow.attempt.stage)
        assertTrue(slow.outcomes.isEmpty())

        // Bonded at the deadline, never announced: the re-read completes it.
        val unannounced = Rig(PairingBondState.Bonding)
        unannounced.attempt.start()
        unannounced.platform.bond = PairingBondState.Bonded
        unannounced.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS)
        assertEquals(listOf(PairingOutcome.Bonded), unannounced.outcomes)

        // Only the user's retry reads again after the wait ran out.
        val late = Rig(PairingBondState.Unbonded)
        late.startAndConfirm()
        late.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS)
        late.platform.bond = PairingBondState.Bonded
        late.platform.becomes(PairingBondState.Bonded)
        late.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS)
        assertEquals(PairingStage.Incomplete, late.attempt.stage)
        assertTrue(late.outcomes.isEmpty())
        late.attempt.confirm()
        assertEquals(listOf(PairingOutcome.Bonded), late.outcomes)
        assertEquals(1, late.platform.createBondCalls)
    }

    @Test
    fun theWaitIsAMinuteAndNotAMomentSooner() {
        // The minute is written out here on purpose: the time the user is held to is the product's
        // one minute, not whatever the attempt's constant says today.
        val rig = Rig(PairingBondState.Bonding)
        rig.attempt.start()

        // A second short of the minute, the system is still given time.
        rig.scheduler.advanceBy(59_000)
        assertEquals(PairingStage.Waiting, rig.attempt.stage)
        rig.scheduler.advanceBy(999)
        assertEquals(PairingStage.Waiting, rig.attempt.stage)
        assertTrue(rig.endings.isEmpty())

        // The minute is over: the user is asked to try again, and nothing is handed over.
        rig.scheduler.advanceBy(1)
        assertEquals(PairingStage.Incomplete, rig.attempt.stage)
        assertTrue(rig.outcomes.isEmpty())
        assertEquals(listOf("Pairing attempt #1 wait ended: incomplete (deadline)"), rig.endings)
    }

    @Test
    fun aWaitThatLosesThePermissionKeepsThatReasonInsteadOfTimingOut() {
        // A wait in progress; nothing announces the end. The Bluetooth permission is revoked, so
        // the bond can no longer be read.
        val revoked = Rig(PairingBondState.Bonding)
        revoked.attempt.start()
        assertEquals(PairingStage.Waiting, revoked.attempt.stage)

        revoked.platform.bond = PairingBondState.PermissionMissing
        revoked.attempt.resume()

        assertEquals(PairingStage.PermissionMissing, revoked.attempt.stage)
        assertEquals(listOf("Pairing attempt #1 wait ended: blocked (PermissionMissing)"), revoked.endings)
        assertTrue(revoked.outcomes.isEmpty())
        assertTrue("the wait is not left armed", revoked.scheduler.live.isEmpty())

        // The permission is granted again: the same request reads the bond and completes, once.
        revoked.platform.bond = PairingBondState.Bonded
        revoked.attempt.resume()
        assertEquals(listOf(PairingOutcome.Bonded), revoked.outcomes)

        // The deadline keeps the reason too: a wait whose bond cannot be read is not a timeout.
        val deadline = Rig(PairingBondState.Bonding)
        deadline.attempt.start()
        deadline.platform.bond = PairingBondState.PermissionMissing
        deadline.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS)

        assertEquals(PairingStage.PermissionMissing, deadline.attempt.stage)
        assertEquals(listOf("Pairing attempt #1 wait ended: blocked (PermissionMissing)"), deadline.endings)
        assertTrue(deadline.outcomes.isEmpty())
        // Only the user's retry (or a return with the permission) reads again: bonded then completes.
        deadline.platform.bond = PairingBondState.Bonded
        deadline.attempt.resume()
        assertEquals(listOf(PairingOutcome.Bonded), deadline.outcomes)

        // A wait that is only bonding is not ended by coming back: the broadcast and the deadline
        // still decide it.
        val running = Rig(PairingBondState.Bonding)
        running.attempt.start()
        running.attempt.resume()
        assertEquals(PairingStage.Waiting, running.attempt.stage)
        assertEquals(1, running.scheduler.live.size)
        assertTrue(running.outcomes.isEmpty())
    }

    @Test
    fun cancelAndSwitchIgnoreLateEvents() {
        // The user leaves while the system is still pairing.
        val rig = Rig(PairingBondState.Unbonded)
        rig.startAndConfirm()
        rig.attempt.cancel()
        assertEquals(listOf(PairingOutcome.Cancelled), rig.outcomes)
        assertEquals(0, rig.platform.listenerCount)

        // Late: the bond completes, the old deadline fires, the user taps again.
        rig.platform.bond = PairingBondState.Bonded
        rig.platform.becomes(PairingBondState.Bonded)
        rig.scheduler.fireLate(0)
        rig.attempt.confirm()
        rig.attempt.cancel()
        assertEquals(listOf(PairingOutcome.Cancelled), rig.outcomes)
        assertEquals(1, rig.platform.createBondCalls)

        // The owner is gone (another camera, the screen destroyed): nothing is reported at all.
        val retired = Rig(PairingBondState.Unbonded)
        retired.startAndConfirm()
        retired.attempt.retire()
        assertTrue(retired.outcomes.isEmpty())
        assertEquals(0, retired.platform.listenerCount)
        retired.platform.becomes(PairingBondState.Bonded)
        retired.scheduler.fireLate(0)
        assertTrue(retired.outcomes.isEmpty())

        // Another camera's broadcast is not this request's business.
        val other = Rig(PairingBondState.Bonding)
        other.attempt.start()
        val reads = other.platform.events.count { it.startsWith("read:") }
        other.platform.broadcast(PairingBondBroadcast.Bonded, PairingBondBroadcast.Bonding, OTHER_CAMERA)
        assertTrue(other.outcomes.isEmpty())
        assertEquals(reads, other.platform.events.count { it.startsWith("read:") })

        // A deadline from an earlier wait is late once a retry opened a new one.
        val retried = Rig(PairingBondState.Unbonded)
        retried.startAndConfirm()
        retried.platform.bond = PairingBondState.Bonding
        retried.platform.broadcast(PairingBondBroadcast.Bonding, PairingBondBroadcast.None)
        retried.platform.bond = PairingBondState.Unbonded
        retried.platform.broadcast(PairingBondBroadcast.None, PairingBondBroadcast.Bonding)
        assertEquals(PairingStage.Failed, retried.attempt.stage)
        retried.attempt.confirm()
        assertEquals(PairingStage.Waiting, retried.attempt.stage)
        assertEquals(1, retried.scheduler.live.size)
        retried.scheduler.fireLate(0)
        assertEquals(PairingStage.Waiting, retried.attempt.stage)
        assertTrue(retried.outcomes.isEmpty())
        assertEquals(1, retried.scheduler.live.size)
    }

    @Test
    fun retryAfterNoneCompletesExactlyOnce() {
        val rig = Rig(PairingBondState.Unbonded)
        rig.startAndConfirm()

        // The system started the pairing and dropped it without a bond.
        rig.platform.bond = PairingBondState.Bonding
        rig.platform.broadcast(PairingBondBroadcast.Bonding, PairingBondBroadcast.None)
        rig.platform.bond = PairingBondState.Unbonded
        rig.platform.broadcast(PairingBondBroadcast.None, PairingBondBroadcast.Bonding)
        assertEquals(PairingStage.Failed, rig.attempt.stage)
        assertTrue(rig.outcomes.isEmpty())
        assertEquals(1, rig.platform.createBondCalls)

        // The user retries: the bond is read again, the pairing is started again.
        rig.attempt.confirm()
        assertEquals(PairingStage.Waiting, rig.attempt.stage)
        assertEquals(2, rig.platform.createBondCalls)

        rig.platform.bond = PairingBondState.Bonding
        rig.platform.broadcast(PairingBondBroadcast.Bonding, PairingBondBroadcast.None)
        rig.platform.becomes(PairingBondState.Bonded)
        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
        // A repeated announcement, a late deadline and more taps change nothing.
        rig.platform.broadcast(PairingBondBroadcast.Bonded, PairingBondBroadcast.Bonding)
        rig.scheduler.fireLate(1)
        rig.attempt.confirm()
        assertEquals(1, rig.outcomes.size)
        assertEquals(2, rig.platform.createBondCalls)
        assertEquals(0, rig.platform.listenerCount)
        assertFalse(rig.attempt.isActive)
    }

    @Test
    fun anAlreadyPairedCameraCompletesWithoutAsking() {
        val rig = Rig(PairingBondState.Bonded)
        rig.attempt.start()
        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
        assertEquals(PairingStage.Bonded, rig.attempt.stage)
        assertTrue("no step of the dialog was shown: ${rig.stages}", rig.stages.isEmpty())
        assertEquals(0, rig.platform.createBondCalls)
        assertEquals(0, rig.platform.listenerCount)
    }

    @Test
    fun aFailedWaitKeepsListeningSoTheRetryIsTheOnlyRead() {
        val rig = Rig(PairingBondState.Bonding)
        rig.attempt.start()
        rig.platform.bond = PairingBondState.Unbonded
        rig.platform.broadcast(PairingBondBroadcast.None, PairingBondBroadcast.Bonding)
        assertEquals(PairingStage.Failed, rig.attempt.stage)
        // The system reports the end: that is a failure, and it is not the user's cancel.
        assertTrue(rig.outcomes.isEmpty())
        // Still open for the retry, and no deadline is armed while waiting for the user.
        assertEquals(1, rig.platform.listenerCount)
        assertTrue(rig.scheduler.live.isEmpty())
        rig.platform.bond = PairingBondState.Bonded
        rig.platform.becomes(PairingBondState.Bonded)
        assertEquals(PairingStage.Failed, rig.attempt.stage)
        rig.attempt.confirm()
        assertEquals(listOf(PairingOutcome.Bonded), rig.outcomes)
    }

    @Test
    fun aUserCancelAndASystemFailureAreToldApart() {
        // The user leaves while the system is still pairing: Cancelled, and never a success.
        val cancelled = Rig(PairingBondState.Unbonded)
        cancelled.startAndConfirm()
        cancelled.attempt.cancel()
        assertEquals(listOf(PairingOutcome.Cancelled), cancelled.outcomes)
        assertEquals(listOf("Pairing attempt #1 ended: cancelled (user)"), cancelled.endings)

        // The system dropped the pairing: Failed. It is not passed off as the user's cancel, and
        // no exit is taken at all: the request stays open for the retry.
        val failed = Rig(PairingBondState.Unbonded)
        failed.startAndConfirm()
        failed.platform.bond = PairingBondState.Bonding
        failed.platform.broadcast(PairingBondBroadcast.Bonding, PairingBondBroadcast.None)
        failed.platform.bond = PairingBondState.Unbonded
        failed.platform.broadcast(PairingBondBroadcast.None, PairingBondBroadcast.Bonding)
        assertTrue(failed.outcomes.isEmpty())
        assertEquals(listOf("Pairing attempt #1 wait ended: failed (bond-none)"), failed.endings)
        assertTrue(failed.attempt.isActive)

        // The wait ran out: one line, and still no exit.
        val late = Rig(PairingBondState.Bonding)
        late.attempt.start()
        late.scheduler.advanceBy(PAIRING_WAIT_TIMEOUT_MILLIS)
        assertEquals(listOf("Pairing attempt #1 wait ended: incomplete (deadline)"), late.endings)
        assertTrue(late.outcomes.isEmpty())

        // The owner is gone: one line says so, and nobody is told.
        val retired = Rig(PairingBondState.Unbonded)
        retired.startAndConfirm()
        retired.attempt.retire()
        assertTrue(retired.outcomes.isEmpty())
        assertEquals(listOf("Pairing attempt #1 ended: retired (owner-retired)"), retired.endings)

        // A success has its own line, with what made the request read the bond.
        val bonded = Rig(PairingBondState.Bonded)
        bonded.attempt.start()
        assertEquals(listOf("Pairing attempt #1 ended: bonded (first-read)"), bonded.endings)
    }

    @Test
    fun theDialogShowsOnlyWhatTheUserCanActOn() {
        // Nothing while the bond is read, and nothing once the request ended on its own.
        for (stage in listOf(PairingStage.Reading, PairingStage.Bonded, PairingStage.Cancelled)) {
            assertNull(stage.toString(), pairingView(stage, null))
            assertFalse(stage.toString(), stage.isDialogStage)
        }
        assertEquals(PairingView.Confirm, pairingView(PairingStage.Confirm, null))
        assertEquals(PairingView.Waiting, pairingView(PairingStage.Waiting, null))
        assertEquals(PairingView.Failed, pairingView(PairingStage.Failed, null))
        assertEquals(PairingView.Incomplete, pairingView(PairingStage.Incomplete, null))
        assertEquals(PairingView.BluetoothOff, pairingView(PairingStage.BluetoothOff, null))
        assertEquals(PairingView.PermissionMissing, pairingView(PairingStage.PermissionMissing, null))
        assertEquals(PairingView.Unavailable, pairingView(PairingStage.Unavailable, null))

        // After the bond the host's part keeps the wait up; then only a result to act on is shown.
        assertEquals(PairingView.Waiting, pairingView(PairingStage.Bonded, PairingHandoff.Running))
        assertEquals(
            PairingView.Succeeded,
            pairingView(PairingStage.Bonded, PairingHandoff.Done(PairingHandoffResult.Completed)),
        )
        assertEquals(
            PairingView.ConnectManually,
            pairingView(PairingStage.Bonded, PairingHandoff.Done(PairingHandoffResult.ConnectManually)),
        )
    }

    @Test
    fun onlyASilentSuccessClosesByItself() {
        // A camera that was paired already: no step was shown, nothing stays open.
        for (source in PairingRequestSource.entries) {
            assertTrue(source.name, closesByItself(PairingView.Succeeded, shown = false, source = source))
        }

        // A request a Connect button asked for closes by itself once it succeeded: its page or
        // dialog shows the connection that was started, so there is nothing to dismiss.
        assertTrue(closesByItself(PairingView.Succeeded, shown = true, source = PairingRequestSource.DeviceConnect))
        // A first pairing the user confirmed still shows its result, which they close.
        assertFalse(closesByItself(PairingView.Succeeded, shown = true, source = PairingRequestSource.NewAssociation))

        // A result the user has to act on, every step they have seen, and no view at all: never.
        for (source in PairingRequestSource.entries) {
            assertFalse("$source", closesByItself(PairingView.ConnectManually, shown = true, source = source))
            assertFalse("$source", closesByItself(PairingView.ConnectManually, shown = false, source = source))
            for (view in listOf(
                null,
                PairingView.Confirm,
                PairingView.Waiting,
                PairingView.Failed,
                PairingView.Incomplete,
                PairingView.BluetoothOff,
                PairingView.PermissionMissing,
                PairingView.Unavailable,
            )) {
                assertFalse("$source $view", closesByItself(view, shown = true, source = source))
            }
        }
    }
}
