package com.saschl.cameragps.ui.pairing

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.room.useWriterConnection
import com.saschl.cameragps.CameraGpsApplication
import com.saschl.cameragps.service.HostAppRig
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequests
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource
import com.saschl.cameragps.ui.device.AndroidDeviceDetailServiceActions
import com.saschl.cameragps.ui.device.AssociatedPairingHandoff
import com.saschl.cameragps.ui.device.AssociatedPairingResult
import com.saschl.cameragps.ui.device.AssociationIdentity
import com.saschl.cameragps.ui.device.DevicePairingRequests
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.sasch.cameragps.sharednew.database.devices.CameraDeviceDAO
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionAction
import com.sasch.cameragps.sharednew.ui.device.DeviceConnectionReceipt
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** The camera as the system holds it: one address with one companion association. */
private const val CAMERA_ADDRESS = "AA:BB:CC:DD:EE:21"
private const val CAMERA_ASSOCIATION = 7
private const val CAMERA_NAME = "Test camera"

/**
 * Drives the pairing dialog from a confirmed bond down to the camera table: the production
 * [PairingManager] on an activity, the production [DevicePairingRequests] and
 * [AssociatedPairingHandoff], and the production [DeviceConnectionRequests] on the production
 * [CameraDeviceDAO] of the real database the app opens.
 *
 * What is asserted is what is left behind: the rows of the camera table (how many, switched on or
 * off, which intent version, who owns the intent), the audited DAO calls and their effects,
 * how often the system was asked to observe the camera and how often it took it, the steps the
 * pairing component showed, and what its host published for the request. The manual retry after
 * an observation failure also counts SQLite inserts directly.
 * Only the platform effects are replaced: starting the presence observation and starting the
 * location service, both counted. A later Connect is the real [AndroidDeviceDetailServiceActions].
 *
 * The camera is bonded from the first frame on, so that the pairing dialog goes straight to the
 * host's part; the wait for the system's pairing is [PairingAttemptTest]'s and
 * [PairingManagerTest]'s.
 *
 * Room answers on its own threads. The dialog waits give the request ten seconds to produce a
 * result or close. Tests that check for repeated side effects keep driving the page after the
 * first result.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = CameraGpsApplication::class)
class PairingHandoffEndToEndTest {
    private lateinit var rig: HostAppRig
    private lateinit var table: CameraDeviceDAO
    private lateinit var connection: DeviceConnectionRequests
    private lateinit var pairing: DevicePairingRequests
    private lateinit var actions: AndroidDeviceDetailServiceActions
    private var page: ActivityController<ComponentActivity>? = null

    /** Every step the dialog showed, oldest first; null is "nothing is shown". */
    private val views = mutableListOf<PairingView?>()
    private var dialogView: PairingView? = null

    /** Every request the screen published, in order. */
    private val published = mutableListOf<PendingPairingRequest?>()
    private var pending: PendingPairingRequest? = null
    private var attempts = 0
    private var closes = 0

    /** One write made to the real table: what it was, and how many rows the camera had right after. */
    private class Write(val what: String, val rowsAfter: Int)

    /**
     * Every write the handoff and a later Connect made to the real table, oldest first. A write
     * is put here once it is fully read: what it was and how many rows the camera had right after
     * it, so that the two never tell different stories.
     */
    private val writeRecords = mutableListOf<Write>()

    /** What every one of those calls was. A write that changed nothing or was refused still counts. */
    private val writes: List<String> get() = writeRecords.map { it.what }

    /** How many rows the camera had right after every write, in the order the writes were made. */
    private val rowsAfterWrites: List<Int> get() = writeRecords.map { it.rowsAfter }

    /** How many of those writes put the camera's row into the table, where there was none. */
    private var insertedRows = 0

    /** Full owner supplied to Room when the latest pairing placeholder was inserted. */
    private var insertedPairingOwner: String? = null

    /** How many writes took the camera's row from switched off to switched on. */
    private var switchOns = 0

    /** The app's own switch in its settings. */
    private var appOn = true

    /** The association the system holds for the camera right now. */
    private var systemAssociation: PairingAssociation? = PairingAssociation(CAMERA_ADDRESS, CAMERA_ASSOCIATION)
    private var bondReads = 0

    /** Runs right after the handoff's attempt to switch on the saved camera. */
    private var afterEnabled: (() -> Unit)? = null

    /** Runs once when the coordinator's next read has returned from Room. */
    private var afterRead: (suspend () -> Unit)? = null

    /**
     * Runs right after a placeholder row was inserted into the real table and the write was
     * recorded.
     */
    private var afterInsert: (suspend () -> Unit)? = null

    /** How often the handoff was cut off by the hook above. */
    private var cutOffs = 0

    private var refreshes = 0
    private var refreshFailure: RuntimeException? = null

    /** How often the platform was asked to start observing the camera, also when it refused. */
    private var observationAttempts = 0

    /** Stands in for the platform's presence observation: one entry per start it took. */
    private val observations = mutableListOf<String>()
    private var observationFailure: RuntimeException? = null
    private var serviceStarts = 0

    @Before
    fun setUp() {
        rig = HostAppRig(withDatabase = true)
        rig.grant(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(CAMERA_ADDRESS))
            .setBondState(BluetoothDevice.BOND_BONDED)

        val real = checkNotNull(rig.database()).cameraDeviceDao()
        table = real
        // The schema is built here, not out of the first step's time budget.
        runBlocking { real.getAllCameraDevices() }

        connection = DeviceConnectionRequests(
            devices = audited(real),
            associations = { systemAssociation?.let { mapOf(it.address.uppercase() to it.associationId) } ?: emptyMap() },
            bondState = {
                bondReads++
                PairingBondState.Bonded
            },
            appEnabled = { appOn },
        )
        val handoff = AssociatedPairingHandoff(
            requests = connection,
            startObservation = { address, associationId ->
                observationAttempts++
                observationFailure?.let { throw it }
                observations += "pairing:$address#$associationId"
            },
            refreshAssociations = ::refresh,
        )
        pairing = DevicePairingRequests(
            current = { pending },
            publish = {
                pending = it
                published += it
            },
            nextAttempt = { ++attempts },
            identity = AssociationIdentity(
                idsIdentify = true,
                associationOf = { address ->
                    systemAssociation?.takeIf { it.address.equals(address, ignoreCase = true) }
                },
            ),
            newAssociation = handoff,
            refreshAssociations = ::refresh,
        )
        actions = AndroidDeviceDetailServiceActions(
            requests = connection,
            bluetoothReady = { true },
            observePresence = { request, enabled ->
                observationAttempts++
                observations += "connect:$enabled:${request.address}#${request.associationId}"
            },
            scope = CoroutineScope(Dispatchers.Unconfined),
            hasLocationPermission = { true },
            startForegroundService = {
                serviceStarts++
                true
            },
            startDisconnectService = { true },
            shutdownService = {},
        )
    }

    @After
    fun tearDown() {
        AutoCloseable { if (::rig.isInitialized) rig.close() }.use { page?.close() }
    }

    @Test
    fun aNewAssociationIsSavedSwitchedOnAndObservedOnceThenTheRequestClosesByItself() {
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitClosed()
        // Asked for, taken, ended well, gone.
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        // Nothing was shown: a first pairing that went well leaves nothing for the user to do.
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertRow("saved camera", switchedOn = true, intentVersion = 1L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        // Saved once and switched on once, and the camera had one row all along.
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(1, refreshes)
        // Observing the camera is not the same as starting the location service: nothing starts it.
        assertEquals(0, serviceStarts)
        assertTrue(logged("Pairing handoff of a new association ended: Observing"))

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
    }

    @Test
    fun aConnectRequestReconnectsThePageOnceAndLeavesTheSavedCameraAsItWas() {
        runBlocking { table.insertDevice(CameraDevice(mac = CAMERA_ADDRESS, deviceEnabled = true, intentVersion = 3)) }
        var reconnects = 0
        showPairing(request(PairingRequestSource.DeviceConnect), reconnect = { reconnects++ })

        awaitClosed()
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        // The page shows the connection it started, so the request closes without a result to dismiss.
        assertEquals(listOf(null), views)
        assertEquals(1, reconnects)
        assertEquals(1, refreshes)
        assertEquals(1, closes)
        // The saved camera is not saved a second time, and nothing is observed in the request's name.
        assertTrue("writes: $writes", writes.isEmpty())
        assertTrue(observations.isEmpty())
        val row = rows().single()
        assertTrue(row.deviceEnabled)
        assertEquals(3L, row.intentVersion)

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertTrue("writes: $writes", writes.isEmpty())
        assertTrue(observations.isEmpty())
    }

    @Test
    fun aCameraTheTableRefusesLeavesOneResultToConnectByHandAndNoRow() {
        refuseNewRows()
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitView(PairingView.ConnectManually)
        assertEquals("the one result the user acts on", listOf(null, PairingView.ConnectManually), views)
        assertTrue("rows: ${rows()}", rows().isEmpty())
        assertTrue(observations.isEmpty())
        // The insert was made and refused: the one write, and no row after it.
        assertEquals(listOf("insert"), writes)
        assertEquals(listOf(0), rowsAfterWrites)
        assertEquals(0, switchOns)
        assertEquals(0, insertedRows)
        assertEquals(1, refreshes)
        // The host's part did not end in a result of its own: the dialog's result is all there
        // is, and the request stays open until the user closes it.
        assertEquals(listOf(null, null), published.map { it?.result })
        assertEquals(true, pending?.consumed)
        assertEquals(0, closes)
        assertTrue(logged("Pairing handoff failed"))

        // Nothing follows: no second result, no close, and no row appears late.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertTrue("rows: ${rows()}", rows().isEmpty())
        assertEquals(listOf("insert"), writes)
        assertEquals(listOf(0), rowsAfterWrites)

        // The user closes that result and leaves the page.
        pairing.closed(request(PairingRequestSource.NewAssociation))
        assertNull(pending)
        leavePage()
        val viewsOfTheFailedPairing = views.toList()

        // The table takes rows again, and the user pairs the camera a second time: saved, switched
        // on and observed, each once. Nothing of the failed attempt is left to be done twice.
        acceptNewRows()
        showPairing(request(PairingRequestSource.NewAssociation))
        awaitClosed()
        // Closing the failed request published an empty request; the second pairing published its
        // own request, took it, brought its result and closed it.
        assertEquals(
            listOf(null, null, null, null, null, PairingHandoffResult.Completed, null),
            published.map { it?.result },
        )
        assertRow("camera paired again", switchedOn = true, intentVersion = 1L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert", "insert", "switch on: 1 row"), writes)
        // Only the second pairing's insert put the row there, and nothing was switched on before.
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        // No row after the refused insert, and the one row after each write of the second pairing.
        assertEquals(listOf(0, 1, 1), rowsAfterWrites)
        assertEquals(1, observationAttempts)
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(viewsOfTheFailedPairing + null, views)
        assertEquals(1, closes)
    }

    @Test
    fun anObservationThatDoesNotStartLeavesTheCameraSwitchedOnAndAConnectDoesNotSaveItTwice() = withCameraInsertAudit {
        observationFailure = IllegalStateException("the companion manager refused the observation")
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitView(PairingView.ConnectManually)
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        // The camera is saved and switched on, once, and nobody observes it.
        assertRow(
            "camera whose observation did not start",
            switchedOn = true,
            intentVersion = 1L,
            intentOwner = pairingOwnerAtInsert(),
        )
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        // The platform was asked once, and nothing is observed: that one start failed.
        assertEquals(1, observationAttempts)
        assertTrue(observations.isEmpty())
        assertEquals(1, refreshes)
        assertEquals(listOf(null, null, PairingHandoffResult.ConnectManually), published.map { it?.result })
        assertEquals(0, closes)
        assertTrue(logged("Pairing handoff of a new association ended: ObservationFailed"))
        assertFalse(logged("Pairing handoff failed"))

        // The one result stays: the observation window runs to its end before the user acts.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertEquals(listOf("insert", "switch on: 1 row"), writes)

        // The user connects the camera by hand, the way its page does.
        assertEquals("SQLite inserts before manual Connect", 1, cameraInsertCount())
        observationFailure = null
        var rowsWhileConnecting = -1
        afterInsert = { rowsWhileConnecting = table.getAllCameraDevices().size }
        val receipt = runBlocking {
            actions.requestConnection(CAMERA_ADDRESS, DeviceConnectionAction.Connect, CAMERA_ASSOCIATION, "connect-by-hand")
        }
        assertTrue("$receipt", receipt is DeviceConnectionReceipt.Accepted)

        assertEquals("SQLite inserts after manual Connect", 1, cameraInsertCount())

        // Still the one row, under its name: before, during and after the connect. Still switched
        // on. The hand connect takes the intent over (the next version, no pairing owner any
        // more); it does not save or switch on again.
        assertEquals("rows while the hand connect was under way", 1, rowsWhileConnecting)
        assertRow("camera connected by hand", switchedOn = true, intentVersion = 2L, intentOwner = null)
        assertEquals(
            "writes: saved and switched on once, then the intent changes hands once",
            listOf("insert", "switch on: 1 row", "insert", "set enabled: 1 row"),
            writes,
        )
        assertEquals(1, insertedRows)
        // The camera went from off to on exactly once, by the handoff; the hand connect only
        // took the intent over.
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        // The handoff's one attempt failed; the system is asked once more, by the hand connect,
        // and that start is taken: exactly one observation.
        assertEquals(2, observationAttempts)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(1, serviceStarts)
        assertEquals(listOf(null, PairingView.ConnectManually), views)

        // Nothing follows the connect either.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertEquals(
            listOf("insert", "switch on: 1 row", "insert", "set enabled: 1 row"),
            writes,
        )
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
    }

    @Test
    fun anAssociationThatChangedUnderTheHandoverIsNotObservedAndItsCameraIsSwitchedOff() {
        // The camera was removed and associated again right after its row was switched on.
        afterEnabled = { systemAssociation = PairingAssociation(CAMERA_ADDRESS, CAMERA_ASSOCIATION + 1) }
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitView(PairingView.ConnectManually)
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertRow("camera of an association that changed", switchedOn = false, intentVersion = 2L, intentOwner = null)
        assertEquals(listOf("insert", "switch on: 1 row", "withdraw: 1 row"), writes)
        assertEquals(1, insertedRows)
        // Switched on once, and switched off again by the same handoff: nothing is left half on.
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertTrue(observations.isEmpty())
        assertEquals(0, observationAttempts)
        assertEquals(listOf(null, null, PairingHandoffResult.ConnectManually), published.map { it?.result })
        assertEquals(0, closes)
        assertTrue(logged("Pairing handoff of a new association ended: AssociationChanged"))

        // Nothing follows: the one result stays, and the row is not touched again.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertEquals(listOf("insert", "switch on: 1 row", "withdraw: 1 row"), writes)
        assertRow("camera of an association that changed", switchedOn = false, intentVersion = 2L, intentOwner = null)
    }

    @Test
    fun aNewCameraIsNotSavedIfItsAssociationChangesBeforeTheInsert() {
        afterRead = { systemAssociation = PairingAssociation(CAMERA_ADDRESS, CAMERA_ASSOCIATION + 1) }
        showPairing(request(PairingRequestSource.NewAssociation))

        assertManualResult()
        assertTrue("rows: ${rows()}", rows().isEmpty())
        assertTrue("writes: $writes", writes.isEmpty())
        assertEquals(0, observationAttempts)
        assertTrue(logged("Pairing handoff of a new association ended: AssociationChanged"))
    }

    @Test
    fun anAssociationThatChangedRightAfterTheRowWasInsertedLeavesTheRowInertAndNothingObserved() {
        // The camera was removed from the companion app between the insert and the switch-on.
        afterInsert = { systemAssociation = null }
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitView(PairingView.ConnectManually)
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        // One row, switched off and nobody's: nothing in the app acts on it, and nothing is observed.
        assertRow("row left behind by a changed association", switchedOn = false, intentVersion = 0L, intentOwner = null)
        assertEquals(listOf("insert", "clear: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(0, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(0, observationAttempts)
        assertEquals(listOf(null, null, PairingHandoffResult.ConnectManually), published.map { it?.result })
        assertEquals(0, closes)
        assertTrue(logged("Pairing handoff of a new association ended: AssociationChanged"))

        // The whole observation window runs before anything is judged: the one result stays.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertEquals(listOf("insert", "clear: 1 row"), writes)
    }

    @Test
    fun aConnectByHandDuringTheSaveTakesTheCameraOverAndItIsObservedOnce() {
        // The camera was connected by hand while the handoff was saving it: the real page's
        // Connect, right after the row was inserted.
        afterInsert = {
            afterInsert = null
            val receipt = actions.requestConnection(CAMERA_ADDRESS, DeviceConnectionAction.Connect, CAMERA_ASSOCIATION, "connect-meanwhile")
            check(receipt is DeviceConnectionReceipt.Accepted) { "$receipt" }
        }
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitClosed()
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        // Saved once. The hand connect's switch-on took the intent over; the handoff's own switch-on
        // then changes nothing, and it does not observe again: observed once, by the hand connect.
        assertRow("camera taken over by a hand connect", switchedOn = true, intentVersion = 1L, intentOwner = null)
        assertEquals(listOf("insert", "insert", "set enabled: 1 row", "switch on: 0 rows"), writes)
        assertEquals(1, insertedRows)
        // The camera went from off to on exactly once, although both tried.
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(1, observationAttempts)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(1, serviceStarts)
        assertFalse(logged("Pairing handoff failed"))

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertEquals(listOf("insert", "insert", "set enabled: 1 row", "switch on: 0 rows"), writes)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
    }

    @Test
    fun aConnectByHandRightAfterTheSwitchOnTakesTheObservationOverAndItIsObservedOnce() {
        // The user's Connect came right after the handoff switched the row on, before the handoff
        // got to observe the camera.
        afterEnabled = {
            afterEnabled = null
            val receipt = runBlocking {
                actions.requestConnection(CAMERA_ADDRESS, DeviceConnectionAction.Connect, CAMERA_ASSOCIATION, "connect-after-switch-on")
            }
            check(receipt is DeviceConnectionReceipt.Accepted) { "$receipt" }
        }
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitClosed()
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        // Saved once and switched on once. The hand connect took the intent over, and the handoff
        // left the observing to it: observed exactly once, by the hand connect.
        assertRow("camera taken over after its switch-on", switchedOn = true, intentVersion = 2L, intentOwner = null)
        assertEquals(listOf("insert", "switch on: 1 row", "insert", "set enabled: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(1, observationAttempts)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(1, serviceStarts)
        assertTrue(logged("Pairing handoff of a new association ended: Observing"))
        assertFalse(logged("Pairing handoff failed"))

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertEquals(listOf("insert", "switch on: 1 row", "insert", "set enabled: 1 row"), writes)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
    }

    @Test
    fun aDisconnectRightAfterTheSwitchOnKeepsTheCameraOffAndLeavesOneManualResult() {
        afterEnabled = {
            val receipt = runBlocking {
                actions.requestConnection(
                    CAMERA_ADDRESS, DeviceConnectionAction.Disconnect, CAMERA_ASSOCIATION, "disconnect-after-switch-on",
                )
            }
            check(receipt is DeviceConnectionReceipt.Accepted) { "$receipt" }
        }
        showPairing(request(PairingRequestSource.NewAssociation))

        assertManualResult()
        assertRow("camera disconnected during handoff", switchedOn = false, intentVersion = 2L, intentOwner = null)
        assertEquals(listOf("insert", "switch on: 1 row", "insert", "set enabled: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(listOf("connect:false:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(0, serviceStarts)
        assertTrue(logged("Pairing handoff of a new association ended: Skipped"))
    }

    @Test
    fun aNameTheUserGivesWhileTheCameraIsSavedIsKeptAndAConnectSavesNothingTwice() {
        // The user renamed the new camera while the handoff was saving it.
        afterInsert = { table.setDeviceName(CAMERA_ADDRESS, "Kitchen", true) }
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitView(PairingView.ConnectManually)
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        // Not switched on, the user's name kept, nothing observed: the setting is not overruled.
        val row = rows().single()
        assertFalse(row.deviceEnabled)
        assertEquals("Kitchen", row.deviceName)
        assertTrue(row.deviceNameIsCustom)
        assertEquals(listOf("insert", "switch on: 0 rows"), writes)
        assertEquals(1, insertedRows)
        assertEquals(0, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(0, observationAttempts)
        assertEquals(listOf(null, null, PairingHandoffResult.ConnectManually), published.map { it?.result })
        assertEquals(0, closes)
        assertTrue(logged("Pairing handoff of a new association ended: Skipped"))

        // Nothing follows the result.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(0, closes)

        // The user connects the camera by hand: the one row is switched on, not saved again and
        // not switched on twice, and the camera is observed exactly once.
        afterInsert = null
        val receipt = runBlocking {
            actions.requestConnection(CAMERA_ADDRESS, DeviceConnectionAction.Connect, CAMERA_ASSOCIATION, "connect-after-rename")
        }
        assertTrue("$receipt", receipt is DeviceConnectionReceipt.Accepted)
        val saved = rows().single()
        assertTrue(saved.deviceEnabled)
        assertEquals("Kitchen", saved.deviceName)
        assertTrue(saved.deviceNameIsCustom)
        assertEquals(1L, saved.intentVersion)
        assertEquals(listOf("insert", "switch on: 0 rows", "insert", "set enabled: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(1, observationAttempts)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(1, serviceStarts)
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(0, closes)
    }

    @Test
    fun aSkippedEnableChecksWhetherTheAssociationChanged() {
        afterInsert = { table.setDeviceName(CAMERA_ADDRESS, "Kitchen", true) }
        afterEnabled = { systemAssociation = PairingAssociation(CAMERA_ADDRESS, CAMERA_ASSOCIATION + 1) }
        showPairing(request(PairingRequestSource.NewAssociation))

        assertManualResult()
        val row = rows().single()
        assertEquals("Kitchen", row.deviceName)
        assertTrue(row.deviceNameIsCustom)
        assertFalse(row.deviceEnabled)
        assertEquals(listOf("insert", "switch on: 0 rows"), writes)
        assertOneRowAfterEveryWrite()
        assertEquals(0, observationAttempts)
        assertTrue(rig.logs().toString(), logged("Pairing handoff of a new association ended: AssociationChanged"))
    }

    @Test
    fun aCameraThatIsSavedAlreadyIsOnlyObservedWhenItIsPairedAgain() {
        runBlocking {
            table.insertDevice(CameraDevice(mac = CAMERA_ADDRESS, deviceName = "Renamed", deviceEnabled = true, intentVersion = 5))
        }
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitClosed()
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        // Not saved again and not switched on again: the row is the user's, as it was.
        assertTrue("writes: $writes", writes.isEmpty())
        assertEquals(0, insertedRows)
        assertEquals(0, switchOns)
        val row = rows().single()
        assertTrue(row.deviceEnabled)
        assertEquals("Renamed", row.deviceName)
        assertEquals(5L, row.intentVersion)
        assertEquals(1, observationAttempts)
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertTrue("writes: $writes", writes.isEmpty())
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
    }

    @Test
    fun aSavedCameraWhoseAssociationChangesDuringTheReadIsNotObserved() {
        saveEnabledCamera()
        afterRead = { systemAssociation = PairingAssociation(CAMERA_ADDRESS, CAMERA_ASSOCIATION + 1) }
        showPairing(request(PairingRequestSource.NewAssociation))

        assertManualResult()
        assertRow("saved camera under a new association", switchedOn = true, intentVersion = 5L, intentOwner = null)
        assertTrue("writes: $writes", writes.isEmpty())
        assertEquals(0, observationAttempts)
        assertTrue(logged("Pairing handoff of a new association ended: AssociationChanged"))
    }

    @Test
    fun aSavedCameraIsNotObservedWhenTheAppIsSwitchedOff() {
        saveEnabledCamera()
        appOn = false
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitClosed()
        rig.settle()
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertRow("saved camera while the app is switched off", switchedOn = true, intentVersion = 5L, intentOwner = null)
        assertTrue("writes: $writes", writes.isEmpty())
        assertEquals(0, observationAttempts)
        assertTrue(logged("Pairing handoff of a new association ended: AppDisabled"))
    }

    @Test
    fun aListThatCannotBeReadChangesNothingOfAHandoverThatWentWell() {
        refreshFailure = IllegalStateException("the system's camera list is unreadable")
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitClosed()
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertRow("saved camera", switchedOn = true, intentVersion = 1L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(1, refreshes)
        assertTrue(logged("Could not refresh the associations"))
        assertFalse(logged("Pairing handoff failed"))

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
    }

    @Test
    fun anAppThatIsSwitchedOffSavesAndSwitchesOnTheCameraButObservesNothingAndShowsNothing() {
        // The user switched the app off in its settings before pairing the camera.
        appOn = false
        showPairing(request(PairingRequestSource.NewAssociation))

        awaitClosed()
        // Saved and switched on like any first pairing, but the app is off: the platform is not
        // even asked, and nothing is started for it.
        assertRow("camera saved while the app is switched off", switchedOn = true, intentVersion = 1L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(0, observationAttempts)
        assertTrue(observations.isEmpty())
        assertEquals(0, serviceStarts)
        // Nothing failed, so there is no result to act on: the request closes without a word.
        assertEquals(listOf(null, null, PairingHandoffResult.Completed, null), published.map { it?.result })
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertTrue(logged("Pairing handoff of a new association ended: AppDisabled"))
        assertFalse(logged("Pairing handoff failed"))

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null), views)
        assertEquals(1, closes)
        assertEquals(0, observationAttempts)
    }

    @Test
    fun aHandoffCutOffRightAfterTheRowWasSavedLeavesOneRowThatAConnectSwitchesOnAndObservesOnce() {
        // The page is torn down between the insert and the switch-on, the way a process death or a
        // navigation does it: what runs the handoff is cancelled right after the row reached the
        // table.
        var bondReadsAtCutOff = 0
        afterInsert = {
            bondReadsAtCutOff = bondReads
            cutOffHandoff()
        }
        showPairing(request(PairingRequestSource.NewAssociation))
        // The cut-off ran right after the row was saved and the write recorded.
        assertTrue("the cut-off handoff never saved the row", rig.await(timeoutMs = 10_000) { cutOffs == 1 })
        // The write that was to be cut off already holds its hook; clearing it here only keeps a
        // later Connect's insert from being cut off too.
        afterInsert = null

        // What is left behind: the one row, switched off and still the pairing request's; the
        // platform not asked; a request that was taken and never answered (no result, no close),
        // and a dialog that shows nothing.
        assertRow("row left by the cut-off handoff", switchedOn = false, intentVersion = 0L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert"), writes)
        assertEquals(0, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(0, observationAttempts)
        assertEquals(listOf(null, null), published.map { it?.result })
        assertEquals(true, pending?.consumed)
        assertNull(pending?.result)
        assertEquals(listOf(null), views)

        // The whole observation window runs before anything is judged: the cut-off handoff does
        // not finish late (no switch-on, no result, no close).
        rig.settle()
        assertRow("row left by the cut-off handoff", switchedOn = false, intentVersion = 0L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert"), writes)
        assertEquals(listOf(null, null), published.map { it?.result })
        assertEquals(listOf(null), views)
        assertEquals(0, closes)
        assertEquals("the cancelled handoff read the platform bond again", bondReadsAtCutOff, bondReads)

        // The app comes back with the request it saved: taken, without a result. That request is
        // never handed over again; the page shows the one result the user can act on.
        val saved = checkNotNull(pending)
        leavePage()
        views.clear()
        showRestored(saved)
        awaitView(PairingView.ConnectManually)
        assertEquals(listOf(PairingView.ConnectManually), views)
        rig.settle()
        assertEquals(listOf(PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertEquals(listOf("insert"), writes)
        assertEquals(listOf(null, null), published.map { it?.result })
        assertEquals(0, observationAttempts)

        // The user does what it says: Connect on the camera's page. The one row is switched on,
        // not saved again, and the camera is observed exactly once.
        val receipt = runBlocking {
            actions.requestConnection(CAMERA_ADDRESS, DeviceConnectionAction.Connect, CAMERA_ASSOCIATION, "connect-after-cut-off")
        }
        assertTrue("$receipt", receipt is DeviceConnectionReceipt.Accepted)
        assertRow("camera connected by hand after the cut-off", switchedOn = true, intentVersion = 1L, intentOwner = null)
        assertEquals(listOf("insert", "insert", "set enabled: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(1, observationAttempts)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(1, serviceStarts)

        // Nothing follows the connect: no second result, no close, no second observation.
        rig.settle()
        assertEquals(listOf(PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertEquals(listOf("insert", "insert", "set enabled: 1 row"), writes)
        assertEquals(listOf("connect:true:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
    }

    @Test
    fun aRowLeftSwitchedOffByACutOffHandoffIsNotSavedAgainWhenTheCameraIsPairedAgain() {
        afterInsert = {
            cutOffs++
            throw CancellationException("the page is gone while the camera is saved")
        }
        showPairing(request(PairingRequestSource.NewAssociation))
        // The cut-off ran right after the row was saved and the write recorded.
        assertTrue("the cut-off handoff never saved the row", rig.await(timeoutMs = 10_000) { cutOffs == 1 })
        afterInsert = null
        leavePage()

        // The user pairs the same camera a second time, the way the camera list's add button does.
        // The row it finds is switched off and still owned by the first pairing: a saved camera
        // that is switched off is the user's to connect, so nothing is written and nothing is
        // observed, and the one result says so.
        showPairing(request(PairingRequestSource.NewAssociation, attempt = 2))
        awaitView(PairingView.ConnectManually)
        assertEquals(listOf(null, null, PairingView.ConnectManually), views)
        assertRow("row of the camera paired again", switchedOn = false, intentVersion = 0L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert"), writes)
        assertEquals(1, insertedRows)
        assertEquals(0, switchOns)
        assertOneRowAfterEveryWrite()
        assertEquals(0, observationAttempts)
        assertEquals(listOf(null, null, null, null, PairingHandoffResult.ConnectManually), published.map { it?.result })
        assertEquals(0, closes)
        // Only the second pairing brings the list up to date: a handoff that was cut off refreshes
        // nothing, and its request was taken, so nothing is refreshed for it when it goes either.
        assertEquals(1, refreshes)
        assertTrue(logged("Pairing handoff of a new association ended: Skipped"))
        assertFalse(logged("Pairing handoff failed"))

        // Nothing follows the result: no second result, no close, no write.
        rig.settle()
        assertEquals(listOf(null, null, PairingView.ConnectManually), views)
        assertEquals(0, closes)
        assertEquals(listOf("insert"), writes)
        assertEquals(0, observationAttempts)
        assertEquals(1, refreshes)
        assertRow("row of the camera paired again", switchedOn = false, intentVersion = 0L, intentOwner = pairingOwnerAtInsert())
    }

    @Test
    fun aCameraWhoseObservationDidNotStartIsObservedOnceWhenItIsPairedAgain() {
        observationFailure = IllegalStateException("the companion manager refused the observation")
        showPairing(request(PairingRequestSource.NewAssociation))
        awaitView(PairingView.ConnectManually)
        // Saved and switched on once, observed by nobody: the half that got done.
        assertRow("camera whose observation did not start", switchedOn = true, intentVersion = 1L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertEquals(1, observationAttempts)
        assertTrue(observations.isEmpty())

        // The user closes the result, leaves the page and pairs the camera a second time instead
        // of connecting by hand. This time the platform takes the observation.
        observationFailure = null
        pairing.closed(request(PairingRequestSource.NewAssociation))
        assertNull(pending)
        leavePage()
        showPairing(request(PairingRequestSource.NewAssociation, attempt = 2))

        awaitClosed()
        // Asked for, taken, its result brought, gone: nothing failed this time.
        assertEquals(listOf(null, null, PairingHandoffResult.ConnectManually, null, null, null, PairingHandoffResult.Completed, null),
            published.map { it?.result })
        assertRow("camera paired again after its observation did not start", switchedOn = true, intentVersion = 1L, intentOwner = pairingOwnerAtInsert())
        // Not saved again and not switched on again: these are still the first pairing's two writes.
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertEquals(1, insertedRows)
        assertEquals(1, switchOns)
        assertOneRowAfterEveryWrite()
        // Asked twice (the first start failed), and observed once.
        assertEquals(2, observationAttempts)
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
        assertEquals(0, serviceStarts)
        // The first page's result, then the second page: nothing to show, closed by itself.
        assertEquals(listOf(null, PairingView.ConnectManually, null), views)
        assertEquals(1, closes)
        assertTrue(logged("Pairing handoff of a new association ended: Observing"))

        // Nothing follows the request that closed.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually, null), views)
        assertEquals(1, closes)
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertEquals(listOf("pairing:$CAMERA_ADDRESS#$CAMERA_ASSOCIATION"), observations)
    }

    @Test
    fun cancellingAfterReadingAnExistingCameraPreventsObservationAndResult() {
        saveEnabledCamera()
        afterRead = ::cutOffHandoff
        showPairing(request(PairingRequestSource.NewAssociation))

        assertHandoffWasCutOff()
        assertRow("existing camera after cancellation", switchedOn = true, intentVersion = 5L, intentOwner = null)
        assertTrue("writes: $writes", writes.isEmpty())
    }

    @Test
    fun cancellingAfterReadingTheNewlyEnabledCameraPreventsObservationAndResult() {
        afterEnabled = { afterRead = ::cutOffHandoff }
        showPairing(request(PairingRequestSource.NewAssociation))

        assertHandoffWasCutOff()
        assertRow("newly enabled camera after cancellation", switchedOn = true, intentVersion = 1L, intentOwner = pairingOwnerAtInsert())
        assertEquals(listOf("insert", "switch on: 1 row"), writes)
        assertOneRowAfterEveryWrite()
    }

    @Test
    fun cancellingAfterTheEnableIsSkippedPreventsAResultAfterTheRead() {
        afterInsert = { table.setDeviceName(CAMERA_ADDRESS, "Kitchen", true) }
        afterEnabled = { afterRead = ::cutOffHandoff }
        showPairing(request(PairingRequestSource.NewAssociation))

        assertHandoffWasCutOff()
        val row = rows().single()
        assertEquals("Kitchen", row.deviceName)
        assertTrue(row.deviceNameIsCustom)
        assertFalse(row.deviceEnabled)
        assertEquals(listOf("insert", "switch on: 0 rows"), writes)
        assertOneRowAfterEveryWrite()
    }

    @Test
    fun anOldHandoffCannotWithdrawANewPlaceholderForTheSameAssociation() = runBlocking {
        val first = checkNotNull(connection.request(CAMERA_ADDRESS, DeviceConnectionSource.Pairing, CAMERA_ASSOCIATION))
        assertEquals(AssociatedPairingResult.Observing, connection.finishPairing(first, CAMERA_NAME) {
            AssociatedPairingResult.Observing
        })
        val firstRow = checkNotNull(table.findDevice(CAMERA_ADDRESS))
        val oldOwner = checkNotNull(firstRow.pairingIntentOwner)

        // Remove the old row so the same association's new handoff has to insert a fresh one.
        // Keep the old owner to simulate its delayed withdrawal after the new row is enabled.
        table.deleteDevice(firstRow)
        val second = checkNotNull(connection.request(CAMERA_ADDRESS, DeviceConnectionSource.Pairing, CAMERA_ASSOCIATION))
        assertEquals(AssociatedPairingResult.Observing, connection.finishPairing(second, CAMERA_NAME) {
            AssociatedPairingResult.Observing
        })
        val newRow = checkNotNull(table.findDevice(CAMERA_ADDRESS))
        val newOwner = checkNotNull(newRow.pairingIntentOwner)

        // Both rows have the same version, so only the request identity can guard the withdrawal.
        assertEquals(firstRow.intentVersion, newRow.intentVersion)
        assertEquals(
            "rows withdrawn by the old request for the same association ($oldOwner against $newOwner)",
            0,
            table.withdrawPlaceholder(CAMERA_ADDRESS, firstRow.intentVersion, oldOwner),
        )
        assertEquals("first handoff owner", "$CAMERA_ASSOCIATION/${first.id}", oldOwner)
        assertTrue("the two stored handoff owners must differ", oldOwner != newOwner)
        assertRow(
            "new handoff after the old request tried to withdraw it",
            switchedOn = true,
            intentVersion = 1L,
            intentOwner = "$CAMERA_ASSOCIATION/${second.id}",
        )
        assertEquals(
            "rows withdrawn by the current owner",
            1,
            table.withdrawPlaceholder(CAMERA_ADDRESS, newRow.intentVersion, newOwner),
        )
    }

    @Test
    fun anOldHandoffCannotWithdrawTheNewPlaceholderItRacesWith() = runBlocking {
        val first = checkNotNull(connection.request(CAMERA_ADDRESS, DeviceConnectionSource.Pairing, CAMERA_ASSOCIATION))
        val second = checkNotNull(connection.request(CAMERA_ADDRESS, DeviceConnectionSource.Pairing, CAMERA_ASSOCIATION))
        var oldOwner: String? = null
        var oldVersion = 0L
        // Let the second handoff take the same association's row right after the first switched its
        // placeholder on, then make the association invalid before the first reaches its withdrawal.
        afterEnabled = {
            afterEnabled = null
            runBlocking {
                val row = checkNotNull(table.findDevice(CAMERA_ADDRESS))
                oldOwner = row.pairingIntentOwner
                oldVersion = row.intentVersion
                table.deleteDevice(row)
                assertEquals(AssociatedPairingResult.Observing, connection.finishPairing(second, CAMERA_NAME) {
                    AssociatedPairingResult.Observing
                })
            }
            systemAssociation = null
        }

        // The old handoff withdraws its own placeholder through the coordinator, not the new row.
        assertEquals(AssociatedPairingResult.AssociationChanged, connection.finishPairing(first, CAMERA_NAME) {
            error("the stale handoff observed the camera")
        })
        val newRow = table.findDevice(CAMERA_ADDRESS)
        assertTrue("the new handoff's row must survive the old withdrawal", newRow != null)
        val stored = checkNotNull(newRow)
        assertEquals("first handoff owner", "$CAMERA_ASSOCIATION/${first.id}", oldOwner)
        assertTrue("the two stored handoff owners must differ", oldOwner != stored.pairingIntentOwner)
        assertRow(
            "new handoff after the old request withdrew its own placeholder",
            switchedOn = true,
            intentVersion = oldVersion,
            intentOwner = "$CAMERA_ASSOCIATION/${second.id}",
        )
        assertEquals(1, rows().size)
    }

    private fun saveEnabledCamera() = runBlocking {
        table.insertDevice(CameraDevice(mac = CAMERA_ADDRESS, deviceName = CAMERA_NAME, deviceEnabled = true, intentVersion = 5))
    }

    private fun assertManualResult() {
        awaitView(PairingView.ConnectManually)
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(listOf(null, null, PairingHandoffResult.ConnectManually), published.map { it?.result })
        assertEquals(0, closes)
    }

    private suspend fun cutOffHandoff() {
        cutOffs++
        currentCoroutineContext().cancel()
    }

    private fun assertHandoffWasCutOff() {
        assertTrue("the cut-off hook did not run", rig.await(timeoutMs = 10_000) { cutOffs == 1 })
        rig.settle()
        assertEquals(0, observationAttempts)
        assertEquals(0, refreshes)
        assertEquals(listOf(null, null), published.map { it?.result })
        assertEquals(true, pending?.consumed)
        assertEquals(listOf(null), views)
        assertEquals(0, closes)
    }

    /**
     * The real table behind the real SQL, plus a record of selected writes made in the request's
     * name (and of a later Connect): what the call was, whether it left a fresh row, whether it
     * took the camera from off to on, and how many rows the camera had right after. A write that
     * changed nothing still counts, and so does one the table refused.
     *
     * A write is recorded only once it is over and read back, and what a hook is to run into is
     * taken when the write starts and runs only once the write is recorded: so whenever the test
     * sees a write in the record, that write is completely told, and a hook that was set for it
     * is not lost when the test clears it meanwhile.
     */
    private fun audited(real: CameraDeviceDAO): CameraDeviceDAO = object : CameraDeviceDAO by real {
        override suspend fun findDevice(address: String): CameraDevice? {
            val after = afterRead
            afterRead = null
            return real.findDevice(address).also { after?.invoke() }
        }

        override suspend fun insertDevice(device: CameraDevice) {
            val after = afterInsert
            val wasSaved = real.findDevice(device.mac) != null
            try {
                real.insertDevice(device)
                if (!wasSaved && real.findDevice(device.mac) != null) {
                    insertedRows++
                    insertedPairingOwner = device.pairingIntentOwner
                }
            } catch (failure: Throwable) {
                // The write was made and refused: it counts, with the rows it left behind.
                withContext(NonCancellable) { writeRecords += Write("insert", rowsOfCamera()) }
                throw failure
            }
            writeRecords += Write("insert", rowsOfCamera())
            after?.invoke()
        }

        override suspend fun setDeviceEnabled(deviceId: String, enabled: Boolean) {
            val before = real.findDevice(deviceId)
            real.setDeviceEnabled(deviceId, enabled)
            val after = real.findDevice(deviceId)
            if (before?.deviceEnabled != true && after?.deviceEnabled == true) switchOns++
            // The statement says nothing about what it did; the intent version does.
            val changed = if (before?.intentVersion != after?.intentVersion) 1 else 0
            writeRecords += Write(rowsWritten("set enabled", changed), rowsOfCamera())
        }

        override suspend fun enablePlaceholder(
            deviceId: String,
            placeholderName: String,
            expectedVersion: Long,
            owner: String,
        ): Int {
            val after = afterEnabled
            val wasOn = real.findDevice(deviceId)?.deviceEnabled
            val changed = real.enablePlaceholder(deviceId, placeholderName, expectedVersion, owner)
            if (wasOn != true && real.findDevice(deviceId)?.deviceEnabled == true) switchOns++
            writeRecords += Write(rowsWritten("switch on", changed), rowsOfCamera())
            after?.invoke()
            return changed
        }

        override suspend fun withdrawPlaceholder(deviceId: String, expectedVersion: Long, owner: String): Int {
            val changed = real.withdrawPlaceholder(deviceId, expectedVersion, owner)
            writeRecords += Write(rowsWritten("withdraw", changed), rowsOfCamera())
            return changed
        }

        override suspend fun clearDisabledPlaceholder(deviceId: String, owner: String): Int {
            val changed = real.clearDisabledPlaceholder(deviceId, owner)
            writeRecords += Write(rowsWritten("clear", changed), rowsOfCamera())
            return changed
        }
    }

    /** How a write that changed [rows] rows is told. */
    private fun rowsWritten(what: String, rows: Int): String = "$what: $rows row" + if (rows == 1) "" else "s"

    /** How many rows the camera has in the real table right now. */
    private suspend fun rowsOfCamera(): Int =
        checkNotNull(rig.database()).cameraDeviceDao().getAllCameraDevices()
            .count { it.mac.equals(CAMERA_ADDRESS, ignoreCase = true) }

    /**
     * Makes the real table refuse every new camera with a database error, the way a full or
     * damaged database would. The production insert runs its real SQL and fails on it.
     */
    private fun refuseNewRows() {
        runSql("CREATE TRIGGER refuse_new_camera BEFORE INSERT ON camera_devices " +
            "BEGIN SELECT RAISE(ABORT, 'the camera table refuses new rows'); END")
    }

    /** Lets the table take rows again. */
    private fun acceptNewRows() {
        runSql("DROP TRIGGER IF EXISTS refuse_new_camera")
    }

    private fun withCameraInsertAudit(test: () -> Unit) {
        runSql("CREATE TABLE test_camera_inserts (mac TEXT NOT NULL)")
        AutoCloseable { runSql("DROP TABLE test_camera_inserts") }.use {
            runSql("CREATE TRIGGER test_audit_camera_insert AFTER INSERT ON camera_devices " +
                "BEGIN INSERT INTO test_camera_inserts (mac) VALUES (NEW.mac); END")
            AutoCloseable { runSql("DROP TRIGGER test_audit_camera_insert") }.use { test() }
        }
    }

    private fun cameraInsertCount(): Int = runBlocking {
        checkNotNull(rig.database()).useWriterConnection { writer ->
            writer.usePrepared("SELECT COUNT(*) FROM test_camera_inserts WHERE mac = ?") { statement ->
                statement.bindText(1, CAMERA_ADDRESS)
                check(statement.step())
                statement.getInt(0)
            }
        }
    }

    /** One statement of the real database's own SQL. */
    private fun runSql(sql: String) {
        runBlocking {
            checkNotNull(rig.database()).useWriterConnection { writer ->
                writer.usePrepared(sql) { it.step() }
            }
        }
    }

    /**
     * Whether a line of the run log starts with [line]. A logged failure carries the failure's
     * stack below its message, so the whole line is never equal to the message.
     */
    private fun logged(line: String): Boolean = rig.logs().any { it.startsWith(line) }

    private fun refresh() {
        refreshes++
        refreshFailure?.let { throw it }
    }

    private fun request(source: PairingRequestSource, attempt: Int = 1) =
        PendingPairingRequest(address = CAMERA_ADDRESS, source = source, attempt = attempt, associationId = CAMERA_ASSOCIATION)

    /** The user asks for the pairing from the page, and the page shows the dialog for it. */
    private fun showPairing(request: PendingPairingRequest, reconnect: (() -> Unit)? = null) {
        // The page asks the screen for the pairing first, the way its buttons do.
        pairing.request(PairingAssociation(request.address, request.associationId), request.source)
        showDialog(checkNotNull(pending) { "the screen did not publish the request" }, reconnect)
    }

    /**
     * The app comes back after it was torn down, with the request the screen saved (taken or not,
     * with a result or without): a new page shows the dialog for exactly that request.
     */
    private fun showRestored(saved: PendingPairingRequest) = showDialog(saved)

    /** Opens the pairing component with the supplied [request] and the host's handoff callbacks. */
    private fun showDialog(request: PendingPairingRequest, reconnect: (() -> Unit)? = null) {
        val screen = pairing
        dialogView = null
        val host: ActivityController<ComponentActivity> = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        page = host
        host.get().setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    PairingManager(
                        request = request,
                        deviceName = CAMERA_NAME,
                        onBonded = { screen.bonded(request, deviceName = CAMERA_NAME, reconnect = reconnect) },
                        onClosed = {
                            closes++
                            screen.closed(request)
                        },
                        onViewChanged = {
                            dialogView = it
                            views += it
                        },
                    )
                }
            }
        }
    }

    private fun awaitView(view: PairingView) {
        val finished = rig.await(timeoutMs = 10_000) { dialogView == view || hasPairingOutcome() }
        assertTrue("timed out awaiting $view; ${pairingOutcome()}", finished)
        assertEquals("expected the pairing component to show $view; ${pairingOutcome()}", view, dialogView)
    }

    /** The user navigates away from the page that shows the dialog. */
    private fun leavePage() {
        checkNotNull(page).pause().stop().destroy()
        page = null
        rig.settle()
    }

    /** Waits until the dialog closed the request by itself. */
    private fun awaitClosed() {
        val finished = rig.await(timeoutMs = 10_000) { hasPairingOutcome() }
        assertTrue("timed out awaiting request close; ${pairingOutcome()}", finished)
        assertNull("expected the pairing request to close; ${pairingOutcome()}", pending)
    }

    private fun hasPairingOutcome(): Boolean =
        pending == null || when (dialogView) {
            null, PairingView.Confirm, PairingView.Waiting -> false
            else -> true
        }

    private fun pairingOutcome(): String =
        "views=$views; published=$published; observationAttempts=$observationAttempts; run log=${rig.logs()}"

    private fun pairingOwnerAtInsert(): String {
        val owner = checkNotNull(insertedPairingOwner) { "no pairing owner was supplied at insert" }
        assertEquals("association of the inserted owner", "$CAMERA_ASSOCIATION", owner.substringBefore('/'))
        assertTrue("inserted owner is missing the request identity: $owner", owner.substringAfter('/', "").isNotEmpty())
        return owner
    }

    /** The rows of the camera table, as the device list reads them. */
    private fun rows(): List<CameraDevice> = runBlocking { table.getAllCameraDevices() }

    /**
     * The one row of the camera table, as the device list shows it. [intentOwner] is the pairing
     * request that still owns the row's intent (association and request IDs), or null once cleared.
     */
    private fun assertRow(label: String, switchedOn: Boolean, intentVersion: Long, intentOwner: String?) {
        val rows = rows()
        assertEquals("$label: rows of the camera table", 1, rows.size)
        val row = rows.single()
        assertEquals("$label: address", CAMERA_ADDRESS, row.mac)
        assertEquals("$label: name", CAMERA_NAME, row.deviceName)
        assertEquals("$label: switched on", switchedOn, row.deviceEnabled)
        assertEquals("$label: intent version", intentVersion, row.intentVersion)
        assertEquals("$label: owner of the intent", intentOwner, row.pairingIntentOwner)
    }

    /** After every write that was made the camera had exactly one row: never none, never two. */
    private fun assertOneRowAfterEveryWrite() {
        assertEquals("rows of the camera after every write ($writes)", List(writes.size) { 1 }, rowsAfterWrites)
    }
}
