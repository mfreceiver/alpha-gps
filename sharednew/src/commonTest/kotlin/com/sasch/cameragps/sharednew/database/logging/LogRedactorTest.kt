package com.sasch.cameragps.sharednew.database.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogRedactorTest {
    @Test
    fun keepsOnlyTheLastByteOfAColonSeparatedAddress() {
        assertEquals("••:••:••:••:••:FF", redactDeviceIdentifiers("AA:BB:CC:DD:EE:FF"))
        assertEquals("••:••:••:••:••:ff", redactDeviceIdentifiers("aa:bb:cc:dd:ee:ff"))
    }

    @Test
    fun keepsOnlyTheLastByteOfAHyphenSeparatedAddress() {
        assertEquals("••-••-••-••-••-0a", redactDeviceIdentifiers("00-11-22-33-44-0a"))
    }

    @Test
    fun masksEveryPairButTheLastOfALongerAddress() {
        assertEquals("••:••:••:••:••:••:••:77", redactDeviceIdentifiers("AA:BB:CC:DD:EE:FF:00:77"))
    }

    @Test
    fun masksAddressesAcrossDelimiterAndPrefixBoundaries() {
        val redacted = listOf(
            "BT=AA:BB:CC:DD:EE:FF% signal=80" to "BT=••:••:••:••:••:FF% signal=80",
            "BT=00-11-22-33-44-0a% signal=80" to "BT=••-••-••-••-••-0a% signal=80",
            "[AA:BB:CC:DD:EE:FF] connected" to "[••:••:••:••:••:FF] connected",
            "[00-11-22-33-44-0a] connected" to "[••-••-••-••-••-0a] connected",
            "mac:AA:BB:CC:DD:EE:FF" to "mac:••:••:••:••:••:FF",
            "device:AA:BB:CC:DD:EE:FF" to "device:••:••:••:••:••:FF",
            "AA:BB:CC:DD:EE:FF:connected" to "••:••:••:••:••:FF:connected",
            "AA:BB:CC:DD:EE:FF-disconnected" to "••:••:••:••:••:FF-disconnected",
            "url=https://example.test/photos,mac=AA:BB:CC:DD:EE:FF" to
                "url=https://example.test/photos,mac=••:••:••:••:••:FF",
            "url=http://[fe80::1%25wlan.aa-bb-cc-dd-ee-ff.guest]/photos,dev=AA:BB:CC:DD:EE:FF" to
                "url=http://[fe80::1%25wlan.aa-bb-cc-dd-ee-ff.guest]/photos,dev=••:••:••:••:••:FF",
            "(https://example.test/photos) for AA:BB:CC:DD:EE:FF" to
                "(https://example.test/photos) for ••:••:••:••:••:FF",
            "error::AA:BB:CC:DD:EE:FF" to "error::••:••:••:••:••:FF",
            "id=12:34:56:78:90:ab" to "id=••:••:••:••:••:ab",
            "设备AA:BB:CC:DD:EE:FF已断开" to "设备••:••:••:••:••:FF已断开",
        )
        for ((input, expected) in redacted) {
            assertEquals(expected, redactDeviceIdentifiers(input))
        }
    }

    @Test
    fun masksAddressesInsideLogLinesAndKeepsTheRestOfTheLine() {
        assertEquals(
            "Aborting removal of ••:••:••:••:••:7F (id=•••): companion disassociation failed",
            redactDeviceIdentifiers(
                "Aborting removal of 4C:87:5D:12:9B:7F (id=17): companion disassociation failed"
            )
        )
        assertEquals(
            "MTU changed for ••:••:••:••:••:FF: mtu=517 status=0",
            redactDeviceIdentifiers("MTU changed for AA:BB:CC:DD:EE:FF: mtu=517 status=0")
        )
        assertEquals(
            "SecurityException while connecting to device ••:••:••:••:••:EF, " +
                "previously ••-••-••-••-••-11, attempt=3",
            redactDeviceIdentifiers(
                "SecurityException while connecting to device AA:BB:CC:DD:EE:EF, " +
                    "previously 00-11-22-33-44-11, attempt=3"
            )
        )
    }

    @Test
    fun masksTheAssociationIdBehindEveryKeyForm() {
        assertEquals("(id=•••)", redactDeviceIdentifiers("(id=123)"))
        assertEquals("(id=•••)", redactDeviceIdentifiers("(id=-1)"))
        assertEquals("association id: •••", redactDeviceIdentifiers("association id: 42"))
        assertEquals(
            "CDM presence event: BLE_APPEARED (0), association=•••",
            redactDeviceIdentifiers("CDM presence event: BLE_APPEARED (0), association=42"),
        )
        assertEquals("associationId=•••", redactDeviceIdentifiers("associationId=123456"))
        assertEquals(
            "Could not get address for disappeared device with association id: •••",
            redactDeviceIdentifiers(
                "Could not get address for disappeared device with association id: 7"
            )
        )
        assertEquals(
            "Failed to disassociate device ••:••:••:••:••:AB (id=•••)",
            redactDeviceIdentifiers("Failed to disassociate device 10:20:30:40:50:AB (id=98)")
        )
    }

    @Test
    fun masksAddressesInAStackTraceButLeavesTheFramesAlone() {
        assertEquals(
            "GATT failure for ••:••:••:••:••:12 (id=•••)\n" +
                "java.lang.IllegalStateException: not connected to ••:••:••:••:••:12\n" +
                "\tat com.saschl.cameragps.service.transport.AndroidBleTransport.connect(AndroidBleTransport.kt:106)\n" +
                "\tat com.saschl.cameragps.service.LocationSenderService.onStartCommand(LocationSenderService.kt:1)",
            redactDeviceIdentifiers(
                "GATT failure for 4C:87:5D:12:9B:12 (id=5)\n" +
                    "java.lang.IllegalStateException: not connected to 4C:87:5D:12:9B:12\n" +
                    "\tat com.saschl.cameragps.service.transport.AndroidBleTransport.connect(AndroidBleTransport.kt:106)\n" +
                    "\tat com.saschl.cameragps.service.LocationSenderService.onStartCommand(LocationSenderService.kt:1)"
            )
        )
    }

    @Test
    fun leavesTimestampsVersionsCodesUuidsUrlsIpv6AndEmbeddedTokensAlone() {
        val untouched = listOf(
            "12:34:56",
            "2026-12-17 08:28:35.123",
            "2026-12-17T08:28:35+01:00",
            "elapsed 00:01:30, timeout 30s",
            "v0.16.4 (versionCode 47) API 33",
            "status=133 bondState=10 mtu=517 attempt=3 end=ready retry 2/5",
            "characteristic=00002a00-0000-1000-8000-00805f9b34fb descriptor=00002902-0000-1000-8000-00805f9b34fb",
            "cid=42 handle=100 pid=1234 guid=7",
            "http://192.168.122.1:8080/sony/camera",
            "https://example.test/photos?id=42",
            "https://example.test/photos?foo=1&id=42",
            "https://example.test/photos?association=42",
            "https://example.test/photos#id=42",
            """url="https://example.test/photos;association=42"""",
            "http://aa-bb-cc-dd-ee-ff.local/sony/camera",
            "http://[fe80::1%25wlan.aa-bb-cc-dd-ee-ff.guest]/photos",
            "peer=[fe80::1%25wlan.aa-bb-cc-dd-ee-ff.guest]:8080",
            "[2001:0d:b8:00:00:00:00:01]",
            "Connected to fe80::aa:bb:cc:dd:ee:ff%wlan0",
            "Connected to fe80::aa:bb:cc:dd:ee:ff.",
            "Connected to fe80::1%wlan.aa-bb-cc-dd-ee-ff.guest",
            "Gateway 2001:0d:b8:00:00:00:00:01 ready",
            "characteristic id=00002a00-0000-1000-8000-00805f9b34fb",
            "token=FAA:BB:CC:DD:EE:FF0",
            "token=FAA:BB:CC:DD:EE:FF:11",
            "fooAA:BB:CC:DD:EE:FF",
            "AA:BB:CC:DD:EE:FFbar",
            "000-11-22-33-44-55-66",
            "foo-00-11-22-33-44-0a",
            "00-11-22-33-44-0a-foo",
            "device-id=42",
            "disassociation=42",
            "id=123xyz",
            "id=12345678-0000-1000-8000-00805f9b34fb",
            "https://[2001:0d:b8:00:00:00:00:01]/photos",
            "http://[fe80::aa:bb:cc:dd:ee:ff%25wlan0]/photos",
            "CC13 sending=00001e612c0e00",
            "association id does not exist",
        )
        for (line in untouched) {
            assertEquals(line, redactDeviceIdentifiers(line))
        }
    }

    @Test
    fun validatesIpv6LiteralsAccordingToZoneIpv4AndTwoDigitEightGroupRules() {
        assertTrue(isIpv6Literal("2001:0d:b8:00:00:00:00:01", allowAllTwoDigitEightGroup = false))
        assertTrue(isIpv6Literal("fe80::1%wlan.aa-bb-cc-dd-ee-ff.guest", allowAllTwoDigitEightGroup = false))
        assertTrue(isIpv6Literal("::ffff:192.0.2.128", allowAllTwoDigitEightGroup = false))
        assertTrue(isIpv6Literal("AA:BB:CC:DD:EE:FF:00:77", allowAllTwoDigitEightGroup = true))
        assertFalse(isIpv6Literal("AA:BB:CC:DD:EE:FF:00:77", allowAllTwoDigitEightGroup = false))
        assertFalse(isIpv6Literal("AA:BB:CC:DD:EE:FF", allowAllTwoDigitEightGroup = true))
        assertFalse(isIpv6Literal("fe80:::1", allowAllTwoDigitEightGroup = true))
        assertFalse(isIpv6Literal("fe80::1::2", allowAllTwoDigitEightGroup = true))
        assertFalse(isIpv6Literal("fe80::1%", allowAllTwoDigitEightGroup = true))
        assertFalse(isIpv6Literal("::ffff:256.0.0.1", allowAllTwoDigitEightGroup = true))
    }
}
