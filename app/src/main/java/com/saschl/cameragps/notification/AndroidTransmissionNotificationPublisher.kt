package com.saschl.cameragps.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants.locationTransmissionNotificationId
import com.sasch.cameragps.sharednew.notification.TransmissionNotificationCoordinator
import com.sasch.cameragps.sharednew.bluetooth.status.LocationDeliveryState
import com.saschl.cameragps.R

/** Renders shared transmission state into the service's existing ongoing notification. */
internal class AndroidTransmissionNotificationPublisher(
    private val context: Context,
    private val isChannelEnabled: (String) -> Boolean = { channelId ->
        context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(channelId)?.importance != NotificationManager.IMPORTANCE_NONE
    },
    private val postNotification: (Int, Notification) -> Unit = { id, notification ->
        NotificationsHelper.showNotification(context, id, notification)
    },
) : TransmissionNotificationCoordinator.Publisher {
    private var previousCameraCount = 0
    private var previousConnectedDevices: Set<String> = emptySet()
    private var previousConfirmedCount = 0

    override suspend fun showDeliveryStatus(status: TransmissionNotificationCoordinator.DeliveryStatus) {
        val connected = status.connectedDevices
        val disconnected = (previousConnectedDevices - connected).isNotEmpty()
        val disconnectAlert = disconnected && isChannelEnabled(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL)
        val channelId = when {
            disconnectAlert -> NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL
            connected.isNotEmpty() -> NotificationsHelper.TRANSMISSION_NOTIFICATION_CHANNEL
            else -> NotificationsHelper.NOTIFICATION_CHANNEL_ID
        }
        val silent = !disconnectAlert && status.confirmedCount <= previousConfirmedCount
        val notification = when (connected.size) {
            0 -> NotificationsHelper.buildWaitingNotification(context, channelId)
            1 -> {
                val name = status.singleCameraName?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.foreground_service_notification_single_camera_name)
                val text = context.getString(when (status.singleDelivery) {
                    LocationDeliveryState.WaitingForFix -> R.string.notification_delivery_waiting_fix
                    LocationDeliveryState.Expired -> R.string.notification_delivery_expired
                    LocationDeliveryState.WaitingForWrite -> R.string.notification_delivery_waiting_write
                    LocationDeliveryState.Written -> R.string.notification_delivery_written
                    LocationDeliveryState.WriteFailed -> R.string.notification_delivery_failed
                    LocationDeliveryState.DisabledByCamera -> R.string.notification_delivery_disabled_camera
                    null -> R.string.notification_delivery_unknown
                })
                NotificationsHelper.buildNotification(context, name, text, channelId, silent)
            }
            else -> NotificationsHelper.buildNotification(
                context,
                context.getString(R.string.notification_connected_count, connected.size),
                context.getString(R.string.notification_confirmed_count, status.confirmedCount, connected.size),
                channelId,
                silent,
            )
        }
        postNotification(locationTransmissionNotificationId, notification)
        previousConnectedDevices = connected.toSet()
        previousConfirmedCount = status.confirmedCount
    }

    override suspend fun showStatus(cameraCount: Int, cameraName: String?, connectedDevices: Set<String>) {
        val disconnected = (previousConnectedDevices - connectedDevices).isNotEmpty()
        previousConnectedDevices = connectedDevices.toSet()
        publish(cameraCount, cameraName, disconnected, connectedDevices.isNotEmpty())
    }

    override suspend fun show(cameraCount: Int) = publish(cameraCount)

    // A single ready camera gets a "Connected to camera" title with the camera's name.
    override suspend fun showSingleCamera(cameraCount: Int, cameraName: String?) =
        publish(cameraCount, cameraName)

    // A foreground service must retain its notification even with no transmitting cameras.
    override fun showIdle() = publish(0)

    private fun publish(cameraCount: Int, singleCameraName: String? = null, actualDisconnect: Boolean? = null, hasConnectedDevices: Boolean = false) {
        // A disabled disconnect-alert channel must not block foreground status updates.
        val decreasing = actualDisconnect ?: (cameraCount < previousCameraCount)
        val disconnectAlert = decreasing &&
                isChannelEnabled(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL)
        val channelId = when {
            disconnectAlert -> NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL
            cameraCount > 0 -> NotificationsHelper.TRANSMISSION_NOTIFICATION_CHANNEL
            else -> NotificationsHelper.NOTIFICATION_CHANNEL_ID
        }
        val notification = when {
            cameraCount == 0 && hasConnectedDevices -> NotificationsHelper.buildNotification(
                context,
                context.getString(com.saschl.cameragps.R.string.notification_connected_title),
                context.getString(com.saschl.cameragps.R.string.notification_transfer_inactive),
                channelId,
            )
            cameraCount == 0 -> NotificationsHelper.buildWaitingNotification(context, channelId)
            cameraCount == 1 -> NotificationsHelper.buildSingleCameraNotification(
                context,
                singleCameraName,
                channelId,
                silent = decreasing && !disconnectAlert,
            )
            else -> NotificationsHelper.buildNotification(
                context,
                cameraCount,
                channelId,
                silent = decreasing && !disconnectAlert,
            )
        }
        postNotification(locationTransmissionNotificationId, notification)
        previousCameraCount = cameraCount
    }
}
