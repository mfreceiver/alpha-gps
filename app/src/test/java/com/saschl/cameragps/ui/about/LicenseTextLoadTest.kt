package com.saschl.cameragps.ui.about

import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The outcomes of [loadLicenseText]. The read is a stand-in that counts its calls, so these tests
 * touch no asset and no disk.
 */
class LicenseTextLoadTest {
    private val entry = LicenseEntry("lib", "Lib", "MIT", "MIT.txt", null)

    @Test
    fun anUnknownIdReadsNothing() = runTest {
        var reads = 0

        val state = loadLicenseText(LicenseCatalog.find("no-such-component")) { reads++; "" }

        assertSame(LicenseTextState.Missing, state)
        assertEquals(0, reads)
    }

    @Test
    fun anEmptyOrUnreadableTextFailsAndALaterReadCanSucceed() = runTest {
        val asked = mutableListOf<String>()
        var attempts = 0
        suspend fun read(name: String): String {
            asked += name
            attempts++
            return when (attempts) {
                1 -> "  \n\t"
                2 -> throw FileNotFoundException("the bundled file is missing")
                else -> "MIT License\n\nCopyright (c) the authors"
            }
        }

        assertSame(LicenseTextState.Failed, loadLicenseText(entry, ::read))
        assertSame(LicenseTextState.Failed, loadLicenseText(entry, ::read))
        assertEquals(LicenseTextState.Ready("MIT License\n\nCopyright (c) the authors"), loadLicenseText(entry, ::read))
        // The reader is handed the entry's own asset name, and nothing else.
        assertEquals(List(3) { "MIT.txt" }, asked)
    }

    @Test
    fun aCancelledReadPropagatesInsteadOfBecomingAFailure() = runTest {
        val cancelled = CancellationException("the page was left")

        val thrown = try {
            loadLicenseText(entry) { throw cancelled }
            null
        } catch (passed: CancellationException) {
            passed
        }

        assertSame(cancelled, thrown)
    }
}
