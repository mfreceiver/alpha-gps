package com.saschl.cameragps.ui.about

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.m9_about_licenses_entry
import cameragps.sharednew.generated.resources.m9_licenses_intro
import cameragps.sharednew.generated.resources.m9_licenses_load_failed
import cameragps.sharednew.generated.resources.review_license_loading
import cameragps.sharednew.generated.resources.review_license_missing
import cameragps.sharednew.generated.resources.try_again
import com.sasch.cameragps.sharednew.ui.components.glass.CapsuleButton
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressCircle
import com.sasch.cameragps.sharednew.ui.components.glass.GlassProgressSize
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSurface
import com.sasch.cameragps.sharednew.ui.components.glass.isScrolledUnderTopBar
import com.sasch.cameragps.sharednew.ui.components.motion.hostedContentReplacement
import com.sasch.cameragps.sharednew.ui.components.page.GlassPageScaffold
import com.sasch.cameragps.sharednew.ui.components.verticalScrollbar
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsColumn
import com.sasch.cameragps.sharednew.ui.settings.SharedSettingsNavRow
import com.sasch.cameragps.sharednew.ui.theme.AlphaTheme
import com.sasch.cameragps.sharednew.ui.theme.AlphaType
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** List of components with their licenses; tapping an item opens its bundled full license text. */
@Composable
fun LicensesScreen(onBackClick: () -> Unit, onOpenLicense: (String) -> Unit) {
    val scrollState = rememberScrollState()
    GlassPageScaffold(
        title = stringResource(Res.string.m9_about_licenses_entry),
        onBackClick = onBackClick,
        scrolled = scrollState.isScrolledUnderTopBar,
    ) { padding ->
        SharedSettingsColumn(Modifier.fillMaxSize(), state = scrollState, contentPadding = padding) {
            BodyText(stringResource(Res.string.m9_licenses_intro))
            LicenseCatalog.entries.forEach { entry ->
                val purpose = entry.purpose?.let { stringResource(it) }
                SharedSettingsNavRow(
                    title = entry.name,
                    description = listOfNotNull(entry.licenseName, purpose).joinToString(" · "),
                    onClick = { onOpenLicense(entry.id) },
                )
            }
        }
    }
}

/** What the full-text page shows for one catalog entry. */
internal sealed interface LicenseTextState {
    /** The id is not in the [LicenseCatalog]: nothing to read and nothing to retry. */
    data object Missing : LicenseTextState

    data object Loading : LicenseTextState

    data class Ready(val text: String) : LicenseTextState

    /** The bundled file could not be read, or is empty; the reader can try again. */
    data object Failed : LicenseTextState
}

/**
 * Resolves [entry] to its full text through [read], which is handed the entry's bundled asset file
 * name and nothing else. An unreadable or empty file is [LicenseTextState.Failed]. Cancellation of
 * the caller is not an I/O failure and propagates unchanged.
 */
internal suspend fun loadLicenseText(
    entry: LicenseEntry?,
    read: suspend (String) -> String,
): LicenseTextState {
    if (entry == null) return LicenseTextState.Missing
    return try {
        val text = read(entry.assetFile)
        if (text.isBlank()) LicenseTextState.Failed else LicenseTextState.Ready(text)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (unreadable: IOException) {
        LicenseTextState.Failed
    }
}

/** Full license text of one component, read from the bundled assets (no network). */
@Composable
fun LicenseTextScreen(licenseId: String?, gplText: Boolean = false, onBackClick: () -> Unit) {
    val entry = if (gplText) LicenseCatalog.find("app") else licenseId?.let(LicenseCatalog::find)
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    // Another id or a retry starts from Loading in a fresh producer, so the previous text can
    // never flash back before the new read lands.
    val state by key(entry?.id, attempt) {
        produceState<LicenseTextState>(initialValue = LicenseTextState.Loading, entry) {
            value = loadLicenseText(entry) { asset ->
                withContext(Dispatchers.IO) {
                    context.assets.open("licenses/$asset").bufferedReader().use { it.readText() }
                }
            }
        }
    }
    val scrollState = rememberScrollState()
    GlassPageScaffold(
        title = entry?.let { "${it.name} · ${it.licenseName}" } ?: stringResource(Res.string.m9_about_licenses_entry),
        onBackClick = onBackClick,
        scrolled = scrollState.isScrolledUnderTopBar,
    ) { padding ->
        GlassSurface(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            val shown = state
            Box(Modifier.fillMaxSize().hostedContentReplacement(shown::class)) {
                when (shown) {
                    is LicenseTextState.Ready -> SelectionContainer(Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .verticalScrollbar(scrollState.scrollIndicatorState)
                                .verticalScroll(scrollState)
                                .padding(padding)
                                .padding(bottom = 16.dp)
                        ) {
                            Text(
                                text = shown.text,
                                style = AlphaType.Mono,
                                color = AlphaTheme.colors.textSecondary,
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                            )
                        }
                    }

                    LicenseTextState.Loading -> LicenseNotice(padding) {
                        GlassProgressCircle(size = GlassProgressSize.Large)
                        Text(
                            text = stringResource(Res.string.review_license_loading),
                            style = AlphaType.Body,
                            color = AlphaTheme.colors.textSecondary,
                        )
                    }

                    // Nothing to retry: the entry is not one this build bundles.
                    LicenseTextState.Missing -> LicenseNotice(padding) {
                        Text(
                            text = stringResource(Res.string.review_license_missing),
                            style = AlphaType.Body,
                            color = AlphaTheme.colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }

                    LicenseTextState.Failed -> LicenseNotice(padding) {
                        Text(
                            text = stringResource(Res.string.m9_licenses_load_failed),
                            style = AlphaType.Body,
                            color = AlphaTheme.colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                        CapsuleButton(text = stringResource(Res.string.try_again), onClick = { attempt++ })
                    }
                }
            }
        }
    }
}

/** Centres a short notice in the area the full text otherwise scrolls in. */
@Composable
private fun LicenseNotice(padding: PaddingValues, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        content()
    }
}
