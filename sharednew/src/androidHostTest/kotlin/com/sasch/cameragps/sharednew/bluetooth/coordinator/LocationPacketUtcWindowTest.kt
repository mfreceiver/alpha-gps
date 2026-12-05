package com.sasch.cameragps.sharednew.bluetooth.coordinator

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Host-side checks of the clock-dependent half of the location packet. The builder
 * reads the system clock itself, so every call is bracketed with [Instant.now] and
 * the packet must carry one whole UTC second from inside its own bracket. The
 * candidate set is built from java.time alone and compared as a whole; nothing here
 * reads a production constant.
 */
class LocationPacketUtcWindowTest {
    @Test
    fun dateAndTimeAreWholeUtcSecondsInsideTheCallWindow() {
        assertUtcWindow("without zone", LocationDataConfig(shouldSendTimeZoneAndDst = false))
        assertUtcWindow("with zone", LocationDataConfig(shouldSendTimeZoneAndDst = true))
    }

    @Test
    fun packetClockIgnoresJvmDefaultTimeZone() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
            assertUtcWindow("without zone", LocationDataConfig(shouldSendTimeZoneAndDst = false))
            assertUtcWindow("with zone", LocationDataConfig(shouldSendTimeZoneAndDst = true))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun zoneSuffixCarriesSignedStandardThenDstOffsetMinutes() {
        val cases = listOf(
            ZoneCase("America/St_Johns", "2024-07-15T12:00:00Z", "FF 2E 00 3C"),
            ZoneCase("Australia/Lord_Howe", "2024-01-15T12:00:00Z", "02 76 00 1E"),
            ZoneCase("UTC", "2024-07-15T12:00:00Z", "00 00 00 00"),
        )
        for (case in cases) {
            val info = PlatformTimeZoneInfo(Instant.parse(case.utc), ZoneId.of(case.zone))
            val zoned = LocationPacketBuilder.buildLocationDataPacket(
                LocationDataConfig(shouldSendTimeZoneAndDst = true),
                0.0,
                0.0,
                info,
            )
            assertEquals(95, zoned.size, "${case.zone}: packet length with zone")
            assertBytes("${case.zone}: zone suffix", zoned, 91, case.expected)

            val basic = LocationPacketBuilder.buildLocationDataPacket(
                LocationDataConfig(shouldSendTimeZoneAndDst = false),
                0.0,
                0.0,
                info,
            )
            assertEquals(91, basic.size, "${case.zone}: packet length without zone")
        }
    }

    private fun assertUtcWindow(label: String, config: LocationDataConfig) {
        val before = Instant.now()
        val packet = LocationPacketBuilder.buildLocationDataPacket(config, 0.0, 0.0, PlatformTimeZoneInfo())
        val after = Instant.now()
        val window = Duration.between(before, after)
        if (window.isNegative) {
            // Without this the candidate range below is empty and a clock that was set back would be
            // reported as a wrongly encoded date.
            fail(
                "$label: clock precondition failed (时钟前提失败): the host clock went backwards during the " +
                    "call, so the date bytes cannot be judged (before=$before, after=$after)"
            )
        }
        if (window > Duration.ofSeconds(2)) {
            fail(
                "$label: clock precondition failed (时钟前提失败): the call took ${window.toMillis()} ms, " +
                    "more than the 2 s this check allows, so the date bytes cannot be judged " +
                    "(before=$before, after=$after)"
            )
        }
        val candidates = (before.epochSecond..after.epochSecond).map { utcBytes(Instant.ofEpochSecond(it)) }
        if (packet.size < 26) {
            fail("$label: the packet has only ${packet.size} bytes, so the date/time bytes[19..25] are missing")
        }
        val actual = packet.copyOfRange(19, 26)
        assertTrue(
            candidates.any { it.contentEquals(actual) },
            "$label: date/time bytes[19..25] = ${hex(actual)} are not one whole UTC second of the call " +
                "window; candidates: ${candidates.map { hex(it) }} (before=$before, after=$after)",
        )
    }

    /** Year high, year low, month, day of month, hour, minute and second, as java.time reports them for UTC. */
    private fun utcBytes(instant: Instant): ByteArray {
        val utc = instant.atZone(ZoneOffset.UTC)
        return byteArrayOf(
            (utc.year shr 8).toByte(),
            utc.year.toByte(),
            utc.monthValue.toByte(),
            utc.dayOfMonth.toByte(),
            utc.hour.toByte(),
            utc.minute.toByte(),
            utc.second.toByte(),
        )
    }

    private fun assertBytes(label: String, packet: ByteArray, start: Int, expectedText: String) {
        val expected = bytes(expectedText)
        val end = start + expected.size
        if (packet.size < end) {
            fail("$label: the packet has only ${packet.size} bytes, so bytes[$start..${end - 1}] are missing")
        }
        val actualText = (start until end).joinToString(" ") { hex(packet[it]) }
        for (offset in expected.indices) {
            if (packet[start + offset] != expected[offset]) {
                fail(
                    "$label: byte[${start + offset}] expected ${hex(expected[offset])} but was " +
                        "${hex(packet[start + offset])}; bytes[$start..${end - 1}] expected " +
                        "<$expectedText> but was <$actualText>"
                )
            }
        }
    }

    private fun bytes(hexText: String): ByteArray =
        hexText.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { hex(it) }

    /** Two hex digits of the unsigned value, so 0xFC is never reported as -4. */
    private fun hex(byte: Byte): String {
        val value = byte.toInt() and 0xFF
        return HEX_DIGITS[value shr 4].toString() + HEX_DIGITS[value and 0x0F]
    }

    private data class ZoneCase(val zone: String, val utc: String, val expected: String)

    private companion object {
        const val HEX_DIGITS = "0123456789ABCDEF"
    }
}
