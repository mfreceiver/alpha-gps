package com.saschl.cameragps.ui.device

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.IntentCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.app_settings
import cameragps.sharednew.generated.resources.bluetooth_connect_required_title
import cameragps.sharednew.generated.resources.device_already_associated
import cameragps.sharednew.generated.resources.device_association_removed_retry
import cameragps.sharednew.generated.resources.device_hero_fix_permission
import cameragps.sharednew.generated.resources.internal_error_happened
import cameragps.sharednew.generated.resources.onboarding_pair_step1
import cameragps.sharednew.generated.resources.onboarding_pair_step1_path
import cameragps.sharednew.generated.resources.onboarding_pair_step2
import cameragps.sharednew.generated.resources.onboarding_pair_step2_screen
import cameragps.sharednew.generated.resources.onboarding_pair_step3
import cameragps.sharednew.generated.resources.onboarding_pair_title
import cameragps.sharednew.generated.resources.scan_internal_error_log_hint
import cameragps.sharednew.generated.resources.scan_internal_error_retry
import cameragps.sharednew.generated.resources.scan_timeout_action
import cameragps.sharednew.generated.resources.scan_timeout_creators_app_hint
import cameragps.sharednew.generated.resources.scan_timeout_title
import cameragps.sharednew.generated.resources.the_request_was_canceled
import cameragps.sharednew.generated.resources.the_user_explicitly_declined_the_request
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassWarningCard
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.components.motion.HostedPageEnter
import com.sasch.cameragps.sharednew.ui.components.motion.hostedContentReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberHostedPageSettled
import com.sasch.cameragps.sharednew.ui.devicelist.AddCameraButton
import com.sasch.cameragps.sharednew.ui.help.GuideStepRow
import com.sasch.cameragps.sharednew.ui.help.GuideTopic
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.saschl.cameragps.service.AssociatedDeviceCompat
import com.saschl.cameragps.service.AssociationResult
import com.saschl.cameragps.service.DisassociateFailureReason
import com.saschl.cameragps.service.DisassociateResult
import com.saschl.cameragps.service.isUsableDeviceAddress
import com.saschl.cameragps.ui.BluetoothWarningCard
import com.saschl.cameragps.ui.LocationWarningCard
import com.saschl.cameragps.utils.DeviceAssociationUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import timber.log.Timber

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
@Composable
fun ScanForDevicesMenu(
    deviceManager: CompanionDeviceManager,
    isBluetoothEnabled: Boolean,
    isLocationEnabled: Boolean,
    associatedDevices: List<AssociatedDeviceCompat>,
    /**
     * The saved-camera list could not be read (a permission is missing). An empty list then does
     * not stand for "no cameras yet", so the first-time guide stays hidden and the permission
     * notice speaks instead.
     */
    associationsUnreadable: Boolean = false,
    /**
     * Every new association goes here, paired or not: the pairing flow reads the real bond and
     * completes an already paired camera without asking.
     */
    onPairingRequested: (AssociatedDeviceCompat) -> Unit,
    onTroubleshootingClick: (GuideTopic?) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var issue by remember { mutableStateOf<ScanIssue>(ScanIssue.None) }
    val requestCanceledText = stringResource(Res.string.the_request_was_canceled)
    val internalErrorText = stringResource(Res.string.internal_error_happened)
    val userDeclinedText = stringResource(Res.string.the_user_explicitly_declined_the_request)
    val duplicateAssociatedText = stringResource(Res.string.device_already_associated)
    val duplicateRemovedText = stringResource(Res.string.device_association_removed_retry)

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) {
        when (it.resultCode) {
            CompanionDeviceManager.RESULT_OK -> {
                val bluetoothManager = context.getSystemService<BluetoothManager>()
                val adapter = bluetoothManager?.adapter
                val parsed = DeviceAssociationUtils.parseAssociationResult(
                    intent = it.data,
                    adapter = adapter,
                    context = context,
                )
                issue = handleAssociationOkResult(
                    result = parsed,
                    associatedDevices = associatedDevices,
                    duplicateAssociatedText = duplicateAssociatedText,
                    duplicateRemovedText = duplicateRemovedText,
                    unreadableResultText = internalErrorText,
                    onDisassociateDuplicate = { device ->
                        DeviceAssociationUtils.disassociate(deviceManager, device)
                    },
                    onPairingRequested = onPairingRequested,
                )
            }

            // RESULT_CANCELED can also carry SendIntentException when launching the chooser failed.
            CompanionDeviceManager.RESULT_CANCELED -> {
                val sendException = it.data?.let { intent ->
                    IntentCompat.getSerializableExtra(
                        intent,
                        ActivityResultContracts.StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION,
                        IntentSender.SendIntentException::class.java,
                    )
                }
                if (sendException != null) {
                    Timber.e(sendException, "Failed to launch companion device association intent")
                    issue = ScanIssue.Internal(
                        sendException.message?.takeIf { it.isNotBlank() } ?: internalErrorText,
                    )
                } else {
                    issue = ScanIssue.Quiet(requestCanceledText)
                }
            }

            CompanionDeviceManager.RESULT_USER_REJECTED -> {
                issue = ScanIssue.Quiet(userDeclinedText)
            }

            CompanionDeviceManager.RESULT_DISCOVERY_TIMEOUT -> {
                issue = ScanIssue.Timeout
            }

            else -> {
                issue = ScanIssue.Internal(internalErrorText)
            }
        }
    }

    val startAssociation: () -> Unit = {
        // The outcome of the previous request is gone in the frame the new one starts.
        issue = ScanIssue.None
        scope.launch {
            try {
                val intentSender =
                    DeviceAssociationUtils.requestDeviceAssociation(deviceManager)
                launcher.launch(IntentSenderRequest.Builder(intentSender).build())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Failed to start device association")
                issue = ScanIssue.Internal(
                    e.message?.takeIf { it.isNotBlank() } ?: internalErrorText,
                )
            }
        }
    }

    val settled = rememberHostedPageSettled()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {

        if (!isBluetoothEnabled) {
            HostedPageEnter(settled, Modifier.padding(horizontal = AlphaDimens.screenMargin)) { BluetoothWarningCard() }
        }

        if (!isLocationEnabled) {
            HostedPageEnter(settled, Modifier.padding(horizontal = AlphaDimens.screenMargin)) { LocationWarningCard() }
        }

        AddCameraButton(onClick = startAssociation)
        val current = issue
        if (current != ScanIssue.None) {
            ScanIssueResult(
                issue = current,
                modifier = Modifier.hostedContentReplacement(current),
                // A retry belongs to the result on screen: it only runs while that is still current.
                onRetry = { if (issue == current) startAssociation() },
                onGuide = { onTroubleshootingClick(it) },
                onOpenSettings = {
                    val settingsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    context.startActivity(settingsIntent)
                },
            )
        }

        // "No cameras yet" is only true once the list was read. When it could not be read, the
        // permission notice stands in and nothing here claims the list is empty.
        if (associatedDevices.isEmpty() && !associationsUnreadable) {
            HostedPageEnter(settled, Modifier.padding(horizontal = AlphaDimens.screenMargin)) { FirstTimePairingGuideCard() }
        }
    }
}

/**
 * Shows the outcome of one association request, graded by how much the user has to act.
 *
 * Each outcome announces itself through exactly one polite live region, and that node is never
 * the action: the one line of a quiet or notice outcome, or a warning outcome read as its title
 * and message while the button stays outside the announced node.
 *
 * [onRetry] is used by the one outcome that offers a retry; the caller decides whether that
 * outcome is still the one on screen.
 */
@Composable
internal fun ScanIssueResult(
    issue: ScanIssue,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit,
    onGuide: (GuideTopic) -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    when (issue) {
        ScanIssue.None -> Unit

        // Cancelled / declined by the user: nothing went wrong for them, so a quiet muted line.
        is ScanIssue.Quiet -> ScanIssueLine(issue.text, AlphaTheme.colors.textMuted, modifier)

        // The request did not lead to a pairing, but nothing is broken either.
        is ScanIssue.Notice -> ScanIssueLine(issue.text, AlphaTheme.colors.warningText, modifier)

        // The camera was not found in time: warning card with a link to the re-pairing steps.
        ScanIssue.Timeout -> ScanIssueCard(
            modifier = modifier,
            title = stringResource(Res.string.scan_timeout_title),
            message = stringResource(Res.string.scan_timeout_creators_app_hint),
            tone = StatusTone.Warning,
            actionLabel = stringResource(Res.string.scan_timeout_action),
            onAction = { onGuide(GuideTopic.Repair) },
        )

        // The Nearby devices permission is missing so the associated camera identity could not be read.
        ScanIssue.PermissionMissing -> ScanIssueCard(
            modifier = modifier,
            title = stringResource(Res.string.bluetooth_connect_required_title),
            message = stringResource(Res.string.device_hero_fix_permission),
            tone = StatusTone.Warning,
            actionLabel = stringResource(Res.string.app_settings),
            onAction = onOpenSettings,
        )

        // Something broke on this phone: say so, offer a retry and point to the activity log.
        is ScanIssue.Internal -> {
            val title = stringResource(Res.string.internal_error_happened)
            ScanIssueCard(
                modifier = modifier,
                title = title,
                message = listOfNotNull(
                    issue.message.takeIf { it.isNotBlank() && it != title },
                    stringResource(Res.string.scan_internal_error_log_hint),
                ).joinToString(separator = "\n"),
                tone = StatusTone.Error,
                actionLabel = stringResource(Res.string.scan_internal_error_retry),
                onAction = onRetry,
            )
        }
    }
}

/** One centered line of text; the line itself is what gets announced. */
@Composable
private fun ScanIssueLine(text: String, color: Color, modifier: Modifier) {
    Text(
        text = text,
        style = AlphaType.Caption,
        color = color,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AlphaDimens.screenMargin)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * A warning outcome as an error-toned [GlassWarningCard]. The card has no announcement hook of
 * its own, so the merged wrapper around it is the live region: the announcement is the title and
 * the message, and merging keeps the clickable action out of that node so it is not read as well.
 */
@Composable
private fun ScanIssueCard(
    modifier: Modifier,
    title: String,
    message: String,
    tone: StatusTone,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Box(
        modifier = modifier
            .padding(horizontal = AlphaDimens.screenMargin)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        GlassWarningCard(
            title = title,
            message = message,
            tone = tone,
            actionLabel = actionLabel,
            onAction = onAction,
        )
    }
}

/** Pre-pairing 3-step guide shown below "Add camera" only when no cameras are saved yet. */
@Composable
private fun FirstTimePairingGuideCard() {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(Res.string.onboarding_pair_title),
            style = AlphaType.Heading,
            color = AlphaTheme.colors.textPrimary,
        )
        GuideStepRow(
            number = 1,
            text = stringResource(Res.string.onboarding_pair_step1),
            menuPath = stringResource(Res.string.onboarding_pair_step1_path),
        )
        GuideStepRow(
            number = 2,
            text = stringResource(Res.string.onboarding_pair_step2),
            menuPath = stringResource(Res.string.onboarding_pair_step2_screen),
        )
        GuideStepRow(
            number = 3,
            text = stringResource(Res.string.onboarding_pair_step3),
        )
    }
}

/**
 * Processes a parsed `RESULT_OK` association callback without throwing and without ever letting
 * an unreadable or placeholder `"N/A"` address reach duplicate cleanup, pairing, or connection.
 */
internal fun handleAssociationOkResult(
    result: AssociationResult,
    associatedDevices: List<AssociatedDeviceCompat>,
    sdkInt: Int = Build.VERSION.SDK_INT,
    duplicateAssociatedText: String,
    duplicateRemovedText: String,
    unreadableResultText: String,
    onDisassociateDuplicate: (AssociatedDeviceCompat) -> DisassociateResult,
    onPairingRequested: (AssociatedDeviceCompat) -> Unit,
): ScanIssue = when (result) {
    is AssociationResult.Associated -> {
        val device = result.device
        if (!isUsableDeviceAddress(device.address)) {
            Timber.w("Refusing to process associated camera with unusable address")
            ScanIssue.Internal(unreadableResultText)
        } else if (associatedDevices.any { existingDevice ->
                existingDevice.address.equals(device.address, ignoreCase = true)
            }
        ) {
            Timber.i("Device ${device.name} already associated, skipping pairing")
            when (val cleanup = onDisassociateDuplicate(device)) {
                DisassociateResult.Success -> if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                    ScanIssue.Notice(duplicateAssociatedText)
                } else {
                    ScanIssue.Notice(duplicateRemovedText)
                }

                is DisassociateResult.Rejected -> when (cleanup.reason) {
                    DisassociateFailureReason.PermissionMissing -> ScanIssue.PermissionMissing
                    DisassociateFailureReason.PlatformRejected -> ScanIssue.Internal(
                        cleanup.message ?: unreadableResultText,
                    )
                }
            }
        } else {
            // Whether the camera is paired is decided by the pairing flow, from the
            // bond store at that moment; a list snapshot is not good enough for it.
            Timber.i("Device ${device.name} associated, handing it to the pairing flow")
            onPairingRequested(device)
            ScanIssue.None
        }
    }

    AssociationResult.PermissionMissing -> {
        Timber.w("Association result could not be read because Bluetooth permission is missing")
        ScanIssue.PermissionMissing
    }

    AssociationResult.Empty,
    AssociationResult.UnreadableIdentity,
    -> {
        Timber.w("Association result was empty or had no usable camera identity: $result")
        ScanIssue.Internal(unreadableResultText)
    }
}

/** Outcome of the last CompanionDeviceManager request, graded by how much the user must act. */
internal sealed interface ScanIssue {
    data object None : ScanIssue

    /** The user cancelled or declined: informational only. */
    data class Quiet(val text: String) : ScanIssue

    /** Discovery timed out: the camera is probably not in pairing mode. */
    data object Timeout : ScanIssue

    /** Bluetooth permission is missing so the associated camera's identity could not be read. */
    data object PermissionMissing : ScanIssue

    /** The request could not be started or failed for an unexpected reason. */
    data class Internal(val message: String) : ScanIssue

    /** Duplicate-association notices. */
    data class Notice(val text: String) : ScanIssue
}
