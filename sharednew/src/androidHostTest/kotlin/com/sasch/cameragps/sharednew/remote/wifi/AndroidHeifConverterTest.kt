package com.sasch.cameragps.sharednew.remote.wifi

import com.diamondedge.logging.FixedLogLevel
import com.diamondedge.logging.KmLogging
import com.diamondedge.logging.Logger
import com.diamondedge.logging.PlatformLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AndroidHeifConverterTest {
    /** Keeps every warning and error written while it is the installed logger. */
    private class WarningsAndErrors : Logger {
        val lines = mutableListOf<String>()
        override fun verbose(tag: String, msg: String) = Unit
        override fun debug(tag: String, msg: String) = Unit
        override fun info(tag: String, msg: String) = Unit
        override fun warn(tag: String, msg: String, t: Throwable?) { lines += "$tag $msg" }
        override fun error(tag: String, msg: String, t: Throwable?) { lines += "$tag $msg" }
        override fun isLoggingVerbose() = false
        override fun isLoggingDebug() = false
        override fun isLoggingInfo() = false
        override fun isLoggingWarning() = true
        override fun isLoggingError() = true
    }

    @Test
    fun encodingClassifiesOnlyObservedOutputIoFailuresAsStorage() {
        assertFailsWith<JpegStorageException> { writeEncodedJpeg({ throw IOException("open") }) { true } }
        assertFailsWith<JpegStorageException> {
            writeEncodedJpeg({ object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun close() { throw IOException("close") }
            } }) { true }
        }
        fun brokenOutput() = object : OutputStream() {
            override fun write(b: Int) { throw IOException("write") }
        }
        assertFailsWith<JpegStorageException> {
            writeEncodedJpeg(::brokenOutput) { it.write(1); true }
        }
        assertFailsWith<JpegStorageException> {
            writeEncodedJpeg(::brokenOutput) { try { it.write(1) } catch (_: IOException) { }; true }
        }
        assertFailsWith<IllegalStateException> {
            writeEncodedJpeg({ java.io.ByteArrayOutputStream() }) { false }
        }
        val cancelled = CancellationException("cancelled")
        val result = assertFailsWith<CancellationException> {
            writeEncodedJpeg(::brokenOutput) {
                try { it.write(1) } catch (_: IOException) { }
                throw cancelled
            }
        }
        assertTrue(result === cancelled)
    }

    @Test
    fun conversionPropagatesOperationCancellationWhileTransferIsActive() {
        val logs = WarningsAndErrors()
        KmLogging.setLoggers(logs)
        try {
            // The transfer that asked for the conversion is still running, and one operation inside the
            // conversion stops by raising its own cancellation. The conversion hands that ending to the
            // caller as it is: returning as if the photo were done would pass half a photo for a whole
            // one, and reporting it as a failed conversion would send the operator looking for a
            // decoding fault that did not happen. The caller sits on the dispatcher of the real
            // transfer, so no change of dispatcher, only the conversion itself, carries the ending back.
            val cause = IllegalStateException("the operation's original cause")
            val operationCancellation =
                CancellationException("the path could not be read because the operation was cancelled", cause)
            var pathReads = 0
            val source = object : File("unused.hif") {
                override fun getAbsolutePath(): String {
                    pathReads++
                    throw operationCancellation
                }
            }
            val ending = runBlocking(Dispatchers.IO) {
                val ofTheConversion = runCatching { convertAndroidHeifToJpeg(source, File("unused.jpg")) }
                assertTrue(isActive, "the transfer was cancelled by the conversion it asked for")
                ofTheConversion
            }
            assertTrue(ending.isFailure, "the conversion ended as $ending while the transfer was still active")
            val cancellation = assertIs<CancellationException>(ending.exceptionOrNull())
            assertEquals(operationCancellation.message, cancellation.message)
            // Coroutine stack-trace recovery can wrap the original cancellation even on the same dispatcher.
            assertTrue(
                generateSequence<Throwable>(cancellation) { it.cause }.any { it === operationCancellation },
                "the caller must receive the original cancellation in the exception chain",
            )
            assertEquals(1, pathReads)
            assertEquals(emptyList<String>(), logs.lines, "the cancellation was reported as a failure")
        } finally {
            KmLogging.setLoggers(PlatformLogger(FixedLogLevel(true)))
        }
    }
}
