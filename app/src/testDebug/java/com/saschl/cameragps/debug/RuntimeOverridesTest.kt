package com.saschl.cameragps.debug

import org.junit.Assert.assertNotNull
import org.junit.Test

class RuntimeOverridesTest {
    @Test
    fun debugSourceSetProvidesTheRuntimeOverride() {
        assertNotNull(DebugHooks.overrides)
    }
}
