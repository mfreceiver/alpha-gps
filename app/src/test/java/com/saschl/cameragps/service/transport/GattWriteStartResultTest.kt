package com.saschl.cameragps.service.transport

import com.saschl.cameragps.service.transport.GattConnectionRegistry.StartResult
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants as Sony
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import timber.log.Timber

class GattWriteStartResultTest {
    @Test
    fun `platform busy and retry refusal are logged with the target and required flag`() {
        val messages = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                messages += message
            }
        }
        val characteristic = UUID.fromString(Sony.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA)
        val cccd = UUID.fromString(Sony.CCCD_UUID)
        Timber.plant(tree)
        try {
            assertEquals(StartResult.Busy, gattWriteStartResult(201, characteristic, null, required = true, retry = false))
            assertEquals(StartResult.Busy, gattWriteStartResult(201, characteristic, null, required = false, retry = false))
            assertEquals(StartResult.Busy, gattWriteStartResult(201, characteristic, cccd, required = false, retry = false))
            assertEquals(StartResult.Busy, gattWriteStartResult(201, characteristic, cccd, required = false, retry = true))
            assertEquals(StartResult.Rejected, gattWriteStartResult(4, characteristic, cccd, required = false, retry = true))
            assertEquals(StartResult.Started, gattWriteStartResult(0, characteristic, cccd, required = false, retry = true))
        } finally {
            Timber.uproot(tree)
        }
        val target = "characteristic=$characteristic"
        assertEquals(
            listOf(
                "GATT write BUSY: $target descriptor=null required=true status=201",
                "GATT write BUSY: $target descriptor=null required=false status=201",
                "GATT write BUSY: $target descriptor=$cccd required=false status=201",
                "GATT write BUSY retry rejected: $target descriptor=$cccd required=false status=201",
                "GATT write BUSY retry rejected: $target descriptor=$cccd required=false status=4",
            ),
            messages,
        )
    }
}
