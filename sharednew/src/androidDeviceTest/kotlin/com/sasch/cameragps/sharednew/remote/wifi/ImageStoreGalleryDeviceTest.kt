package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentResolver
import android.content.ContentUris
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Behavioral contract and cleanup-ownership tests for [ImageStoreGallery] together with [GalleryRowsRule] and
 * [GalleryOfTheDevice], using injectable gallery answers so untrusted responses and ownership boundaries can be
 * exercised deterministically.
 */
class ImageStoreGalleryDeviceTest {
    private val token = "1f2e3d4c-5b6a-4978-8123-456789abcdef"
    private val photoA = "DSC0123-$token-a.jpg"
    private val photoB = "DSC0123-$token-b.jpg"

    @Test
    fun entriesSendsDisplayNameConditionAutoRenamePatternMatchPendingAndProjectionWithoutHonoredArgs() {
        val pendingRow = fakeRow(11, photoA, pending = true, folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val committedRow = fakeRow(12, photoB, pending = false, folder = FOLDER_OF_THE_ROWS_OF_A_TEST)
        val answers = ScriptedAnswers(
            nextCursors = listOf(entriesCursor(pendingRow, committedRow, extras = Bundle.EMPTY)),
        )
        val gallery = ImageStoreGallery(answers)

        val observed = gallery.entries(linkedSetOf(photoA, photoB))

        val (projection, question) = answers.queries.single()
        assertEquals(ImageStoreGallery.ENTRIES_PROJECTION.toList(), projection.toList())
        assertEquals(
            "${MediaStore.MediaColumns.DISPLAY_NAME} IN (?, ?) OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE ? OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE ?",
            question.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
        )
        assertEquals(
            listOf(
                photoA,
                photoB,
                "DSC0123-$token-a (%).jpg",
                "\\",
                "DSC0123-$token-b (%).jpg",
                "\\",
            ),
            question.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toList(),
        )
        assertEquals(MediaStore.MATCH_INCLUDE, question.getInt(MediaStore.QUERY_ARG_MATCH_PENDING))
        assertEquals(
            mapOf(
                photoA to ImageStoreEntry(pendingRow.uri, photoA, "image/jpeg", pending = true, folder = FOLDER_OF_THE_ROWS_OF_A_TEST),
                photoB to ImageStoreEntry(committedRow.uri, photoB, "image/jpeg", pending = false, folder = FOLDER_OF_THE_ROWS_OF_A_TEST),
            ),
            observed,
        )
    }

    @Test
    fun entriesEscapesLikeWildcardsInReservedName() {
        val wildcardName = "DSC_0123%$token\\x.jpg"
        val answers = ScriptedAnswers(nextCursors = listOf(entriesCursor()))
        val gallery = ImageStoreGallery(answers)

        assertTrue(gallery.entries(setOf(wildcardName)).isEmpty())

        val (_, question) = answers.queries.single()
        assertEquals(
            listOf(wildcardName, "DSC\\_0123\\%$token\\\\x (%).jpg", "\\"),
            question.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toList(),
        )
    }

    @Test
    fun entriesWithReservedAutoRenamedCopyDoesNotChainASecondAutoRenameLevel() {
        val renamed = "DSC0123-$token-a (1).jpg"
        val chained = "DSC0123-$token-a (1) (2).jpg"
        val answers = ScriptedAnswers(
            nextCursors = listOf(
                entriesCursor(fakeRow(11, photoA), fakeRow(12, renamed)),
                entriesCursor(fakeRow(13, chained)),
            ),
        )
        val gallery = ImageStoreGallery(answers)

        val valid = gallery.entries(linkedSetOf(photoA, renamed))
        assertEquals(setOf(photoA, renamed), valid.keys)
        val (_, firstQuestion) = answers.queries.first()
        assertEquals(
            "${MediaStore.MediaColumns.DISPLAY_NAME} IN (?, ?) OR " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE ?",
            firstQuestion.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
        )
        assertEquals(
            listOf(photoA, renamed, "DSC0123-$token-a (%).jpg", "\\"),
            firstQuestion.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toList(),
        )

        val failure = assertFailsWith<IllegalStateException> {
            gallery.entries(linkedSetOf(photoA, renamed))
        }
        assertContains(checkNotNull(failure.message), "cannot be trusted")
    }

    @Test
    fun listedSendsIdConditionMatchPendingAndProjectionWithoutHonoredArgs() {
        val row = fakeRow(42, photoA, folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val answers = ScriptedAnswers(
            nextCursors = listOf(
                addressCursor(row, extras = Bundle.EMPTY),
                addressCursor(extras = Bundle.EMPTY),
            ),
        )
        val gallery = ImageStoreGallery(answers)

        assertTrue(gallery.listed(row.uri, setOf(photoA)))
        assertFalse(gallery.listed(row.uri, setOf(photoA)))

        answers.queries.forEach { (projection, question) ->
            assertEquals(ImageStoreGallery.ADDRESS_PROJECTION.toList(), projection.toList())
            assertEquals("${MediaStore.MediaColumns._ID} IN (?)", question.getString(ContentResolver.QUERY_ARG_SQL_SELECTION))
            assertEquals(listOf("42"), question.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toList())
            assertEquals(MediaStore.MATCH_INCLUDE, question.getInt(MediaStore.QUERY_ARG_MATCH_PENDING))
        }
    }

    @Test
    fun entriesAndListedAcceptEmptyHonoredArgsListAsReturnedOnApi35() {
        val row = fakeRow(15, photoA, pending = true, folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val api35Extras = Bundle().apply {
            putStringArrayList(ContentResolver.EXTRA_HONORED_ARGS, arrayListOf())
        }
        val answers = ScriptedAnswers(
            nextCursors = listOf(
                entriesCursor(row, extras = api35Extras),
                addressCursor(row, extras = api35Extras),
            ),
        )
        val gallery = ImageStoreGallery(answers)

        assertEquals(setOf(photoA), gallery.entries(setOf(photoA)).keys)
        assertTrue(gallery.listed(row.uri, setOf(photoA)))
    }

    @Test
    fun entriesAcceptsValidAutoRenamedFormsIncludingNoExtensionName() {
        val noExt = "PHOTO-$token"
        val rows = listOf(
            fakeRow(11, photoA, folder = FOLDER_OF_THE_ROWS_OF_A_TEST),
            fakeRow(12, "DSC0123-$token-a (1).jpg", pending = true, folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/"),
            fakeRow(13, "DSC0123-$token-a (12).jpg", folder = FOLDER_OF_THE_ROWS_OF_A_TEST),
            fakeRow(14, "$noExt (2)", folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/"),
        )
        val gallery = ImageStoreGallery(ScriptedAnswers(nextCursors = listOf(entriesCursor(*rows.toTypedArray()))))

        val observed = gallery.entries(setOf(photoA, noExt))

        assertEquals(
            setOf(photoA, "DSC0123-$token-a (1).jpg", "DSC0123-$token-a (12).jpg", "$noExt (2)"),
            observed.keys,
        )
        assertTrue(observed.getValue("DSC0123-$token-a (1).jpg").pending)
    }

    @Test
    fun entriesRejectsNullCursorAndNeverPollutesCleanup() {
        val own = fakeRow(11, photoA)
        val control = fakeRow(21, "other-$token.jpg")
        val backing = InMemoryDeviceGallery(listOf(own, control)).apply {
            nullOnNextEntriesQuery = true
        }
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        rule.reserve(photoA)
        val gallery = ImageStoreGallery(backing)

        val failure = assertFailsWith<IllegalStateException> { gallery.observeEntries(rule) }
        assertContains(checkNotNull(failure.message), "did not answer")
        assertEquals(setOf(photoA), rule.names())

        val cleanup = rule.cleanUp()
        assertTrue(cleanup.clean, cleanup.describe())
        assertEquals(listOf(own.uri to photoA), backing.removals)
        assertEquals(listOf(control), backing.rows)
    }

    @Test
    fun entriesRejectsUnrelatedAndNonSystemAutoRenamedNamesAndNeverIncludesThemInCleanup() {
        val rejectedNames = listOf(
            "IMG_9999.jpg",
            "other-$token.jpg",
            "DSC0123-$token-a-extra.jpg",
            "DSC0123-$token-a (abc).jpg",
            "DSC0123-$token-a (0).jpg",
            "DSC0123-$token-a (01).jpg",
            "DSC0123-$token-a (-1).jpg",
            "DSC0123-$token-a ().jpg",
            "DSC0123-$token-a (1) (2).jpg",
            "DSC0123-$token-a (1).png",
            "DSC0123-$token-a.JPG",
            "",
            null,
        )

        rejectedNames.forEachIndexed { index, badName ->
            val own = fakeRow(10, photoA)
            val badRow = fakeRow(100 + index, badName)
            val backing = InMemoryDeviceGallery(listOf(own, badRow)).apply {
                forcedEntriesCursor = entriesCursor(badRow)
            }
            val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
            rule.reserve(photoA)
            val gallery = ImageStoreGallery(backing)

            val failure = assertFailsWith<IllegalStateException>("Expected rejection for name=$badName") {
                gallery.observeEntries(rule)
            }
            assertContains(checkNotNull(failure.message), "cannot be trusted", message = "name=$badName")
            assertEquals(setOf(photoA), rule.names(), "Rejected name=$badName must not be reserved")

            val cleanup = rule.cleanUp()
            assertTrue(cleanup.clean, "name=$badName: ${cleanup.describe()}")
            assertEquals(listOf(own.uri to photoA), backing.removals, "name=$badName must never be deleted")
            assertEquals(listOf(badRow), backing.rows, "name=$badName must remain untouched")
        }
    }

    @Test
    fun entriesRejectsWrongOrMissingFolderForExactAndAutoRenamedNamesWithoutTouchingThemInCleanup() {
        val badFolders = listOf(
            "DCIM/Camera",
            "DCIM/Camera/",
            "Pictures/Other",
            "$FOLDER_OF_THE_ROWS_OF_A_TEST/Sub",
            "${FOLDER_OF_THE_ROWS_OF_A_TEST}2",
            "/",
            "",
            null,
        )
        val candidateNames = listOf(photoA, "DSC0123-$token-a (1).jpg")

        badFolders.forEachIndexed { folderIndex, badFolder ->
            candidateNames.forEachIndexed { nameIndex, candidateName ->
                val foreign = fakeRow(200 + folderIndex * 10 + nameIndex, candidateName, folder = badFolder)
                val backing = InMemoryDeviceGallery(listOf(foreign)).apply {
                    forcedEntriesCursor = entriesCursor(foreign)
                }
                val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
                rule.reserve(photoA)
                val gallery = ImageStoreGallery(backing)

                val failure = assertFailsWith<IllegalStateException>(
                    "Expected rejection for name=$candidateName folder=$badFolder",
                ) {
                    gallery.observeEntries(rule)
                }
                assertContains(checkNotNull(failure.message), "cannot be trusted")
                assertEquals(setOf(photoA), rule.names(), "Foreign folder row must not be reserved")

                val cleanup = rule.cleanUp()
                assertEquals(
                    emptyList(),
                    backing.removals,
                    "Row in folder=$badFolder must never be deleted during cleanup",
                )
                assertEquals(listOf(foreign), backing.rows, "Row in folder=$badFolder must survive untouched")
                if (candidateName == photoA) {
                    assertFalse(cleanup.clean, "Same-name row in another folder is left alone and reported")
                } else {
                    assertTrue(cleanup.clean, cleanup.describe())
                }
            }
        }
    }

    @Test
    fun entriesRejectsMixedCursorAtomicallyWithoutReservingEvenTheValidAutoRenamedRow() {
        val validAutoRename = fakeRow(12, "DSC0123-$token-a (1).jpg")
        val foreign = fakeRow(22, "other-$token.jpg")
        val backing = InMemoryDeviceGallery(listOf(validAutoRename, foreign)).apply {
            forcedEntriesCursor = entriesCursor(validAutoRename, foreign)
        }
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        rule.reserve(photoA)
        val gallery = ImageStoreGallery(backing)

        assertFailsWith<IllegalStateException> { gallery.observeEntries(rule) }
        assertEquals(
            setOf(photoA),
            rule.names(),
            "An untrusted mixed cursor must be rejected atomically before reserving any row from it",
        )
        val cleanup = rule.cleanUp()
        assertTrue(cleanup.clean, cleanup.describe())
        assertEquals(emptyList(), backing.removals)
    }

    @Test
    fun entriesRejectsDuplicateDisplayNameAndMissingId() {
        val dupGallery = ImageStoreGallery(
            ScriptedAnswers(nextCursors = listOf(entriesCursor(fakeRow(11, photoA), fakeRow(12, photoA)))),
        )
        val dupFailure = assertFailsWith<IllegalStateException> { dupGallery.entries(setOf(photoA)) }
        assertContains(checkNotNull(dupFailure.message), "two rows under the same display name")

        val nullIdCursor = MatrixCursor(ImageStoreGallery.ENTRIES_PROJECTION).apply {
            addRow(arrayOf<Any?>(null, photoA, "image/jpeg", 0, FOLDER_OF_THE_ROWS_OF_A_TEST))
        }
        val nullIdGallery = ImageStoreGallery(ScriptedAnswers(nextCursors = listOf(nullIdCursor)))
        val nullIdFailure = assertFailsWith<IllegalStateException> { nullIdGallery.entries(setOf(photoA)) }
        assertContains(checkNotNull(nullIdFailure.message), "without an _ID")
    }

    @Test
    fun listedRejectsNullCursorWrongUriForeignNameWrongFolderAndMixedCursor() {
        val queried = fakeRow(11, photoA)
        val otherUriSameName = fakeRow(99, photoA)
        val foreignName = fakeRow(11, "other-$token.jpg")
        val nonSystemRename = fakeRow(11, "DSC0123-$token-a (abc).jpg")
        val nullName = fakeRow(11, null)
        val wrongFolder = fakeRow(11, photoA, folder = "DCIM/Camera")
        val nullFolder = fakeRow(11, photoA, folder = null)
        val wrongFolderAutoRename = fakeRow(11, "DSC0123-$token-a (1).jpg", folder = "DCIM/Camera")

        // Null cursor must fail loudly instead of pretending the row is gone.
        assertFailsWith<IllegalStateException> {
            ImageStoreGallery(ScriptedAnswers(nextCursors = listOf(null))).listed(queried.uri, setOf(photoA))
        }

        // Non-MediaStore URI is rejected before querying.
        assertFailsWith<IllegalStateException> {
            ImageStoreGallery(ScriptedAnswers()).listed(Uri.parse("content://other.provider/images/11"), setOf(photoA))
        }

        val badCursors = listOf(
            "different URI" to addressCursor(otherUriSameName),
            "unrelated name" to addressCursor(foreignName),
            "non-system rename" to addressCursor(nonSystemRename),
            "null name" to addressCursor(nullName),
            "wrong folder" to addressCursor(wrongFolder),
            "null folder" to addressCursor(nullFolder),
            "wrong folder auto-rename" to addressCursor(wrongFolderAutoRename),
            "mixed valid and foreign URI" to addressCursor(queried, otherUriSameName),
            "duplicate identical rows" to addressCursor(queried, queried),
        )
        badCursors.forEach { (label, cursor) ->
            val gallery = ImageStoreGallery(ScriptedAnswers(nextCursors = listOf(cursor)))
            val failure = assertFailsWith<IllegalStateException>("Expected listed() rejection for $label") {
                gallery.listed(queried.uri, setOf(photoA))
            }
            assertContains(checkNotNull(failure.message), "cannot be trusted", message = label)
        }
    }

    @Test
    fun listedAcceptsValidAutoRenamedRowAtQueriedUriInTestFolder() {
        val renamed = fakeRow(11, "DSC0123-$token-a (1).jpg", folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val gallery = ImageStoreGallery(ScriptedAnswers(nextCursors = listOf(addressCursor(renamed))))

        assertTrue(gallery.listed(renamed.uri, setOf(photoA)))
    }

    @Test
    fun anAutoRenamedRowThatWasListedAlreadyIsSomebodyElsesAndIsNeitherObservedNorRemoved() {
        val own = fakeRow(11, photoA)
        val wasThereAlready = fakeRow(12, "DSC0123-$token-a (1).jpg")
        val backing = InMemoryDeviceGallery(listOf(wasThereAlready, own))
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        val gallery = ImageStoreGallery(backing)

        var seen: Pair<Set<String>, Set<String>>? = null
        val ending = runThroughTheRule(rule) {
            rule.reserve(photoA)
            seen = gallery.observeEntries(rule).keys to rule.names()
        }

        assertNull(ending, "Rule teardown must succeed cleanly once the row of this test is removed")
        assertEquals(
            listOf(wasThereAlready),
            backing.rows,
            "A row of the shape of a copy the gallery makes that was listed already was not made by this test, " +
                "so the cleaning up must leave it",
        )
        assertEquals(listOf(own.uri to photoA), backing.removals, "Only the row under the name of this test may be removed")
        val (observed, names) = assertNotNull(seen)
        assertEquals(setOf(photoA), observed, "A row this test did not make is not one of its entries")
        assertEquals(setOf(photoA), names, "A row this test did not make is not reserved for the cleaning up")
    }

    @Test
    fun aCopyListedBeforeTheDuplicateWriteIsLeftAloneWhileTheOneTheWriteMadeIsCleanedUp() {
        val own = fakeRow(11, photoA)
        val wasThereAlready = fakeRow(12, "DSC0123-$token-a (1).jpg")
        val madeByTheWrite = fakeRow(13, "DSC0123-$token-a (2).jpg")
        val backing = InMemoryDeviceGallery(listOf(wasThereAlready, own))
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        val gallery = ImageStoreGallery(backing)

        var observed: Set<String>? = null
        val ending = runThroughTheRule(rule) {
            rule.reserve(photoA)
            gallery.withADuplicateWriteOf(rule, photoA) { backing.rows += madeByTheWrite }
            observed = gallery.observeEntries(rule).keys
        }

        assertNull(ending, "Rule teardown must succeed cleanly once all own rows are removed")
        assertEquals(
            setOf(photoA, madeByTheWrite.name),
            assertNotNull(observed, "The entries must have been observed"),
            "Only the copy that appeared while the test wrote the name again is a row of this test",
        )
        assertEquals(
            listOf(own.uri to photoA, madeByTheWrite.uri to madeByTheWrite.name),
            backing.removals,
            "The copy made by the write is cleaned up; the one that was listed already is not",
        )
        assertEquals(
            listOf(wasThereAlready),
            backing.rows,
            "A row of the shape of a copy the gallery makes that was listed before the write must survive it",
        )
    }

    @Test
    fun copiesMadeByAControlledDuplicateWriteAreObservedAndCleanedUpWhileUnrelatedControlsSurvive() {
        val own = fakeRow(11, photoA, pending = false, folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val autoRenamed1 = fakeRow(12, "DSC0123-$token-a (1).jpg", pending = true, folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val autoRenamed2 = fakeRow(13, "DSC0123-$token-a (12).jpg", pending = false, folder = FOLDER_OF_THE_ROWS_OF_A_TEST)
        val unrelatedSameToken = fakeRow(21, "other-$token.jpg")
        val extraSuffix = fakeRow(22, "DSC0123-$token-a-extra.jpg")
        val otherFolderPhoto = fakeRow(23, "IMG_0001.jpg", folder = "DCIM/Camera")
        val controls = listOf(unrelatedSameToken, extraSuffix, otherFolderPhoto)

        val backing = InMemoryDeviceGallery(controls + own)
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        val gallery = ImageStoreGallery(backing)

        val ending = runThroughTheRule(rule) {
            rule.reserve(photoA)
            assertEquals(setOf(photoA), gallery.observeEntries(rule).keys)
            gallery.withADuplicateWriteOf(rule, photoA) { backing.rows += autoRenamed1 }
            assertEquals(setOf(photoA, autoRenamed1.name), gallery.observeEntries(rule).keys)
            gallery.withADuplicateWriteOf(rule, photoA) { backing.rows += autoRenamed2 }
            assertEquals(
                setOf(photoA, autoRenamed1.name, autoRenamed2.name),
                gallery.observeEntries(rule).keys,
                "The copies the controlled duplicate writes made are entries of this test",
            )
            assertTrue(gallery.listed(autoRenamed1.uri, rule.names()))
        }

        assertNull(ending, "Rule teardown must succeed cleanly once all own rows are removed")
        assertEquals(
            listOf(
                own.uri to photoA,
                autoRenamed1.uri to "DSC0123-$token-a (1).jpg",
                autoRenamed2.uri to "DSC0123-$token-a (12).jpg",
            ),
            backing.removals,
            "Only the proven own row and the copies of it that its controlled duplicate writes made may be removed",
        )
        assertTrue(backing.removalConditions.all { it == "${MediaStore.MediaColumns.DISPLAY_NAME} = ?" })
        assertEquals(controls, backing.rows, "Independent controls must remain untouched")
    }

    @Test
    fun theCopyAFailedDuplicateWriteMadeIsStillCleanedUpAndTheFailureOfTheWriteIsWhatFailsTheTest() {
        val own = fakeRow(11, photoA)
        val madeByTheWrite = fakeRow(12, "DSC0123-$token-a (1).jpg")
        val backing = InMemoryDeviceGallery(listOf(own))
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        val gallery = ImageStoreGallery(backing)

        val ending = runThroughTheRule(rule) {
            rule.reserve(photoA)
            gallery.withADuplicateWriteOf(rule, photoA) {
                backing.rows += madeByTheWrite
                error("the write broke after the gallery had made its row")
            }
        }

        val failure = assertIs<IllegalStateException>(ending, "The failure of the write must fail the test")
        assertEquals("the write broke after the gallery had made its row", failure.message)
        assertEquals(
            listOf(own.uri to photoA, madeByTheWrite.uri to madeByTheWrite.name),
            backing.removals,
            "A copy that the gallery made must be cleaned up although the write failed afterwards",
        )
        assertTrue(backing.rows.isEmpty(), "Nothing of this test may stay in the gallery")
    }

    @Test
    fun aDuplicateWriteOfANotReservedNameOrIntoAGalleryThatCannotBeReadIsRefusedBeforeAnythingIsWritten() {
        val own = fakeRow(11, photoA)
        val reservedCopy = "DSC0123-$token-a (1).jpg"
        val backing = InMemoryDeviceGallery(listOf(own))
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        val gallery = ImageStoreGallery(backing)
        rule.reserve(photoA)
        rule.reserve(reservedCopy)

        listOf(photoB, reservedCopy, "other-$token.jpg").forEach { name ->
            var written = false
            val failure = assertFailsWith<IllegalStateException>("Expected refusal of a duplicate write of $name") {
                gallery.withADuplicateWriteOf(rule, name) { written = true }
            }
            assertContains(checkNotNull(failure.message), "not a name the test reserved to write again", message = name)
            assertFalse(written, "$name must not be written at all")
        }

        backing.nullOnNextEntriesQuery = true
        var written = false
        val failure = assertFailsWith<IllegalStateException> {
            gallery.withADuplicateWriteOf(rule, photoA) { written = true }
        }
        assertContains(checkNotNull(failure.message), "did not answer")
        assertFalse(written, "Nothing may be written when the gallery cannot say what is listed already")
        assertEquals(setOf(photoA, reservedCopy), rule.names(), "A refused duplicate write reserves nothing")
    }

    @Test
    fun anUntrustedAnswerAfterADuplicateWriteReservesNothingAndCleanupStillRemovesOnlyTheProvenRow() {
        val own = fakeRow(11, photoA)
        val leaked = fakeRow(22, "other-$token.jpg")
        val backing = InMemoryDeviceGallery(listOf(own, leaked))
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        val gallery = ImageStoreGallery(backing)

        val ending = runThroughTheRule(rule) {
            rule.reserve(photoA)
            gallery.withADuplicateWriteOf(rule, photoA) { backing.leakAllRowsOnEntriesQuery = true }
        }

        val failure = assertIs<IllegalStateException>(ending, "The untrusted answer after the write must fail the test")
        assertContains(checkNotNull(failure.message), "cannot be trusted")
        assertEquals(setOf(photoA), rule.names(), "Nothing from an untrusted answer may be reserved")
        assertEquals(
            listOf(own.uri to photoA),
            backing.removals,
            "Rows leaked by the query after the write must never be fed into cleanup",
        )
        assertEquals(listOf(leaked), backing.rows, "The leaked foreign row must remain intact")
    }

    @Test
    fun untrustedLeakQueryDuringTestBodyFailsBodyAndCleanupStillRemovesOnlyOwnRow() {
        val own = fakeRow(11, photoA)
        val unrelatedSameToken = fakeRow(21, "other-$token.jpg")
        val nonSystemRename = fakeRow(22, "DSC0123-$token-a (abc).jpg")
        val otherFolderRenamed = fakeRow(23, "DSC0123-$token-a (1).jpg", folder = "DCIM/Camera")
        val controls = listOf(unrelatedSameToken, nonSystemRename, otherFolderRenamed)

        val backing = InMemoryDeviceGallery(controls + own).apply {
            leakAllRowsOnEntriesQuery = true
        }
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        val gallery = ImageStoreGallery(backing)

        val ending = runThroughTheRule(rule) {
            rule.reserve(photoA)
            gallery.observeEntries(rule)
        }

        val failure = assertIs<IllegalStateException>(ending, "The untrusted entries answer must fail the test")
        assertContains(checkNotNull(failure.message), "cannot be trusted")
        assertEquals(
            listOf(own.uri to photoA),
            backing.removals,
            "Foreign rows leaked by the query must NEVER be fed into cleanup",
        )
        assertEquals(controls, backing.rows, "All foreign and cross-folder rows must remain intact")
    }

    @Test
    fun cleanupOwnershipDeletesOnlyOwnFolderRowAndPreservesCrossFolderSameNameAndUnrelatedControls() {
        val own = fakeRow(11, photoA, folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val sameNameInDcim = fakeRow(21, photoA, folder = "DCIM/Camera/")
        val unrelatedInTestFolder = fakeRow(22, "other-$token.jpg", folder = "$FOLDER_OF_THE_ROWS_OF_A_TEST/")
        val backing = InMemoryDeviceGallery(listOf(own, sameNameInDcim, unrelatedInTestFolder))
        val rule = GalleryRowsRule(GalleryOfTheDevice(backing))
        rule.reserve(photoA)

        val cleanup = rule.cleanUp()

        assertFalse(cleanup.clean, "A same-name row in another folder is left alone and reported rather than deleted")
        assertEquals(listOf(own.uri to photoA), backing.removals)
        assertEquals(listOf("${MediaStore.MediaColumns.DISPLAY_NAME} = ?"), backing.removalConditions)
        assertEquals(
            listOf(sameNameInDcim, unrelatedInTestFolder),
            backing.rows,
            "Both the cross-folder same-name control and the unrelated same-folder control must survive cleanup",
        )
        assertEquals(
            listOf(GalleryRow(sameNameInDcim.uri, photoA, "DCIM/Camera")),
            cleanup.leftBehind,
        )
    }

    private data class FakeRow(
        val id: Long,
        val name: String?,
        val mimeType: String = "image/jpeg",
        val pending: Boolean = false,
        val folder: String? = FOLDER_OF_THE_ROWS_OF_A_TEST,
    ) {
        val uri: Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
    }

    private fun fakeRow(
        id: Int,
        name: String?,
        pending: Boolean = false,
        folder: String? = FOLDER_OF_THE_ROWS_OF_A_TEST,
    ): FakeRow = FakeRow(id.toLong(), name, pending = pending, folder = folder)

    private fun entriesCursor(vararg rows: FakeRow, extras: Bundle = Bundle.EMPTY): Cursor =
        MatrixCursor(ImageStoreGallery.ENTRIES_PROJECTION).apply {
            setExtras(extras)
            rows.forEach {
                addRow(arrayOf<Any?>(it.id, it.name, it.mimeType, if (it.pending) 1 else 0, it.folder))
            }
        }

    private fun addressCursor(vararg rows: FakeRow, extras: Bundle = Bundle.EMPTY): Cursor =
        MatrixCursor(ImageStoreGallery.ADDRESS_PROJECTION).apply {
            setExtras(extras)
            rows.forEach { addRow(arrayOf<Any?>(it.id, it.name, it.folder)) }
        }

    private fun runThroughTheRule(rule: GalleryRowsRule, body: () -> Unit): Throwable? = runCatching {
        rule.apply(object : Statement() {
            override fun evaluate() = body()
        }, Description.createTestDescription(javaClass, "a test")).evaluate()
    }.exceptionOrNull()

    private class ScriptedAnswers(
        private val nextCursors: List<Cursor?> = emptyList(),
    ) : ImageStoreGalleryAnswers {
        val queries = mutableListOf<Pair<Array<String>, Bundle>>()
        private var index = 0

        override fun query(projection: Array<String>, question: Bundle): Cursor? {
            queries += projection.copyOf() to Bundle(question)
            val current = index++
            return if (current in nextCursors.indices) nextCursors[current] else MatrixCursor(projection)
        }
    }

    /**
     * In-memory device gallery implementing both [ImageStoreGalleryAnswers] (for test queries) and [GalleryAnswers]
     * (for [GalleryOfTheDevice] / [GalleryRowsRule] cleanup) over the same mutable row table.
     */
    private class InMemoryDeviceGallery(initial: List<FakeRow>) : ImageStoreGalleryAnswers, GalleryAnswers {
        val rows = initial.toMutableList()
        val removals = mutableListOf<Pair<Uri, String>>()
        val removalConditions = mutableListOf<String>()

        var nullOnNextEntriesQuery = false
        var leakAllRowsOnEntriesQuery = false
        var forcedEntriesCursor: Cursor? = null

        override fun query(projection: Array<String>, question: Bundle): Cursor? {
            val isEntriesQuery = projection.contentEquals(ImageStoreGallery.ENTRIES_PROJECTION)
            if (isEntriesQuery) {
                if (nullOnNextEntriesQuery) {
                    nullOnNextEntriesQuery = false
                    return null
                }
                forcedEntriesCursor?.let {
                    forcedEntriesCursor = null
                    return it
                }
                val selected = if (leakAllRowsOnEntriesQuery) rows.toList() else filterRows(question)
                return MatrixCursor(projection).apply {
                    selected.forEach {
                        addRow(arrayOf<Any?>(it.id, it.name, it.mimeType, if (it.pending) 1 else 0, it.folder))
                    }
                }
            }
            val selected = filterRows(question)
            return MatrixCursor(projection).apply {
                selected.forEach { addRow(arrayOf<Any?>(it.id, it.name, it.folder)) }
            }
        }

        override fun insert(values: ContentValues): Uri? = null

        override fun rows(question: Bundle): Cursor {
            val selected = filterRows(question)
            return MatrixCursor(
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                ),
            ).apply {
                selected.forEach { addRow(arrayOf<Any?>(it.id, it.name, it.folder)) }
            }
        }

        override fun remove(uri: Uri, where: String, args: Array<String>): Int {
            removalConditions += where
            val expectedName = args.single()
            removals += uri to expectedName
            check(where == "${MediaStore.MediaColumns.DISPLAY_NAME} = ?") {
                "Unexpected delete where clause: $where"
            }
            val target = rows.singleOrNull { it.uri == uri && it.name == expectedName } ?: return 0
            rows -= target
            return 1
        }

        private fun filterRows(question: Bundle): List<FakeRow> {
            val includePending = question.getInt(MediaStore.QUERY_ARG_MATCH_PENDING) == MediaStore.MATCH_INCLUDE
            val selection = question.getString(ContentResolver.QUERY_ARG_SQL_SELECTION).orEmpty()
            val args = question.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)?.toList().orEmpty()
            val visible = if (includePending) rows else rows.filter { !it.pending }
            if (selection.startsWith("${MediaStore.MediaColumns._ID} IN")) {
                val ids = args.mapNotNull { it.toLongOrNull() }.toSet()
                return visible.filter { it.id in ids }
            }
            // Parse "DISPLAY_NAME IN (?, ...) [OR DISPLAY_NAME LIKE ? ESCAPE ?]*"
            val clauses = selection.split(" OR ")
            var argCursor = 0
            val exactNames = linkedSetOf<String>()
            val likeRegexes = mutableListOf<Regex>()
            for (clause in clauses) {
                when {
                    clause.startsWith("${MediaStore.MediaColumns.DISPLAY_NAME} IN (") -> {
                        val count = clause.count { it == '?' }
                        exactNames += args.subList(argCursor, argCursor + count)
                        argCursor += count
                    }
                    clause == "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE ?" -> {
                        val pattern = args[argCursor++]
                        val escape = args[argCursor++].single()
                        likeRegexes += sqlLikeToRegex(pattern, escape)
                    }
                    else -> error("Unsupported test SQL selection: $selection")
                }
            }
            return visible.filter { row ->
                val name = row.name ?: return@filter false
                name in exactNames || likeRegexes.any { it.matches(name) }
            }
        }

        private fun sqlLikeToRegex(pattern: String, escape: Char): Regex {
            val sb = StringBuilder("^")
            var i = 0
            while (i < pattern.length) {
                val ch = pattern[i]
                when {
                    ch == escape && i + 1 < pattern.length -> {
                        sb.append(Regex.escape(pattern[++i].toString()))
                    }
                    ch == '%' -> sb.append(".*")
                    ch == '_' -> sb.append('.')
                    else -> sb.append(Regex.escape(ch.toString()))
                }
                i++
            }
            sb.append('$')
            return Regex(sb.toString(), RegexOption.IGNORE_CASE)
        }
    }
}
