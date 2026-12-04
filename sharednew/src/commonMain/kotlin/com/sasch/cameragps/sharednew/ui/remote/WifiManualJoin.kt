package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.content_copy_24px
import cameragps.sharednew.generated.resources.review_hide_wifi_password
import cameragps.sharednew.generated.resources.review_show_wifi_password
import cameragps.sharednew.generated.resources.wifi_remote_copy_password
import cameragps.sharednew.generated.resources.wifi_remote_copy_ssid
import cameragps.sharednew.generated.resources.wifi_remote_manual_join_continue
import cameragps.sharednew.generated.resources.wifi_remote_manual_join_hint
import cameragps.sharednew.generated.resources.wifi_remote_network_name
import cameragps.sharednew.generated.resources.wifi_remote_network_password
import cameragps.sharednew.generated.resources.wifi_remote_password_copied
import cameragps.sharednew.generated.resources.wifi_remote_settings
import cameragps.sharednew.generated.resources.wifi_remote_ssid_copied
import com.sasch.cameragps.sharednew.remote.wifi.CameraWifiCredentials
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.GlassIconButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassTextField
import com.sasch.cameragps.sharednew.ui.components.glass.LocalGlassNavigationTarget
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private val MaskedPassword: VisualTransformation = PasswordVisualTransformation()

/**
 * Join the camera network in system settings, then continue opening the session here.
 *
 * The password starts masked and can be revealed by the button below it. The reveal is session
 * state only: it is never saved, stored or logged, it is dropped when the credentials change, and
 * it is hidden again as soon as the page stops (background, lock) or stops being the navigation
 * target — the same field instance keeps its focus and selection throughout.
 *
 * [onCopied] receives the confirmation text once a credential reached the system clipboard. The
 * page that hosts this card owns the single message queue, so a copy confirmation and a connection
 * result never stack two messages.
 */
@Composable
internal fun WifiManualJoin(
    credentials: CameraWifiCredentials,
    onWifiSettings: () -> Unit,
    onContinue: () -> Unit,
    onCopied: (String) -> Unit = {},
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val ssidCopied = stringResource(Res.string.wifi_remote_ssid_copied)
    val passwordCopied = stringResource(Res.string.wifi_remote_password_copied)
    var passwordShown by remember(credentials.ssid, credentials.password) { mutableStateOf(false) }
    // Read in composition so the first frame after the page stops being the target already draws
    // the mask; the effect below makes the hide permanent.
    val shown = passwordShown && LocalGlassNavigationTarget.current
    HidePasswordWhenPageEnds { passwordShown = false }
    GlassCard(Modifier.fillMaxWidth()) {
        Text(
            stringResource(Res.string.wifi_remote_manual_join_hint),
            style = AlphaType.Body,
            color = AlphaTheme.colors.textSecondary,
        )
        WifiCredentialField(
            value = credentials.ssid,
            label = stringResource(Res.string.wifi_remote_network_name),
            copyLabel = stringResource(Res.string.wifi_remote_copy_ssid),
            onCopy = {
                scope.launch {
                    copyToClipboard(clipboard, credentials.ssid, sensitive = false, ssidCopied, onCopied)
                }
            },
        )
        WifiCredentialField(
            value = credentials.password,
            label = stringResource(Res.string.wifi_remote_network_password),
            copyLabel = stringResource(Res.string.wifi_remote_copy_password),
            masked = !shown,
            onCopy = {
                scope.launch {
                    copyToClipboard(clipboard, credentials.password, sensitive = true, passwordCopied, onCopied)
                }
            },
        )
        CapsuleButton(
            text = stringResource(
                if (shown) Res.string.review_hide_wifi_password else Res.string.review_show_wifi_password,
            ),
            onClick = { passwordShown = !passwordShown },
            role = CapsuleRole.Tonal,
            modifier = Modifier.fillMaxWidth(),
            maxLines = 2,
        )
        CapsuleButton(
            text = stringResource(Res.string.wifi_remote_settings),
            onClick = onWifiSettings,
            role = CapsuleRole.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        CapsuleButton(
            text = stringResource(Res.string.wifi_remote_manual_join_continue),
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Drops the revealed password when the page leaves the foreground (ON_STOP: background, lock) or
 * stops being the navigation target (leaving to the device page / a new session). ON_PAUSE alone —
 * a dialog on top, a brief loss of focus — keeps the user's choice.
 */
@Composable
private fun HidePasswordWhenPageEnds(hide: () -> Unit) {
    val latestHide by rememberUpdatedState(hide)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) latestHide()
        }
        lifecycle.addObserver(observer)
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) latestHide()
        onDispose { lifecycle.removeObserver(observer) }
    }
    val leaving = !LocalGlassNavigationTarget.current
    LaunchedEffect(leaving) {
        if (leaving) latestHide()
    }
}

/** Reports [confirmation] only after the clipboard accepted the entry; a refused copy stays silent. */
private suspend fun copyToClipboard(
    clipboard: Clipboard,
    value: String,
    sensitive: Boolean,
    confirmation: String,
    onCopied: (String) -> Unit,
) {
    try {
        clipboard.setClipEntry(wifiCredentialClip(value, sensitive))
        onCopied(confirmation)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Nothing reached the clipboard, so there is nothing to confirm.
    }
}

@Composable
private fun WifiCredentialField(
    value: String,
    label: String,
    copyLabel: String,
    onCopy: () -> Unit,
    masked: Boolean = false,
) {
    GlassTextField(
        value = value,
        onValueChange = {},
        readOnly = true,
        label = label,
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (masked) MaskedPassword else VisualTransformation.None,
        trailing = {
            GlassIconButton(
                icon = painterResource(Res.drawable.content_copy_24px),
                contentDescription = copyLabel,
                onClick = onCopy,
            )
        },
    )
}

internal expect fun wifiCredentialClip(value: String, sensitive: Boolean): ClipEntry
