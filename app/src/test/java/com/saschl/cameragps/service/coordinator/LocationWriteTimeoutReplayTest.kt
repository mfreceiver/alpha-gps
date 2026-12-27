package com.saschl.cameragps.service.coordinator

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.PlatformLogger
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationQueue
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult
import com.sasch.cameragps.sharednew.bluetooth.transport.BleTransportEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Before
import org.junit.After

@OptIn(ExperimentalCoroutinesApi::class)
class LocationWriteTimeoutReplayTest {
    @Before fun silenceLogs() { KmLogging.setLoggers() }
    @After fun restoreLogs() { KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true))) }
    @Test
    fun timeoutRetiresOldHandleAndLateReplyCannotAnswerReplacement() = runTest {
        val transport = ReplayGattTransport(backgroundScope)
        val queue = BleOperationQueue(transport, backgroundScope, operationTimeoutMs = 100)
        val events = mutableListOf<BleTransportEvent>()
        backgroundScope.launch { transport.events.collect { events += it; queue.onTransportEvent(it) } }
        transport.open("AA", 1)
        transport.holdLocation += "AA"
        val write = BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, byteArrayOf(1))
        val first = async { queue.execute("AA", write) }
        runCurrent()
        assertFalse("operation must be in flight", first.isCompleted)
        assertTrue("radio must have accepted the write", transport.handles.first().pending != null)
        advanceTimeBy(101)
        runCurrent()
        assertEquals(BleOperationResult.Timeout, first.await())
        assertTrue(transport.hasHandle("AA"))
        assertTrue(transport.isParked("AA"))
        assertEquals(1, transport.handles.first().closes)
        assertEquals(1, events.count { it is BleTransportEvent.Disconnected })

        transport.activate("AA")
        transport.holdLocation += "AA"
        val second = async { queue.execute("AA", write) }
        runCurrent()
        transport.deliverLateReply("AA")
        runCurrent()
        assertFalse(second.isCompleted)
        transport.answer("AA")
        runCurrent()
        assertEquals(BleOperationResult.Success(), second.await())
        assertTrue(transport.callbacksOnClosedHandles.isEmpty())
    }
    @Test
    fun physicalDisconnectReplacesHandleWithoutWaitingForPresenceEvent() = runTest {
        val transport = ReplayGattTransport(backgroundScope)
        val queue = BleOperationQueue(transport, backgroundScope, operationTimeoutMs = 100)
        backgroundScope.launch { transport.events.collect { queue.onTransportEvent(it) } }
        transport.open("AA", 1)
        transport.holdLocation += "AA"
        val write = BleOperation.Write(SonyBluetoothConstants.CHARACTERISTIC_UUID, byteArrayOf(1))
        val first = async { queue.execute("AA", write) }
        runCurrent()
        transport.loseLink("AA")
        runCurrent()
        assertTrue(transport.isParked("AA"))
        assertEquals(2, transport.handles.size)
        assertEquals(1, transport.handles.first().closes)
        transport.radioAbsent.remove("AA")
        transport.activate("AA")
        transport.holdLocation += "AA"
        val second = async { queue.execute("AA", write) }
        runCurrent()
        transport.deliverLateReply("AA")
        runCurrent()
        assertFalse(second.isCompleted)
        transport.answer("AA")
        runCurrent()
        assertEquals(BleOperationResult.Success(), second.await())
        first.cancel()
    }

}
