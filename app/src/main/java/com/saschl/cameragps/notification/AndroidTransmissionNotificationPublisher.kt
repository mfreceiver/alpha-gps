package com.saschl.cameragps.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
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
    private var previousConfirmedCount = 0

    override suspend fun showDeliveryStatus(status: TransmissionNotificationCoordinator.DeliveryStatus) {
        val connected = status.connectedDevices
        val channelId = when {
            connected.isNotEmpty() -> NotificationsHelper.TRANSMISSION_NOTIFICATION_CHANNEL
            else -> NotificationsHelper.NOTIFICATION_CHANNEL_ID
        }
        val silent = status.confirmedCount <= previousConfirmedCount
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
                    LocationDeliveryState.ApproximateAuthorization -> R.string.notification_precision_approximate
                    LocationDeliveryState.UnknownAccuracy -> R.string.notification_precision_unknown
                    LocationDeliveryState.ExcessiveAccuracyRadius -> R.string.notification_precision_excessive
                    null -> R.string.notification_delivery_unknown
                })
                NotificationsHelper.buildNotification(context, name, text, channelId, silent)
            }
            else -> NotificationsHelper.buildNotification(
                context,
                context.getString(R.string.notification_connected_count, connected.size),
                buildList {
                    add(context.getString(R.string.notification_confirmed_count, status.confirmedCount, connected.size))
                    if (status.failedCount > 0) add(context.getString(R.string.notification_failed_count, status.failedCount))
                    if (status.cameraDisabledCount > 0) add(context.getString(R.string.notification_camera_disabled_count, status.cameraDisabledCount))
                    when (status.restriction) {
                        LocationDeliveryState.ApproximateAuthorization -> add(context.getString(R.string.notification_precision_approximate))
                        LocationDeliveryState.UnknownAccuracy -> add(context.getString(R.string.notification_precision_unknown))
                        LocationDeliveryState.ExcessiveAccuracyRadius -> add(context.getString(R.string.notification_precision_excessive))
                        else -> Unit
                    }
                }.joinToString("\n"),
                channelId,
                silent,
            )
        }
        postNotification(locationTransmissionNotificationId, notification)
        previousConfirmedCount = status.confirmedCount
    }

    override suspend fun showStatus(cameraCount: Int, cameraName: String?, connectedDevices: Set<String>) {
        publish(cameraCount, cameraName, connectedDevices.isNotEmpty())
    }

    override suspend fun showDisconnect(status: TransmissionNotificationCoordinator.Status) {
        if (!isChannelEnabled(NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL)) return
        val notification = NotificationCompat.Builder(context, NotificationsHelper.DISCONNECT_NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_gps_fixed)
            .setContentTitle(context.getString(R.string.disconnect_notification_channel_name))
            .setContentText(context.getString(R.string.notification_device_disconnected))
            .setAutoCancel(true)
            .build()
        postNotification(DISCONNECT_ALERT_ID, notification)
    }

    companion object {
        internal const val DISCONNECT_ALERT_ID = 405
    }

    override suspend fun show(cameraCount: Int) = publish(cameraCount)

    // A single ready camera gets a "Connected to camera" title with the camera's name.
    override suspend fun showSingleCamera(cameraCount: Int, cameraName: String?) =
        publish(cameraCount, cameraName)

    // A foreground service must retain its notification even with no transmitting cameras.
    override fun showIdle() = publish(0)

    private fun publish(cameraCount: Int, singleCameraName: String? = null, hasConnectedDevices: Boolean = false) {
        val channelId = if (cameraCount > 0) NotificationsHelper.TRANSMISSION_NOTIFICATION_CHANNEL
            else NotificationsHelper.NOTIFICATION_CHANNEL_ID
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
                silent = true,
            )
            else -> NotificationsHelper.buildNotification(
                context,
                cameraCount,
                channelId,
                silent = true,
            )
        }
        postNotification(locationTransmissionNotificationId, notification)
    }
}
