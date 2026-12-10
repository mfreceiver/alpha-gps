package com.saschl.cameragps.ui.pairing

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.saschl.cameragps.service.HostAppRig
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.theme.CameraGpsTheme
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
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
import java.time.Duration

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
 * no Compose test rule on this module's unit test classpath, so the wait for a pairing starts from
 * one the system is already running, and the tests of what follows a confirmed bond start from a
 * camera that is already bonded.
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

    @Test
    fun aWaitThatLosesBluetoothKeepsThatReasonAndComingBackWithItReadsAgain() {
        // What the page hands the manager whenever the Bluetooth state around it changed.
        val surroundings = mutableStateOf(listOf(true))
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPage(request(PairingRequestSource.DeviceConnect), surroundings)
        assertTrue("the page is not waiting yet", rig.await { shownStep == PairingView.Waiting })

        // Bluetooth is switched off while the system is pairing, and the page notices: the one
        // step with its way to the Bluetooth settings. Nothing is handed over, nothing is closed.
        shadowOf(adapter).setEnabled(false)
        surroundings.value = listOf(false)
        assertTrue("the page is not on the Bluetooth step", rig.await { shownStep == PairingView.BluetoothOff })
        assertEquals(listOf(null, PairingView.Waiting, PairingView.BluetoothOff), views)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: blocked (BluetoothOff)"))

        // The user comes back from the settings with Bluetooth on: the request reads again, and
        // since the system is still pairing it goes on waiting. Nothing is asked twice. The page
        // has to see that it was stopped before it can see that it is resumed: leaving and coming
        // back are two moments, so the main thread runs once in between.
        shadowOf(adapter).setEnabled(true)
        page.pause()
        shadowOf(Looper.getMainLooper()).idle()
        page.resume()
        assertTrue("the page did not read again", rig.await { shownStep == PairingView.Waiting })
        assertEquals(listOf(null, PairingView.Waiting, PairingView.BluetoothOff, PairingView.Waiting), views)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertEquals(1, bondListeners())

        // The system's bond completes it like any other wait: handed over once, and since the page
        // of a Connect request shows the connection itself, the request closes by itself.
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        assertTrue("the camera was not handed over", rig.await { handoffs == 1 })
        // The whole observation window runs before anything is judged.
        rig.settle()
        assertEquals(listOf(null, PairingView.Waiting, PairingView.BluetoothOff, PairingView.Waiting, null), views)
        assertEquals(1, handoffs)
        assertEquals(1, closed)
        assertEquals(0, bondListeners())
    }

    @Test
    fun theWaitEndsWhenTheMinuteIsOverAndNotAMomentBefore() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDING)
        showPage(request(PairingRequestSource.NewAssociation))
        assertTrue("the page is not waiting yet", rig.await { shownStep == PairingView.Waiting })
        // Nothing is shown while the bond is read; the wait is the first step on screen.
        assertEquals(listOf(null, PairingView.Waiting), views)

        // The page times the wait from its own scope, and that scope waits on the clock of this
        // run; the main thread's clock, which a test can turn ahead by the minute, does not move
        // it. So the minute is waited for, for real, from the moment the page was seen waiting.
        // This one test takes a minute. The minute is written out here on purpose, not taken from
        // the attempt's constant.
        val waitingSince = System.nanoTime()
        val minute = Duration.ofMinutes(1).toNanos()
        val leftTheWait = rig.await(timeoutMs = 75_000) { shownStep != PairingView.Waiting }
        val leftAfter = System.nanoTime() - waitingSince
        assertTrue("the page was still waiting 15 seconds after the minute was over", leftTheWait)
        // The wait starts a moment before the page is seen waiting, and the page is looked at
        // every few milliseconds; the step is never left more than that moment early.
        assertTrue(
            "the page gave up ${Duration.ofNanos(minute - leftAfter).toMillis()} ms before the minute was over",
            leftAfter >= minute - Duration.ofMillis(100).toNanos(),
        )

        // The minute is over: the step the user can act on, and nothing else. Nothing is handed
        // over, and the page is not left.
        assertEquals(PairingView.Incomplete, shownStep)
        assertEquals(listOf(null, PairingView.Waiting, PairingView.Incomplete), views)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertTrue(rig.logs().contains("Pairing attempt #1 wait ended: incomplete (deadline)"))

        // The request is still open for the retry: the page is told nothing, and it still listens.
        // (Try again needs a click; the step it is on and what stays open are what can be seen.)
        assertEquals(1, bondListeners())

        // A bond that is confirmed after the wait gave up changes nothing; only a retry reads again.
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        bondBroadcast(CAMERA, BluetoothDevice.BOND_BONDED, BluetoothDevice.BOND_BONDING)
        // The whole observation window runs before anything is judged.
        rig.settle()
        assertEquals(listOf(null, PairingView.Waiting, PairingView.Incomplete), views)
        assertEquals(0, handoffs)
        assertEquals(0, closed)
        assertEquals(1, bondListeners())
    }

    @Test
    fun aHostPartThatThrowsLeavesOneResultToConnectByHand() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        showPage(request(PairingRequestSource.NewAssociation)) {
            handoffs++
            throw IllegalStateException("the camera could not be saved")
        }

        assertTrue("the page is not on the connect-by-hand result", rig.await { shownStep == PairingView.ConnectManually })
        assertEquals(listOf(null, PairingView.ConnectManually), views)

        // The whole observation window runs before anything is judged: no second result and no
        // close follow; this one result stays until the user closes it.
        rig.settle()
        assertEquals(listOf(null, PairingView.ConnectManually), views)
        assertEquals(1, handoffs)
        assertEquals(0, closed)
        assertEquals(0, bondListeners())
        assertTrue("logs: ${rig.logs()}", logged("Pairing handoff failed"))
    }

    @Test
    fun leavingWhileTheHostPartRunsIsNotALeaveAndNothingIsReportedToThePageGone() {
        var hostsStopped = 0
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        showPage(request(PairingRequestSource.NewAssociation)) {
            handoffs++
            // The host's part is cancelled with the page, the way a row access under way is.
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                hostsStopped++
                throw e
            }
            PairingHandoffResult.Completed
        }
        assertTrue("the camera was never handed over", rig.await { handoffs == 1 })

        leavePage()

        // The host's part was cancelled with the page. That is not the user leaving: the page
        // that is gone is told nothing, neither a result nor a close.
        assertTrue("the host's part was not cancelled with the page", rig.await { hostsStopped == 1 })
        rig.settle()
        assertEquals(1, handoffs)
        assertEquals(0, closed)
        assertEquals(listOf(null), views)
        assertEquals(0, bondListeners())
        assertEquals(1, rig.logs().count { it.contains("Pairing attempt #1 ended") })
    }

    @Test
    fun aHostThatAnswersAfterThePageIsGoneTellsThePageGoneNothing() {
        val answer = CompletableDeferred<Unit>()
        var lateAnswers = 0
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        showPage(request(PairingRequestSource.NewAssociation)) {
            handoffs++
            // A host that does not give up when the page leaves, and answers all the same.
            try {
                answer.await()
            } catch (e: CancellationException) {
                // The page is gone; the answer comes anyway, as far as this host is concerned.
            }
            lateAnswers++
            PairingHandoffResult.Completed
        }
        assertTrue("the camera was never handed over", rig.await { handoffs == 1 })

        leavePage()

        // The whole observation window runs before anything is judged.
        rig.settle()

        // The host did answer; the page that is gone was told nothing, once or twice.
        assertEquals(1, lateAnswers)
        assertEquals(1, handoffs)
        assertEquals(0, closed)
        assertEquals(listOf(null), views)
        assertEquals(1, rig.logs().count { it.contains("Pairing attempt #1 ended") })
    }

    @Test
    fun aRequestThatWasAlreadyTakenShowsItsResultButIsNeverHandedOverAgain() {
        bondInStore(CAMERA, BluetoothDevice.BOND_BONDED)
        // The host's part never ended (the page was left while it ran): the user connects by hand.
        val taken = request(PairingRequestSource.NewAssociation).copy(consumed = true)
        showPage(taken)
        assertTrue("the result of the taken request is not shown", rig.await { shownStep == PairingView.ConnectManually })
        // The result is there from the first frame on: nothing is shown before it.
        assertEquals(listOf(PairingView.ConnectManually), views)
        assertEquals(0, closed)
        leavePage()

        // The host's part ended well: nothing is left to do, and the request closes by itself.
        showPage(taken.copy(result = PairingHandoffResult.Completed))
        assertTrue("the restored request never closed", rig.await { closed == 1 })

        // The whole observation window runs before anything is judged.
        rig.settle()
        assertEquals(listOf(PairingView.ConnectManually), views.filterNotNull())
        assertEquals(1, closed)

        // The camera is bonded in the system, but a taken request is never handed over again.
        assertEquals(0, handoffs)
        assertEquals(0, bondListeners())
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

    /**
     * Whether a line of the run log starts with [line]. A logged failure carries the failure's
     * stack below its message, so the whole line is never equal to the message.
     */
    private fun logged(line: String): Boolean = rig.logs().any { it.startsWith(line) }

    /** How many receivers the app has registered for bond broadcasts. */
    private fun bondListeners(): Int =
        shadowOf(rig.app).registeredReceivers.count { it.intentFilter.hasAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }

    /** The receiver the app currently has registered for bond broadcasts. */
    private fun bondReceiver(): BroadcastReceiver =
        shadowOf(rig.app).registeredReceivers.single { it.intentFilter.hasAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) }
            .broadcastReceiver

    private fun showPairing(
        address: String,
        source: PairingRequestSource = PairingRequestSource.DeviceConnect,
        onBonded: suspend () -> PairingHandoffResult = {
            handoffs++
            PairingHandoffResult.Completed
        },
    ) {
        showPage(request(source).copy(address = address), onBonded = onBonded)
        assertTrue("pairing never started listening", rig.await { bondListeners() == 1 })
    }

    /** The request the device page or the camera list publishes for the first pairing of a camera. */
    private fun request(source: PairingRequestSource): PendingPairingRequest =
        PendingPairingRequest(address = CAMERA, source = source, attempt = 1, associationId = 7)

    /**
     * Puts the dialog for [request] on a page; a request that was already taken starts nothing.
     * [surroundings] is what the page hands the manager as what changed around the request
     * (the Bluetooth state): a new value makes the request read again.
     */
    private fun showPage(
        request: PendingPairingRequest,
        surroundings: State<Any?>? = null,
        onBonded: suspend () -> PairingHandoffResult = {
            handoffs++
            PairingHandoffResult.Completed
        },
    ) {
        page = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        page.get().setContent {
            CameraGpsTheme(glassRenderMode = GlassRenderMode.Solid) {
                GlassBackground {
                    PairingManager(
                        request = request,
                        deviceName = "Cam",
                        onBonded = onBonded,
                        onClosed = { closed++ },
                        surroundingsChanged = surroundings?.value,
                        onViewChanged = { views += it },
                    )
                }
            }
        }
    }

    /** The user navigates away from the page while the pairing is under way. */
    private fun leavePage() {
        page.pause().stop().destroy()
        assertTrue("the page kept listening for bond broadcasts", rig.await { bondListeners() == 0 })
    }
}
