package com.sasch.cameragps.sharednew.bluetooth.coordinator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Byte reference for the location packet that shares nothing with the builder: every
 * expected value is literal hex text converted by private helpers below, never a
 * production constant, so a wrong header, scale or byte order cannot drag the
 * expectation along. Only fields that do not depend on the clock or the zone are
 * checked here; the date lives in the host-side window test.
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

    /** Bytes 26..90 are the fixed zero padding that follows header, coordinates and date. */
    private fun assertZeroPadding(label: String, packet: ByteArray) {
        for (index in 26 until 91) {
            if (packet[index] != 0.toByte()) {
                fail("$label: byte[$index] expected 00 but was ${hex(packet[index])}")
            }
        }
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

    private companion object {
        const val HEX_DIGITS = "0123456789ABCDEF"
    }
}
