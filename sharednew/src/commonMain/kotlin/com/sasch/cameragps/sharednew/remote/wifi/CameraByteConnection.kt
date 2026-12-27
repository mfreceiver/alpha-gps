package com.sasch.cameragps.sharednew.remote.wifi

internal interface CameraByteConnection {
    val streamLost: Boolean get() = false
    suspend fun write(bytes: ByteArray)
    /** Each returned array is owned by the caller and remains valid after later reads. */
    suspend fun read(): ByteArray?
    suspend fun close()
}

internal class CameraByteStreamClosed(cause: Throwable? = null) : Exception("Camera socket stream closed", cause)

internal class CameraPtpIpConnection(private val connection: CameraByteConnection) : PtpIpPacketConnection {
    override val streamLost: Boolean get() = connection.streamLost
    private val decoder = PtpIpPacketCodec()
    private val pending = ArrayDeque<PtpIpPacket>()

    override suspend fun send(packet: PtpIpPacket) = connection.write(PtpIpPacketCodec.encode(packet))

    override suspend fun receive(): PtpIpPacket {
        while (pending.isEmpty()) {
            val bytes = connection.read() ?: throw CameraByteStreamClosed()
            try {
                pending.addAll(decoder.feed(bytes))
            } catch (failure: InvalidPtpIpPacketLength) {
                // The owner must stop waiters before awaiting physical socket cleanup.
                throw CameraByteStreamClosed(failure)
            }
        }
        return pending.removeFirst()
    }

    override suspend fun close() = connection.close()
}
