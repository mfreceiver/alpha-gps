package com.sasch.cameragps.sharednew.remote.wifi

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

class LiveViewAllocationProbeTest {
    @Test fun measureDecoder() {
        val jpeg = testJpeg() + ByteArray(18176 - testJpeg().size)
        val header = ByteArray(16)
        listOf(160, jpeg.size, 24, 136).forEachIndexed { index, value ->
            repeat(4) { byte -> header[index * 4 + byte] = (value ushr (byte * 8)).toByte() }
        }
        val frame = header + ByteArray(144) + jpeg
        val chunks = frame.toList().chunked(4096).map { it.toByteArray() }
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        fun run(count: Int): Long {
            val decoder = SonyLiveViewFrameDecoder()
            var frames = 0
            val start = bean.getThreadAllocatedBytes(Thread.currentThread().id)
            repeat(count) { chunks.forEach { frames += decoder.feed(it).size } }
            val allocated = bean.getThreadAllocatedBytes(Thread.currentThread().id) - start
            assertEquals(count, frames)
            return allocated
        }
        run(500)
        println("LIVE_VIEW_ALLOC_BYTES=" + run(2000))
    }
}
