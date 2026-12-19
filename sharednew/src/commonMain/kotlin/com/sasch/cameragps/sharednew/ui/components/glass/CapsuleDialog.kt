package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.close_24px
import cameragps.sharednew.generated.resources.m0_dialog_close
import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.ui.components.motion.DialogAnchorDistance
import com.sasch.cameragps.sharednew.ui.components.motion.DialogShift
import com.sasch.cameragps.sharednew.ui.components.motion.dialogPanelMotion
import com.sasch.cameragps.sharednew.ui.components.verticalScrollbar
import com.sasch.cameragps.sharednew.ui.theme.AlphaDimens
import com.sasch.cameragps.sharednew.ui.theme.AlphaShapes
import com.sasch.cameragps.sharednew.ui.theme.AlphaSpacing
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import com.sasch.cameragps.sharednew.ui.theme.GlassLevel
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private val dialogLog = logging("CapsuleDialog")
internal const val MISSING_DIALOG_HOST = "CapsuleDialog requires a GlassBackground overlay host"

/** A dialog button: [loading] shows a spinner and ignores clicks (async confirm). */
@Immutable
data class DialogAction(
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val loading: Boolean = false,
)

/**
 * Pure button layout of a dialog, start → end (design `lib3.dlg_btns`): cancel/dismiss on the left as
 * [CapsuleRole.Secondary], confirm on the right as [CapsuleRole.Primary] ([CapsuleRole.Danger] when
 * [destructive]); a single button spans the full width with its own role.
 */
fun dialogButtonRoles(hasDismiss: Boolean, hasConfirm: Boolean, destructive: Boolean): List<CapsuleRole> {
    val confirmRole = if (destructive) CapsuleRole.Danger else CapsuleRole.Primary
    return buildList {
        if (hasDismiss) add(CapsuleRole.Secondary)
        if (hasConfirm) add(confirmRole)
    }
}

/** The bottom capsule row of every dialog: [dismiss] left (secondary), [confirm] right (primary / red). */
@Composable
fun DialogButtonRow(
    confirm: DialogAction?,
    dismiss: DialogAction?,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
) {
    val roles = dialogButtonRoles(dismiss != null, confirm != null, destructive)
    val actions = listOfNotNull(dismiss, confirm)
    if (actions.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val buttonSize = CapsuleSize.Regular
        val sideBySide = actions.size == 2 && actions.all { action ->
            val textWidth = with(density) {
                measurer.measure(action.label, style = AlphaType.Label, maxLines = 1).size.width.toDp()
            }
            val spinnerWidth = if (action.loading) buttonSize.spinnerSize + AlphaSpacing.capsuleIconGap else 0.dp
            textWidth + buttonSize.horizontalPadding * 2 + spinnerWidth <=
                    (maxWidth - AlphaSpacing.dialogButtonGap) / 2
        }
        val buttons: @Composable (Modifier, Int) -> Unit = { buttonModifier, index ->
            val action = actions[index]
            CapsuleButton(
                text = action.label,
                onClick = action.onClick,
                modifier = buttonModifier,
                role = roles[index],
                size = buttonSize,
                enabled = action.enabled,
                loading = action.loading,
                maxLines = if (sideBySide) 1 else Int.MAX_VALUE,
                verticalPadding = if (sideBySide) 0.dp else 8.dp,
            )
        }
        if (sideBySide) {
            Row(horizontalArrangement = Arrangement.spacedBy(AlphaSpacing.dialogButtonGap)) {
                actions.indices.forEach { buttons(Modifier.weight(1f), it) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(AlphaSpacing.dialogButtonGap)) {
                actions.indices.forEach { buttons(Modifier.fillMaxWidth(), it) }
            }
        }
    }
}

/**
 * Confirmation dialog (design page 9): optional icon, centred title and message, capsule row.
 * Example — remove a camera:
 * ```
 * CapsuleDialog(
 *     onDismissRequest = onCancel,
 *     title = stringResource(Res.string.device_remove_confirm_title),
 *     message = stringResource(Res.string.device_remove_confirm_message, name),
 *     dismiss = DialogAction(stringResource(Res.string.cancel_button), onCancel),
 *     confirm = DialogAction(stringResource(Res.string.remove), onRemove),
 *     destructive = true,
 * )
 * ```
 */
@Composable
fun CapsuleDialog(
    onDismissRequest: () -> Unit,
    title: String,
    message: String?,
    confirm: DialogAction?,
    dismiss: DialogAction?,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    icon: Painter? = null,
    iconTint: Color = Color.Unspecified,
    anchor: GlassAnchorState? = null,
) {
    CapsuleDialog(
        onDismissRequest = onDismissRequest,
        confirm = confirm,
        dismiss = dismiss,
        modifier = modifier,
        title = title,
        icon = icon,
        iconTint = iconTint,
        destructive = destructive,
        centered = true,
        anchor = anchor,
    ) {
        if (message != null) {
            Text(
                message,
                style = AlphaType.Body,
                color = AlphaTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The single dialog container of the app: G3 glass panel (radius 28, ≤ 318 dp wide) over a scrim,
 * content slot, capsule row at the bottom. Form / info dialogs (rename, Ⓘ) keep [centered] false.
 *
 * - Scrim tap and system back call [onDismissRequest] — wire it to the same thing as the left
 *   (cancel) button. Disable with [dismissOnScrimClick] / [dismissOnBack] while busy.
 * - [onClose] adds a ✕ at the top end, in a header row shared with [title] (never overlapping the
 *   content; info dialogs: ✕ instead of an OK button).
 * - Place it inside a [GlassBackground] for same-window blur and modal keyboard focus.
 * - [anchor] returns focus to the trigger and gives a nearby non-destructive panel its entry edge.
 * - The content scrolls when the window is short (landscape, IME); the buttons stay visible.
 */
@Composable
fun CapsuleDialog(
    onDismissRequest: () -> Unit,
    confirm: DialogAction?,
    dismiss: DialogAction?,
    modifier: Modifier = Modifier,
    title: String? = null,
    icon: Painter? = null,
    iconTint: Color = Color.Unspecified,
    destructive: Boolean = false,
    centered: Boolean = false,
    onClose: (() -> Unit)? = null,
    dismissOnBack: Boolean = true,
    dismissOnScrimClick: Boolean = true,
    anchor: GlassAnchorState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalGlassOverlayHost.current
    if (host == null) {
        LaunchedEffect(Unit) { dialogLog.w { MISSING_DIALOG_HOST } }
        return
    }
    if (!destructive) anchor?.press?.HandOff()
    GlassOverlay(
        host,
        scrim = AlphaTheme.colors.scrim,
        returnFocus = anchor?.focusHandle,
        replacementKey = LocalDialogOverlayKey.current,
        depthRole = OverlayDepthRole.Modal,
    ) { entry ->
        val onDismissRequest = host.guardAction(entry, onDismissRequest)
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = dismissOnBack,
            onBackCompleted = onDismissRequest,
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(dismissOnScrimClick, onDismissRequest) {
                    detectTapGestures { if (dismissOnScrimClick) onDismissRequest() }
                }
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            OverlayPanel(
                entry, AlphaShapes.dialog, modifier.widthIn(max = AlphaDimens.dialogWidth).fillMaxWidth(),
                panelMotion = { panel ->
                    dialogPanelMotion(anchor?.bounds.takeUnless { destructive }, panel, DialogShift.toPx(), DialogAnchorDistance.toPx())
                },
            ) { motion ->
                CapsuleDialogPanel(
                    confirm = confirm?.let { it.copy(onClick = host.guardAction(entry, it.onClick)) },
                    dismiss = dismiss?.let { it.copy(onClick = host.guardAction(entry, it.onClick)) },
                    modifier = motion,
                    title = title,
                    icon = icon,
                    iconTint = iconTint,
                    destructive = destructive,
                    centered = centered,
                    onClose = onClose?.let { host.guardAction(entry, it) },
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun CapsuleDialogPanel(
    confirm: DialogAction?,
    dismiss: DialogAction?,
    modifier: Modifier,
    title: String?,
    icon: Painter?,
    iconTint: Color,
    destructive: Boolean,
    centered: Boolean,
    onClose: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = AlphaTheme.colors
    val horizontal = if (centered) Alignment.CenterHorizontally else Alignment.Start
    val panelFocus = rememberModalPanelFocus()
    GlassSurface(
        modifier = modifier
            // Swallow taps so they do not reach the scrim.
            .pointerInput(Unit) { detectTapGestures { } }
            .semantics {
                isTraversalGroup = true
                if (title != null) paneTitle = title
            }
            .modalPanelFocus(panelFocus),
        level = GlassLevel.Modal,
        shape = AlphaShapes.dialog,
    ) {
        Column(Modifier.padding(PaddingValues(AlphaSpacing.dialogPadding)), horizontalAlignment = horizontal) {
            if (onClose != null) {
                // ✕ sits in its own header row (title | ✕), so it can never overlap the content.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (title != null) {
                        DialogTitle(title, centered = false, modifier = Modifier.weight(1f))
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    GlassIconButton(
                        icon = painterResource(Res.drawable.close_24px),
                        contentDescription = stringResource(Res.string.m0_dialog_close),
                        onClick = onClose,
                        // Optically align the glyph (not the 48 dp touch box) with the content edge.
                        modifier = Modifier.offset(x = 12.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            val bodyScroll = rememberScrollState()
            Column(
                // Own focus level: a focus return reaches the element inside the scrolling content.
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScrollbar(bodyScroll.scrollIndicatorState)
                    .overlayFocusLevel()
                    .verticalScroll(bodyScroll),
                horizontalAlignment = horizontal,
            ) {
                if (icon != null) {
                    Image(
                        icon,
                        contentDescription = null,
                        modifier = Modifier.size(40.dp),
                        colorFilter = ColorFilter.tint(
                            when {
                                iconTint.isSpecified -> iconTint
                                destructive -> colors.danger
                                else -> colors.accent
                            },
                        ),
                    )
                    Spacer(Modifier.height(16.dp))
                }
                if (title != null && onClose == null) {
                    DialogTitle(title, centered = centered, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(12.dp))
                }
                CompositionLocalProvider(LocalDialogOverlayKey provides null) { content() }
            }
            if (confirm != null || dismiss != null) {
                Spacer(Modifier.height(24.dp))
                DialogButtonRow(confirm = confirm, dismiss = dismiss, destructive = destructive)
            }
        }
    }
}

@Composable
private fun DialogTitle(title: String, centered: Boolean, modifier: Modifier) {
    Text(
        title,
        style = AlphaType.Heading,
        color = AlphaTheme.colors.textPrimary,
        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        modifier = modifier.semantics { heading() },
    )
}
