package com.saschl.cameragps.ui.device

import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.ui.pairing.PairingBondState
import com.saschl.cameragps.ui.pairing.PairingAssociation
import com.saschl.cameragps.ui.pairing.PairingHandoffResult
import com.saschl.cameragps.ui.pairing.PendingPairingRequest
import com.saschl.cameragps.ui.pairing.PairingRequestSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production handoff of a new association, with the DAO, the presence observation, the
 * system's associations and the refresh of the association list replaced by records.
 */
class AssociatedPairingHandoffTest {

    private companion object {
        const val CAMERA = "AA:BB:CC:DD:EE:11"
        const val ASSOCIATION = 7
        val association = PairingAssociation(CAMERA, ASSOCIATION)
        val target = AssociatedPairingTarget(address = CAMERA, name = "Test camera", associationId = ASSOCIATION)

        /** What a full, successful handoff reads and does, in order. */
        val OBSERVED = listOf(
            "system:$ASSOCIATION",
            "findEnabled:$CAMERA",
            "system:$ASSOCIATION",
            "insert:$CAMERA",
            "system:$ASSOCIATION",
            "enablePlaceholder:$CAMERA",
            // The intent and association are read once more after the enable committed.
            "findEnabled:$CAMERA",
            "system:$ASSOCIATION",
            "observe:$CAMERA#$ASSOCIATION",
            "refresh",
        )
    }

    /**
     * The handoff and everything it touches; all calls land in one log, in order. [listed] is the
     * association list as the screen would show it; [Rig.refresh] brings it up to date.
     */
    private class Rig(val appOn: Boolean = true, idsIdentify: Boolean = true) {
        val dao = FakeCameraDeviceDao()
        val log: MutableList<String> get() = dao.events

        /** The cameras the association list shows right now. */
        val listed = mutableListOf<String>()

        /** The association the system has for the camera right now; null: none. */
        var systemHas: PairingAssociation? = association
        var associationFailure: RuntimeException? = null
        var observationFailure: RuntimeException? = null
        var refreshFailure: RuntimeException? = null

        val identity = AssociationIdentity(
            idsIdentify = idsIdentify,
            associationOf = { address ->
                val current = systemHas
                log += "system:${current?.associationId}"
                associationFailure?.let { throw it }
                current?.takeIf { it.address.equals(address, ignoreCase = true) }
            },
        )

        /** Brings [listed] up to date — unless it fails, in which case the list stays as it was. */
        fun refresh() {
            log += "refresh"
            refreshFailure?.let { throw it }
            systemHas?.let { if (it.address !in listed) listed += it.address }
        }

        val handoff = AssociatedPairingHandoff(
            requests = DeviceConnectionRequests(
                devices = dao,
                associations = {
                    val current = systemHas
                    log += "system:${current?.associationId}"
                    associationFailure?.let { throw it }
                    current?.let { mapOf(it.address.uppercase() to it.associationId) }.orEmpty()
                },
                bondState = { PairingBondState.Bonded },
                appEnabled = { appOn },
            ),
            startObservation = { address, associationId ->
                log += "observe:$address#$associationId"
                observationFailure?.let { throw it }
            },
            refreshAssociations = ::refresh,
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
            identity = rig.identity,
            newAssociation = rig.handoff,
            refreshAssociations = rig::refresh,
        )
    }

    @Test
    fun cancelOnlyRefreshesAssociation() = runBlocking {
        val screen = Screen(Rig())
        screen.requests.request(association, PairingRequestSource.NewAssociation)
        val request = screen.pending!!
        screen.requests.closed(request)

        assertNull(screen.pending)
        assertEquals(listOf("refresh"), screen.rig.log)
        assertTrue("nothing is saved for a cancelled pairing", screen.rig.dao.table.isEmpty())

        // The association is still there, so the same camera can be paired again later.
        screen.requests.request(association, PairingRequestSource.NewAssociation)
        val again = checkNotNull(screen.pending)
        assertEquals(PairingRequestSource.NewAssociation, again.source)
        assertEquals(2, again.attempt)
        assertEquals(
            PairingHandoffResult.Completed,
            screen.requests.bonded(again, deviceName = target.name, reconnect = null),
        )
        assertEquals(
            "saved, read back, observed once, then the list refreshed",
            OBSERVED,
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
            "the association confirmed, saved, read back, confirmed again, observed exactly once, then the list refreshed",
            OBSERVED,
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
        screen.requests.request(association, PairingRequestSource.NewAssociation)
        val request = screen.pending!!

        assertEquals(PairingHandoffResult.Completed, screen.requests.bonded(request, target.name, reconnect = null))
        // A second report of the same bond (a recreated page, a late caller) registers nothing again.
        assertEquals(PairingHandoffResult.Completed, screen.requests.bonded(request, target.name, reconnect = null))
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
        screen.requests.request(association, PairingRequestSource.NewAssociation)
        assertEquals(replaced, screen.pending)
        assertEquals(PairingHandoffResult.Completed, screen.requests.bonded(request, target.name, reconnect = null))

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
        assertEquals(
            listOf("system:$ASSOCIATION", "findEnabled:$CAMERA", "system:$ASSOCIATION", "refresh"),
            off.log,
        )
        val kept = off.dao.table.single()
        assertEquals("My camera", kept.deviceName)
        assertEquals(false, kept.deviceEnabled)
        assertEquals(true, kept.alwaysOnEnabled)

        // The record disappeared while the save was running.
        val gone = Rig()
        gone.dao.afterInsert = { gone.dao.table.clear() }
        assertEquals(AssociatedPairingResult.Skipped, gone.handoff.finish(target))
        assertTrue(gone.dao.table.isEmpty())
        assertEquals(
            listOf(
                "system:$ASSOCIATION",
                "findEnabled:$CAMERA",
                "system:$ASSOCIATION",
                "insert:$CAMERA",
                "system:$ASSOCIATION",
                "enablePlaceholder:$CAMERA",
                "findEnabled:$CAMERA",
                "system:$ASSOCIATION",
                "refresh",
            ),
            gone.log,
        )

        // Either way the user is told to connect by hand.
        assertEquals(PairingHandoffResult.ConnectManually, AssociatedPairingResult.Skipped.asHandoffResult())
    }

    @Test
    fun failedObservationLeavesManualConnectAvailable() = runBlocking {
        val rig = Rig()
        // The picker just returned this camera: the list does not have it yet.
        assertTrue(rig.listed.isEmpty())
        rig.observationFailure = SecurityException("Nearby devices permission revoked")
        val result = rig.handoff.finish(target)

        assertEquals(AssociatedPairingResult.ObservationFailed, result)
        assertEquals(PairingHandoffResult.ConnectManually, result.asHandoffResult())
        // Tried once, not retried.
        assertEquals(1, rig.log.count { it.startsWith("observe:") })
        // The camera is saved and enabled, so Connect on its page connects it.
        assertTrue(rig.dao.table.single().deviceEnabled)
        // That page is reachable: the failed handoff brought the list up to date all the same.
        assertEquals(CAMERA, rig.listed.single())
        assertEquals(OBSERVED, rig.log)
    }

    @Test
    fun aChangedAssociationIsNotHandedOver() = runBlocking {
        // Removed and associated again under the same address: not the association that was paired.
        val anew = Rig()
        anew.systemHas = PairingAssociation(CAMERA, ASSOCIATION + 1)
        assertEquals(AssociatedPairingResult.AssociationChanged, anew.handoff.finish(target))
        assertEquals(PairingHandoffResult.ConnectManually, AssociatedPairingResult.AssociationChanged.asHandoffResult())
        // Checked before anything is saved, so no record brings the old association back as an
        // enabled camera. The list still learns what the system has now.
        assertTrue(anew.dao.table.isEmpty())
        assertEquals(listOf("system:${ASSOCIATION + 1}", "refresh"), anew.log)

        val removed = Rig()
        removed.systemHas = null
        assertEquals(AssociatedPairingResult.AssociationChanged, removed.handoff.finish(target))
        assertTrue(removed.dao.table.isEmpty())
        assertEquals(listOf("system:null", "refresh"), removed.log)

        // The association cannot be read at all (e.g. the permission went away): not confirmed.
        val unreadable = Rig()
        unreadable.associationFailure = SecurityException("Nearby devices permission revoked")
        assertEquals(AssociatedPairingResult.AssociationChanged, unreadable.handoff.finish(target))
        assertTrue(unreadable.dao.table.isEmpty())
        assertEquals(listOf("system:$ASSOCIATION", "refresh"), unreadable.log)

        // Changed while the record was being saved: the placeholder is saved switched off, and
        // nothing is observed or enabled for it.
        val duringSave = Rig()
        duringSave.dao.afterInsert = { duringSave.systemHas = PairingAssociation(CAMERA, ASSOCIATION + 1) }
        assertEquals(AssociatedPairingResult.AssociationChanged, duringSave.handoff.finish(target))
        val placeholder = duringSave.dao.table.single()
        assertFalse("a placeholder whose association changed stays switched off", placeholder.deviceEnabled)
        assertTrue(duringSave.log.none { it.startsWith("observe:") })
        assertTrue(duringSave.log.none { it.startsWith("enablePlaceholder:") })
        assertEquals(
            listOf(
                "system:$ASSOCIATION",
                "findEnabled:$CAMERA",
                "system:$ASSOCIATION",
                "insert:$CAMERA",
                "system:${ASSOCIATION + 1}",
                "clearPlaceholder:$CAMERA",
                "refresh",
            ),
            duringSave.log,
        )

        // Before API 33 the address alone identifies the association.
        val older = Rig(idsIdentify = false)
        older.systemHas = PairingAssociation(CAMERA, -1)
        assertEquals(AssociatedPairingResult.Observing, older.handoff.finish(target.copy(associationId = -1)))
        assertEquals(listOf("observe:$CAMERA#-1", "refresh"), older.log.takeLast(2))

        // The app's main switch is off: saved and enabled, but nothing is started for it.
        val off = Rig(appOn = false)
        assertEquals(AssociatedPairingResult.AppDisabled, off.handoff.finish(target))
        assertEquals(PairingHandoffResult.Completed, AssociatedPairingResult.AppDisabled.asHandoffResult())
        assertEquals(
            listOf(
                "system:$ASSOCIATION",
                "findEnabled:$CAMERA",
                "system:$ASSOCIATION",
                "insert:$CAMERA",
                "system:$ASSOCIATION",
                "enablePlaceholder:$CAMERA",
                "findEnabled:$CAMERA",
                "system:$ASSOCIATION",
                "refresh",
            ),
            off.log,
        )
    }

    @Test
    fun aNewRecordIsInertUntilTheAssociationIsConfirmed() = runBlocking {
        // The first association check passed, but the camera was removed and associated again
        // under the same address while the row was being written. The record that remains stays
        // switched off, so no entrance reconnects the old association on its own.
        val rig = Rig()
        rig.dao.afterInsert = { rig.systemHas = PairingAssociation(CAMERA, ASSOCIATION + 1) }

        assertEquals(AssociatedPairingResult.AssociationChanged, rig.handoff.finish(target))
        assertFalse(rig.dao.table.single().deviceEnabled)
        assertNull(
            "the inert placeholder keeps no owner, so a later pairing pairs again",
            rig.dao.table.single().pairingIntentOwner,
        )
        assertTrue(rig.log.none { it.startsWith("observe:") })
        assertTrue(rig.log.none { it.startsWith("enablePlaceholder:") })
    }

    @Test
    fun anEnableThatOutlivesTheAssociationIsTakenBack() = runBlocking {
        // The conditional enable committed, but the DAO had not returned it yet when the camera was
        // removed and associated again under the same address. The row is switched off again before
        // anything is observed: an enabled row would reconnect the old association at the next
        // foreground resume, which reads it by address.
        val rig = Rig()
        rig.dao.enableGate = CompletableDeferred()
        val handoff = async(start = CoroutineStart.UNDISPATCHED) { rig.handoff.finish(target) }
        assertEquals("the enable is committed and the caller still waits", true, rig.dao.table.single().deviceEnabled)

        rig.systemHas = PairingAssociation(CAMERA, ASSOCIATION + 1)
        rig.dao.enableGate!!.complete(Unit)

        assertEquals(AssociatedPairingResult.AssociationChanged, handoff.await())
        assertFalse("the enable for the replaced association is taken back", rig.dao.table.single().deviceEnabled)
        assertTrue(rig.log.none { it.startsWith("observe:") })
        assertEquals(
            listOf(
                "system:$ASSOCIATION",
                "findEnabled:$CAMERA",
                "system:$ASSOCIATION",
                "insert:$CAMERA",
                "system:$ASSOCIATION",
                "enablePlaceholder:$CAMERA",
                "findEnabled:$CAMERA",
                "system:${ASSOCIATION + 1}",
                "enable:$CAMERA=false",
                "refresh",
            ),
            rig.log,
        )
        // The camera is still there for the user: the failed handoff brought the list up to date.
        assertEquals(CAMERA, rig.listed.single())
    }

    @Test
    fun anExplicitConnectDuringTheSaveIsNotOverruled() = runBlocking {
        // The user tapped Connect while the placeholder save was suspended: that path enabled the
        // row and started everything. The conditional enable changes nothing and this handoff
        // starts no second observation.
        val rig = Rig()
        rig.dao.afterInsert = { rig.dao.table.replaceAll { it.copy(deviceEnabled = true) } }

        assertEquals(AssociatedPairingResult.Observing, rig.handoff.finish(target))
        assertTrue(rig.dao.table.single().deviceEnabled)
        assertTrue(rig.log.none { it.startsWith("observe:") })
    }

    @Test
    fun aSettingDuringTheSaveIsNotOverwrittenByEnablingTheCamera() = runBlocking {
        // Another setting made its own row while the save was running (here: a rename). The
        // conditional enable does not match it any more, so the camera stays off and unobserved.
        val rig = Rig()
        rig.dao.afterInsert = {
            rig.dao.table.replaceAll { it.copy(deviceName = "My camera", deviceNameIsCustom = true) }
        }

        assertEquals(AssociatedPairingResult.Skipped, rig.handoff.finish(target))
        assertFalse(rig.dao.table.single().deviceEnabled)
        assertEquals("My camera", rig.dao.table.single().deviceName)
        assertTrue(rig.log.none { it.startsWith("observe:") })
    }

    @Test
    fun aListThatCannotBeRefreshedDoesNotHoldUpTheHandoff() = runBlocking {
        val rig = Rig()
        rig.refreshFailure = SecurityException("Nearby devices permission revoked")

        // The camera is observed; only the list stays as it was.
        assertEquals(AssociatedPairingResult.Observing, rig.handoff.finish(target))
        assertEquals("refresh", rig.log.last())
        assertTrue(rig.listed.isEmpty())
        // A cancel ends without a throw as well.
        rig.handoff.cancel()
        assertEquals(2, rig.log.count { it == "refresh" })

        val failing = Rig()
        failing.observationFailure = SecurityException("Nearby devices permission revoked")
        failing.refreshFailure = SecurityException("Nearby devices permission revoked")
        assertEquals(AssociatedPairingResult.ObservationFailed, failing.handoff.finish(target))
    }

    @Test
    fun aHandoffThatFailsStillBringsTheListUpToDate() = runBlocking {
        val rig = Rig()
        rig.dao.insertFailure = RuntimeException("the database is locked")

        val failure = runCatching { rig.handoff.finish(target) }.exceptionOrNull()

        assertTrue("the failure is passed on", failure is RuntimeException)
        assertEquals("the list is refreshed before the failure leaves", "refresh", rig.log.last())
        assertEquals(1, rig.log.count { it == "refresh" })
        assertTrue(rig.dao.table.isEmpty())
    }

    @Test
    fun aCancelledCallerIsNotSwallowed() = runBlocking {
        val rig = Rig()
        rig.dao.insertGate = CompletableDeferred()
        val save = launch(start = CoroutineStart.UNDISPATCHED) { rig.handoff.finish(target) }
        assertEquals(listOf("system:$ASSOCIATION", "findEnabled:$CAMERA", "system:$ASSOCIATION", "insert:$CAMERA"), rig.log)

        save.cancelAndJoin()

        assertTrue(save.isCancelled)
        assertTrue("nothing is observed for a handoff that was cancelled", rig.log.none { it.startsWith("observe:") })
        assertTrue(rig.log.none { it == "refresh" })
    }
}
