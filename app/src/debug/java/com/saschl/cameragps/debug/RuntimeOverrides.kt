package com.saschl.cameragps.debug

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import com.sasch.cameragps.sharednew.remote.wifi.VirtualPhotoLibrary
import com.saschl.cameragps.DebugOverrides
import com.saschl.cameragps.VirtualAssociation
import com.saschl.cameragps.service.transport.CameraBleTransport
import kotlinx.coroutines.CoroutineScope

internal class RuntimeOverrides : DebugOverrides {
    @Volatile
    private var cameras: VirtualCameraController? = null

    /** Libraries installed for one camera ahead of its generated one; guarded by this instance. */
    private val photoLibraries = mutableMapOf<String, VirtualPhotoLibrary>()

    val controller: VirtualCameraController get() = checkNotNull(cameras)

    @Synchronized
    override fun initialize(context: Context, scope: CoroutineScope) {
        // The controller runs its cameras on the scope it was given. A scope that no longer runs
        // (each test's app graph is stopped when its test ends) would leave every camera added
        // afterwards asleep, so a scope other than the controller's gets a controller of its own.
        // The app has but one graph for its whole process, so there this happens once.
        val current = cameras
        if (current == null || current.scope !== scope) {
            cameras = VirtualCameraController(scope, VirtualCameraController.preferences(context))
        }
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
