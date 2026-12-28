package com.saschl.cameragps.debug

import android.content.Context
import androidx.core.content.edit
import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.BleSessionPhase
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSession
import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionOrchestrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

internal enum class VirtualFailure { None, AuthenticationError, HandshakeTimeout, LinkLoss }

internal enum class VirtualLink { Disconnected, Connecting, Connected, Parked }

internal data class VirtualFix(val latitude: Double, val longitude: Double)

internal data class VirtualCamera(
    val id: Int,
    val mac: String,
    val name: String,
    val latencyMs: Int = 40,
    val battery: Int = 80,
    val failureMode: VirtualFailure = VirtualFailure.None,
    val photos: PhotoLibrarySize = PhotoLibrarySize.Off,
    val link: VirtualLink = VirtualLink.Disconnected,
    val phase: BleSessionPhase? = null,
    val locationReady: Boolean = false,
    val failure: BleFailure? = null,
    val packets: Long = 0,
    val lastFix: VirtualFix? = null,
) {
    val bonded: Boolean get() = true

    fun withSession(session: CameraSession?, failure: BleFailure?) = copy(
        phase = session?.phase,
        locationReady = link == VirtualLink.Connected && session?.isLocationReady == true,
        failure = failure,
    )
}

internal class VirtualCameraController(
    internal val scope: CoroutineScope,
    private val store: Store,
) {
    interface Store {
        fun load(): Map<String, String>
        fun save(values: Map<String, String>)
    }

    // Serializes synchronous transport calls, radio callbacks and persisted edits together.
    internal val lock = Any()
    private val saved = store.load()
    private var nextId = saved["nextId"]?.toIntOrNull() ?: FIRST_ID
    private val records = MutableStateFlow(saved.mapNotNull { (key, name) ->
        val id = key.removePrefix("name.").toIntOrNull()?.takeIf { key.startsWith("name.") }
            ?: return@mapNotNull null
        val camera = VirtualCamera(
            id, address(id), name,
            latencyMs = saved["latency.$id"]?.toIntOrNull() ?: 40,
            battery = saved["battery.$id"]?.toIntOrNull() ?: 80,
            failureMode = VirtualFailure.entries.firstOrNull { it.name == saved["failure.$id"] }
                ?: VirtualFailure.None,
            photos = PhotoLibrarySize.entries.firstOrNull { it.name == saved["photos.$id"] }
                ?: PhotoLibrarySize.Off,
        )
        camera.mac to camera
    }.toMap())
    private val orchestrator = MutableStateFlow<CameraSessionOrchestrator?>(null)
    internal lateinit var transport: VirtualCameraTransport

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val summaries = orchestrator.flatMapLatest { owner ->
        if (owner == null) flowOf<(VirtualCamera) -> VirtualCamera>({ it })
        else combine(owner.registry.sessions, owner.registry.failures) { sessions, failures ->
            { camera: VirtualCamera ->
                camera.withSession(sessions[camera.mac], failures[camera.mac])
            }
        }
    }

    val cameras = combine(records, summaries) { cameras, summarize ->
        cameras.values.map(summarize)
    }.stateIn(scope, SharingStarted.Eagerly, records.value.values.toList())

    fun bind(orchestrator: CameraSessionOrchestrator) {
        this.orchestrator.value = orchestrator
    }

    fun snapshot(): List<VirtualCamera> = records.value.values.map { camera ->
        val registry = orchestrator.value?.registry
        camera.withSession(registry?.get(camera.mac), registry?.failures?.value?.get(camera.mac))
    }

    fun find(mac: String): VirtualCamera? = records.value[mac.uppercase()]

    fun add(name: String, defaultName: ((Int) -> String)? = null): VirtualCamera = synchronized(lock) {
        val resolvedName = name.trim().ifEmpty { defaultName?.invoke(nextId - FIRST_ID + 1).orEmpty() }
        require(resolvedName.isNotBlank()) { "Camera name is required" }
        check(nextId <= LAST_ID) { "Virtual camera IDs exhausted" }
        val id = nextId
        val camera = VirtualCamera(id, address(id), resolvedName)
        val updated = records.value + (camera.mac to camera)
        persist(updated, id + 1)
        nextId++
        records.value = updated
        camera
    }

    fun remove(id: Int): Boolean = synchronized(lock) {
        records.value.values.firstOrNull { it.id == id }?.let { remove(it.mac) } ?: false
    }

    fun remove(mac: String): Boolean = synchronized(lock) {
        val camera = find(mac) ?: return false
        val updated = records.value - camera.mac
        persist(updated, nextId)
        if (::transport.isInitialized) transport.disconnectDevice(camera.mac)
        records.value = updated
        true
    }

    suspend fun connect(mac: String) = withContext(scope.coroutineContext.minusKey(Job)) {
        synchronized(lock) {
            val camera = requireNotNull(find(mac)) { "Unknown virtual camera" }
            if (transport.isConnected(camera.mac)) {
                if (orchestrator.value?.registry?.get(camera.mac)?.phase == BleSessionPhase.Error) {
                    orchestrator.value?.retryDiscoveryAndHandshake(camera.mac)
                }
            } else if (camera.link != VirtualLink.Connecting) {
                orchestrator.value?.onConnectRequested(camera.mac)
            }
            transport.connectWithResult(camera.mac)
        }
    }

    suspend fun disconnect(mac: String): Boolean = withContext(scope.coroutineContext.minusKey(Job)) {
        synchronized(lock) {
            val camera = find(mac) ?: return@synchronized false
            val disconnected = transport.disconnectDevice(camera.mac)
            if (!disconnected) orchestrator.value?.onManualDisconnect(camera.mac)
            disconnected
        }
    }

    fun drop(mac: String): Boolean = synchronized(lock) {
        find(mac)?.let { transport.drop(it.mac) } ?: false
    }

    fun set(
        mac: String,
        latency: Int? = null,
        battery: Int? = null,
        failureMode: VirtualFailure? = null,
        photos: PhotoLibrarySize? = null,
    ): VirtualCamera =
        synchronized(lock) {
            require(latency == null || latency in 0..60_000) { "Latency must be 0–60000 ms" }
            require(battery == null || battery in 0..100) { "Battery must be 0–100" }
            val camera = requireNotNull(find(mac)) { "Unknown virtual camera" }
            val revised = camera.copy(
                latencyMs = latency ?: camera.latencyMs,
                battery = battery ?: camera.battery,
                failureMode = failureMode ?: camera.failureMode,
                photos = photos ?: camera.photos,
            )
            val updated = records.value + (camera.mac to revised)
            persist(updated, nextId)
            records.value = updated
            if (::transport.isInitialized) transport.settingsChanged(camera, revised)
            revised
        }

    internal fun update(mac: String, change: (VirtualCamera) -> VirtualCamera) = synchronized(lock) {
        find(mac)?.let { records.value = records.value + (it.mac to change(it)) }
    }

    private fun persist(cameras: Map<String, VirtualCamera>, nextId: Int) {
        store.save(buildMap {
            put("nextId", nextId.toString())
            for (camera in cameras.values) {
                put("name.${camera.id}", camera.name)
                put("latency.${camera.id}", camera.latencyMs.toString())
                put("battery.${camera.id}", camera.battery.toString())
                put("failure.${camera.id}", camera.failureMode.name)
                put("photos.${camera.id}", camera.photos.name)
            }
        })
    }

    companion object {
        const val PREFERENCES = "debug_virtual_cameras"
        const val MAC_PREFIX = "02:A1:FA:"
        private const val FIRST_ID = 0x60000000
        private const val LAST_ID = FIRST_ID + 0xFFFFFF

        fun reserves(mac: String): Boolean = mac.startsWith(MAC_PREFIX, ignoreCase = true)

        private fun address(id: Int): String {
            val suffix = (id - FIRST_ID).toString(16).padStart(6, '0').uppercase()
            return MAC_PREFIX + suffix.chunked(2).joinToString(":")
        }

        fun preferences(context: Context): Store {
            val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            return object : Store {
                override fun load() = prefs.all.mapNotNull { (key, value) ->
                    (value as? String)?.let { key to it }
                }.toMap()

                override fun save(values: Map<String, String>) {
                    prefs.edit {
                        clear()
                        values.forEach { (key, value) -> putString(key, value) }
                    }
                }
            }
        }
    }
}
