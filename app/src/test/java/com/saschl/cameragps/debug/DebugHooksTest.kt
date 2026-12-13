package com.saschl.cameragps.debug

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.saschl.cameragps.DebugHooks
import com.saschl.cameragps.DebugOverrides
import com.saschl.cameragps.VirtualAssociation
import com.saschl.cameragps.service.transport.CameraBleTransport
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber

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
    fun logsUnexpectedOverrideFailuresWithoutExceptionDetails() {
        val messages = mutableListOf<Pair<String, Throwable?>>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                messages += message to t
            }
        }
        Timber.plant(tree)
        try {
            assertNull(DebugHooks.load("com.saschl.cameragps.debug.MissingOverrides"))
            assertTrue(messages.isEmpty())
            assertNull(DebugHooks.load(BrokenOverrides::class.java.name))
            assertEquals(listOf("Debug overrides could not be loaded" to null), messages)
        } finally {
            Timber.uproot(tree)
        }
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
