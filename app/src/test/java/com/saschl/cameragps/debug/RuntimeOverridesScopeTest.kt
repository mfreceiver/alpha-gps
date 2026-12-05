package com.saschl.cameragps.debug

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The virtual cameras run on the scope their controller was started with, and the debug
 * overrides are one object for the whole process. Each app graph calls [RuntimeOverrides.initialize]
 * with its scope: in the app that happens once, in the host tests once per test, after the graph
 * of the test before has been stopped. A controller left on that stopped scope would keep every
 * camera a later test adds asleep, so the controller has to follow the scope it is given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RuntimeOverridesScopeTest {
    @Test
    fun `a new scope gets a controller that runs on it`() {
        val overrides = RuntimeOverrides()
        val stopped = scope()
        val live = scope()
        overrides.initialize(ApplicationProvider.getApplicationContext(), stopped)
        val first = overrides.controller

        stopped.cancel()
        overrides.initialize(ApplicationProvider.getApplicationContext(), live)

        assertTrue("the stopped scope is stopped", stopped.coroutineContext[kotlinx.coroutines.Job]!!.isCancelled)
        assertSame("the controller still runs on the stopped scope", live, overrides.controller.scope)
        assertTrue("the controller of the stopped scope was kept", first !== overrides.controller)
        live.cancel()
    }

    @Test
    fun `the scope that is already the controller's keeps its controller`() {
        val overrides = RuntimeOverrides()
        val live = scope()
        overrides.initialize(ApplicationProvider.getApplicationContext(), live)
        val first = overrides.controller

        overrides.initialize(ApplicationProvider.getApplicationContext(), live)

        assertSame("the controller was replaced for the scope it already ran on", first, overrides.controller)
        live.cancel()
    }

    private fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
}
