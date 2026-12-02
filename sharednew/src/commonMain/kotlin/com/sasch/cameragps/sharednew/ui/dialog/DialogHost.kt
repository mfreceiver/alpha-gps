package com.sasch.cameragps.sharednew.ui.dialog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalDialogOverlayKey = staticCompositionLocalOf<Any?> { null }

private data class DialogOverlayKey(val queue: DialogQueue<*>, val slot: Long)

/**
 * Renders only the first request in [queue]. The content decides when to call
 * its dismiss callback (for example, after an asynchronous action finishes).
 * Hiding or removing the host leaves requests queued for its next appearance.
 *
 * The content should render the app's single dialog container,
 * [com.sasch.cameragps.sharednew.ui.components.glass.CapsuleDialog] (glass panel + capsule buttons,
 * cancel left / confirm right), passing `dismiss` as both `onDismissRequest` and the cancel action:
 * ```
 * DialogHost(queue) { request, dismiss ->
 *     CapsuleDialog(
 *         onDismissRequest = dismiss,
 *         title = request.title,
 *         message = request.message,
 *         dismiss = DialogAction(cancelLabel, dismiss),
 *         confirm = DialogAction(okLabel, { request.onConfirm(); dismiss() }),
 *     )
 * }
 * ```
 */
@Composable
fun <T : Any> DialogHost(
    queue: DialogQueue<T>,
    canShow: Boolean = true,
    content: @Composable (dialog: T, dismiss: () -> Unit) -> Unit,
) {
    if (!canShow) return
    val request = queue.activeRequest ?: return
    val overlayKey = DialogOverlayKey(queue, currentCompositeKeyHashCode)
    key(queue, request) {
        CompositionLocalProvider(LocalDialogOverlayKey provides overlayKey) {
            content(request.dialog) { queue.dismiss(request) }
        }
    }
}
