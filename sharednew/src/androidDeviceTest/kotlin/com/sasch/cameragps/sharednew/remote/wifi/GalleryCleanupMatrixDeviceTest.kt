package com.sasch.cameragps.sharednew.remote.wifi

import android.net.Uri
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters
import kotlin.test.assertEquals

/** Where the row of a case comes from: the test made it and holds its address, or only its name is known. */
enum class GalleryRowSource(private val label: String) {
    HELD_BY_THE_TEST("held by the test"),
    FOUND_BY_NAME_ONLY("found by its name"),
    ;

    override fun toString() = label
}

/** What the gallery answers to the one removal the cleaning up asks for. */
enum class RemovalReceipt {
    REMOVED_ONE,
    REMOVED_NOTHING,
    REFUSED,
}

/** What the gallery answers when it is asked the last time whether it still lists rows of this test. */
enum class FinalAnswer {
    LISTS_THE_ROW,
    TRUSTED_EMPTY,
    REFUSED,
    DID_NOT_ANSWER,
}

/**
 * What the gallery answers when, after that, it is asked what it keeps at the address the test holds. Only a test
 * that holds an address asks; one that goes by a name only does not, so for it the answer is the agreeing one.
 */
enum class AddressAnswer {
    AGREES_WITH_THE_LAST_ANSWER,
    KEEPS_UNDER_ANOTHER_NAME,
    DID_NOT_ANSWER,
    REFUSED,
}

/**
 * The verdict of [removeWhatTheTestLeftInTheGallery] for every combination of the answers a gallery can give to
 * the cleaning up. A gallery that keeps its rows in memory stands in for the real one, so that every answer can
 * be asked for.
 *
 * - the last answer lists the row: it is left behind, whatever the removal said before, and that is a reason next
 *   to it unless the removal said that it removed one;
 * - the last answer is trusted to be empty, and so is the answer by the address: the cleaning up is clean, and
 *   what was answered on the way is not held against it;
 * - the row is gone from the answer by the names and kept at the address under another name: it is left behind
 *   and not removed a second time, and that is said;
 * - the answer by the address is refused or absent after a last answer that came: no verdict, whether that answer
 *   listed the row or not, with that as the reason next to what the removal said;
 * - the last answer is refused or absent after a removal that answered 0: both are reasons, and neither alone;
 * - the last answer is refused or absent after a refused removal: the two refusals keep their own places.
 *
 * The row is removed once in every combination, in the cleaning up, under its whole name, and the gallery is asked
 * by the address only when the test holds one and the last answer came.
 */
@RunWith(Parameterized::class)
class GalleryCleanupMatrixDeviceTest(
    private val source: GalleryRowSource,
    private val receipt: RemovalReceipt,
    private val final: FinalAnswer,
    private val atAddresses: AddressAnswer,
) {
    @Test
    fun cleanupVerdictFollowsFinalAnswer() {
        val row = GalleryRow(Uri.parse("content://media/external/images/media/12"), NAME)
        val gallery = CaseGallery(receipt, final, atAddresses)
        val held = if (source == GalleryRowSource.HELD_BY_THE_TEST) listOf(HeldGalleryRow(row.uri, NAME)) else emptyList()
        val askedByAddresses = held.isNotEmpty() && final in setOf(FinalAnswer.LISTS_THE_ROW, FinalAnswer.TRUSTED_EMPTY)
        val keptUnderAnotherName = askedByAddresses && atAddresses == AddressAnswer.KEEPS_UNDER_ANOTHER_NAME &&
            final != FinalAnswer.LISTS_THE_ROW
        val answerByAddressesMissing = askedByAddresses &&
            atAddresses in setOf(AddressAnswer.DID_NOT_ANSWER, AddressAnswer.REFUSED)

        val cleanup = removeWhatTheTestLeftInTheGallery(gallery, held, setOf(NAME))

        assertEquals(
            when {
                final == FinalAnswer.LISTS_THE_ROW -> listOf(row)
                keptUnderAnotherName -> listOf(GalleryRow(row.uri, RENAMED_NAME))
                else -> emptyList()
            },
            cleanup.leftBehind,
            cleanup.describe(),
        )
        assertEquals(
            final == FinalAnswer.TRUSTED_EMPTY && !keptUnderAnotherName && !answerByAddressesMissing,
            cleanup.clean,
            cleanup.describe(),
        )
        val reasonOfTheRemoval = when (receipt) {
            RemovalReceipt.REMOVED_ONE -> null
            RemovalReceipt.REMOVED_NOTHING -> "removing ${row.uri}, listed as $NAME, removed nothing"
            RemovalReceipt.REFUSED -> "removing ${row.uri}, listed as $NAME, was refused: $REFUSAL_OF_THE_REMOVAL"
        }
        val reasonOfTheLastAnswer = when (final) {
            FinalAnswer.LISTS_THE_ROW, FinalAnswer.TRUSTED_EMPTY -> null
            FinalAnswer.REFUSED ->
                "asking whether the gallery still lists rows of this test was refused: $REFUSAL_OF_THE_LAST_QUESTION"
            FinalAnswer.DID_NOT_ANSWER ->
                "asking whether the gallery still lists rows of this test got no answer: " +
                    GalleryDidNotAnswer("The gallery did not answer the query")
        }
        val reasonOfTheAnswerByAddresses = when (atAddresses) {
            AddressAnswer.AGREES_WITH_THE_LAST_ANSWER, AddressAnswer.KEEPS_UNDER_ANOTHER_NAME -> null
            AddressAnswer.DID_NOT_ANSWER ->
                "asking what the gallery keeps at the addresses this test holds got no answer: " +
                    GalleryDidNotAnswer("The gallery did not answer the query")
            AddressAnswer.REFUSED ->
                "asking what the gallery keeps at the addresses this test holds was refused: $REFUSAL_OF_THE_ADDRESS_QUESTION"
        }
        val reasonOfTheRenaming =
            "the gallery keeps ${row.uri} under another name than the $NAME this test made it under: $RENAMED_NAME"
        assertEquals(
            when {
                final == FinalAnswer.LISTS_THE_ROW && answerByAddressesMissing ->
                    listOfNotNull(reasonOfTheRemoval, reasonOfTheAnswerByAddresses)
                final != FinalAnswer.TRUSTED_EMPTY -> listOfNotNull(reasonOfTheRemoval, reasonOfTheLastAnswer)
                keptUnderAnotherName -> listOfNotNull(reasonOfTheRemoval, reasonOfTheRenaming)
                answerByAddressesMissing -> listOfNotNull(reasonOfTheRemoval, reasonOfTheAnswerByAddresses)
                else -> emptyList()
            },
            cleanup.reasons,
            "What the gallery keeps decides; what it answered on the way is a reason only when something is left " +
                "or an answer is missing",
        )
        assertEquals(listOf(NAME), gallery.removals, "The row is removed once, in the cleaning up, under its whole name")
        assertEquals(
            if (askedByAddresses) 1 else 0,
            gallery.askedByAddresses,
            "The gallery is asked by the addresses only when the test holds one and the last answer came",
        )
    }

    private companion object {
        const val NAME = "DSC04123.MIDWAY1f2e3d4c-5b6a-4978-8123-456789abcdef-probe.jpg"
        const val RENAMED_NAME = "DSC04123-renamed.jpg"
        const val REFUSAL_OF_THE_REMOVAL = "no access to content://media/external/images/media/12"
        const val REFUSAL_OF_THE_LAST_QUESTION = "no access to content://media/external/images/media"
        const val REFUSAL_OF_THE_ADDRESS_QUESTION = "no access to the addresses this test holds"

        /**
         * The row of the case is there from the start, whoever made it; what differs is who holds its address. A
         * test that goes by a name only never asks by addresses, so the answer to that is not a dimension for it.
         */
        @JvmStatic
        @Parameters(name = "source={0} receipt={1} final={2} addresses={3}")
        fun cases(): List<Array<Any>> = GalleryRowSource.values().flatMap { source ->
            RemovalReceipt.values().flatMap { receipt ->
                finalAnswers(source).map { (final, atAddresses) -> arrayOf(source, receipt, final, atAddresses) }
            }
        }

        private fun finalAnswers(source: GalleryRowSource): List<Pair<FinalAnswer, AddressAnswer>> =
            FinalAnswer.values().flatMap { final ->
                when (source) {
                    GalleryRowSource.HELD_BY_THE_TEST -> AddressAnswer.values().map { final to it }
                    GalleryRowSource.FOUND_BY_NAME_ONLY -> listOf(final to AddressAnswer.AGREES_WITH_THE_LAST_ANSWER)
                }
            }
    }

    /**
     * A gallery with the one row of the case. It keeps the row when it lists it again; otherwise the removal takes
     * it away, whatever the gallery answers to that removal. What it keeps at the address of the row, and under
     * which name, is told apart from that.
     */
    private class CaseGallery(
        private val receipt: RemovalReceipt,
        private val final: FinalAnswer,
        private val atAddresses: AddressAnswer,
    ) : GalleryBackend {
        /** The names the removals were asked under. */
        val removals = mutableListOf<String>()

        /** How often the gallery was asked by addresses. */
        var askedByAddresses = 0
            private set

        private var questions = 0

        override fun insertPending(name: String): Uri = throw IllegalStateException("A case makes no photo itself")

        override fun remove(uri: Uri, name: String): Int {
            removals += name
            return when (receipt) {
                RemovalReceipt.REMOVED_ONE -> 1
                RemovalReceipt.REMOVED_NOTHING -> 0
                RemovalReceipt.REFUSED -> throw SecurityException(REFUSAL_OF_THE_REMOVAL)
            }
        }

        override fun list(names: Set<String>): List<GalleryRow> {
            questions++
            val row = GalleryRow(Uri.parse("content://media/external/images/media/12"), NAME).takeIf {
                questions == 1 || final == FinalAnswer.LISTS_THE_ROW
            }
            return when {
                questions >= 2 && final == FinalAnswer.REFUSED -> throw SecurityException(REFUSAL_OF_THE_LAST_QUESTION)
                questions >= 2 && final == FinalAnswer.DID_NOT_ANSWER ->
                    throw GalleryDidNotAnswer("The gallery did not answer the query")
                else -> listOfNotNull(row)
            }
        }

        override fun rowsAt(addresses: Set<Uri>): List<GalleryRow> {
            askedByAddresses++
            return when (atAddresses) {
                AddressAnswer.AGREES_WITH_THE_LAST_ANSWER ->
                    listOfNotNull(GalleryRow(Uri.parse("content://media/external/images/media/12"), NAME).takeIf {
                        final == FinalAnswer.LISTS_THE_ROW
                    })
                AddressAnswer.KEEPS_UNDER_ANOTHER_NAME ->
                    listOf(GalleryRow(Uri.parse("content://media/external/images/media/12"), RENAMED_NAME))
                AddressAnswer.DID_NOT_ANSWER -> throw GalleryDidNotAnswer("The gallery did not answer the query")
                AddressAnswer.REFUSED -> throw SecurityException(REFUSAL_OF_THE_ADDRESS_QUESTION)
            }
        }
    }
}
