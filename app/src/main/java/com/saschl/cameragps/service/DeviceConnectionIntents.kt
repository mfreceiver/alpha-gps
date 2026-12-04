package com.saschl.cameragps.service

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequest
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource

private const val SOURCE = "connectionSource"
private const val REQUEST_ID = "connectionRequestId"
private const val ASSOCIATION = "connectionAssociationId"
private const val VERSION = "connectionIntentVersion"
private const val VISIT_ID = "connectionVisitId"
private const val VISIT_GENERATION = "connectionVisitGeneration"
private const val BOOT_REQUESTS = "bootConnectionRequests"

internal fun DeviceConnectionRequest.serviceIntent(context: Context): Intent =
    Intent(context, LocationSenderService::class.java).apply {
        action = when (source) {
            DeviceConnectionSource.Disconnect -> ServiceCommandRouter.ACTION_DISCONNECT_DEVICE
            DeviceConnectionSource.PresenceLost -> ServiceCommandRouter.ACTION_DEVICE_DISAPPEARED
            else -> null
        }
        putExtra("address", address)
        putExtras(connectionExtras())
    }

internal fun Intent.putBootConnectionRequests(requests: Map<String, DeviceConnectionRequest>) {
    putExtra(BOOT_REQUESTS, Bundle().apply {
        requests.forEach { (address, request) -> putBundle(address, request.connectionExtras()) }
    })
}

internal fun Intent.bootConnectionRequests(): Map<String, DeviceConnectionRequest>? {
    val snapshots = getBundleExtra(BOOT_REQUESTS) ?: return null
    return buildMap {
        snapshots.keySet().forEach { address ->
            val request = snapshots.getBundle(address)?.connectionRequest(address)
            if (request?.source == DeviceConnectionSource.Boot) put(address, request)
        }
    }
}

private fun DeviceConnectionRequest.connectionExtras() = Bundle().apply {
    putString(SOURCE, source.name)
    putString(REQUEST_ID, id)
    putInt(ASSOCIATION, associationId)
    intentVersion?.let { putLong(VERSION, it) }
    visitId?.let { putString(VISIT_ID, it) }
    visitGeneration?.let { putLong(VISIT_GENERATION, it) }
}

internal fun Intent.connectionRequest(address: String): DeviceConnectionRequest? =
    extras?.connectionRequest(address)

private fun Bundle.connectionRequest(address: String): DeviceConnectionRequest? {
    val source = getString(SOURCE)?.let { name ->
        DeviceConnectionSource.entries.firstOrNull { it.name == name }
    } ?: return null
    val id = getString(REQUEST_ID) ?: return null
    if (!containsKey(ASSOCIATION)) return null
    return DeviceConnectionRequest(
        address,
        getInt(ASSOCIATION, -1),
        source,
        id,
        if (containsKey(VERSION)) getLong(VERSION) else null,
        getString(VISIT_ID),
        if (containsKey(VISIT_GENERATION)) getLong(VISIT_GENERATION) else null,
    )
}
