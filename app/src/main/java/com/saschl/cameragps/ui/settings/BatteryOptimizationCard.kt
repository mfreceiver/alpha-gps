package com.saschl.cameragps.ui.settings

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.Settings
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.text.HtmlCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import cameragps.sharednew.generated.resources.Res
import cameragps.sharednew.generated.resources.battery_optimization_open_failed
import cameragps.sharednew.generated.resources.battery_optimization_settings_short
import com.sasch.cameragps.sharednew.ui.components.glass.GlassSnackbarHost
import com.sasch.cameragps.sharednew.ui.components.glass.rememberGlassSnackbarHostState
import com.sasch.cameragps.sharednew.ui.settings.SharedBatteryOptimizationCard
import com.saschl.cameragps.R
import com.saschl.cameragps.utils.BatteryOptimizationUtil
import org.jetbrains.compose.resources.stringResource
import timber.log.Timber

@Composable
internal fun BatteryOptimizationCard() {
    val context = LocalContext.current
    val openFailedText = stringResource(Res.string.battery_optimization_open_failed)
    // In-page error notice (no system Toast window); the host draws into the page's GlassBackground.
    val snackbar = rememberGlassSnackbarHostState()
    GlassSnackbarHost(snackbar)

    val shortDescHtml = stringResource(Res.string.battery_optimization_settings_short)
    val shortDescription = remember(shortDescHtml) {
        HtmlCompat.fromHtml(shortDescHtml, HtmlCompat.FROM_HTML_MODE_COMPACT).toAnnotatedString()
    }

    var canOpenAutostart by remember(context) {
        mutableStateOf(BatteryOptimizationUtil.getResolveableComponentName(context) != null)
    }
    fun refreshAutostart() {
        canOpenAutostart = BatteryOptimizationUtil.getResolveableComponentName(context) != null
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshAutostart() }
    DisposableEffect(context) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                refreshAutostart()
            }
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }

    fun openAutostart() {
        val intent = BatteryOptimizationUtil.getResolveableComponentName(context)
        canOpenAutostart = intent != null
        if (intent == null) return
        try {
            intent.data = "package:${context.packageName}".toUri()
            context.startActivity(intent)
            Timber.i("Opened autostart settings")
        } catch (e: Exception) {
            refreshAutostart()
            Timber.e(
                e,
                "Failed to open autostart settings, trying fallback"
            )
            try {
                val fallbackIntent =
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts(
                            "package",
                            context.packageName,
                            null
                        )
                    }
                context.startActivity(fallbackIntent)
                Timber.i("Opened app details settings as fallback")
            } catch (fallbackException: Exception) {
                Timber.e(
                    fallbackException,
                    "Failed to open any settings"
                )
                snackbar.show(openFailedText)
            }
        }
    }

    SharedBatteryOptimizationCard(
        shortDescription = shortDescription,
        expandIcon = { expanded ->
            painterResource(if (expanded) R.drawable.expand_less_24px else R.drawable.expand_more_24px)
        },
        onOpenOptimizationSettings = {
            try {
                val uri = "package:${context.packageName}".toUri()
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    uri
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                Timber.i("Opened battery optimization settings for package: ${context.packageName}")
            } catch (e: Exception) {
                Timber.e(
                    e,
                    "Failed to open battery optimization settings, trying fallback"
                )
                try {
                    val fallbackIntent =
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    context.startActivity(fallbackIntent)
                    Timber.i("Opened general battery optimization settings")
                } catch (fallbackException: Exception) {
                    Timber.e(
                        fallbackException,
                        "Failed to open any battery optimization settings"
                    )
                    snackbar.show(openFailedText)
                }
            }
        },
        onOpenAutostart = if (canOpenAutostart) ::openAutostart else null,
        onOpenAppSettings = {
            try {
                val intent =
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data =
                            Uri.fromParts("package", context.packageName, null)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                context.startActivity(intent)
                Timber.i("Opened app details settings")
            } catch (e: Exception) {
                Timber.e(e, "Failed to open app details settings")
                snackbar.show(openFailedText)
            }
        },
    )
}

/**
 * Extension function to convert Android Spanned (HTML) to Compose AnnotatedString.
 */
private fun Spanned.toAnnotatedString(): AnnotatedString = buildAnnotatedString {
    append(this@toAnnotatedString.toString())
    getSpans(0, length, Any::class.java).forEach { span ->
        val start = getSpanStart(span)
        val end = getSpanEnd(span)
        when (span) {
            is StyleSpan -> {
                when (span.style) {
                    android.graphics.Typeface.BOLD -> addStyle(
                        SpanStyle(fontWeight = FontWeight.Bold),
                        start,
                        end
                    )

                    android.graphics.Typeface.ITALIC -> addStyle(
                        SpanStyle(fontWeight = FontWeight.Normal),
                        start,
                        end
                    )

                    android.graphics.Typeface.BOLD_ITALIC -> addStyle(
                        SpanStyle(fontWeight = FontWeight.Bold),
                        start,
                        end
                    )
                }
            }
        }
    }
}

