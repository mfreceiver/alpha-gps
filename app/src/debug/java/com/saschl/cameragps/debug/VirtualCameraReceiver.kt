package com.saschl.cameragps.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.database.devices.CameraDevice
import com.saschl.cameragps.AppServices
import com.saschl.cameragps.DebugHooks
import com.saschl.cameragps.service.LocationSenderService
import com.saschl.cameragps.service.coordinator.DeviceRemovalCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

class VirtualCameraReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val overrides = DebugHooks.overrides as? RuntimeOverrides ?: return
        val services = AppServices.from(context)
        val pending = goAsync()
        services.scope.launch {
            try {
                pending.resultData = execute(context, intent, services, overrides.controller)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Virtual camera command failed")
                pending.resultCode = 1
                pending.resultData = JSONObject().put("error", e.message ?: e.javaClass.simpleName).toString()
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun execute(
        context: Context,
        intent: Intent,
        services: AppServices,
        controller: VirtualCameraController,
    ): String {
        val command = intent.getStringExtra("cmd") ?: error("cmd is required")
        val mac = intent.getStringExtra("mac")
        val id = intent.intExtra("id")
        if (command == "list" || (command == "state" && mac == null && id == null)) return list(controller)
        if (command == "add") {
            val added = controller.add(intent.getStringExtra("name") ?: "Virtual Camera")
            return added.json().toString()
        }
        val target = controller.snapshot().firstOrNull {
            (mac != null || id != null) && (mac == null || it.mac.equals(mac, true)) && (id == null || it.id == id)
        } ?: error("Specify an existing virtual camera with mac or id")

        // Start the normal event collector before exercising its transport.
        services.orchestrator
        when (command) {
            "state" -> Unit
            "connect" -> controller.connect(target.mac)
            "disconnect" -> controller.disconnect(target.mac)
            "drop" -> controller.drop(target.mac)
            "set" -> controller.set(
                target.mac,
                intent.intExtra("latency"),
                intent.intExtra("battery"),
                intent.getStringExtra("failure")?.let(::failureMode),
                intent.getStringExtra("photos")?.let { value ->
                    PhotoLibrarySize.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
                        ?: error("Photos must be off, small or large")
                },
            )
            "remove" -> {
                removeVirtualCamera(context, services, controller, target)
                return list(controller)
            }
            else -> error("Unknown cmd: $command")
        }
        return controller.snapshot().first { it.mac == target.mac }.json().toString()
    }

    private fun failureMode(name: String): VirtualFailure = when (name.lowercase()) {
        "none" -> VirtualFailure.None
        "auth", "authentication_error" -> VirtualFailure.AuthenticationError
        "timeout", "handshake_timeout" -> VirtualFailure.HandshakeTimeout
        "drop", "link_loss" -> VirtualFailure.LinkLoss
        else -> error("Unknown failure mode: $name")
    }

    private fun Intent.intExtra(name: String): Int? =
        if (hasExtra(name)) getIntExtra(name, Int.MIN_VALUE) else null

    private fun list(controller: VirtualCameraController): String =
        JSONArray(controller.snapshot().map { it.json() }).toString()

    private fun VirtualCamera.json() = JSONObject()
        .put("id", id)
        .put("mac", mac)
        .put("name", name)
        .put("bonded", bonded)
        .put("link", link.name)
        .put("phase", phase?.name ?: JSONObject.NULL)
        .put("locationReady", locationReady)
        .put("failure", failure?.reason?.name ?: JSONObject.NULL)
        .put("platformStatus", failure?.platformStatus ?: JSONObject.NULL)
        .put("failureMode", failureMode.name)
        .put("latencyMs", latencyMs)
        .put("battery", battery)
        .put("photos", photos.name.lowercase())
        .put("packets", packets)
        .put("lastFix", lastFix?.let {
            JSONObject().put("latitude", it.latitude).put("longitude", it.longitude)
        } ?: JSONObject.NULL)

    private companion object {
        const val ACTION = "cn.vectory.alphagps.debug.VIRTUAL_CAMERA"
    }
}

internal suspend fun removeVirtualCamera(
    context: Context,
    services: AppServices,
    controller: VirtualCameraController,
    target: VirtualCamera,
) {
    val orchestrator = services.orchestrator
    services.closeWifiIfStarted(target.mac)
    services.connectionRequests.retireAssociation(target.mac, target.id)
    controller.remove(target.mac)
    orchestrator.onManualDisconnect(target.mac)
    orchestrator.clearDevice(target.mac)
    DeviceRemovalCoordinator(services.deviceDao) { address ->
        runCatching {
            context.startService(Intent(context, LocationSenderService::class.java).apply {
                action = SonyBluetoothConstants.ACTION_REQUEST_SHUTDOWN
                putExtra("address", address)
            })
        }.onFailure { Timber.w(it, "Unable to request location service shutdown") }
    }.remove(CameraDevice(target.mac))
}
