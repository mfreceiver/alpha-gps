package com.sasch.cameragps.sharednew.ui.device

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.intl.Locale
import java.text.SimpleDateFormat
import java.util.Date

@Composable
internal actual fun formatDeviceInfoReadTime(readAtMillis: Long): String {
    // Prefer the screen's observable Configuration so updates that only change LocalConfiguration
    // recompose immediately without drifting behind process defaults; fall back to the Compose
    // locale (head of the process list, never Locale.getDefault()) only if the config list is empty.
    val locale = LocalConfiguration.current.locales[0]
        ?: java.util.Locale.forLanguageTag(Locale.current.toLanguageTag())
    val timeSkeleton = if (DateFormat.is24HourFormat(LocalContext.current)) "Hm" else "hm"
    val pattern = DateFormat.getBestDateTimePattern(locale, "MMMd$timeSkeleton")
    return SimpleDateFormat(pattern, locale).format(Date(readAtMillis))
}
