package com.saschl.cameragps.debug

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import com.saschl.cameragps.service.transport.CameraBleTransport

internal interface DebugOverrides {
    fun createTransport(
        context: Context,
        bluetoothManager: BluetoothManager,
        real: () -> CameraBleTransport,
    ): CameraBleTransport

    /** Virtual associations keyed by uppercase MAC, using the same ID type as the system. */
    fun associations(): Map<String, Int>

    /** Returns true for a bonded virtual camera. False delegates to the platform bond check. */
    fun isBonded(mac: String): Boolean

    val settingsGroup: (@Composable () -> Unit)?
}

internal object DebugHooks {
    val overrides: DebugOverrides? by lazy {
        load("com.saschl.cameragps.debug.RuntimeOverrides")
    }

    internal fun load(className: String): DebugOverrides? = runCatching {
        Class.forName(className).asSubclass(DebugOverrides::class.java)
            .getDeclaredConstructor().newInstance()
    }.getOrNull()
}
