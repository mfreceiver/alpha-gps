package com.sasch.cameragps.sharednew.database.logging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LogRepositoryTest {
    @Test
    fun keepsStableEqualTimestampOrderAndDropsAnOlderEntryAtTheTrimBoundary() = runTest {
        val repository = LogRepository()
        repeat(1000) { repository.insertLog((it / 2).toLong(), 4, null, "$it", null) }
        repository.insertLog(-1, 4, null, "too old", null)
        val expected = (499 downTo 250).flatMap { listOf(it * 2, it * 2 + 1) }.map(Int::toString)
        assertEquals(expected, repository.getRecentLogs(2000).first().map { it.message })
    }

    @Test
    fun preservesAllOutOfOrderWritesFromConcurrentProducers() = runTest {
        val repository = LogRepository()
        coroutineScope {
            repeat(4) { producer ->
                launch(Dispatchers.Default) {
                    repeat(200) { index ->
                        val timestamp = (index * 4 + producer).toLong()
                        repository.insertLog(timestamp, 4, null, "$timestamp", null)
                    }
                }
            }
        }
        assertEquals((799L downTo 0L).toList(), repository.getRecentLogs(1000).first().map { it.timestamp })
    }

    @Test
    fun trimsToNewest500OnlyAfterExceeding1000AndClears() = runTest {
        val repository = LogRepository()
        repeat(1000) { repository.insertLog(it.toLong(), 4, null, "$it", null) }
        assertEquals(1000, repository.getRecentLogs(2000).first().size)
        assertEquals((999 downTo 800).map(Int::toString), repository.getRecentLogs().first().map { it.message })

        repository.insertLog(1000, 4, null, "1000", null)
        val trimmed = repository.getRecentLogs(2000).first()
        assertEquals(500, trimmed.size)
        assertEquals((1000 downTo 501).map(Int::toString), trimmed.map { it.message })

        repository.clearAllLogs()
        assertTrue(repository.getRecentLogs().first().isEmpty())
        assertTrue(LogRepository().getRecentLogs().first().isEmpty())
    }

    @Test
    fun storesTheMessageAndTheExceptionWithDeviceIdentifiersRedacted() = runTest {
        val repository = LogRepository()
        repository.insertLog(
            1,
            6,
            "AndroidBleTransport",
            "SecurityException while connecting to device AA:BB:CC:DD:EE:FF",
            "java.lang.SecurityException: no permission for CC:DD:EE:FF:00:11 (id=7)\n" +
                "\tat com.example.Foo.bar(Foo.kt:1)"
        )
        repository.insertLog(2, 4, null, "Connected with status 0 at 12:34:56, attempt=3", null)

        val redacted = repository.getRecentLogs().first().single { it.timestamp == 1L }
        assertEquals(
            "SecurityException while connecting to device ••:••:••:••:••:FF",
            redacted.message
        )
        assertEquals(
            "java.lang.SecurityException: no permission for ••:••:••:••:••:11 (id=•••)\n" +
                "\tat com.example.Foo.bar(Foo.kt:1)",
            redacted.exception
        )

        val plain = repository.getRecentLogs().first().single { it.timestamp == 2L }
        assertEquals("Connected with status 0 at 12:34:56, attempt=3", plain.message)
        assertEquals(null, plain.exception)
    }
}
