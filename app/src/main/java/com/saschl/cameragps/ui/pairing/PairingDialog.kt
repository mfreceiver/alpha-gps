package com.saschl.cameragps.ui.pairing

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources._1_turn_on_your_camera
import cameragps.sharednew.generated.resources._2_go_to_camera_settings_and_enable_bluetooth_pairing_mode
import cameragps.sharednew.generated.resources._3_make_sure_the_camera_is_discoverable
import cameragps.sharednew.generated.resources.app_settings
import cameragps.sharednew.generated.resources.bluetooth_connect_permanently_denied
import cameragps.sharednew.generated.resources.bluetooth_connect_required_title
import cameragps.sharednew.generated.resources.bluetooth_disabled_title
import cameragps.sharednew.generated.resources.camera_pairing_required_title
import cameragps.sharednew.generated.resources.cancel
import cameragps.sharednew.generated.resources.continue_label
import cameragps.sharednew.generated.resources.dialog_ok
import cameragps.sharednew.generated.resources.done
import cameragps.sharednew.generated.resources.failed_to_pair_with_device
import cameragps.sharednew.generated.resources.once_your_camera_is_ready_tap_continue_to_start_pairing
import cameragps.sharednew.generated.resources.open_bluetooth_settings
import cameragps.sharednew.generated.resources.pairing_bluetooth_off_message
import cameragps.sharednew.generated.resources.pairing_camera_title
import cameragps.sharednew.generated.resources.pairing_complete_title
import cameragps.sharednew.generated.resources.pairing_connect_manually
import cameragps.sharednew.generated.resources.pairing_failed_hint_camera_pairing
import cameragps.sharednew.generated.resources.pairing_failed_hint_intro
import cameragps.sharednew.generated.resources.pairing_failed_hint_pairing_mode
import cameragps.sharednew.generated.resources.pairing_failed_hint_phone_pairing
import cameragps.sharednew.generated.resources.pairing_failed_title
import cameragps.sharednew.generated.resources.pairing_incomplete_message
import cameragps.sharednew.generated.resources.pairing_incomplete_title
import cameragps.sharednew.generated.resources.pairing_target_unavailable
import cameragps.sharednew.generated.resources.pairing_with_device_please_wait
import cameragps.sharednew.generated.resources.successfully_paired_with_device
import cameragps.sharednew.generated.resources.to_pair_with_your_camera_please
import cameragps.sharednew.generated.resources.try_again
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressSize
import com.sasch.cameragps.sharednew.ui.components.motion.hostedContentReplacement
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import org.jetbrains.compose.resources.stringResource

/** The views of the pairing dialog. */
internal enum class PairingView {
    Confirm,
    Waiting,
    Failed,
    Incomplete,
    BluetoothOff,
    PermissionMissing,
    Unavailable,
    Succeeded,
    ConnectManually,
}

/** The view for a stage and, once the bond is confirmed, for the host's part. Null: no dialog. */
internal fun pairingView(stage: PairingStage, handoff: PairingHandoff?): PairingView? = when (handoff) {
    PairingHandoff.Running -> PairingView.Waiting
    is PairingHandoff.Done -> when (handoff.result) {
        PairingHandoffResult.Completed -> PairingView.Succeeded
        PairingHandoffResult.ConnectManually -> PairingView.ConnectManually
    }
    null -> when (stage) {
        PairingStage.Confirm -> PairingView.Confirm
        PairingStage.Waiting -> PairingView.Waiting
        PairingStage.Failed -> PairingView.Failed
        PairingStage.Incomplete -> PairingView.Incomplete
        PairingStage.BluetoothOff -> PairingView.BluetoothOff
        PairingStage.PermissionMissing -> PairingView.PermissionMissing
        PairingStage.Unavailable -> PairingView.Unavailable
        PairingStage.Reading, PairingStage.Bonded, PairingStage.Cancelled -> null
    }
}

/**
 * Whether a view that is never shown closes the request by itself. Only a success is ever
 * silent:
 *
 * - a camera that was paired already: no step was shown ([shown] is false), so nothing is left
 *   for the user to close;
 * - a request of a camera page's or a dialog's Connect button ([source] DeviceConnect): the page
 *   shows the connection its result starts, so a "paired" result with a Done button would only be
 *   in the way.
 *
 * A result the user has to act on (connect by hand), and every step the user has seen, stays.
 */
internal fun closesByItself(view: PairingView?, shown: Boolean, source: PairingRequestSource): Boolean =
    view == PairingView.Succeeded && (!shown || source == PairingRequestSource.DeviceConnect)

/**
 * The one pairing dialog, an in-page overlay for every step of a request.
 *
 * - [onConfirm]: Continue on the confirmation, Try again after a failed or incomplete wait.
 * - [onCancel]: leaving the request. Allowed while waiting too: it only ends the local wait, the
 *   system's own pairing is not cancelled. Null once the bond is confirmed and only the host's
 *   part is still running: there is nothing left to leave.
 * - [onClose]: Done on a result.
 *
 * Every view speaks its one main status line when it appears; a camera that cannot be paired has
 * a single OK, which is the same way out as its Cancel would be.
 */
@Composable
internal fun PairingDialog(
    deviceName: String,
    view: PairingView,
    onConfirm: () -> Unit,
    onCancel: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val title = when (view) {
        PairingView.Confirm -> stringResource(Res.string.camera_pairing_required_title)
        PairingView.Waiting -> stringResource(Res.string.pairing_camera_title)
        PairingView.Failed, PairingView.Unavailable -> stringResource(Res.string.pairing_failed_title)
        PairingView.Incomplete -> stringResource(Res.string.pairing_incomplete_title)
        PairingView.BluetoothOff -> stringResource(Res.string.bluetooth_disabled_title)
        PairingView.PermissionMissing -> stringResource(Res.string.bluetooth_connect_required_title)
        PairingView.Succeeded, PairingView.ConnectManually -> stringResource(Res.string.pairing_complete_title)
    }
    val done = view == PairingView.Succeeded || view == PairingView.ConnectManually
    val confirm = when (view) {
        PairingView.Confirm -> DialogAction(stringResource(Res.string.continue_label), onConfirm)
        PairingView.Failed, PairingView.Incomplete -> DialogAction(stringResource(Res.string.try_again), onConfirm)
        // Nothing to pair until the user changed something outside the app; the request reads
        // again on its own when the user comes back.
        PairingView.BluetoothOff -> DialogAction(stringResource(Res.string.open_bluetooth_settings), onClick = {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        })
        PairingView.PermissionMissing -> DialogAction(stringResource(Res.string.app_settings), onClick = {
            openAppSettings(context)
        })
        // Nothing to pair here: closing is the way back to the camera page.
        PairingView.Unavailable -> DialogAction(stringResource(Res.string.dialog_ok), onClick = onCancel ?: onClose)
        PairingView.Succeeded, PairingView.ConnectManually -> DialogAction(stringResource(Res.string.done), onClose)
        PairingView.Waiting -> null
    }
    // While the request is still the user's to leave there is a Cancel; a result only has Done.
    // A camera that cannot be paired is one way out, and its OK is that way: a second button
    // would only be the same exit under another name.
    val dismiss = if (onCancel != null && !done && view != PairingView.Unavailable) {
        DialogAction(stringResource(Res.string.cancel), onCancel)
    } else {
        null
    }
    CapsuleDialog(
        onDismissRequest = { if (done) onClose() else onCancel?.invoke() },
        title = title,
        confirm = confirm,
        dismiss = dismiss,
        // A stray tap on the scrim must not end a running pairing; Back still may.
        dismissOnBack = done || onCancel != null,
        dismissOnScrimClick = view != PairingView.Waiting,
    ) {
        val colors = AlphaTheme.colors
        Column(
            modifier = Modifier.hostedContentReplacement(view),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (view) {
                PairingView.Waiting -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp)
                    ) {
                        GlassProgressCircle(
                            modifier = Modifier.padding(end = 16.dp),
                            color = colors.accent,
                            size = GlassProgressSize.Large,
                            strokeWidth = 3.dp,
                        )
                        PairingText(
                            stringResource(Res.string.pairing_with_device_please_wait, deviceName),
                            announce = true,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }

                PairingView.Succeeded -> {
                    PairingText(
                        stringResource(Res.string.successfully_paired_with_device, deviceName),
                        announce = true,
                        color = colors.success,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                PairingView.ConnectManually -> {
                    PairingText(
                        stringResource(Res.string.pairing_connect_manually, deviceName),
                        announce = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                PairingView.Failed -> {
                    // Camera-side troubleshooting steps (the dialog scrolls)
                    PairingText(
                        stringResource(Res.string.failed_to_pair_with_device, deviceName),
                        announce = true,
                        color = colors.danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PairingText(stringResource(Res.string.pairing_failed_hint_intro), secondary = true)
                    PairingText(stringResource(Res.string.pairing_failed_hint_pairing_mode), secondary = true)
                    PairingText(stringResource(Res.string.pairing_failed_hint_camera_pairing), secondary = true)
                    PairingText(stringResource(Res.string.pairing_failed_hint_phone_pairing), secondary = true)
                }

                PairingView.Incomplete -> {
                    PairingText(stringResource(Res.string.pairing_incomplete_message, deviceName), announce = true)
                }

                PairingView.BluetoothOff -> {
                    PairingText(stringResource(Res.string.pairing_bluetooth_off_message), announce = true)
                }

                PairingView.PermissionMissing -> {
                    PairingText(stringResource(Res.string.bluetooth_connect_permanently_denied), announce = true)
                }

                // Shares its title with Failed: this line is what tells the two apart when spoken.
                PairingView.Unavailable -> {
                    PairingText(stringResource(Res.string.pairing_target_unavailable), announce = true)
                }

                PairingView.Confirm -> {
                    PairingText(stringResource(Res.string.to_pair_with_your_camera_please, deviceName), announce = true)
                    PairingText(stringResource(Res.string._1_turn_on_your_camera))
                    PairingText(stringResource(Res.string._2_go_to_camera_settings_and_enable_bluetooth_pairing_mode))
                    PairingText(stringResource(Res.string._3_make_sure_the_camera_is_discoverable))
                    PairingText(
                        stringResource(Res.string.once_your_camera_is_ready_tap_continue_to_start_pairing),
                        color = colors.accent,
                    )
                }
            }
        }
    }
}

/** The app's page in the system settings, where the Nearby devices permission is granted. */
private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    context.startActivity(intent)
}

/**
 * One line of the dialog. [announce] marks the line that says what state the request is in: it is
 * the view's one polite live region, so a new view is spoken once, briefly, from its main line.
 * Steps, hints and the progress ring stay silent.
 */
@Composable
private fun PairingText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    secondary: Boolean = false,
    textAlign: TextAlign? = null,
    announce: Boolean = false,
) {
    val colors = AlphaTheme.colors
    Text(
        text = text,
        modifier = if (announce) {
            modifier.semantics { liveRegion = LiveRegionMode.Polite }
        } else {
            modifier
        },
        style = AlphaType.Body,
        color = when {
            color != Color.Unspecified -> color
            secondary -> colors.textSecondary
            else -> colors.textPrimary
        },
        textAlign = textAlign,
    )
}
