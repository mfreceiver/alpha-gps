package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal interface CameraByteConnection {
    suspend fun write(bytes: ByteArray)
    /** Each returned array is owned by the caller and remains valid after later reads. */
    suspend fun read(): ByteArray?
    suspend fun close()
}

internal class CameraByteStreamClosed(cause: Throwable? = null) : Exception("Camera socket stream closed", cause)

internal class CameraPtpIpConnection(private val connection: CameraByteConnection) : PtpIpPacketConnection {
    private val decoder = PtpIpPacketCodec()
    private val pending = ArrayDeque<PtpIpPacket>()

    override suspend fun send(packet: PtpIpPacket) = connection.write(PtpIpPacketCodec.encode(packet))

    override suspend fun receive(): PtpIpPacket {
        while (pending.isEmpty()) {
            val bytes = connection.read() ?: throw CameraByteStreamClosed()
            try {
                pending.addAll(decoder.feed(bytes))
            } catch (failure: InvalidPtpIpPacketLength) {
                // The next frame boundary is unknown; this socket cannot be reused.
                withContext(NonCancellable) {
                    try {
                        connection.close()
                    } catch (_: Exception) {
                        // The framing failure remains the reason for retiring the stream.
                    }
                }
                throw CameraByteStreamClosed(failure)
            }
        }
        return pending.removeFirst()
    }

    override suspend fun close() = connection.close()
}
