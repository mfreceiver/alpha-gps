package com.saschl.cameragps.debug

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.remote.wifi.VirtualPhotoLibrary
import kotlinx.coroutines.CoroutineScope
import timber.log.Timber

internal data class VirtualAssociation(val id: Int, val address: String, val displayName: String)

internal interface DebugOverrides {
    fun createTransport(
        context: Context,
        bluetoothManager: BluetoothManager,
        real: () -> CameraBleTransport,
    ): CameraBleTransport

    fun initialize(context: Context, scope: CoroutineScope)

    fun bindSession(orchestrator: CameraSessionOrchestrator)

    fun virtualAssociations(): List<VirtualAssociation>

    fun isVirtual(mac: String): Boolean

    fun disassociateVirtual(mac: String): Boolean

    /** Returns true for a bonded virtual camera. False delegates to the platform bond check. */
    fun isBonded(mac: String): Boolean

    fun virtualPhotos(mac: String): VirtualPhotoLibrary? = null

    val settingsGroup: (@Composable () -> Unit)?
}

internal object DebugHooks {
    val overrides: DebugOverrides? by lazy {
        load("com.saschl.cameragps.debug.RuntimeOverrides")
    }

    internal fun load(className: String): DebugOverrides? = runCatching {
        Class.forName(className).asSubclass(DebugOverrides::class.java)
            .getDeclaredConstructor().newInstance()
    }.getOrElse { failure ->
        if (failure !is ClassNotFoundException) Timber.w("Debug overrides could not be loaded")
        null
    }
}
