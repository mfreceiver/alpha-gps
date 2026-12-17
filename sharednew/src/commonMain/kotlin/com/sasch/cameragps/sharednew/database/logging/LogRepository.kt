package com.sasch.cameragps.sharednew.database.logging

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** A process-local, bounded log buffer. Updates and clears are atomic across producers. */
class LogRepository {
    private val logs = MutableStateFlow<List<LogEntry>>(emptyList())

    fun insertLog(
        timestamp: Long,
        priority: Int,
        tag: String?,
        message: String,
        exception: String?
    ) {
        // Device identifiers never reach the stored entry: the log page and the clipboard text
        // are built from these entries and rely on the pipeline having redacted them.
        val entry = LogEntry(
            timestamp = timestamp,
            priority = priority,
            tag = tag,
            message = redactDeviceIdentifiers(message),
            exception = exception?.let(::redactDeviceIdentifiers),
        )
        logs.update { current ->
            // Insert after existing entries with the same timestamp, even for out-of-order input.
            var low = 0
            var high = current.size
            while (low < high) {
                val middle = (low + high) / 2
                if (current[middle].timestamp >= timestamp) low = middle + 1
                else high = middle
            }
            val size = if (current.size == 1000) 500 else current.size + 1
            if (low >= size) current.take(size)
            else buildList(size) {
                addAll(current.subList(0, low))
                add(entry)
                addAll(current.subList(low, size - 1))
            }
        }
    }

    fun getRecentLogs(limit: Int = 200): Flow<List<LogEntry>> =
        logs.map { it.take(limit.coerceAtLeast(0)) }.distinctUntilChanged()

    suspend fun clearAllLogs() {
        RemoteDiagnostics.latest.value = emptyList()
        logs.value = emptyList()
    }
}
