package com.sasch.cameragps.sharednew.remote.wifi

import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

private val wifiBootstrapClockOrigin = TimeSource.Monotonic.markNow()

/** Every BLE operation is delegated to the existing per-device GATT queue. */
internal interface WifiBootstrapBlePort {
    fun isConnected(identifier: String): Boolean
    fun hasCharacteristic(identifier: String, characteristicUuid: String): Boolean
    suspend fun execute(identifier: String, operation: BleOperation): BleOperationResult
}

/** Held only while joining; diagnostic strings must never expose credentials. */
class CameraWifiCredentials(val ssid: String, val password: String, val bssid: String?) {
    override fun toString(): String = "CameraWifiCredentials(redacted)"
}

/**
 * APK-observed CC08 → CC06 → CC07 → optional CC0C bootstrap. CC09 provides context,
 * but an unknown status cannot block the connection indefinitely.
 */
internal class SonyWifiBootstrap(
    private val ble: WifiBootstrapBlePort,
    private val overallTimeoutMs: Long = 45_000,
    private val credentialPollMs: Long = 500,
    private val stoppingTimeoutMs: Long = 10_000,
    private val restartGraceMs: Long = 4_000,
    private val nowMs: () -> Long = { wifiBootstrapClockOrigin.elapsedNow().inWholeMilliseconds },
    /**
     * The summary of this preparation. The orchestrator passes the one it started before its
     * MTU request so the line covers that result too; a bootstrap used on its own starts its own.
     */
    private val summary: WifiPreparationSummary? = null,
    /** Receives the summary line of a preparation that started its own summary; the default logs it at INFO. */
    private val summarySink: ((String) -> Unit)? = null,
    /**
     * Whether the caller holds a record that the user asked to end the preparation (the
     * orchestrator keeps one for the preparation in flight and sets it when the connection
     * overlay's Cancel or system Back leaves while the attempt is still connecting). Only then
     * is a cancellation reported as [WifiPrepareEnd.userCancelled]: a disconnect, a passive
     * disposal after the attempt stopped connecting, and a scope teardown all arrive here as
     * the same CancellationException, and none of them may be passed off as the user's decision
     * without such a record.
     */
    private val userCancelRequested: () -> Boolean = { false },
) {
    private val log = logging("SonyWifiBootstrap")

    /**
     * Reads the camera's Wi-Fi credentials or gives up; see [readCredentials] for the stages.
     * The one-line summary of the attempt is sealed on every exit, and the caller's
     * cancellation propagates untouched.
     */
    suspend fun prepare(identifier: String): CameraWifiCredentials? {
        val summary = this.summary
            ?: WifiPreparationSummary.begin(nowMs, summarySink ?: { line -> log.i { line } })
        return try {
            readCredentials(identifier, summary)
        } catch (cancelled: CancellationException) {
            summary.finish(if (userCancelRequested()) WifiPrepareEnd.userCancelled else WifiPrepareEnd.cancelled)
            throw cancelled
        } catch (failed: Throwable) {
            summary.finish(WifiPrepareEnd.failed)
            throw failed
        }
    }

    private suspend fun readCredentials(identifier: String, summary: WifiPreparationSummary): CameraWifiCredentials? {
        var startAccepted = false
        var alreadyOn = false
        var stage = "activation"
        var lastStatus: Pair<Int, Int>? = null
        var loggedFailure = false
        /** Why the budget block gave up before it read usable credentials; null when it ran out of time. */
        var earlyExit: WifiPrepareEnd? = null
        /** Moves to [next] in the failure log and to [summaryStage] on the summary. */
        fun enterStage(next: String, summaryStage: WifiPrepareStage) {
            stage = next
            summary.stage(summaryStage)
        }

        /** Leaves the budget block without credentials; the cause is sealed once, after the block. */
        fun giveUp(end: WifiPrepareEnd): CameraWifiCredentials? {
            earlyExit = end
            return null
        }

        suspend fun readStatus(): Pair<Int, Int>? {
            val result = ble.execute(identifier, BleOperation.Read(SonyBluetoothConstants.CAMERA_STATUS_UUID))
            val status = (result as? BleOperationResult.Success)?.value?.let(::parseWifiStatus)
            if (status != null) {
                if (status != lastStatus) log.i { "Camera Wi-Fi status state=${status.first} err=${status.second}" }
                lastStatus = status
            } else if (!loggedFailure) {
                loggedFailure = true
                val reason = if (result is BleOperationResult.Success) "parse failed" else "read failed"
                log.i { "Camera Wi-Fi status $reason" }
            }
            return status
        }
        val credentials = withTimeoutOrNull(overallTimeoutMs) {
            summary.stage(WifiPrepareStage.status)
            if (!ble.isConnected(identifier)) return@withTimeoutOrNull giveUp(WifiPrepareEnd.linkLost)
            if (!ble.hasCharacteristic(identifier, SonyBluetoothConstants.WIFI_ON_UUID) ||
                !ble.hasCharacteristic(identifier, SonyBluetoothConstants.WIFI_SSID_UUID) ||
                !ble.hasCharacteristic(identifier, SonyBluetoothConstants.WIFI_PASSWORD_UUID)
            ) return@withTimeoutOrNull giveUp(WifiPrepareEnd.unavailable)

            if (ble.hasCharacteristic(identifier, SonyBluetoothConstants.CAMERA_STATUS_UUID)) {
                ble.execute(
                    identifier,
                    BleOperation.Subscribe(SonyBluetoothConstants.CAMERA_STATUS_UUID, true)
                )
                val initialStatus = readStatus()
                alreadyOn = initialStatus?.first == 2
                if (initialStatus?.first == 3) {
                    enterStage("waiting for Wi-Fi to stop", WifiPrepareStage.status)
                    log.i { "Camera Wi-Fi stopping; waiting before start state=${initialStatus.first} err=${initialStatus.second}" }
                    val stopped = withTimeoutOrNull(stoppingTimeoutMs) {
                        while (ble.isConnected(identifier)) {
                            delay(credentialPollMs)
                            if (!ble.isConnected(identifier)) return@withTimeoutOrNull false
                            val status = readStatus() ?: return@withTimeoutOrNull false
                            if (status.first == 2) {
                                alreadyOn = true
                                return@withTimeoutOrNull true
                            }
                            if (status.first == 0) return@withTimeoutOrNull true
                        }
                        false
                    } == true
                    if (!stopped) {
                        log.w { "Camera Wi-Fi stop wait failed state=${lastStatus?.first} err=${lastStatus?.second}" }
                        return@withTimeoutOrNull giveUp(WifiPrepareEnd.stopWaitFailed)
                    }
                }
            }
            if (alreadyOn) log.i { "Camera Wi-Fi already on; skipping start command" }
            if (!alreadyOn) {
                summary.stage(WifiPrepareStage.start)
                if (ble.execute(
                        identifier, BleOperation.Write(
                            SonyBluetoothConstants.WIFI_ON_UUID, SonyBluetoothConstants.WIFI_ON_COMMAND,
                        )
                    ) !is BleOperationResult.Success
                ) return@withTimeoutOrNull giveUp(WifiPrepareEnd.startFailed)
                startAccepted = true
                enterStage("camera status", WifiPrepareStage.status)
                log.i { "Camera accepted Wi-Fi start command; waiting for connection details" }

                if (ble.hasCharacteristic(identifier, SonyBluetoothConstants.CAMERA_STATUS_UUID)) {
                    var stalledSinceMs: Long? = null
                    var retried = false
                    while (ble.isConnected(identifier)) {
                        val status = readStatus() ?: break
                        if (status.first == 2) break
                        if (status.first == 0 && status.second in 2..5) {
                            startAccepted = false
                            log.w { "Camera reported Wi-Fi startup error=${status.second}" }
                            return@withTimeoutOrNull giveUp(WifiPrepareEnd.cameraError)
                        }
                        if (status.first == 1) {
                            stalledSinceMs = null
                        } else if (stalledSinceMs == null && (status.first == 0 || status.first == 3)) {
                            stalledSinceMs = nowMs()
                        }
                        // Wait until the camera is off before retrying: a write while stopping can be swallowed.
                        if (!retried && status.first == 0 && stalledSinceMs != null &&
                            nowMs() - stalledSinceMs >= restartGraceMs
                        ) {
                            log.i { "Camera Wi-Fi start stalled; retrying state=${status.first} err=${status.second}" }
                            retried = true
                            summary.stage(WifiPrepareStage.start)
                            if (ble.execute(
                                    identifier, BleOperation.Write(
                                        SonyBluetoothConstants.WIFI_ON_UUID, SonyBluetoothConstants.WIFI_ON_COMMAND,
                                    )
                                ) !is BleOperationResult.Success
                            ) return@withTimeoutOrNull giveUp(WifiPrepareEnd.startFailed)
                            summary.stage(WifiPrepareStage.status)
                        }
                        delay(credentialPollMs)
                    }
                }
            }

            enterStage("SSID", WifiPrepareStage.ssid)
            var ssid: String? = null
            while (ssid == null && ble.isConnected(identifier)) {
                ssid = credential(
                    ble.execute(identifier, BleOperation.Read(SonyBluetoothConstants.WIFI_SSID_UUID)),
                    summary, isSsid = true,
                )
                if (ssid == null) delay(credentialPollMs)
            }
            if (ssid == null) return@withTimeoutOrNull giveUp(WifiPrepareEnd.linkLost)

            enterStage("password", WifiPrepareStage.password)
            var password: String? = null
            while (password == null && ble.isConnected(identifier)) {
                password = credential(
                    ble.execute(identifier, BleOperation.Read(SonyBluetoothConstants.WIFI_PASSWORD_UUID)),
                    summary, isSsid = false,
                )
                if (password == null) delay(credentialPollMs)
            }
            if (password == null) return@withTimeoutOrNull giveUp(WifiPrepareEnd.linkLost)
            // A read that succeeded still counts as a parse failure when the value is unusable.
            if (ssid.length !in 1..32) summary.parseFailed(isSsid = true)
            if (password.length !in 8..63) summary.parseFailed(isSsid = false)
            if (ssid.length !in 1..32 || password.length !in 8..63) {
                return@withTimeoutOrNull giveUp(WifiPrepareEnd.credentialsUnavailable)
            }
            enterStage("BSSID", WifiPrepareStage.bssid)
            val bssid =
                if (ble.hasCharacteristic(identifier, SonyBluetoothConstants.WIFI_BSSID_UUID)) {
                    (ble.execute(
                        identifier,
                        BleOperation.Read(SonyBluetoothConstants.WIFI_BSSID_UUID)
                    )
                            as? BleOperationResult.Success)?.value?.let(::parseAscii)
                } else null
            CameraWifiCredentials(ssid, password, bssid)
        }
        if (credentials == null) {
            // The budget block records why it left; the one seal of the line happens here.
            summary.finish(earlyExit ?: WifiPrepareEnd.timeout)
            log.w { "Camera Wi-Fi setup failed during $stage; startAccepted=$startAccepted" }
            if (startAccepted || alreadyOn) throw WifiRemoteConnectException(WifiRemoteFailure.CameraCredentialsUnavailable)
        } else {
            summary.finish(WifiPrepareEnd.ready)
            log.i { "Camera Wi-Fi connection details read successfully" }
        }
        return credentials
    }

    /**
     * The credential a successful read carried, or null when the camera has not provided it
     * yet. A refused read and a successful read with an empty or unusable payload are counted
     * separately on the summary; to the polling loop both simply mean "not yet".
     */
    private fun credential(result: BleOperationResult, summary: WifiPreparationSummary, isSsid: Boolean): String? {
        if (result !is BleOperationResult.Success) {
            summary.readFailed(isSsid)
            return null
        }
        return result.value?.let(::parsePrefixedAscii) ?: run {
            summary.parseFailed(isSsid)
            null
        }
    }

    private fun parsePrefixedAscii(value: ByteArray): String? =
        if (value.size > 3) parseAscii(value.copyOfRange(3, value.size)) else null

    private fun parseAscii(value: ByteArray): String? {
        if (value.isEmpty() || value.any { it.toInt() !in 32..126 }) return null
        return value.map { it.toInt().toChar() }.joinToString("")
    }

    /** CC09 type 1: Wi-Fi state (0 off, 1 starting, 2 on, 3 stopping), error. */
    private fun parseWifiStatus(value: ByteArray): Pair<Int, Int>? {
        var offset = 0
        while (offset < value.size) {
            val length = value[offset].toInt() and 0xff
            if (length < 2 || offset + length + 1 > value.size) return null
            val type = ((value[offset + 1].toInt() and 0xff) shl 8) or (value[offset + 2].toInt() and 0xff)
            if (type == 1 && length >= 4) {
                val state = value[offset + 3].toInt() and 0xff
                return if (state in 0..3) state to (value[offset + 4].toInt() and 0xff) else null
            }
            offset += length + 1
        }
        return null
    }
}
