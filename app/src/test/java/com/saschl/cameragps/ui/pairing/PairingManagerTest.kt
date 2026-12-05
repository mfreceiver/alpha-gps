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
 * What is asserted is what the page gets told and what is left behind: how often the bonded camera
 * is handed over (`onBonded`), how often the page is told the request is over (`onClosed`), whether
 * the app still listens for bond broadcasts, and what the manager writes into the run log.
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
        assertFalse(rig.logs().any { it.contains("ended") })

        // The same unrelated broadcast handed straight to the receiver the app registered, so
        // that no registration filter stands between it and the receiver's own check.
        bondReceiver().onReceive(rig.app, unrelatedIntent(CAMERA))
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertEquals(1, bondListeners())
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
        // The pairing has only begun.
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE)
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(1, bondListeners())

        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        assertTrue(rig.await { handoffs == 1 })
        assertTrue(rig.await { closed == 1 })
        assertTrue(rig.logs().contains("Pairing attempt #1 ended: bonded (broadcast)"))
        assertEquals(0, bondListeners())

        // The system may repeat itself; nothing more is handed over or closed.
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE)
        rig.settle()
        assertEquals(1, handoffs)
        assertEquals(1, closed)
    }

    @Test
    fun aBondThatFallsBackToNoneEndsTheWaitAsFailedWithoutHandingTheCameraOver() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_NONE)
        bondInStore(CAMERA, BluetoothDevice.BOND_NONE)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDING)
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)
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

        leavePage()

        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 ended: retired (owner-retired)"))

        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)
    }

    @Test
    fun aMissingBluetoothPermissionEndsTheWaitWithAReasonAndNothingIsHandedOver() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)
        showPairing(CAMERA)
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: blocked (PermissionMissing)"))
    }

    @Test
    fun anAddressTheBluetoothStackCannotUseEndsTheWaitWithAReasonAndNothingIsHandedOver() {
        showPairing("not-a-mac")
        rig.settle()
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: blocked (Unavailable)"))
    }

    @Test
    fun losingTheBluetoothPermissionDuringTheWaitBlocksTheHandoverWithAReason() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPairing(CAMERA)
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        rig.deny(Manifest.permission.BLUETOOTH_CONNECT)

        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)

        rig.settle()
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
        val intent = Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            .putExtra(BluetoothDevice.EXTRA_BOND_STATE, state)
            .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, previous)
        if (address != null) intent.putExtra(BluetoothDevice.EXTRA_DEVICE, adapter.getRemoteDevice(address))
        rig.app.sendBroadcast(intent)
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
