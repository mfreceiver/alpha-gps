package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [removeWhatTheTestLeftInTheGallery], [GalleryRowsRule] and [GalleryOfTheDevice] decide which rows a test removes
 * from the gallery and whether what the gallery said lets the test trust that nothing is left. A gallery that keeps
 * its rows in memory stands in for the real one, so that a refusal and a removal that does nothing can be asked for.
 * The verdict for every combination of a removal and a last answer is in [GalleryCleanupMatrixDeviceTest].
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
        assertEquals(listOf(ownProbe.uri to probe, ownPhoto.uri to photo), gallery.removals)
        assertEquals(others, gallery.rows, "A row under another name is somebody else's and is left alone")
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

    /**
     * The first question is refused: the rows whose addresses the test holds are still removed once, and a row
     * only a later answer shows is reported as left behind, for it was never said to be this test's while there
     * was a removal to be done.
     */
    @Test
    fun aRefusalOfTheFirstQuestionRemovesWhatIsHeldOnceAndRemovesNothingElse() {
        val ownPhoto = row(11, photo)
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownPhoto, ownProbe)).apply {
            failureOfTheFirstListing = SecurityException("no access to the first question")
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertEquals(listOf(ownPhoto), cleanup.leftBehind)
        assertContains(
            cleanup.describe(),
            "asking which rows of this test the gallery lists was refused: no access to the first question",
        )
        assertEquals(
            listOf(ownProbe.uri to probe),
            gallery.removals,
            "Only a row whose address is held is removed on the way; one that only the last answer shows is not",
        )
    }

    /**
     * A row was made and its address is held: the removal of it was asked for, and only the gallery's last
     * answer can say that it is gone. A gallery that refuses that answer leaves the matter open, which is a
     * failure with the refusal as the reason, also when nothing was removed on the way.
     */
    @Test
    fun aRefusalToConfirmThatAHeldRowIsGoneIsAFailureThatKeepsTheReason() {
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownProbe)).apply {
            failureOfTheLastListings = SecurityException("no access to content://media/external/images/media")
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertTrue(cleanup.leftBehind.isEmpty(), "Nothing was seen to be left behind; what is missing is the answer")
        assertContains(
            cleanup.describe(),
            "asking whether the gallery still lists rows of this test was refused: " +
                "no access to content://media/external/images/media",
        )
        assertEquals(listOf(ownProbe.uri to probe), gallery.removals, "The held row is removed once, under its own name")
    }

    @Test
    fun aHeldRowWhoseRemovalRemovedNothingAndIsNotConfirmedKeepsBothReasons() {
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownProbe)).apply {
            ineffective += ownProbe.uri
            failureOfTheLastListings = SecurityException("no access to content://media/external/images/media")
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertContains(cleanup.describe(), "removing ${ownProbe.uri}, listed as $probe, removed nothing")
        assertContains(cleanup.describe(), "was refused: no access to content://media/external/images/media")
        assertEquals(listOf(ownProbe.uri to probe), gallery.removals)
    }

    @Test
    fun aHeldRowWhoseRemovalWasRefusedAndIsNotConfirmedKeepsBothReasons() {
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownProbe)).apply {
            refused += ownProbe.uri
            failureOfTheLastListings = SecurityException("no access to content://media/external/images/media")
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertContains(cleanup.describe(), "removing ${ownProbe.uri}, listed as $probe, was refused: no access to ${ownProbe.uri}")
        assertContains(cleanup.describe(), "asking whether the gallery still lists rows of this test was refused")
        assertEquals(listOf(ownProbe.uri to probe), gallery.removals)
    }

    /**
     * The real gallery says by giving no cursor at all that it did not answer. That ends the cleaning up without a
     * verdict and with that as the reason; what went wrong on the way is not dropped with it.
     */
    @Test
    fun aLastQuestionWithoutAnAnswerEndsTheCleaningUpWithTheReasonsSoFar() {
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownProbe)).apply {
            ineffective += ownProbe.uri
            failureOfTheLastListings = GalleryDidNotAnswer("The gallery did not answer the query")
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertTrue(cleanup.leftBehind.isEmpty())
        assertContains(cleanup.describe(), "removing ${ownProbe.uri}, listed as $probe, removed nothing")
        assertContains(
            cleanup.describe(),
            "asking whether the gallery still lists rows of this test got no answer: " +
                GalleryDidNotAnswer("The gallery did not answer the query"),
        )
        assertEquals(listOf(ownProbe.uri to probe), gallery.removals)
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

    /** A test whose rows are gone when it ends ends with the failure of its body, if it has one, and nothing else. */
    @Test
    fun aTestWhoseRowsAreGoneAtTheEndEndsWithoutAFailure() {
        val gallery = FakeGallery(emptyList())
        val rule = GalleryRowsRule(gallery)
        val made = mutableListOf<HeldGalleryRow>()

        val ending = runThroughTheRule(rule) {
            made += rule.insertPending(probe)
            assertEquals(listOf(GalleryRow(made.single().uri, probe)), rule.question())
        }

        assertNull(ending)
        assertEquals(listOf(made.single().uri to probe), gallery.removals, "The photo the test made is removed once, at the end")
        assertTrue(gallery.rows.isEmpty())
    }

    /**
     * A row the test made and the gallery keeps, whatever it is told, is what the end of the test reports, with
     * the gallery's own reason for the removal next to it; the row is not asked for a second time.
     */
    @Test
    fun aHeldRowTheGalleryKeepsIsReportedByTheEndOfTheTest() {
        val gallery = FakeGallery(emptyList())
        val rule = GalleryRowsRule(gallery)
        var made: HeldGalleryRow? = null

        val ending = runThroughTheRule(rule) {
            made = rule.insertPending(probe).also { gallery.ineffective += it.uri }
        }

        val report = checkNotNull(assertIs<AssertionError>(ending).message)
        assertContains(report, "The gallery keeps what this test made: $probe at ${made?.uri}", message = report)
        assertContains(report, "removing ${made?.uri}, listed as $probe, removed nothing", message = report)
        assertEquals(listOf(made?.uri to probe), gallery.removals, "The row is removed once, and that is all")
    }

    /**
     * A photo made to be left out of the question while the body runs is this test's from the moment it is made. A
     * body that throws at once still has it removed at the end, once, by its address and under its whole name, while
     * the gallery would not say which rows it lists the first time it is asked. Whether it is gone is read off the
     * gallery's own rows, not off what the cleaning up says about itself.
     */
    @Test
    fun outsideRowIsOwnedEvenWhenBodyThrows() {
        val gallery = FakeGallery(emptyList()).apply {
            failureOfTheFirstListing = SecurityException("no access to the first question")
        }
        val rule = GalleryRowsRule(gallery)
        val other = "${photo.removeSuffix(".jpg")}-of-another-test.jpg"

        val ending = runThroughTheRule(rule) {
            rule.reserve(probe)
            rule.withARowOutsideTheQuestion(other) { throw IllegalStateException("BODY_SENTINEL") }
        }

        val failure = assertIs<IllegalStateException>(ending, "The failure of the body is the failure of the test; nothing else failed")
        assertEquals("BODY_SENTINEL", failure.message)
        val control = gallery.inserted.single()
        assertEquals(listOf(control.uri to other), gallery.removals, "The photo is removed once, by its address under its whole name")
        assertTrue(gallery.rows.isEmpty(), "The gallery's own rows no longer have the photo")
        assertTrue(other in gallery.asked.last(), "Once the body ended, the photo's name is asked about again")
    }

    /**
     * The report of a run keeps the last failure of a test only, and the cleaning up is the last thing a test
     * does. A body that failed and a gallery that will not confirm at the end are one failure with both reasons.
     */
    @Test
    fun bodyAndCleanupFailuresAreBothReported() {
        val gallery = FakeGallery(emptyList()).apply {
            failureOfTheLastListings = SecurityException("FINAL_DENIED")
        }
        val rule = GalleryRowsRule(gallery)

        val ending = runThroughTheRule(rule) {
            rule.reserve(probe)
            throw AssertionError("BODY_SENTINEL")
        }

        val failure = assertIs<AssertionError>(ending)
        val report = checkNotNull(failure.message)
        assertContains(report, "FINAL_DENIED", message = "The reason of the cleaning up is kept")
        assertContains(report, "BODY_SENTINEL", message = "How the body ended is kept next to it")
        assertTrue(report.indexOf("FINAL_DENIED") < report.indexOf("BODY_SENTINEL"), report)
    }

    /**
     * The product under test is known to register its photo under a name; nobody holds the address. The name alone
     * is what the test goes by: the row is listed while the body runs and removed once at the end, by its address
     * under that whole name.
     */
    @Test
    fun reservedOutputIsFoundWithoutAHeldUri() {
        val own = row(11, photo)
        val gallery = FakeGallery(listOf(own))
        val rule = GalleryRowsRule(gallery)

        val ending = runThroughTheRule(rule) {
            rule.reserve(photo)
            assertEquals(listOf(own), rule.question(), "The reserved name is asked about while the body runs")
        }

        assertNull(ending)
        assertEquals(listOf(own.uri to photo), gallery.removals)
        assertTrue(gallery.rows.isEmpty())
    }

    /**
     * The gallery of the device says by giving no cursor that it did not answer. After a removal that did nothing,
     * or was refused, that ends the cleaning up with both reasons: neither the one nor the other is dropped, and
     * nothing is claimed to be gone.
     */
    @Test
    fun nullCursorAfterFailedRemovalKeepsBothReasons() {
        val own = row(12, probe)
        val removals = mapOf(
            "removed nothing" to { _: Uri -> 0 },
            "was refused: REFUSED_ON_THE_WAY" to { uri: Uri -> throw SecurityException("REFUSED_ON_THE_WAY: no access to $uri") },
        )

        removals.forEach { (how, removal) ->
            val gallery = GalleryOfTheDevice(
                FakeAnswers().apply {
                    rowsOfEveryQuestion = listOf(cursorOf(own), null)
                    answerToRemoval = removal
                },
            )

            val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(own.uri, probe)), setOf(probe))

            assertFalse(cleanup.clean, how)
            assertTrue(cleanup.leftBehind.isEmpty(), how)
            assertContains(cleanup.describe(), "removing ${own.uri}, listed as $probe, $how", message = how)
            assertContains(
                cleanup.describe(),
                "asking whether the gallery still lists rows of this test got no answer: " +
                    GalleryDidNotAnswer("The gallery did not answer the query"),
                message = how,
            )
        }
    }

    /** A refusal of the gallery reaches the reason of the cleaning up as the gallery said it, name for name. */
    @Test
    fun adapterPreservesRemovalRefusal() {
        val own = row(12, probe)
        val refusal = "REFUSAL_MARKER-7f3a: no access to content://media/external/images/media/12"
        val gallery = GalleryOfTheDevice(
            FakeAnswers().apply {
                answerToRemoval = { throw SecurityException(refusal) }
                refusalOfQuestions = SecurityException(refusal)
            },
        )

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(own.uri, probe)), setOf(probe))

        assertFalse(cleanup.clean)
        assertEquals(
            listOf(
                "removing ${own.uri}, listed as $probe, was refused: $refusal",
                "asking which rows of this test the gallery lists was refused: $refusal",
                "asking whether the gallery still lists rows of this test was refused: $refusal",
            ),
            cleanup.reasons,
        )
    }

    /** The gallery is asked by the whole names, with the pending rows included, and a row is removed under one name. */
    @Test
    fun theGalleryIsAskedByWholeNamesWithThePendingRowsAndARowIsRemovedUnderItsName() {
        val own = row(12, probe)
        val answers = FakeAnswers().apply {
            rowsOfEveryQuestion = listOf(cursorOf(own))
            answerToRemoval = { 1 }
        }
        val gallery = GalleryOfTheDevice(answers)
        val names = linkedSetOf(probe, photo)

        assertEquals(listOf(own), gallery.list(names))
        val question = answers.questions.single()
        assertEquals(
            "${MediaStore.MediaColumns.DISPLAY_NAME} IN (?, ?)",
            question.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
        )
        assertEquals(listOf(probe, photo), question.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toList())
        assertEquals(MediaStore.MATCH_INCLUDE, question.getInt(MediaStore.QUERY_ARG_MATCH_PENDING))
        assertEquals(1, gallery.remove(own.uri, probe))
        assertEquals(listOf(own.uri to probe), answers.removals)
        assertEquals(
            listOf("${MediaStore.MediaColumns.DISPLAY_NAME} = ?"),
            answers.conditions,
            "A row is removed under the whole name it is known by, next to its address",
        )
    }

    /** An answer that lists a row under a name that was not asked about says nothing about the test and is not used. */
    @Test
    fun anAnswerThatListsARowUnderAnotherNameIsNotTrusted() {
        val gallery = GalleryOfTheDevice(
            FakeAnswers().apply { rowsOfEveryQuestion = listOf(cursorOf(row(21, "family-$token.jpg"))) },
        )

        val ending = assertFailsWith<IllegalStateException> { gallery.list(setOf(probe)) }

        assertContains(checkNotNull(ending.message), "cannot be trusted")
    }

    /**
     * A row under a name of this test that lies in another folder is not removed: that folder is not where a test
     * makes its rows. The names are this run's, so the test is told about the row instead of being told all is well.
     */
    @Test
    fun aRowUnderANameOfThisTestThatLiesInAnotherFolderIsLeftAloneAndReported() {
        val elsewhere = GalleryRow(row(11, photo).uri, photo, "DCIM/AnotherApp")
        val gallery = FakeGallery(listOf(elsewhere))

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, emptyList(), names)

        assertFalse(cleanup.clean, "A row under a name of this test is still the test's to answer for")
        assertEquals(listOf(elsewhere), cleanup.leftBehind)
        assertEquals(emptyList(), gallery.removals, "The row is not removed: it was not made where a test makes its rows")
        assertEquals(emptyList(), gallery.askedAt, "No address is held, so the gallery is not asked about addresses")
        assertContains(
            cleanup.describe(),
            "$photo at ${elsewhere.uri} lies in DCIM/AnotherApp, not in Pictures/Alpha GPS where the rows of a " +
                "test are made, so it was left alone",
        )
    }

    /** The last question is refused: no row is claimed to be gone although the removal said it removed one. */
    @Test
    fun aRefusalOfTheLastQuestionsClaimsNothingGoneAndKeepsTheReason() {
        val ownProbe = row(12, probe)
        val gallery = FakeGallery(listOf(ownProbe)).apply {
            failureOfTheLastListings = SecurityException("no access to the last questions")
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(ownProbe.uri, probe)), names)

        assertFalse(cleanup.clean)
        assertTrue(cleanup.leftBehind.isEmpty(), "Nothing is claimed to be gone, and nothing is claimed to be left")
        assertEquals(listOf(ownProbe.uri to probe), gallery.removals, "A row is not removed a second time")
        assertContains(
            cleanup.describe(),
            "asking whether the gallery still lists rows of this test was refused: no access to the last questions",
        )
        assertTrue(gallery.askedAt.isEmpty(), "Once the gallery refused its last answer, nothing more is asked of it")
    }

    /**
     * A row this test made that the gallery lists under another name now was changed by somebody: the last answer
     * says so, the removal is not tried a second time, and the cleaning up is a failure that names the row.
     */
    @Test
    fun aRowThisTestMadeThatIsListedUnderAnotherNameIsReportedAndNotRemovedAgain() {
        val own = row(11, photo)
        val gallery = FakeGallery(listOf(own))
        gallery.rename(own, "IMG_20801231_235959.jpg")
        val renamed = checkNotNull(gallery.rows.single { it.uri == own.uri })

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(own.uri, photo)), names)

        assertFalse(cleanup.clean)
        assertEquals(listOf(renamed), cleanup.leftBehind, "Under no name of this test is a row listed any more")
        assertEquals(listOf(own.uri to photo), gallery.removals, "The row is not removed a second time, under no name")
        assertEquals(listOf(renamed), gallery.rows, "The gallery keeps the row: it was changed by somebody")
        assertContains(
            cleanup.describe(),
            "under another name than the $photo this test made it under: IMG_20801231_235959.jpg",
        )
    }

    /** An answer about addresses that lists a row at an address that was not asked about says nothing and is not used. */
    @Test
    fun anAnswerAboutAnAddressThatWasNotAskedAboutIsNotTrusted() {
        val answers = FakeAnswers().apply {
            rowsOfTheAddressQuestion = listOf(cursorOf(row(11, "IMG_20801231_235959.jpg"), row(22, "family-$token.jpg")))
        }
        val gallery = GalleryOfTheDevice(answers)

        val ending = assertFailsWith<IllegalStateException> { gallery.rowsAt(setOf(row(11, photo).uri)) }

        assertContains(checkNotNull(ending.message), "cannot be trusted")
    }

    /** A row another holder made becomes this test's once the rule takes it over: the end of the test removes it. */
    @Test
    fun aRowTakenOverFromAnotherHolderIsRemovedAtTheEndOfTheTest() {
        val probe = row(12, this.probe)
        val gallery = FakeGallery(listOf(probe))
        val rule = GalleryRowsRule(gallery)

        val ending = runThroughTheRule(rule) { rule.adopt(HeldGalleryRow(probe.uri, this.probe)) }

        assertNull(ending)
        assertEquals(listOf(probe.uri to this.probe), gallery.removals)
        assertEquals(emptyList(), gallery.rows, "The gallery must no longer have the row that was taken over")
    }

    /** A row the rule takes over twice is asked for once, by its address and under its whole name. */
    @Test
    fun aRowTakenOverTwiceIsRemovedOnce() {
        val probe = row(12, this.probe)
        val gallery = FakeGallery(listOf(probe))
        val rule = GalleryRowsRule(gallery)

        val ending = runThroughTheRule(rule) {
            rule.adopt(HeldGalleryRow(probe.uri, this.probe))
            rule.adopt(HeldGalleryRow(probe.uri, this.probe))
        }

        assertNull(ending)
        assertEquals(
            listOf(probe.uri to this.probe),
            gallery.removals,
            "The row is asked for once, under its whole name",
        )
        assertEquals(emptyList(), gallery.rows, "The gallery must no longer have the row that was taken over twice")
    }

    /** A row the test made and then took over as well is asked for once, by its address and under its whole name. */
    @Test
    fun aRowTheTestMadeAndTookOverAsWellIsRemovedOnce() {
        val gallery = FakeGallery(emptyList())
        val rule = GalleryRowsRule(gallery)
        val made = rule.insertPending(this.probe)

        val ending = runThroughTheRule(rule) { rule.adopt(made) }

        assertNull(ending)
        assertEquals(listOf(made.uri to made.name), gallery.removals, "The row is asked for once, under its whole name")
        assertEquals(emptyList(), gallery.rows, "The gallery must no longer have the row the test made")
    }

    /**
     * A row the gallery lists twice over is asked for once, by its address and under its whole name. That holds
     * also when the removal did not take and the gallery keeps listing it twice: it is one row left behind, not
     * two, and it is not asked for again.
     */
    @Test
    fun aRowTheGalleryListsTwiceIsRemovedOnce() {
        val own = row(11, photo)
        val gallery = FakeGallery(listOf(own)).apply {
            listsTwice += own.uri
            ineffective += own.uri
        }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(own.uri, photo)), names)

        assertFalse(cleanup.clean, "The gallery still lists the row, so nothing says that it is gone")
        assertEquals(listOf(own.uri to photo), gallery.removals, "The row is asked for once, under its whole name")
        assertEquals(listOf(own), cleanup.leftBehind, "The row the gallery still lists twice is one row left behind")
        assertEquals(
            listOf("removing ${own.uri}, listed as $photo, removed nothing"),
            cleanup.reasons,
            cleanup.describe(),
        )
    }

    /** A row the gallery lists twice over, under a name of the test and not held, is asked for once. */
    @Test
    fun aRowTheGalleryListsTwiceIsRemovedOnceWhenNotHeld() {
        val own = row(11, photo)
        val gallery = FakeGallery(listOf(own)).apply { listsTwice += own.uri }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, emptyList(), names)

        assertTrue(cleanup.clean, cleanup.describe())
        assertEquals(listOf(own.uri to photo), gallery.removals, "The row is asked for once, under its whole name")
        assertEquals(emptyList(), gallery.rows, "The gallery must no longer have the row it listed twice")
    }

    /** The answer of the gallery naming a row twice makes for one removal, by its address and under its whole name. */
    @Test
    fun anAnswerNamingARowTwiceMakesForOneRemoval() {
        val own = row(11, photo)
        val answers = FakeAnswers().apply {
            rowsOfEveryQuestion = listOf(cursorOf(own, own))
            answerToRemoval = { 1 }
        }
        val gallery = GalleryOfTheDevice(answers)

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, emptyList(), names)

        assertTrue(cleanup.clean, cleanup.describe())
        assertEquals(
            listOf(own.uri to photo),
            answers.removals,
            "One removal is asked for, by the address under the whole name",
        )
        assertEquals(listOf("${MediaStore.MediaColumns.DISPLAY_NAME} = ?"), answers.conditions)
    }

    /**
     * The gallery lists a row the test holds under another name of the test: the row the test holds comes first,
     * it is asked for once and as held, and what came of it says both names.
     */
    @Test
    fun aHeldRowListedUnderAnotherNameOfTheTestIsRemovedOnceAsHeldAndSaid() {
        val own = row(12, probe)
        val gallery = FakeGallery(listOf(own)).apply { rename(own, photo) }

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, listOf(HeldGalleryRow(own.uri, probe)), names)

        assertEquals(listOf(own.uri to probe), gallery.removals, "The row is asked for once, as the test holds it")
        assertEquals(listOf(GalleryRow(own.uri, photo)), cleanup.leftBehind)
        assertTrue(cleanup.reasons.any { it.contains(photo) && it.contains(probe) }, cleanup.describe())
    }

    /**
     * A row the test took over under two names is asked for once, as it was held first; what came of it names the
     * other name too.
     */
    @Test
    fun aRowTakenOverUnderTwoNamesIsRemovedOnceAsHeldFirstAndSaid() {
        val own = row(12, probe)
        val gallery = FakeGallery(listOf(own))

        val held = listOf(HeldGalleryRow(own.uri, photo), HeldGalleryRow(own.uri, probe))

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, held, names)

        assertEquals(listOf(own.uri to photo), gallery.removals, "The row is asked for once, as it was held first")
        assertEquals(listOf(own), cleanup.leftBehind)
        assertTrue(cleanup.reasons.any { it.contains(photo) && it.contains(probe) }, cleanup.describe())
    }

    /** A row comes with the folder the gallery names it in, and with none when the gallery does not name one. */
    @Test
    fun aRowComesWithTheFolderTheGalleryNamesItIn() {
        val named = row(11, photo, "Pictures/Alpha GPS")
        val elsewhere = row(12, probe, "DCIM/AnotherApp")
        val unnamed = row(13, photo, folder = null)
        val gallery = GalleryOfTheDevice(FakeAnswers().apply { rowsOfEveryQuestion = listOf(cursorOf(named, elsewhere, unnamed)) })

        val listed = gallery.list(names)

        assertEquals(listOf(named, elsewhere, unnamed), listed)
        assertTrue(named.liesWhereTheRowsOfATestAreMade, "A row in the folder of the rows of a test lies where they are made")
        assertFalse(elsewhere.liesWhereTheRowsOfATestAreMade, "A row in another folder does not")
        assertFalse(unnamed.liesWhereTheRowsOfATestAreMade, "A row whose folder the gallery does not name does not")
    }

    private fun row(id: Int, name: String?, folder: String? = FOLDER_OF_THE_ROWS_OF_A_TEST) =
        GalleryRow(Uri.parse("content://media/external/images/media/$id"), name, folder)

    /** Runs [body] as the body of a test that [rule] is applied to, and gives how that test ended, if it failed. */
    private fun runThroughTheRule(rule: GalleryRowsRule, body: () -> Unit): Throwable? = runCatching {
        rule.apply(object : Statement() {
            override fun evaluate() = body()
        }, Description.createTestDescription(javaClass, "a test")).evaluate()
    }.exceptionOrNull()

    private fun cursorOf(vararg rows: GalleryRow): Cursor = MatrixCursor(
        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
    ).apply {
        rows.forEach { addRow(arrayOf<Any?>(it.uri.lastPathSegment, it.name, it.folder)) }
    }

    /** A gallery that keeps its rows in memory, does what each removal is told to do, and can be told to refuse. */
    private class FakeGallery(initial: List<GalleryRow>) : GalleryBackend {
        val rows = initial.toMutableList()

        /** The photos the gallery registered through this gallery, in order. */
        val inserted = mutableListOf<HeldGalleryRow>()

        /** Every removal the test asked for, with the name it named. */
        val removals = mutableListOf<Pair<Uri, String>>()

        /** The names of every question the test asked so far. */
        val asked = mutableListOf<Set<String>>()

        /** The addresses of every question by addresses the test asked so far. */
        val askedAt = mutableListOf<Set<Uri>>()

        /** The rows that are in the answer only once the test has asked before. */
        var appearingLater: List<GalleryRow> = emptyList()

        /** What the gallery says when it refuses to tell which rows it lists. */
        var refusalOfListing: SecurityException? = null

        /** What the gallery says, or how it fails, when asked which rows it lists the first time. */
        var failureOfTheFirstListing: RuntimeException? = null

        /** What the gallery says, or how it fails, when asked which rows it lists after the first question. */
        var failureOfTheLastListings: RuntimeException? = null

        /** The rows whose removal the gallery refuses. */
        val refused = mutableSetOf<Uri>()

        /** The rows whose removal does nothing, while the gallery keeps listing them. */
        val ineffective = mutableSetOf<Uri>()

        /** The rows the gallery lists twice over in every answer, as a row under two of its names might be. */
        val listsTwice = mutableSetOf<Uri>()

        private var nextId = 1000
        private var answers = 0

        override fun insertPending(name: String): Uri {
            val held = HeldGalleryRow(Uri.parse("content://media/external/images/media/${nextId++}"), name)
            rows += GalleryRow(held.uri, held.name)
            inserted += held
            return held.uri
        }

        override fun remove(uri: Uri, name: String): Int {
            removals += uri to name
            if (uri in refused) throw SecurityException("no access to $uri")
            if (uri in ineffective) return 0
            val row = rows.singleOrNull { it.uri == uri && it.name == name } ?: return 0
            rows -= row
            return 1
        }

        override fun list(names: Set<String>): List<GalleryRow> {
            asked += names
            refusalOfListing?.let { throw it }
            answers++
            if (answers == 1) failureOfTheFirstListing?.let { throw it }
            if (answers >= 2) failureOfTheLastListings?.let { throw it }
            return (if (answers == 1) rows else rows + appearingLater)
                .filter { it.isUnder(names) }
                .flatMap { if (it.uri in listsTwice) listOf(it, it) else listOf(it) }
        }

        override fun rowsAt(addresses: Set<Uri>): List<GalleryRow> {
            askedAt += addresses
            refusalOfListing?.let { throw it }
            failureOfTheLastListings?.let { throw it }
            return rows.filter { it.uri in addresses }
        }

        /** Changes the name the gallery lists a row under, as another test or another run would. */
        fun rename(row: GalleryRow, name: String) {
            rows -= row
            rows += row.copy(name = name)
        }
    }

    /** The answers of a gallery that is not there: what every question gets is told beforehand. */
    private class FakeAnswers : GalleryAnswers {
        /** Every question of the rows so far, as it was asked. */
        val questions = mutableListOf<Bundle>()

        /** Every removal so far, by the name it named. */
        val removals = mutableListOf<Pair<Uri, String>>()

        /** The condition of every removal so far. */
        val conditions = mutableListOf<String>()

        /** What the first, the second, ... question of the rows gets; a question beyond them gets an empty answer. */
        var rowsOfEveryQuestion: List<Cursor?> = emptyList()

        /** What the first, the second, ... question by addresses gets; a question beyond them gets an empty answer. */
        var rowsOfTheAddressQuestion: List<Cursor?> = emptyList()

        /** What a removal answers. */
        var answerToRemoval: (Uri) -> Int = { 0 }

        /** What every question of the rows does instead of answering, when the gallery refuses them all. */
        var refusalOfQuestions: SecurityException? = null

        override fun insert(values: ContentValues): Uri? = null

        private fun emptyCursor(): Cursor = MatrixCursor(
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
            ),
        )

        private var addressQuestions = 0

        override fun rows(question: Bundle): Cursor? {
            questions += question
            refusalOfQuestions?.let { throw it }
            val byAddresses = question.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
                ?.startsWith("${MediaStore.MediaColumns._ID} IN") == true
            val answersSoFar: List<Cursor?>
            val answer: Int
            if (byAddresses) {
                addressQuestions++
                answersSoFar = rowsOfTheAddressQuestion
                answer = addressQuestions - 1
            } else {
                answersSoFar = rowsOfEveryQuestion
                answer = questions.size - addressQuestions - 1
            }
            return if (answer in answersSoFar.indices) answersSoFar[answer] else emptyCursor()
        }

        override fun remove(uri: Uri, where: String, args: Array<String>): Int {
            conditions += where
            removals += uri to args.single()
            return answerToRemoval(uri)
        }
    }
}
