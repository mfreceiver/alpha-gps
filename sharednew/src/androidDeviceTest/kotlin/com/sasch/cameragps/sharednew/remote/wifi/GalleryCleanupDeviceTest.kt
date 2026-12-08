package com.sasch.cameragps.sharednew.remote.wifi

import android.net.Uri
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [removeWhatTheTestLeftInTheGallery] decides which rows a test removes from the gallery and whether the gallery's
 * answer lets the test trust that nothing is left. A gallery that keeps its rows in memory stands in for the real
 * one, so that a refusal and a removal that does nothing can be asked for.
 */
class GalleryCleanupDeviceTest {
    /** A token of one run of a test, whole and unique. */
    private val token = "1f2e3d4c-5b6a-4978-8123-456789abcdef"
    private val photo = "DSC04123.MIDWAY$token.jpg"
    private val probe = "DSC04123.MIDWAY$token-probe.jpg"
    private val names = setOf(photo, probe)

    @Test
    fun onlyTheRowsUnderTheNamesOfThisTestAreRemoved() {
        val ownPhoto = row(11, photo)
        val ownProbe = row(12, probe)
        val others = listOf(
            row(21, "DSC04123.MIDWAY-probe.jpg"),
            row(22, "family-$token.jpg"),
            row(23, "family-1f2e3d4c.jpg"),
            row(24, "DSC04123.MIDWAY1f2e3d4c-5b6a-4978-8123-456789abcdee.jpg"),
            row(25, ""),
            row(26, null),
        )
        val gallery = FakeGallery(others + ownPhoto + ownProbe)
        val held = listOf(HeldGalleryRow(ownProbe.uri, probe))

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, held, names)

        assertTrue(cleanup.clean, cleanup.describe())
        assertContentEquals(listOf(ownProbe.uri to probe, ownPhoto.uri to photo), gallery.removals)
        assertContentEquals(others, gallery.rows, "A row under another name is somebody else's and is left alone")
    }

    @Test
    fun aHeldRowWhoseRemovalRemovedNothingIsTriedOnceAndReported() {
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownProbe)).apply { ineffective += ownProbe.uri }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertEquals(listOf(ownProbe), cleanup.leftBehind)
        assertContains(cleanup.describe(), "removed nothing")
        assertEquals(
            listOf(ownProbe.uri to probe),
            gallery.removals,
            "A row is not removed a second time: the gallery's answer says that the first time did not do",
        )
    }

    @Test
    fun aRowThatIsListedOnlyByTheSecondAnswerIsReportedAsLeftBehind() {
        val ownPhoto = row(11, photo)
        val gallery = FakeGallery(emptyList()).apply { appearingLater = listOf(ownPhoto) }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, emptyList(), names)

        assertFalse(cleanup.clean)
        assertEquals(listOf(ownPhoto), cleanup.leftBehind)
        assertContains(cleanup.describe(), "did not list")
    }

    @Test
    fun aRefusalToSayWhichRowsAreListedIsAFailureThatKeepsTheReason() {
        val gallery = FakeGallery(emptyList()).apply {
            refusalOfListing = SecurityException("no access to content://media/external/images/media")
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, emptyList(), names)

        assertFalse(cleanup.clean)
        assertTrue(cleanup.leftBehind.isEmpty())
        assertContains(cleanup.describe(), "no access to content://media/external/images/media")
        assertEquals(emptyList(), gallery.removals, "Nothing is removed that the gallery did not say is this test's")
    }

    @Test
    fun aHeldRowThatIsAlreadyGoneIsNotAskedForAgain() {
        val gone = row(12, probe)
        val gallery = FakeGallery(emptyList())

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(gone.uri, probe)), names)

        assertTrue(cleanup.clean, cleanup.describe())
        assertEquals(listOf(gone.uri to probe), gallery.removals)
    }

    @Test
    fun aRefusedRemovalOfAHeldRowTheGalleryNoLongerListsIsNotAFailure() {
        val gone = row(12, probe)
        val gallery = FakeGallery(emptyList()).apply { refused += gone.uri }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(gone.uri, probe)), names)

        assertTrue(cleanup.clean, cleanup.describe())
    }

    @Test
    fun aRefusedRemovalOfAHeldRowThatIsStillListedKeepsTheReason() {
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownProbe)).apply { refused += ownProbe.uri }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertEquals(listOf(ownProbe), cleanup.leftBehind)
        assertContains(cleanup.describe(), "was refused: no access to ${ownProbe.uri}")
    }

    private fun row(id: Int, name: String?) =
        GalleryRow(Uri.parse("content://media/external/images/media/$id"), name)

    /** A gallery that keeps its rows in memory, does what each removal is told to do, and can be told to refuse. */
    private class FakeGallery(initial: List<GalleryRow>) : GalleryOfThisTest {
        val rows = initial.toMutableList()

        /** Every removal the test asked for, with the name it named. */
        val removals = mutableListOf<Pair<Uri, String>>()

        /** The rows that are in the answer only once the test has asked before. */
        var appearingLater: List<GalleryRow> = emptyList()

        /** What the gallery says when it refuses to tell which rows it lists. */
        var refusalOfListing: SecurityException? = null

        /** The rows whose removal the gallery refuses. */
        val refused = mutableSetOf<Uri>()

        /** The rows whose removal does nothing, while the gallery keeps listing them. */
        val ineffective = mutableSetOf<Uri>()

        private var answers = 0

        override fun remove(uri: Uri, name: String): Int {
            removals += uri to name
            if (uri in refused) throw SecurityException("no access to $uri")
            if (uri in ineffective) return 0
            val row = rows.singleOrNull { it.uri == uri && it.name == name } ?: return 0
            rows -= row
            return 1
        }

        override fun list(): List<GalleryRow> {
            refusalOfListing?.let { throw it }
            answers++
            return if (answers == 1) rows.toList() else rows + appearingLater
        }
    }
}
