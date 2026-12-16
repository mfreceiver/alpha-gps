package com.sasch.cameragps.sharednew.ui.permissions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.app_settings
import cameragps.sharednew.generated.resources.background_location_required_error
import cameragps.sharednew.generated.resources.bluetooth_connect_grant_button
import cameragps.sharednew.generated.resources.bluetooth_connect_permanently_denied
import cameragps.sharednew.generated.resources.bluetooth_connect_required_desc
import cameragps.sharednew.generated.resources.bluetooth_connect_required_title
import cameragps.sharednew.generated.resources.camera_gps_permissions
import cameragps.sharednew.generated.resources.continue_anyway
import cameragps.sharednew.generated.resources.permissions_required_app_error
import cameragps.sharednew.generated.resources.step1_desc
import cameragps.sharednew.generated.resources.step1_grant
import cameragps.sharednew.generated.resources.step1_granted
import cameragps.sharednew.generated.resources.step1_missing
import cameragps.sharednew.generated.resources.step1_title
import cameragps.sharednew.generated.resources.step2_android10_warning
import cameragps.sharednew.generated.resources.step2_desc
import cameragps.sharednew.generated.resources.step2_grant
import cameragps.sharednew.generated.resources.step2_granted
import cameragps.sharednew.generated.resources.step2_title
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleRole
import com.sasch.cameragps.sharednew.ui.components.glass.GlassBackground
import com.sasch.cameragps.sharednew.ui.components.glass.GlassCard
import com.sasch.cameragps.sharednew.ui.components.glass.StatusBadge
import com.sasch.cameragps.sharednew.ui.components.glass.StatusTone
import com.sasch.cameragps.sharednew.ui.components.motion.MotionEnter
import com.sasch.cameragps.sharednew.ui.components.motion.motionReplacement
import com.sasch.cameragps.sharednew.ui.components.motion.rememberCompositionSettled
import com.sasch.cameragps.sharednew.ui.components.verticalScrollbar
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import org.jetbrains.compose.resources.stringResource

/** Permission instructions. The platform owns grant eligibility and runs the request callbacks. */
@Composable
fun SharedLocationPermissionContent(
    foregroundGranted: Boolean,
    backgroundGranted: Boolean,
    denied: Boolean,
    revokedDescriptions: List<String>,
    onGrantForeground: () -> Unit,
    onGrantBackground: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onContinueAnyway: () -> Unit,
    rationale: @Composable () -> Unit,
) {
    val settled = rememberCompositionSettled()
    val colors = AlphaTheme.colors
    val error = when {
        revokedDescriptions.isNotEmpty() -> stringResource(
            Res.string.permissions_required_app_error,
            revokedDescriptions.joinToString(),
        )
        foregroundGranted && !backgroundGranted -> stringResource(Res.string.background_location_required_error)
        else -> ""
    }

    PermissionPage(stringResource(Res.string.camera_gps_permissions)) {
        PermissionStepCard(
            title = stringResource(Res.string.step1_title),
            description = stringResource(Res.string.step1_desc),
            granted = foregroundGranted,
            grantedText = stringResource(Res.string.step1_granted),
            grantLabel = stringResource(Res.string.step1_grant),
            onGrant = onGrantForeground,
        ) {
            val revoked = revokedDescriptions.joinToString("\n") { " - $it" }
            Text(
                text = stringResource(Res.string.step1_missing) + "\n" + revoked,
                style = AlphaType.Caption,
                color = colors.textSecondary,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
        }

        if (foregroundGranted) {
            MotionEnter(settled, Modifier.fillMaxWidth()) {
                PermissionStepCard(
                    title = stringResource(Res.string.step2_title),
                    description = stringResource(Res.string.step2_desc),
                    granted = backgroundGranted,
                    grantedText = stringResource(Res.string.step2_granted),
                    grantLabel = stringResource(Res.string.step2_grant),
                    onGrant = onGrantBackground,
                ) {
                    Text(
                        text = stringResource(Res.string.step2_android10_warning),
                        style = AlphaType.Caption,
                        color = colors.warningText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
        }

        if (denied && error.isNotBlank()) {
            MotionEnter(settled) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(AlphaDimens.cardGap),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PermissionError(error)
                    // Opening the system settings is the way out, not the primary action here.
                    CapsuleButton(
                        text = stringResource(Res.string.app_settings),
                        onClick = onOpenAppSettings,
                        role = CapsuleRole.Secondary,
                    )
                    CapsuleButton(
                        text = stringResource(Res.string.continue_anyway),
                        onClick = onContinueAnyway,
                        role = CapsuleRole.Secondary,
                    )
                }
            }
        }

        rationale()
    }
}

@Composable
fun SharedBluetoothPermissionContent(
    showSettings: Boolean,
    onGrant: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val settled = rememberCompositionSettled()
    val deniedText = stringResource(Res.string.bluetooth_connect_permanently_denied)
    // Keep the text replacement history while the current explanation is absent.
    val errorMotion = Modifier.motionReplacement(showSettings)
    PermissionPage(stringResource(Res.string.bluetooth_connect_required_title)) {
        GlassCard(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(Res.string.bluetooth_connect_required_desc),
                    style = AlphaType.Body,
                    color = AlphaTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                CapsuleButton(text = stringResource(Res.string.bluetooth_connect_grant_button), onClick = onGrant)
            }
        }
        if (showSettings) {
            PermissionError(deniedText, errorMotion)
            MotionEnter(settled) {
                CapsuleButton(
                    text = stringResource(Res.string.app_settings),
                    onClick = onOpenAppSettings,
                    role = CapsuleRole.Secondary,
                )
            }
        }
    }
}

/** Width-limited permission page using the surrounding window backdrop. */
@Composable
private fun PermissionPage(title: String, content: @Composable ColumnScope.() -> Unit) {
    val scrollState = rememberScrollState()
    GlassBackground(Modifier.fillMaxSize(), contentIsBackdropSource = false) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScrollbar(scrollState.scrollIndicatorState)
                    .verticalScroll(scrollState)
                    .padding(AlphaDimens.screenMargin),
                verticalArrangement = Arrangement.spacedBy(AlphaDimens.cardGap),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = title,
                    style = AlphaType.Title,
                    color = AlphaTheme.colors.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 4.dp).semantics { heading() },
                )
                content()
            }
        }
    }
}

@Composable
private fun PermissionStepCard(
    title: String,
    description: String,
    granted: Boolean,
    grantedText: String,
    grantLabel: String,
    onGrant: () -> Unit,
    pending: @Composable () -> Unit,
) {
    val colors = AlphaTheme.colors
    GlassCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = AlphaType.Heading, color = colors.textPrimary, textAlign = TextAlign.Center)
            Text(description, style = AlphaType.Body, color = colors.textSecondary, textAlign = TextAlign.Center)
            if (!granted) pending()
            Box(
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = AlphaDimens.minTouchTarget),
                contentAlignment = Alignment.Center,
            ) {
                if (granted) {
                    StatusBadge(
                        text = grantedText,
                        tone = StatusTone.Success,
                        // The granted badge is the result a screen reader waits for; it is the one
                        // node announced, never the whole page.
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else {
                    CapsuleButton(text = grantLabel, onClick = onGrant)
                }
            }
        }
    }
}

@Composable
private fun PermissionError(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = AlphaType.Caption,
        color = AlphaTheme.colors.danger,
        textAlign = TextAlign.Center,
        // Announced when it appears or its text changes; the surrounding page stays silent.
        modifier = modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}
