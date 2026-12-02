package com.sasch.cameragps.sharednew.ui.device

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal actual fun formatDeviceInfoReadTime(readAtMillis: Long): String {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val timeSkeleton = if (DateFormat.is24HourFormat(LocalContext.current)) "Hm" else "hm"
    val pattern = DateFormat.getBestDateTimePattern(locale, "MMMd$timeSkeleton")
    return SimpleDateFormat(pattern, locale).format(Date(readAtMillis))
}
