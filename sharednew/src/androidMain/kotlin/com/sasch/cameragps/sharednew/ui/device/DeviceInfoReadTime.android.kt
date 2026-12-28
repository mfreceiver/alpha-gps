package com.sasch.cameragps.sharednew.ui.device

import android.os.LocaleList
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Date

@Composable
internal actual fun formatDeviceInfoReadTime(readAtMillis: Long): String {
    // Prefer the screen's observable Configuration so updates that only change LocalConfiguration
    // recompose immediately without drifting behind process defaults; fall back to the process
    // locale only if the config list is empty.
    val locale = LocalConfiguration.current.locales[0]
        ?: LocaleList.getDefault()[0]
    val timeSkeleton = if (DateFormat.is24HourFormat(LocalContext.current)) "Hm" else "hm"
    val pattern = DateFormat.getBestDateTimePattern(locale, "MMMd$timeSkeleton")
    return SimpleDateFormat(pattern, locale).format(Date(readAtMillis))
}
