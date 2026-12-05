package com.saschl.cameragps.ui.pairing

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.saschl.cameragps.service.HostAppRig
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Drives [PairingManager] at its real entry on Robolectric: the composable on an activity, the
 * real `AndroidPairingPlatform` on Robolectric's Bluetooth stack, and the bond broadcasts
 * delivered to the receivers the app really registered.
 *
 * What is asserted is the step the page is on and what is left behind: the dialog step the page
 * shows ([PairingView], read through the manager's own view observation), how often the bonded
 * camera is handed over (`onBonded`), how often the page is told the request is over
 * (`onClosed`), whether the app still listens for bond broadcasts, and what the manager writes
 * into the run log (which is only a side witness: the page's step is what the user gets).
 *
 * The confirm button, and with it the path that asks the system to pair, needs a click; there is
 * no Compose test rule on this module's unit test classpath, so every test here starts from a
 * pairing the system is already running.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = com.saschl.cameragps.CameraGpsApplication::class)
class PairingManagerTest {
    private lateinit var rig: HostAppRig
    private lateinit var page: ActivityController<ComponentActivity>
    private var handoffs = 0
    private var closed = 0

    /** Every step the page showed, oldest first; null is "nothing is shown". */
    private val views = mutableListOf<PairingView?>()

    /** The step the page is on now. */
    private val shownStep: PairingView? get() = views.lastOrNull()

    private val adapter: BluetoothAdapter get() = BluetoothAdapter.getDefaultAdapter()

    @Before
    fun setUp() {
        rig = HostAppRig()
        rig.grant(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(adapter).setEnabled(true)
    }

    @After
    fun tearDown() {
        if (::page.isInitialized) page.close()
        rig.close()
    }

    @Test
    fun bondBroadcastsOfAnotherCameraAndUnrelatedBroadcastsNeverHandTheCameraOver() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA)
        // The system has already stored the bond, but other broadcasts come first.
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondInStore(OTHER_CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(OTHER_CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        unrelatedBroadcast(CAMERA)
        bondBroadcast(address = null, state = BluetoothDevice.BOND_BONDED, previous = BluetoothDevice.BOND_BONDING)
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertEquals(1, bondListeners())
        assertEquals("the page is still waiting for its own camera", PairingView.Waiting, shownStep)
        assertFalse(rig.logs().any { it.contains("ended") })

        // The same unrelated broadcast handed straight to the receiver the app registered, so
        // that no registration filter stands between it and the receiver's own check.
        bondReceiver().onReceive(rig.app, unrelatedIntent(CAMERA))
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertEquals(1, bondListeners())
        assertEquals(PairingView.Waiting, shownStep)
        assertFalse(rig.logs().any { it.contains("ended") })

        // The camera's own broadcast still completes it: the wait was left untouched.
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        assertTrue(rig.await { handoffs == 1 })
        assertEquals(0, bondListeners())
    }

    @Test
    fun onlyABondingThatBecameBondedHandsTheCameraOverAndOnlyOnce() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA)
        assertTrue("the page is not waiting yet", rig.await { shownStep == PairingView.Waiting })
        // The pairing has only begun.
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE)
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(1, bondListeners())

        // A broadcast that says "bonded" is not the bond: the system's own record still says the
        // pairing is running, so the page keeps waiting.
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        rig.settle()
        assertEquals("a broadcast alone handed the camera over", 0, handoffs)
        assertEquals(0, closed)
        assertEquals(1, bondListeners())
        assertEquals(PairingView.Waiting, shownStep)
        assertFalse(rig.logs().any { it.contains("ended") })

        // The system's record agrees now, and its broadcast completes the pairing.
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        assertTrue(rig.await { handoffs == 1 })
        assertTrue(rig.await { closed == 1 })
        assertTrue(rig.logs().contains("Pairing attempt #1 ended: bonded (broadcast)"))
        assertEquals(0, bondListeners())
        // A Connect button's request closes by itself: no success step is ever put on screen.
        assertTrue("the request did not close by itself", rig.await { shownStep == null })
        assertFalse("a success that closes by itself was shown", views.contains(PairingView.Succeeded))

        // The system may repeat itself; nothing more is handed over or closed.
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE)
        rig.settle()
        assertEquals(1, handoffs)
        assertEquals(1, closed)
        assertEquals("nothing stays on screen after a request that closed by itself", null, shownStep)
        assertFalse(views.contains(PairingView.Succeeded))
    }

    @Test
    fun aBondThatFallsBackToNoneEndsTheWaitAsFailedWithoutHandingTheCameraOver() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA)
        assertTrue("the page is not waiting yet", rig.await { shownStep == PairingView.Waiting })
        // The pairing has only begun.
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE)
        rig.settle()
        assertEquals(PairingView.Waiting, shownStep)
        bondInStore(CAMERA, BluetoothDevice.BOND_NONE)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDING)
        // The whole observation window runs before anything is judged, so that a handover or a
        // close that follows the failure late on the main thread is still caught.
        rig.settle()
        assertEquals("the page is not on the failed step", PairingView.Failed, shownStep)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        // The failure is a step the user acts on, so the page still listens for them to retry.
        assertEquals(1, bondListeners())
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: failed (bond-none)"))
    }

    @Test
    fun aBondBroadcastThatArrivesAfterThePageIsGoneCannotHandTheCameraOverAgain() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA)
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        assertTrue(rig.await { handoffs == 1 })
        assertTrue(rig.await { closed == 1 })

        leavePage()

        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        rig.settle()
        assertEquals(1, handoffs)
        assertEquals(1, closed)
        assertEquals(0, bondListeners())
    }

    @Test
    fun leavingWhileThePairingIsStillRunningStopsTheListeningAndNothingIsHandedOverLater() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA, PairingRequestSource.NewAssociation)
        assertEquals(1, bondListeners())
        assertTrue("the page is not waiting yet", rig.await { shownStep == PairingView.Waiting })

        // The receiver the page registered while it was still open.
        val receiverWhileOpen = bondReceiver()

        leavePage()

        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 ended: retired (owner-retired)"))

        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)

        // The same broadcast handed straight to the receiver the page had registered: it is no
        // longer registered, and on its own it must not hand anything over or close anything.
        receiverWhileOpen.onReceive(rig.app, bondIntent(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING))
        rig.settle()
        assertEquals("the retired page still handed the camera over", 0, handoffs)
        assertEquals("the retired page still closed the request", 0, closed)
        assertEquals(0, bondListeners())
        // A request that was retired is over: nothing that reaches its old receiver can end it again.
        assertEquals(
            "the retired request was ended a second time",
            1,
            rig.logs().count { it.contains("Pairing attempt #1 ended") },
        )
    }

    @Test
    fun aMissingBluetoothPermissionEndsTheWaitWithAReasonAndNothingIsHandedOver() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)
        showPairing(CAMERA)
        // The whole observation window runs before anything is judged.
        rig.settle()
        assertEquals("the page is not on the permission step", PairingView.PermissionMissing, shownStep)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: blocked (PermissionMissing)"))
    }

    @Test
    fun anAddressTheBluetoothStackCannotUseEndsTheWaitWithAReasonAndNothingIsHandedOver() {
        showPairing("not-a-mac")
        // The whole observation window runs before anything is judged.
        rig.settle()
        assertEquals("the page is not on the unavailable step", PairingView.Unavailable, shownStep)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: blocked (Unavailable)"))
    }

    @Test
    fun losingTheBluetoothPermissionDuringTheWaitBlocksTheHandoverWithAReason() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA)
        assertTrue("the page is not waiting yet", rig.await { shownStep == PairingView.Waiting })
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)

        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)

        // The whole observation window runs before anything is judged, so that a handover that
        // follows the block late on the main thread is still caught.
        rig.settle()
        assertEquals("the page is not on the permission step", PairingView.PermissionMissing, shownStep)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: blocked (PermissionMissing)"))
    }

    /** The system's record of the camera's bond state, which the manager re-reads on every signal. */
    private fun bondInStore(address: String, state: Int) {
        shadowOf(adapter.getRemoteDevice(address)).setBondState(state)
    }

    /** What the system broadcasts when a device's bond state changed from [previous] to [state]. */
    private fun bondBroadcast(address: String?, state: Int, previous: Int) {
        rig.app.sendBroadcast(bondIntent(address, state, previous))
    }

    private fun bondIntent(address: String?, state: Int, previous: Int): Intent {
        val intent = Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            .putExtra(BluetoothDevice.EXTRA_BOND_STATE, state)
            .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, previous)
        if (address != null) intent.putExtra(BluetoothDevice.EXTRA_DEVICE, adapter.getRemoteDevice(address))
        return intent
    }

    /** Any other Bluetooth broadcast, carrying the extras a bond broadcast would. */
    private fun unrelatedBroadcast(address: String) {
        rig.app.sendBroadcast(unrelatedIntent(address))
    }

    private fun unrelatedIntent(address: String): Intent =
        Intent(BluetoothDevice.ACTION_ACL_CONNECTED)
            .putExtra(BluetoothDevice.EXTRA_DEVICE, adapter.getRemoteDevice(address))
            .putExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDED)
            .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_BONDING)

    /** How many receivers the app has registered for bond broadcasts. */
    private fun bondListeners(): Int =
        shadowOf(rig.app).registeredReceivers.count { it.intentFilter.hasAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }

    /** The receiver the app currently has registered for bond broadcasts. */
    private fun bondReceiver(): BroadcastReceiver =
        shadowOf(rig.app).registeredReceivers.single { it.intentFilter.hasAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }
            .broadcastReceiver

    private fun showPairing(address: String, source: PairingRequestSource = PairingRequestSource.DeviceConnect) {
        page = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        page.get().setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    PairingManager(
                        request = PendingPairingRequest(address = address, source = source, attempt = 1, associationId = 7),
                        deviceName = "Cam",
                        onBonded = {
                            handoffs++
                            PairingHandoffResult.Completed
                        },
                        onClosed = { closed++ },
                        onViewChanged = { views += it },
                    )
                }
            }
        }
        assertTrue("pairing never started listening", rig.await { bondListeners() == 1 })
    }

    /** The user navigates away from the page while the pairing is under way. */
    private fun leavePage() {
        page.pause().stop().destroy()
        assertTrue("the page kept listening for bond broadcasts", rig.await { bondListeners() == 0 })
    }
}
