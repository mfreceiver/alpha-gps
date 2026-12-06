package com.sasch.cameragps.sharednew.ui.device

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.intl.Locale
import java.text.SimpleDateFormat
import java.util.Date

@Composable
internal actual fun formatDeviceInfoReadTime(readAtMillis: Long): String {
    // The Compose locale is the app language: applying one puts it at the head of the process
    // locale list (AppCompatDelegate below API 33, the framework's configuration change handling
    // from API 33 on) and composes the screen again. The platform locale only supplies the
    // pattern and the month names.
    val locale = java.util.Locale.forLanguageTag(Locale.current.toLanguageTag())
    val timeSkeleton = if (DateFormat.is24HourFormat(LocalContext.current)) "Hm" else "hm"
    val pattern = DateFormat.getBestDateTimePattern(locale, "MMMd$timeSkeleton")
    return SimpleDateFormat(pattern, locale).format(Date(readAtMillis))
}
