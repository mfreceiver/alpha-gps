package com.saschl.cameragps.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.background_location_access_message
import cameragps.sharednew.generated.resources.background_location_access_title
import cameragps.sharednew.generated.resources.background_location_benefit_1
import cameragps.sharednew.generated.resources.background_location_benefit_2
import cameragps.sharednew.generated.resources.background_location_benefit_3
import cameragps.sharednew.generated.resources.background_location_instruction
import cameragps.sharednew.generated.resources.cancel_button
import cameragps.sharednew.generated.resources.continue_button
import cameragps.sharednew.generated.resources.grant_permissions_button
import cameragps.sharednew.generated.resources.location_bluetooth_access_message
import cameragps.sharednew.generated.resources.location_bluetooth_access_title
import cameragps.sharednew.generated.resources.location_bluetooth_benefit_1
import cameragps.sharednew.generated.resources.location_bluetooth_benefit_2
import cameragps.sharednew.generated.resources.location_bluetooth_benefit_3
import cameragps.sharednew.generated.resources.permission_background_gps
import cameragps.sharednew.generated.resources.permission_bluetooth
import cameragps.sharednew.generated.resources.permission_gps
import cameragps.sharednew.generated.resources.permission_gps_coarse
import cameragps.sharednew.generated.resources.permission_notifications
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog
import com.sasch.cameragps.sharednew.ui.components.glass.DialogAction
import com.sasch.cameragps.sharednew.ui.permissions.SharedBluetoothPermissionContent
import com.sasch.cameragps.sharednew.ui.permissions.SharedLocationPermissionContent
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.google.accompanist.permissions.MultiplePermissionsState
import com.google.accompanist.permissions.PermissionState
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import com.google.accompanist.permissions.rememberPermissionState
import com.google.accompanist.permissions.shouldShowRationale
import com.saschl.cameragps.utils.PreferencesManager
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource


/**
 * Enhanced PermissionBox that properly handles background location permission according to Android guidelines.
 * For Android 10+ (API 29+), background location must be requested separately from foreground location.
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun EnhancedLocationPermissionBox(
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    onAllPermissionsGranted: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current
    var ignorePermissions by remember {
        mutableStateOf(PreferencesManager.isPermissionsIgnored(context))
    }

    // Foreground location permissions. Android 12+ requires ACCESS_COARSE_LOCATION to be
    // requested together with ACCESS_FINE_LOCATION in the same runtime request.
    val foregroundLocationPermissions = foregroundRuntimePermissions(Build.VERSION.SDK_INT)

    var hasUserDeniedPermission by remember { mutableStateOf(false) }

    val foregroundPermissionState = rememberMultiplePermissionsState(
        permissions = foregroundLocationPermissions
    ) { results ->
        if (results.values.any { !it }) {
            hasUserDeniedPermission = true
        }
    }

    val backgroundLocationPermission =
        rememberPermissionState(Manifest.permission.ACCESS_BACKGROUND_LOCATION) { granted ->
            if (!granted) {
                hasUserDeniedPermission = true
            }
        }

    val allForegroundGranted = foregroundPermissionState.allPermissionsGranted
    val backgroundGranted = backgroundLocationPermission.status.isGranted
    val allPermissionsGranted = allForegroundGranted && backgroundGranted
    val shouldAllowContent = allPermissionsGranted || ignorePermissions

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(modifier),
        contentAlignment = if (shouldAllowContent) contentAlignment else Alignment.Center,
    ) {
        if (shouldAllowContent) {
            onAllPermissionsGranted()
        } else {
            EnhancedPermissionScreen(
                foregroundPermissionState = foregroundPermissionState,
                backgroundLocationPermission = backgroundLocationPermission,
                allForegroundGranted = allForegroundGranted,
                hasUserDeniedPermission = hasUserDeniedPermission,
                onContinueAnyway = {
                    ignorePermissions = true
                    PreferencesManager.setPermissionsIgnored(context, true)
                },
            )
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun EnhancedPermissionScreen(
    foregroundPermissionState: MultiplePermissionsState,
    backgroundLocationPermission: PermissionState,
    allForegroundGranted: Boolean,
    hasUserDeniedPermission: Boolean,
    onContinueAnyway: () -> Unit,
) {
    val context = LocalContext.current
    var showForegroundRationale by remember { mutableStateOf(false) }
    var showBackgroundRationale by remember { mutableStateOf(false) }
    val revokedDescriptions = foregroundPermissionState.revokedPermissions.mapNotNull { permission ->
        getPermissionDescription(permission.permission)?.let { stringResource(it) }
    }
    SharedLocationPermissionContent(
        foregroundGranted = allForegroundGranted,
        backgroundGranted = backgroundLocationPermission.status.isGranted,
        denied = hasUserDeniedPermission,
        revokedDescriptions = revokedDescriptions,
        onGrantForeground = {
            if (foregroundPermissionState.shouldShowRationale) {
                showForegroundRationale = true
            } else {
                foregroundPermissionState.launchMultiplePermissionRequest()
            }
        },
        onGrantBackground = {
            if (backgroundLocationPermission.status.shouldShowRationale) {
                showBackgroundRationale = true
            } else {
                backgroundLocationPermission.launchPermissionRequest()
            }
        },
        onOpenAppSettings = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
            context.startActivity(intent)
        },
        onContinueAnyway = onContinueAnyway,
    ) {
        // Rationale dialogs (in-tree overlays of this page's GlassBackground)
        if (showForegroundRationale) {
            CapsuleDialog(
                onDismissRequest = { showForegroundRationale = false },
                title = stringResource(Res.string.location_bluetooth_access_title),
                confirm = DialogAction(stringResource(Res.string.grant_permissions_button), onClick = {
                    showForegroundRationale = false
                    foregroundPermissionState.launchMultiplePermissionRequest()
                }),
                dismiss = DialogAction(stringResource(Res.string.cancel_button), onClick = {
                    showForegroundRationale = false
                }),
            ) { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RationaleText(stringResource(Res.string.location_bluetooth_access_message))
                RationaleText(stringResource(Res.string.location_bluetooth_benefit_1))
                RationaleText(stringResource(Res.string.location_bluetooth_benefit_2))
                RationaleText(stringResource(Res.string.location_bluetooth_benefit_3))
            } }
        }

        if (showBackgroundRationale) {
            CapsuleDialog(
                onDismissRequest = { showBackgroundRationale = false },
                title = stringResource(Res.string.background_location_access_title),
                confirm = DialogAction(stringResource(Res.string.continue_button), onClick = {
                    showBackgroundRationale = false
                    backgroundLocationPermission.launchPermissionRequest()
                }),
                dismiss = DialogAction(stringResource(Res.string.cancel_button), onClick = {
                    showBackgroundRationale = false
                }),
            ) { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RationaleText(stringResource(Res.string.background_location_access_message))
                RationaleText(stringResource(Res.string.background_location_benefit_1))
                RationaleText(stringResource(Res.string.background_location_benefit_2))
                RationaleText(stringResource(Res.string.background_location_benefit_3))
                RationaleText(stringResource(Res.string.background_location_instruction), emphasized = true)
            } }
        }
    }
}

/** Body line of a permission rationale dialog; the closing instruction is emphasised (Label). */
@Composable
private fun RationaleText(text: String, emphasized: Boolean = false) {
    Text(
        text = text,
        style = if (emphasized) AlphaType.Label else AlphaType.Body,
        color = if (emphasized) AlphaTheme.colors.textPrimary else AlphaTheme.colors.textSecondary,
    )
}

/**
 * Gates [content] behind the BLUETOOTH_CONNECT runtime permission.
 * Shows a permission-request UI when the permission is missing, with an optional
 * "continue anyway" escape hatch (consistent with [EnhancedLocationPermissionBox]).
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun BluetoothConnectPermissionGate(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current

    var ignorePermissions by remember {
        mutableStateOf(PreferencesManager.isPermissionsIgnored(context))
    }

    val bluetoothConnectPermission = rememberPermissionState(
        permission = Manifest.permission.BLUETOOTH_CONNECT
    )

    val isGranted = bluetoothConnectPermission.status.isGranted

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(modifier),
        contentAlignment = if (isGranted || ignorePermissions) Alignment.TopStart else Alignment.Center,
    ) {
        if (isGranted || ignorePermissions) {
            content()
        } else {
            SharedBluetoothPermissionContent(
                showSettings = !bluetoothConnectPermission.status.shouldShowRationale,
                onGrant = { bluetoothConnectPermission.launchPermissionRequest() },
                onOpenAppSettings = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    context.startActivity(intent)
                },
            )
        }
    }
}

/**
 * Gets a user-friendly description for what the permission is used for
 */
/**
 * Foreground runtime permissions requested together on the given [sdkInt] (Build.VERSION.SDK_INT).
 *
 * Android 12+ ignores a runtime request that asks for ACCESS_FINE_LOCATION without
 * ACCESS_COARSE_LOCATION, so both are always requested in one shot; access is still
 * gated on FINE being granted. POST_NOTIFICATIONS joins the same request on 33+.
 */
fun foregroundRuntimePermissions(sdkInt: Int): List<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    add(Manifest.permission.BLUETOOTH_CONNECT)
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/**
 * Gets a user-friendly description for what the permission is used for
 */
fun getPermissionDescription(permission: String): StringResource? {
    return when (permission) {
        Manifest.permission.ACCESS_FINE_LOCATION -> Res.string.permission_gps
        Manifest.permission.ACCESS_COARSE_LOCATION -> Res.string.permission_gps_coarse
        Manifest.permission.ACCESS_BACKGROUND_LOCATION -> Res.string.permission_background_gps
        Manifest.permission.BLUETOOTH_CONNECT -> Res.string.permission_bluetooth
        Manifest.permission.POST_NOTIFICATIONS -> Res.string.permission_notifications
        else -> null
    }
}
