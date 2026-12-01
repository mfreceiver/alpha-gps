package com.saschl.cameragps.utils.logging

import android.util.Log
import com.sasch.cameragps.sharednew.database.logging.LogEntry
import com.sasch.cameragps.sharednew.database.logging.LogRepository
import com.sasch.cameragps.sharednew.logging.LogFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.text.SimpleDateFormat
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import java.util.TimeZone

class AndroidLogFormatter(private val logRepository: LogRepository) : LogFormatter {
    override fun format(): Flow<List<String>> = flow {
        val lines = RecentLogLines()
        logRepository.getRecentLogs().collect { entries ->
            emit(lines.format(entries, Locale.getDefault(), TimeZone.getDefault()))
        }
    }.flowOn(Dispatchers.Default)
}

/** A collector owns its formatter and retains strings only for the current display window. */
internal class RecentLogLines {
    private var locale: Locale? = null
    private var formatter: SimpleDateFormat? = null
    private var lines = IdentityHashMap<LogEntry, String>()

    fun format(entries: List<LogEntry>, locale: Locale, timeZone: TimeZone): List<String> {
        val dateFormatter = formatter?.takeIf { this.locale == locale && it.timeZone == timeZone }
            ?: SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", locale).apply {
                this.timeZone = timeZone
                formatter = this
                this@RecentLogLines.locale = locale
                lines.clear()
            }
        val visibleLines = IdentityHashMap<LogEntry, String>(entries.size)
        val formatted = entries.map { entry ->
            val line = lines[entry] ?: formatLine(entry, dateFormatter)
            visibleLines[entry] = line
            line
        }
        lines = visibleLines
        return formatted
    }

    private fun formatLine(entry: LogEntry, formatter: SimpleDateFormat): String {
        val date = formatter.format(Date(entry.timestamp))
        return "[$date] [${priorityToString(entry.priority)}] ${entry.tag ?: "App"}: ${entry.message}" +
            (entry.exception?.let { "\n$it" } ?: "")
    }

    private fun priorityToString(priority: Int): String = when (priority) {
        Log.VERBOSE -> "V"
        Log.DEBUG -> "D"
        Log.INFO -> "I"
        Log.WARN -> "W"
        Log.ERROR -> "E"
        Log.ASSERT -> "A"
        else -> priority.toString()
    }
}
