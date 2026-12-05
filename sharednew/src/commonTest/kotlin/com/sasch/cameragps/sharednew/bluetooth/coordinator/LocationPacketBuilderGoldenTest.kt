package com.sasch.cameragps.sharednew.bluetooth.coordinator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlin.time.Instant

/**
 * Byte reference for the location packet that shares nothing with the builder: every
 * expected value is literal hex text converted by private helpers below, never a
 * production constant, so a wrong header, scale or byte order cannot drag the
 * expectation along. Header, coordinates and padding go through the public entry. The
 * fixed-instant cases go through the internal entry the public one hands over to, so the
 * whole packet, date and zone suffix included, is compared without reading the clock.
 */
class LocationPacketBuilderGoldenTest {
    @Test
    fun headerAndLength() {
        val basic = LocationPacketBuilder.buildLocationDataPacket(
            LocationDataConfig(shouldSendTimeZoneAndDst = false),
            0.0,
            0.0,
            PlatformTimeZoneInfo(),
        )
        assertEquals(91, basic.size, "packet length without zone")
        assertBytes("header without zone", basic, 0, "00 59 08 02 FC 00 00 00 10 10 10")
        assertZeroPadding("padding without zone", basic)

        val zoned = LocationPacketBuilder.buildLocationDataPacket(
            LocationDataConfig(shouldSendTimeZoneAndDst = true),
            0.0,
            0.0,
            PlatformTimeZoneInfo(),
        )
        assertEquals(95, zoned.size, "packet length with zone")
        assertBytes("header with zone", zoned, 0, "00 5D 08 02 FC 03 00 00 10 10 10")
        assertZeroPadding("padding with zone", zoned)
    }

    @Test
    fun signedCoordinates() {
        val cases = listOf(
            CoordinateCase("lat +1, lng -2", 1.0, -2.0, "00 98 96 80 FE CE D3 00"),
            CoordinateCase("lat -1, lng +2", -1.0, 2.0, "FF 67 69 80 01 31 2D 00"),
            CoordinateCase("lat +90, lng -180", 90.0, -180.0, "35 A4 E9 00 94 B6 2E 00"),
            CoordinateCase("lat -90, lng +180", -90.0, 180.0, "CA 5B 17 00 6B 49 D2 00"),
            CoordinateCase("lat +0.00000019, lng -0.00000019", 0.00000019, -0.00000019, "00 00 00 01 FF FF FF FF"),
            CoordinateCase("lat 0, lng 0", 0.0, 0.0, "00 00 00 00 00 00 00 00"),
        )
        val configs = listOf("without zone" to false, "with zone" to true)
        for ((configLabel, sendZone) in configs) {
            val config = LocationDataConfig(shouldSendTimeZoneAndDst = sendZone)
            for (case in cases) {
                val packet = LocationPacketBuilder.buildLocationDataPacket(
                    config,
                    case.latitude,
                    case.longitude,
                    PlatformTimeZoneInfo(),
                )
                assertBytes("$configLabel, ${case.label}: coordinates", packet, 11, case.expected)
            }
        }
    }

    @Test
    fun wholePacketAtAFixedInstantWithoutZone() {
        val packet = LocationPacketBuilder.buildLocationDataPacket(
            LocationDataConfig(shouldSendTimeZoneAndDst = false),
            latitude = 1.0,
            longitude = -2.0,
            standardOffsetMinutes = -210,
            dstOffsetMinutes = 60,
            now = LEAP_DAY_LAST_MINUTE,
        )

        assertEquals(91, packet.size, "packet length without zone")
        assertPacket(
            "without zone at 2024-02-29T23:58:57Z",
            packet,
            packetText(
                header = "00 59 08 02 FC 00 00 00 10 10 10",
                coordinates = "00 98 96 80 FE CE D3 00",
                date = "07 E8 02 1D 17 3A 39",
            ),
        )
    }

    @Test
    fun zoneSuffixAtAFixedInstantKeepsStandardAndDstOffsetApart() {
        val cases = listOf(
            ZoneCase("standard -210, DST +60", -210, 60, "FF 2E 00 3C"),
            ZoneCase("standard +630, DST +30", 630, 30, "02 76 00 1E"),
            ZoneCase("standard 0, DST 0", 0, 0, "00 00 00 00"),
            // Both non-zero and of the same size, so three wrong ways to fill the suffix all
            // differ from the expectation: only the standard offset (00 3C 00 00), the two added
            // (00 00 ...) or one of them written twice (00 3C 00 3C).
            ZoneCase("standard +60, DST -60", 60, -60, "00 3C FF C4"),
        )
        for (case in cases) {
            val packet = LocationPacketBuilder.buildLocationDataPacket(
                LocationDataConfig(shouldSendTimeZoneAndDst = true),
                latitude = 1.0,
                longitude = -2.0,
                standardOffsetMinutes = case.standardOffsetMinutes,
                dstOffsetMinutes = case.dstOffsetMinutes,
                now = LEAP_DAY_LAST_MINUTE,
            )

            assertEquals(95, packet.size, "${case.label}: packet length with zone")
            assertPacket(
                "with zone, ${case.label}, at 2024-02-29T23:58:57Z",
                packet,
                packetText(
                    header = "00 5D 08 02 FC 03 00 00 10 10 10",
                    coordinates = "00 98 96 80 FE CE D3 00",
                    date = "07 E8 02 1D 17 3A 39",
                    zoneSuffix = case.zoneSuffix,
                ),
            )
        }
    }

    /**
     * The offsets only fill the suffix and the date written is the UTC one: at a month boundary
     * (under +480 the local date is already the next month), inside one month (under +480 the
     * local day is already tomorrow) and at the year boundary (under +480 the local year is
     * already 2025).
     */
    @Test
    fun dateSegmentIsTheUtcDateNotTheLocalOne() {
        val cases = listOf(
            DateCase("2024-02-29T23:58:57Z", 480, "07 E8 02 1D 17 3A 39", "01 E0 00 00"),
            // Under -300 the local date is still the leap day.
            DateCase("2024-03-01T00:00:01Z", -300, "07 E8 03 01 00 00 01", "FE D4 00 00"),
            // Same month on both sides of the date line: under +480 the local day is already the
            // 16th, so writing the local day would give 0x10 instead of 0x0F.
            DateCase("2024-03-15T23:58:57Z", 480, "07 E8 03 0F 17 3A 39", "01 E0 00 00"),
            // Year boundary: under +480 the local year is already 2025 (0x07E1).
            DateCase("2024-12-31T23:58:57Z", 480, "07 E8 0C 1F 17 3A 39", "01 E0 00 00"),
        )
        for (case in cases) {
            val packet = LocationPacketBuilder.buildLocationDataPacket(
                LocationDataConfig(shouldSendTimeZoneAndDst = true),
                latitude = 1.0,
                longitude = -2.0,
                standardOffsetMinutes = case.standardOffsetMinutes,
                dstOffsetMinutes = 0,
                now = Instant.parse(case.utc),
            )

            assertEquals(95, packet.size, "${case.utc}: packet length with zone")
            assertPacket(
                "with zone at ${case.utc}, standard ${case.standardOffsetMinutes}, DST 0",
                packet,
                packetText(
                    header = "00 5D 08 02 FC 03 00 00 10 10 10",
                    coordinates = "00 98 96 80 FE CE D3 00",
                    date = case.date,
                    zoneSuffix = case.zoneSuffix,
                ),
            )
        }
    }

    /** Bytes 26..90 are the fixed zero padding that follows header, coordinates and date. */
    private fun assertZeroPadding(label: String, packet: ByteArray) {
        for (index in 26 until 91) {
            if (packet[index] != 0.toByte()) {
                fail("$label: byte[$index] expected 00 but was ${hex(packet[index])}")
            }
        }
    }

    /**
     * The whole packet as literal hex text: header (0..10), coordinates (11..18), date (19..25),
     * the fixed zero padding (26..90) and, when the packet carries a zone, the suffix (91..94).
     */
    private fun packetText(
        header: String,
        coordinates: String,
        date: String,
        zoneSuffix: String = "",
    ): String = listOf(header, coordinates, date, PADDING, zoneSuffix).filter { it.isNotEmpty() }.joinToString(" ")

    /** Compares every byte of [packet] with [expectedText], naming the field and index of a difference. */
    private fun assertPacket(label: String, packet: ByteArray, expectedText: String) {
        val expected = bytes(expectedText)
        if (packet.size != expected.size) {
            fail("$label: packet length expected ${expected.size} but was ${packet.size}")
        }
        for (index in expected.indices) {
            if (packet[index] != expected[index]) {
                fail(
                    "$label: byte[$index] (${fieldAt(index)}) expected ${hex(expected[index])} but was " +
                        "${hex(packet[index])}; whole packet expected <$expectedText> but was <${hex(packet)}>"
                )
            }
        }
    }

    private fun fieldAt(index: Int): String = when (index) {
        in 0..10 -> "header"
        in 11..18 -> "coordinates"
        in 19..25 -> "date"
        in 26..90 -> "padding"
        in 91..94 -> "zone suffix"
        else -> "past the packet"
    }

    /** Compares [expectedText] with the packet bytes starting at [start], byte by byte. */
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

    private fun hex(packet: ByteArray): String = packet.joinToString(" ") { hex(it) }

    /** Two hex digits of the unsigned value, so 0xFC is never reported as -4. */
    private fun hex(byte: Byte): String {
        val value = byte.toInt() and 0xFF
        return HEX_DIGITS[value shr 4].toString() + HEX_DIGITS[value and 0x0F]
    }

    private data class CoordinateCase(
        val label: String,
        val latitude: Double,
        val longitude: Double,
        val expected: String,
    )

    private data class ZoneCase(
        val label: String,
        val standardOffsetMinutes: Int,
        val dstOffsetMinutes: Int,
        val zoneSuffix: String,
    )

    private data class DateCase(
        val utc: String,
        val standardOffsetMinutes: Int,
        val date: String,
        val zoneSuffix: String,
    )

    private companion object {
        const val HEX_DIGITS = "0123456789ABCDEF"

        /** The last minute of the 2024 leap day: a date taken from any zone east of UTC is another month. */
        val LEAP_DAY_LAST_MINUTE = Instant.parse("2024-02-29T23:58:57Z")

        /** Bytes 26..90, the fixed zero padding of every packet, 13 bytes to a line. */
        val PADDING = """
            00 00 00 00 00 00 00 00 00 00 00 00 00
            00 00 00 00 00 00 00 00 00 00 00 00 00
            00 00 00 00 00 00 00 00 00 00 00 00 00
            00 00 00 00 00 00 00 00 00 00 00 00 00
            00 00 00 00 00 00 00 00 00 00 00 00 00
        """.trimIndent().replace('\n', ' ')
    }
}
