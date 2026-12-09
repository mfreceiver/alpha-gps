package com.sasch.cameragps.sharednew.remote.wifi

import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What can hold the Closing phase, and that it is bounded and retryable even then. */
@OptIn(ExperimentalCoroutinesApi::class)
class WifiRemoteClosingTest : WifiLoggingTest() {
    @Test
    fun aBrowserExitThatNeverAnswersCannotHoldClosingForever() = runTest {
        val (controller, registry, connection) = hungBrowserExitFixture()

        // One step before the controller's own bound Closing is still held...
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(WifiRemotePhase.Closing, registry.get("camera")!!.wifiRemote.phase)
        assertEquals("CAMERA", controller.owner.value)
        assertEquals(listOf("browse-close"), connection.closingSteps(), "Nothing after the hung step yet")

        // ...and at it the cleanup goes on although the browser never answered.
        advanceTimeBy(1)
        runCurrent()
        assertNull(controller.owner.value, "Closing must end without the browser's answer")
        assertEquals(WifiRemotePhase.Idle, registry.get("camera")!!.wifiRemote.phase)
        assertEquals(
            listOf("browse-close", "wifi-off", "connection"),
            connection.closingSteps(),
            "A hung browser exit neither blocks nor skips the rest of the cleanup",
        )
        assertTrue(connection.browsing, "The browser's exit itself never completed")

        // After the bound a retry starts a fresh session.
        val visit = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        assertEquals(WifiEntryResult.Started, controller.switchPurpose(visit, "127.0.0.1"))
        runCurrent()
        openFirstDay(controller)
        assertBrowserIsOpen(registry)
        assertEquals(2, connection.catalogOpens)
        assertTrue(controller.ownsVisit(visit))
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        connection.browserExitGate = null
        controller.closeAndJoin()
    }

    @Test
    fun aRetryIssuedWhileTheBrowserExitHangsWaitsForTheBoundAndThenStartsOneSession() = runTest {
        val (controller, registry, connection) = hungBrowserExitFixture()

        val visit = WifiRemoteVisit("camera", WifiSessionPurpose.Browse)
        val retry = async { controller.switchPurpose(visit, "127.0.0.1") }
        runCurrent()
        assertFalse(retry.isCompleted, "A retry waits for the unfinished cleanup")
        assertEquals(1, connection.catalogOpens, "No second session while the first is still closing")

        advanceTimeBy(4_999)
        runCurrent()
        assertFalse(retry.isCompleted)
        assertEquals(1, connection.catalogOpens)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(WifiEntryResult.Started, retry.await(), "The retry goes through at the bound")
        runCurrent()
        openFirstDay(controller)
        assertBrowserIsOpen(registry)
        assertEquals(2, connection.catalogOpens, "Exactly one session for the waiting retry")
        assertTrue(controller.ownsVisit(visit))
        assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
        assertEquals(1, connection.cleanup.count { it == "connection" }, "The hung session was closed once")
        connection.browserExitGate = null
        controller.closeAndJoin()
    }
}

/** The cleanup steps a hung browser exit sits between, in the order the controller ran them. */
internal fun Connection.closingSteps(): List<String> =
    cleanup.filter { it == "browse-close" || it == "wifi-off" || it == "connection" }

/** A Ready session whose browser exit never answers, already disconnected and held in Closing. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.hungBrowserExitFixture(): Triple<WifiRemoteController, CameraSessionRegistry, Connection> {
    val connection = batchConnection().apply {
        browserExitGate = CompletableDeferred()
        shutdownEnabled = true
    }
    val fixture = backgroundFixture(connection)
    assertBrowserIsOpen(fixture.registry)
    fixture.controller.disconnect("camera")
    runCurrent()
    assertEquals(WifiRemotePhase.Closing, fixture.registry.get("camera")!!.wifiRemote.phase)
    assertEquals("CAMERA", fixture.controller.owner.value)
    assertEquals(1, connection.cleanup.count { it == "browse-close" })
    return Triple(fixture.controller, fixture.registry, connection)
}

/** Precondition of every background test: the first day's photo list is open. */
private fun assertBrowserIsOpen(registry: CameraSessionRegistry) {
    assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.open)
}
