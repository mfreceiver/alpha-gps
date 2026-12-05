package com.saschl.cameragps.debug

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugHooksTest {
    @Test
    fun missingOverrideClassReturnsNull() {
        assertNull(DebugHooks.load("com.saschl.cameragps.debug.MissingOverrides"))
    }

    @Test
    fun loadsAnOverrideByClassName() {
        val overrides = DebugHooks.load(TestOverrides::class.java.name)
        assertTrue(overrides is TestOverrides)
    }

    @Test
    fun constructorFailureReturnsNull() {
        assertNull(DebugHooks.load(BrokenOverrides::class.java.name))
    }

    internal open class TestOverrides : DebugOverrides {
        override fun createTransport(
            context: Context,
            bluetoothManager: BluetoothManager,
            real: () -> CameraBleTransport,
        ): CameraBleTransport = real()

        override fun initialize(context: Context, scope: CoroutineScope) = Unit

        override fun bindSession(orchestrator: CameraSessionOrchestrator) = Unit

        override fun virtualAssociations(): List<VirtualAssociation> = emptyList()

        override fun isVirtual(mac: String): Boolean = false

        override fun disassociateVirtual(mac: String): Boolean = false

        override fun isBonded(mac: String): Boolean = false

        override val settingsGroup: (@Composable () -> Unit)? = null
    }

    internal class BrokenOverrides : TestOverrides() {
        init {
            error("Override constructor failed")
        }
    }
}
