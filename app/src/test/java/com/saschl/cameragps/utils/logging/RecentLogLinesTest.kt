package com.saschl.cameragps.utils.logging

import android.util.Log
import com.sasch.cameragps.sharednew.database.logging.LogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class RecentLogLinesTest {
    @Test
    fun `only formats new entries within a window and detects time zone and locale changes`() {
        val formatter = RecentLogLines()
        val utc = TimeZone.getTimeZone("UTC")
        val existing = LogEntry(timestamp = 0, priority = Log.ERROR, tag = null, message = "error", exception = "cause")
        val initial = formatter.format(listOf(existing), Locale.US, utc).single()
        assertEquals("[1970-01-01 00:00:00.000] [E] App: error\ncause", initial)

        val newest = existing.copy(timestamp = 1, tag = "Test", message = "new", exception = null)
        val updated = formatter.format(listOf(newest, existing), Locale.US, utc)
        assertEquals("[1970-01-01 00:00:00.001] [E] Test: new", updated.first())
        assertSame(initial, updated.last())

        val west = TimeZone.getTimeZone("GMT-03:00")
        val retimed = formatter.format(listOf(existing), Locale.US, west).single()
        assertEquals("[1969-12-31 21:00:00.000] [E] App: error\ncause", retimed)
        val localized = formatter.format(listOf(existing), Locale.FRANCE, west).single()
        assertNotSame(retimed, localized)
        assertEquals(emptyList<String>(), formatter.format(emptyList(), Locale.FRANCE, west))
        assertNotSame(localized, formatter.format(listOf(existing), Locale.FRANCE, west).single())
    }
}
