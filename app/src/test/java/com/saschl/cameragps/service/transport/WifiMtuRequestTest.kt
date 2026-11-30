package com.saschl.cameragps.service.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiMtuRequestTest {
    @Test
    fun `requests a larger MTU when the cache is missing or below 68`() {
        for (cachedMtu in listOf(null, 23, 66, 67)) {
            assertEquals("cached MTU = $cachedMtu", 517, wifiMtuRequestFor(cachedMtu))
        }
    }

    @Test
    fun `skips the request when the cached MTU is sufficient`() {
        for (cachedMtu in listOf(68, 517)) {
            assertNull("cached MTU = $cachedMtu", wifiMtuRequestFor(cachedMtu))
        }
    }
}
