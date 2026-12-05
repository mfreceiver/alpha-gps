package com.saschl.cameragps.debug

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import com.saschl.cameragps.service.transport.CameraBleTransport
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.remote.wifi.VirtualPhotoLibrary
import kotlinx.coroutines.CoroutineScope

internal class RuntimeOverrides : DebugOverrides {
    @Volatile
    private var cameras: VirtualCameraController? = null

    /** Libraries installed for one camera ahead of its generated one; guarded by this instance. */
    private val photoLibraries = mutableMapOf<String, VirtualPhotoLibrary>()

    val controller: VirtualCameraController get() = checkNotNull(cameras)

    @Synchronized
    override fun initialize(context: Context, scope: CoroutineScope) {
        if (cameras == null) cameras = VirtualCameraController(scope, VirtualCameraController.preferences(context))
    }

    override fun createTransport(
        context: Context,
        bluetoothManager: BluetoothManager,
        real: () -> CameraBleTransport,
    ): CameraBleTransport = VirtualCameraTransport(real(), controller)

    override fun bindSession(orchestrator: CameraSessionOrchestrator) = controller.bind(orchestrator)

    override fun virtualAssociations(): List<VirtualAssociation> =
        cameras?.snapshot()?.map { VirtualAssociation(it.id, it.mac, it.name) }.orEmpty()

    @Synchronized
    override fun virtualPhotos(mac: String): VirtualPhotoLibrary? =
        photoLibraries[mac.uppercase()] ?: cameras?.find(mac)?.let(::GeneratedPhotoLibrary)

    /** Replaces the generated photo library of one virtual camera; `null` restores it. */
    @Synchronized
    internal fun setPhotoLibrary(mac: String, library: VirtualPhotoLibrary?) {
        if (library == null) photoLibraries.remove(mac.uppercase()) else photoLibraries[mac.uppercase()] = library
    }

    override fun isVirtual(mac: String): Boolean = VirtualCameraController.reserves(mac)

    override fun isBonded(mac: String): Boolean = cameras?.find(mac)?.bonded == true

    override fun disassociateVirtual(mac: String): Boolean = cameras?.remove(mac) == true

    override val settingsGroup: @Composable () -> Unit = {
        cameras?.let { VirtualCameraPanel(it) }
    }
}
