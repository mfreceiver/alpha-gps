package com.sasch.cameragps.sharednew.bluetooth.coordinator

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Shared builder for Sony camera BLE location and time-sync packets.
 * Consolidates Android `LocationDataConverter` and iOS `SonyLocationTransmissionUtils`.
 *
 * Accepts platform-neutral inputs (Double coordinates, [PlatformTimeZoneInfo])
 * so callers just extract lat/lng from their platform location type.
 */
object LocationPacketBuilder {

    /**
     * Build the location data packet sent periodically to the camera.
     */
    @Suppress("DEPRECATION")
    fun buildLocationDataPacket(
        config: LocationDataConfig,
        latitude: Double,
        longitude: Double,
        timeZoneInfo: PlatformTimeZoneInfo,
    ): ByteArray {
        // Read the clock before the zone's offsets are queried, as the packet was always built:
        // the two getters consult the zone rules and may take time.
        val now = Clock.System.now()
        return buildLocationDataPacket(
            config,
            latitude,
            longitude,
            timeZoneInfo.standardOffsetMinutes,
            timeZoneInfo.dstOffsetMinutes,
            now,
        )
    }

    /**
     * The same packet for one instant and the zone's two offsets as plain numbers. The public
     * entry reads the clock once (first) and hands over here; a test passes a fixed instant, so
     * the whole packet, date and zone suffix included, can be compared with a literal expectation.
     */
    @Suppress("DEPRECATION")
    internal fun buildLocationDataPacket(
        config: LocationDataConfig,
        latitude: Double,
        longitude: Double,
        standardOffsetMinutes: Int,
        dstOffsetMinutes: Int,
        now: Instant,
    ): ByteArray {
        val utc = now.toLocalDateTime(TimeZone.UTC)

        val latE7 = (latitude * 1.0E7).toInt()
        val lngE7 = (longitude * 1.0E7).toInt()
        val locationBytes = intToByteArrayBigEndian(latE7) + intToByteArrayBigEndian(lngE7)

        val dateBytes = byteArrayOf(
            (utc.year.toShort().toInt() shr 8).toByte(),
            utc.year.toShort().toByte(),
            utc.monthNumber.toByte(),
            utc.dayOfMonth.toByte(),
            utc.hour.toByte(),
            utc.minute.toByte(),
            utc.second.toByte(),
        )

        val timeZoneOffsetBytes = shortToByteArray(standardOffsetMinutes.toShort())
        val dstOffsetBytes = shortToByteArray(dstOffsetMinutes.toShort())
        val paddingBytes = ByteArray(65)

        val data = ByteArray(config.dataSize)
        var pos = 0

        config.fixedBytes.copyInto(data, pos); pos += config.fixedBytes.size
        locationBytes.copyInto(data, pos); pos += locationBytes.size
        dateBytes.copyInto(data, pos); pos += dateBytes.size
        paddingBytes.copyInto(data, pos)

        if (config.shouldSendTimeZoneAndDst) {
            pos += paddingBytes.size
            timeZoneOffsetBytes.copyInto(data, pos); pos += timeZoneOffsetBytes.size
            dstOffsetBytes.copyInto(data, pos)
        }

        return data
    }

    /**
     * Build the time-sync packet written to the camera during the handshake.
     */
    fun buildTimeSyncPacket(timeZoneInfo: PlatformTimeZoneInfo): ByteArray = buildTimeSyncPacket(
        Clock.System.now(), timeZoneInfo.standardOffsetMinutes, timeZoneInfo.dstOffsetMinutes,
    )

    internal fun buildTimeSyncPacket(
        now: Instant,
        standardOffsetMinutes: Int,
        dstMinutes: Int,
    ): ByteArray {
        // Derive wall time from the same offsets encoded below, including across a zone change.
        val local =
            (now + (standardOffsetMinutes + dstMinutes).minutes).toLocalDateTime(TimeZone.UTC)
        val hoursComponent = abs(standardOffsetMinutes / 60)
        val offsetMinutesComponent = abs(standardOffsetMinutes % 60)
        val signedOffsetHourByte =
            (if (standardOffsetMinutes < 0) -hoursComponent else hoursComponent).toByte()

        val yearBytes = shortToByteArray(local.year.toShort())

        return ByteArray(13).apply {
            this[0] = 12
            this[1] = 0
            this[2] = 0
            this[3] = yearBytes[0]
            this[4] = yearBytes[1]
            this[5] = local.monthNumber.toByte()
            this[6] = local.dayOfMonth.toByte()
            this[7] = local.hour.toByte()
            this[8] = local.minute.toByte()
            this[9] = local.second.toByte()
            this[10] = if (dstMinutes > 0) 1 else 0
            this[11] = signedOffsetHourByte
            this[12] = offsetMinutesComponent.toByte()
        }
    }

    private fun intToByteArrayBigEndian(value: Int): ByteArray = byteArrayOf(
        (value shr 24).toByte(),
        (value shr 16).toByte(),
        (value shr 8).toByte(),
        value.toByte(),
    )

    private fun shortToByteArray(value: Short): ByteArray = byteArrayOf(
        (value.toInt() shr 8).toByte(),
        value.toByte(),
    )
}










