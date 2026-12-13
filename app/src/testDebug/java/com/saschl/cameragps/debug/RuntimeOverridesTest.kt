package com.saschl.cameragps.debug

import com.saschl.cameragps.DebugHooks
import org.junit.Assert.assertNotNull
import org.junit.Test

class RuntimeOverridesTest {
    @Test
    fun debugSourceSetProvidesTheRuntimeOverride() {
        assertNotNull(DebugHooks.overrides)
    }
}
