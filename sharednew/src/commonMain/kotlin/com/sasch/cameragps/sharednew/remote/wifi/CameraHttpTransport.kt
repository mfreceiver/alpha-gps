package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

internal enum class CameraHttpPart { Body, Chunk, FramingLine }

internal class CameraHttpTruncated(val part: CameraHttpPart, remaining: Long? = null) :
    IllegalStateException("Camera HTTP truncated: $part remaining=$remaining")

internal class CameraHttpTransport(
    private val connect: suspend (host: String, port: Int) -> CameraByteConnection,
) : SonyLiveViewHttpTransport {
    override suspend fun open(endpoint: SonyLiveViewEndpoint): SonyLiveViewByteStream {
        val address = endpoint.url.removePrefix("http://")
        val authority = address.takeWhile { it != '/' && it != '?' }
        val host = authority.substringBefore(':')
        val port = authority.substringAfter(':', "80").toInt()
        val suffix = address.removePrefix(authority)
        val path = if (suffix.startsWith('/')) suffix else "/$suffix"
        val connection = connect(host, port)
        try {
            connection.write(("GET $path HTTP/1.1\r\nHost: $authority\r\n" +
                "Connection: close\r\nAccept-Encoding: identity\r\n\r\n").encodeToByteArray())
            return CameraHttpBody(connection).also { it.readHeaders() }
        } catch (failure: Throwable) {
            withContext(NonCancellable) { connection.close() }
            throw failure
        }
    }
}

private class CameraHttpBody(private val connection: CameraByteConnection) : SonyLiveViewByteStream {
    private var buffer = ByteArray(0)
    private var offset = 0
    private var chunked = false
    private var remaining: Long? = null
    private var chunkRemaining = 0L
    private var chunkTerminator = false
    private var ended = false

    suspend fun readHeaders() = withTimeout(10.seconds) {
        val status = line().split(' ')
        require(status.size >= 2 && status[0] in listOf("HTTP/1.1", "HTTP/1.0")) { "Invalid camera HTTP status" }
        val code = status[1].toIntOrNull() ?: error("Invalid camera HTTP status")
        if (code != 200) throw SonyLiveViewHttpStatus(code)
        val headers = mutableMapOf<String, String>()
        var bytes = 0
        while (true) {
            val line = line()
            bytes += line.length + 2
            require(bytes <= 16 * 1024) { "Camera HTTP headers too large" }
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            require(colon > 0) { "Invalid camera HTTP header" }
            val key = line.substring(0, colon).lowercase()
            if (key in setOf("transfer-encoding", "content-length", "content-encoding")) {
                require(key !in headers) { "Ambiguous camera HTTP framing" }
                headers[key] = line.substring(colon + 1).trim().lowercase()
            }
        }
        require(headers["content-encoding"] in listOf(null, "identity")) { "Unsupported camera HTTP encoding" }
        val transfer = headers["transfer-encoding"]
        require(transfer in listOf(null, "chunked")) { "Unsupported camera HTTP transfer" }
        chunked = transfer == "chunked"
        require(!chunked || "content-length" !in headers) { "Ambiguous camera HTTP framing" }
        headers["content-length"]?.let {
            remaining = it.toLongOrNull()?.takeIf { size -> size >= 0 } ?: error("Invalid camera HTTP length")
        }
    }

    override suspend fun read(): ByteArray? = withTimeout(10.seconds) {
        if (ended || remaining == 0L) return@withTimeout null
        if (chunked && chunkRemaining == 0L) {
            if (chunkTerminator) require(line().isEmpty()) { "Invalid camera HTTP chunk terminator" }
            val length = line().substringBefore(';')
            require(length.isNotEmpty() && length.all { it in "0123456789abcdefABCDEF" }) { "Invalid camera HTTP chunk" }
            chunkRemaining = length.toLongOrNull(16)?.takeIf { it in 0..8L * 1024 * 1024 }
                ?: error("Camera HTTP chunk too large")
            if (chunkRemaining == 0L) { ended = true; return@withTimeout null }
            chunkTerminator = true
        }
        if (!fill()) {
            if (chunked) throw CameraHttpTruncated(CameraHttpPart.Chunk, chunkRemaining)
            if (remaining != null) throw CameraHttpTruncated(CameraHttpPart.Body, remaining)
            ended = true
            return@withTimeout null
        }
        val limit = if (chunked) chunkRemaining else remaining ?: Long.MAX_VALUE
        val count = minOf((buffer.size - offset).toLong(), 16 * 1024L, limit).toInt()
        val bytes = if (offset == 0 && count == buffer.size) {
            // The connection transfers ownership, and no framing bytes remain in this buffer.
            buffer.also { buffer = ByteArray(0) }
        } else buffer.copyOfRange(offset, offset + count)
        offset = if (buffer.isEmpty()) 0 else offset + count
        if (chunked) chunkRemaining -= count else remaining = remaining?.minus(count)
        bytes
    }

    private suspend fun fill(): Boolean {
        while (offset == buffer.size) {
            buffer = connection.read() ?: return false
            require(buffer.size <= 64 * 1024)
            offset = 0
        }
        return true
    }

    private suspend fun line(): String {
        val text = StringBuilder()
        while (true) {
            if (!fill()) throw CameraHttpTruncated(CameraHttpPart.FramingLine)
            val byte = buffer[offset++].toInt() and 255
            if (byte == 10) {
                require(text.endsWith("\r")) { "Invalid camera HTTP line" }
                return text.dropLast(1).toString()
            }
            require(text.length < 8192) { "Camera HTTP line too large" }
            text.append(byte.toChar())
        }
    }

    override suspend fun close() = connection.close()
}
