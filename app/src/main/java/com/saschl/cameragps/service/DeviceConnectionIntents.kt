package com.saschl.cameragps.service

import android.content.Context
import android.content.Intent
import com.saschl.cameragps.service.coordinator.DeviceConnectionRequest
import com.saschl.cameragps.service.coordinator.DeviceConnectionSource

private const val SOURCE = "connectionSource"
private const val REQUEST_ID = "connectionRequestId"
private const val ASSOCIATION = "connectionAssociationId"
private const val VERSION = "connectionIntentVersion"

internal fun DeviceConnectionRequest.serviceIntent(context: Context): Intent =
    Intent(context, LocationSenderService::class.java).apply {
        action = when (source) {
            DeviceConnectionSource.Disconnect -> ServiceCommandRouter.ACTION_DISCONNECT_DEVICE
            DeviceConnectionSource.PresenceLost -> ServiceCommandRouter.ACTION_DEVICE_DISAPPEARED
            else -> null
        }
        putExtra("address", address)
        putExtra(SOURCE, source.name)
        putExtra(REQUEST_ID, id)
        putExtra(ASSOCIATION, associationId)
        intentVersion?.let { putExtra(VERSION, it) }
    }

internal fun Intent.connectionRequest(address: String): DeviceConnectionRequest? {
    val source = getStringExtra(SOURCE)?.let { name ->
        DeviceConnectionSource.entries.firstOrNull { it.name == name }
    } ?: return null
    val id = getStringExtra(REQUEST_ID) ?: return null
    if (!hasExtra(ASSOCIATION)) return null
    return DeviceConnectionRequest(
        address,
        getIntExtra(ASSOCIATION, -1),
        source,
        id,
        if (hasExtra(VERSION)) getLongExtra(VERSION, 0) else null,
    )
}
