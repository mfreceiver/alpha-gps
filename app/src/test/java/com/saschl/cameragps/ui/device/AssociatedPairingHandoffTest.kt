package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production handoff of a new association, with the DAO, the presence observation and the
 * refresh of the association list replaced by records.
 */
class AssociatedPairingHandoffTest {

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:11"
        const val ASSOCIATION = 7
        val target = AssociatedPairingTarget(address = CAMERA, name = "Test camera", associationId = ASSOCIATION)
    }

    /** The handoff and everything it touches; all calls land in one log, in order. */
    private class Rig(val appOn: Boolean = true, val compareAssociationId: Boolean = true) {
        val dao = FakeCameraDeviceDao()
        val log: MutableList<String> get() = dao.events
        var associationId: Int? = ASSOCIATION
        var associationFailure: RuntimeException? = null
        var observationFailure: RuntimeException? = null
        val handoff = AssociatedPairingHandoff(
            devices = dao,
            appEnabled = { appOn },
            associationIdOf = {
                associationFailure?.let { throw it }
                associationId
            },
            compareAssociationId = compareAssociationId,
            startObservation = { address, associationId ->
                log += "observe:$address#$associationId"
                observationFailure?.let { throw it }
            },
            refreshAssociations = { log += "refresh" },
        )
    }

    /** The requests of the device screen, wired to a handoff the way CameraDeviceManager does it. */
    private class Screen(val rig: Rig) {
        var pending: PendingPairingRequest? = null

        /** Every request the screen published, in order. */
        val published = mutableListOf<PendingPairingRequest?>()
        var attempts = 0
        val requests = DevicePairingRequests(
            current = { pending },
            publish = {
                pending = it
                published += it
            },
            nextAttempt = { ++attempts },
            newAssociation = rig.handoff,
            refreshAssociations = { rig.log += "refresh" },
        )
    }

    @Test
    fun cancelOnlyRefreshesAssociation() = runBlocking {
        val screen = Screen(Rig())
        screen.requests.request(CAMERA, PairingRequestSource.NewAssociation)
        val request = screen.pending!!
        screen.requests.closed(request)

        assertNull(screen.pending)
        assertEquals(listOf("refresh"), screen.rig.log)
        assertTrue("nothing is saved for a cancelled pairing", screen.rig.dao.table.isEmpty())

        // The association is still there, so the same camera can be paired again later.
        screen.requests.request(CAMERA, PairingRequestSource.NewAssociation)
        val again = checkNotNull(screen.pending)
        assertEquals(PairingRequestSource.NewAssociation, again.source)
        assertEquals(2, again.attempt)
        assertEquals(PairingHandoffResult.Completed, screen.requests.bonded(again, target, reconnect = null))
        assertEquals(
            "saved, read back, observed once, then the list refreshed",
            listOf("insert:$CAMERA", "findEnabled:$CAMERA", "observe:$CAMERA#$ASSOCIATION", "refresh"),
            screen.rig.log.drop(1),
        )
        assertEquals(again.copy(consumed = true, result = PairingHandoffResult.Completed), screen.pending)
        assertEquals(1, screen.rig.log.count { it.startsWith("observe:") })
    }

    @Test
    fun bondedStartsObservationAfterInsert() = runBlocking {
        val rig = Rig()
        val result = rig.handoff.finish(target)

        assertEquals(AssociatedPairingResult.Observing, result)
        assertEquals(PairingHandoffResult.Completed, result.asHandoffResult())
        assertEquals(
            "saved, read back, then observed exactly once, then the list refreshed",
            listOf("insert:$CAMERA", "findEnabled:$CAMERA", "observe:$CAMERA#$ASSOCIATION", "refresh"),
            rig.log,
        )
        val saved = rig.dao.table.single()
        assertEquals(CAMERA, saved.mac)
        assertEquals("Test camera", saved.deviceName)
        assertTrue(saved.deviceEnabled)
    }

    @Test
    fun theSameResultIsHandedOverOnce() = runBlocking {
        val screen = Screen(Rig())
        screen.requests.request(CAMERA, PairingRequestSource.NewAssociation)
        val request = screen.pending!!

        assertEquals(PairingHandoffResult.Completed, screen.requests.bonded(request, target, reconnect = null))
        // A second report of the same bond (a recreated page, a late caller) registers nothing again.
        assertEquals(PairingHandoffResult.Completed, screen.requests.bonded(request, target, reconnect = null))
        // The request is taken before anything suspends, and the result is kept with it.
        assertEquals(
            listOf(
                request,
                request.copy(consumed = true),
                request.copy(consumed = true, result = PairingHandoffResult.Completed),
            ),
            screen.published,
        )

        // A result for a request that was replaced before it arrived belongs to nobody.
        val replaced = request.copy(attempt = 2)
        screen.requests.request(CAMERA, PairingRequestSource.NewAssociation)
        assertEquals(replaced, screen.pending)
        assertEquals(PairingHandoffResult.Completed, screen.requests.bonded(request, target, reconnect = null))

        assertEquals(1, screen.rig.log.count { it.startsWith("insert:") })
        assertEquals(1, screen.rig.log.count { it.startsWith("observe:") })
        assertEquals(1, screen.rig.log.count { it == "refresh" })
        assertEquals(replaced, screen.pending)
        assertEquals(listOf(replaced), screen.published.drop(3))
    }

    @Test
    fun disabledOrRemovedWhileSavingSkipsObservation() = runBlocking {
        // The user had switched this camera off before: it stays off, with its name and settings.
        val off = Rig()
        off.dao.table += CameraDevice(
            mac = CAMERA,
            deviceEnabled = false,
            alwaysOnEnabled = true,
            deviceName = "My camera",
            deviceNameIsCustom = true,
        )
        assertEquals(AssociatedPairingResult.Skipped, off.handoff.finish(target))
        assertEquals(listOf("insert:$CAMERA", "findEnabled:$CAMERA"), off.log)
        val kept = off.dao.table.single()
        assertEquals("My camera", kept.deviceName)
        assertEquals(false, kept.deviceEnabled)
        assertEquals(true, kept.alwaysOnEnabled)

        // The record disappeared while the save was running.
        val gone = Rig()
        gone.dao.afterInsert = { gone.dao.table.clear() }
        assertEquals(AssociatedPairingResult.Skipped, gone.handoff.finish(target))
        assertTrue(gone.dao.table.isEmpty())
        assertEquals(listOf("insert:$CAMERA", "findEnabled:$CAMERA"), gone.log)

        // Either way the user is told to connect by hand.
        assertEquals(PairingHandoffResult.ConnectManually, AssociatedPairingResult.Skipped.asHandoffResult())
    }

    @Test
    fun failedObservationLeavesManualConnectAvailable() = runBlocking {
        val rig = Rig()
        rig.observationFailure = SecurityException("Nearby devices permission revoked")
        val result = rig.handoff.finish(target)

        assertEquals(AssociatedPairingResult.ObservationFailed, result)
        assertEquals(PairingHandoffResult.ConnectManually, result.asHandoffResult())
        // Tried once, not retried, and the list was not refreshed on a failed handoff.
        assertEquals(listOf("insert:$CAMERA", "findEnabled:$CAMERA", "observe:$CAMERA#$ASSOCIATION"), rig.log)
        // The camera is saved and enabled, so Connect on its page connects it.
        assertTrue(rig.dao.table.single().deviceEnabled)
    }

    @Test
    fun aChangedAssociationOrASwitchedOffAppSkipsObservation() = runBlocking {
        // Removed and associated again under the same address: not the association that was paired.
        val anew = Rig()
        anew.associationId = ASSOCIATION + 1
        assertEquals(AssociatedPairingResult.AssociationChanged, anew.handoff.finish(target))
        assertEquals(PairingHandoffResult.ConnectManually, AssociatedPairingResult.AssociationChanged.asHandoffResult())

        val removed = Rig()
        removed.associationId = null
        assertEquals(AssociatedPairingResult.AssociationChanged, removed.handoff.finish(target))

        // Before API 33 the address alone identifies the association.
        val older = Rig(compareAssociationId = false)
        older.associationId = -1
        assertEquals(AssociatedPairingResult.Observing, older.handoff.finish(target))
        assertEquals(listOf("observe:$CAMERA#-1", "refresh"), older.log.takeLast(2))

        // The app's main switch is off: saved and enabled, but nothing is started for it.
        val off = Rig(appOn = false)
        assertEquals(AssociatedPairingResult.AppDisabled, off.handoff.finish(target))
        assertEquals(PairingHandoffResult.Completed, AssociatedPairingResult.AppDisabled.asHandoffResult())
        assertEquals(listOf("insert:$CAMERA", "findEnabled:$CAMERA"), off.log)
        assertEquals(listOf("insert:$CAMERA", "findEnabled:$CAMERA"), removed.log)
    }

    @Test
    fun anAssociationThatCannotBeReadIsNotObserved() = runBlocking {
        val rig = Rig()
        rig.associationFailure = SecurityException("Nearby devices permission revoked")
        assertEquals(AssociatedPairingResult.AssociationChanged, rig.handoff.finish(target))
        assertEquals(listOf("insert:$CAMERA", "findEnabled:$CAMERA"), rig.log)
    }

    @Test
    fun aCancelledCallerIsNotSwallowed() = runBlocking {
        val rig = Rig()
        rig.dao.insertGate = CompletableDeferred()
        val save = launch(start = CoroutineStart.UNDISPATCHED) { rig.handoff.finish(target) }
        assertEquals(listOf("insert:$CAMERA"), rig.log)

        save.cancelAndJoin()

        assertTrue(save.isCancelled)
        assertTrue("nothing is observed for a handoff that was cancelled", rig.log.none { it.startsWith("observe:") })
        assertTrue(rig.log.none { it == "refresh" })
    }
}
