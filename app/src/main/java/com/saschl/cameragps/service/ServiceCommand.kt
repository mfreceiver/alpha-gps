package com.saschl.cameragps.service

import com.saschl.cameragps.service.coordinator.DeviceConnectionRequest

internal sealed interface ServiceCommand {
    data class Connect(val address: String, val request: DeviceConnectionRequest? = null) : ServiceCommand
    data class Shutdown(val address: String) : ServiceCommand
    /** The user manually disconnected this camera: close its link for real. */
    data class Disconnect(val address: String, val request: DeviceConnectionRequest? = null) : ServiceCommand
    data class DeviceDisappeared(val address: String, val request: DeviceConnectionRequest? = null) : ServiceCommand
    data object ReconnectAlwaysOn : ServiceCommand
    data class Ignore(val reason: String) : ServiceCommand
}

