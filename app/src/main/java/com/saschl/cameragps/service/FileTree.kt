package com.saschl.cameragps.service

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.sasch.cameragps.sharednew.database.logging.LogRepository
import com.saschl.cameragps.utils.logging.AndroidLogFormatter
import timber.log.Timber

class FileTree(minPriority: Int? = null) : Timber.Tree() {
    companion object {
        val logRepository = LogRepository()

        fun getLogs(): LiveData<List<String>> = AndroidLogFormatter(logRepository).format().asLiveData()

        suspend fun clearLogs() {
            logRepository.clearAllLogs()
        }
    }

    @Volatile
    private var minPriority = minPriority

    private data class StartupLog(
        val timestamp: Long,
        val priority: Int,
        val tag: String?,
        val message: String,
        val throwable: Throwable?,
    )

    private val startupLogs = ArrayDeque<StartupLog>()

    /** Apply the persisted threshold to startup messages once preferences have loaded. */
    fun setMinPriority(priority: Int) {
        synchronized(startupLogs) {
            startupLogs.forEach {
                if (it.priority >= priority) {
                    logRepository.insertLog(
                        it.timestamp, it.priority, it.tag, it.message, it.throwable?.stackTraceToString(),
                    )
                }
            }
            startupLogs.clear()
            minPriority = priority
        }
    }

    override fun isLoggable(tag: String?, priority: Int): Boolean =
        minPriority?.let { priority >= it } ?: true

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        val timestamp = System.currentTimeMillis()
        if (minPriority == null) {
            synchronized(startupLogs) {
                if (minPriority == null) {
                    if (startupLogs.size == 1000) startupLogs.removeFirst()
                    startupLogs.addLast(StartupLog(timestamp, priority, tag, message, t))
                    return
                }
            }
        }
        if (isLoggable(tag, priority)) {
            logRepository.insertLog(timestamp, priority, tag, message, t?.stackTraceToString())
        }
    }
}
