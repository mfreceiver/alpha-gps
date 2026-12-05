package com.saschl.cameragps.debug

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import com.saschl.cameragps.service.transport.CameraBleTransport

internal class RuntimeOverrides : DebugOverrides {
    // TODO: Connect the virtual camera transport and settings group.
    override fun createTransport(
        context: Context,
        bluetoothManager: BluetoothManager,
        real: () -> CameraBleTransport,
    ): CameraBleTransport = real()

    override fun associations(): Map<String, Int> = emptyMap()

    override fun isBonded(mac: String): Boolean = false

    override val settingsGroup: (@Composable () -> Unit)? = null
}
