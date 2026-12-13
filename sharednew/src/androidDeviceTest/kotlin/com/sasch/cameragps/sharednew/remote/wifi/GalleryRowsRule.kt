package com.sasch.cameragps.sharednew.remote.wifi

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * The rows a test may have left in the gallery, from the making of each one to the end of the test.
 *
 * A photo a test makes in the gallery itself is made through [insertPending] only, which holds the address of the
 * row before it hands the row out: there is no row the test made whose address the end of the test does not have.
 * A photo the product under test is going to make is known by its name only, and that name is [reserved][reserve]
 * beforehand. The names the gallery is asked about are these and no others, and they are kept here in one place:
 * nothing a test asks of the gallery passes a second list of names along.
 *
 * When the test ends, whether its body held or failed, the rows are removed and the gallery's own answer decides
 * whether that is so; see [removeWhatTheTestLeftInTheGallery]. The report of a run keeps only the last failure of a
 * test, and this is the last thing a test does, so when the body failed as well both reasons are given in the one
 * failure: the reason of the cleaning up, then how the body ended.
 */
internal class GalleryRowsRule(private val gallery: GalleryBackend) : TestRule {
    /** The names the product under test may register a photo under; the gallery is asked about them. */
    private val reserved = linkedSetOf<String>()

    /** The rows this test made in the gallery itself, in the order it made them. */
    private val held = mutableListOf<HeldGalleryRow>()

    /** Names of rows of this test that the gallery is not asked about while their [withARowOutsideTheQuestion] runs. */
    private val outsideTheQuestion = mutableSetOf<String>()

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val endingOfTheBody = runCatching { base.evaluate() }.exceptionOrNull()
            val cleaningUp = runCatching { if (held.isEmpty() && reserved.isEmpty()) null else cleanUp() }
            val endingOfTheCleaningUp = cleaningUp.exceptionOrNull()
                ?: cleaningUp.getOrNull()?.takeIf { !it.clean }?.let { AssertionError(it.describe()) }
            if (endingOfTheCleaningUp == null) {
                endingOfTheBody?.let { throw it }
                return
            }
            throw AssertionError(
                (endingOfTheCleaningUp.message ?: endingOfTheCleaningUp.toString()) +
                    (endingOfTheBody?.let { "; before that, the body of the test ended with: $it" } ?: ""),
                endingOfTheCleaningUp,
            )
        }
    }

    /** Lets the product under test register a photo under [name]: the gallery is asked about it at the end. */
    fun reserve(name: String) {
        reserved += name
    }

    /** The names the gallery is asked about for this test now. */
    fun names(): Set<String> = (reserved + held.map { it.name }) - outsideTheQuestion

    /** The rows this test made in the gallery itself, in the order it made them. */
    fun heldRows(): List<HeldGalleryRow> = held.toList()

    /** The rows the gallery lists under the names of this test now, pending ones included. */
    fun question(): List<GalleryRow> = gallery.list(names())

    /**
     * Makes a pending photo in the gallery itself and holds its address, under the name it is given. Every photo a
     * test makes in the gallery goes through here, so that the end of the test removes it by that address and
     * name, whatever the body of the test did.
     */
    fun insertPending(name: String): HeldGalleryRow = HeldGalleryRow(gallery.insertPending(name), name).also { held += it }

    /**
     * Takes over a row that was made in the gallery as [insertPending] makes one, but by another holder: its address
     * is held from now on, and the end of the test removes the row by it and by [name], whatever the body did.
     * A row that is held already is asked for once at the end all the same, under the name it was held under first,
     * and another name it is held under is said in the report; see [removeWhatTheTestLeftInTheGallery].
     */
    fun adopt(row: HeldGalleryRow) {
        held += row
    }

    /**
     * The gallery lists a row that is held under [name] from now on, another name than the one it was held under:
     * the end of the test removes the row by its address and that name, and no more by the name it was held under
     * first. A row that is not held is not taken over by this.
     */
    fun rename(row: HeldGalleryRow, name: String) {
        val index = held.indexOf(row)
        check(index >= 0) { "${row.uri} is not held by this test, so it cannot be held under another name" }
        held[index] = HeldGalleryRow(row.uri, name)
    }

    /**
     * Makes a pending photo under [name] as [insertPending] does, and while [body] runs the gallery is not asked
     * about that name, as it is not asked about the name of anybody else's photo. From its making on the row is
     * this test's: also when [body] throws, the name is asked about again and the end of the test removes the row.
     */
    fun <R> withARowOutsideTheQuestion(name: String, body: (HeldGalleryRow) -> R): R {
        val row = insertPending(name)
        outsideTheQuestion += name
        return try {
            body(row)
        } finally {
            outsideTheQuestion -= name
        }
    }

    /** Removes what the test left, as the end of the test does; the gallery's own answer decides the outcome. */
    fun cleanUp(): GalleryCleanup = removeWhatTheTestLeftInTheGallery(gallery, held, names())
}
