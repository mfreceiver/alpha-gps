package com.sasch.cameragps.sharednew.ui.help

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.review_link_open_failed
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHostState
import kotlin.coroutines.cancellation.CancellationException
import org.jetbrains.compose.resources.stringResource

/**
 * Opens web addresses for one page and reports a failure in that page's [snackbar].
 *
 * A tap only reaches [androidx.compose.ui.platform.UriHandler.openUri]; nothing is opened while
 * composing. When no app can take the address, or the platform refuses it, one in-page bar says so:
 * there is no system window, no automatic retry, and nothing is logged, because an address can
 * carry a private query that must not end up in a message. A success shows nothing at all.
 *
 * Cancellation is not a failure and is rethrown unchanged.
 */
@Composable
fun rememberOpenExternalLink(snackbar: GlassSnackbarHostState): (String) -> Unit {
    val handler = LocalUriHandler.current
    val failedText = stringResource(Res.string.review_link_open_failed)
    return remember(handler, snackbar, failedText) {
        { url: String ->
            try {
                handler.openUri(url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                snackbar.show(failedText)
            }
        }
    }
}
