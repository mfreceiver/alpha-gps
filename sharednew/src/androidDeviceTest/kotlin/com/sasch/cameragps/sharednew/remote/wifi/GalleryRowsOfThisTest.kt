package com.sasch.cameragps.sharednew.remote.wifi

import android.net.Uri

/** A row of the gallery as a test reads it: where it is and under which name the gallery lists it. */
internal data class GalleryRow(val uri: Uri, val name: String?)

/** A row that a test made in the gallery itself: the address it was given and the name it asked for. */
internal class HeldGalleryRow(val uri: Uri, val name: String)

/** What a test asks of the gallery about the rows it may have left there. */
internal interface GalleryOfThisTest {
    /**
     * Removes the row at [uri] while the gallery lists it under [name]; how many rows that removed. The gallery
     * says so with [SecurityException] when it refuses.
     */
    fun remove(uri: Uri, name: String): Int

    /**
     * The rows the gallery lists under the names of the test, pending ones included. The gallery says so with
     * [SecurityException] when it refuses; a gallery that does not answer at all makes the cleaning up fail with
     * that reason.
     */
    fun list(): List<GalleryRow>
}

/** How removing a test's rows from the gallery ended. */
internal class GalleryCleanup(val leftBehind: List<GalleryRow>, val reasons: List<String>) {
    /**
     * Whether the gallery's own answer says that nothing of the test is left there. What the gallery refused to
     * do along the way does not count once its answer shows that the rows are gone.
     */
    val clean: Boolean get() = leftBehind.isEmpty() && reasons.isEmpty()

    /** For the failure of a test whose rows the gallery keeps, or will not tell about. */
    fun describe(): String = when {
        leftBehind.isEmpty() ->
            "The gallery would not say whether it keeps what this test made: " + reasons.joinToString("; ")
        else ->
            "The gallery keeps what this test made: " + leftBehind.joinToString { "${it.name} at ${it.uri}" } +
                (if (reasons.isEmpty()) "" else "; " + reasons.joinToString("; "))
    }
}

/**
 * Removes what a test left in the gallery.
 *
 * A row whose address the test holds is removed once in this call, under the name it was given. What the gallery
 * then lists under the names of the test is removed the same way, and only that: a row under another name is
 * somebody else's, also when that name has a name of the test in it. Then the gallery is asked again, and its
 * answer settles the matter. A row it still lists was left behind, whatever removed nothing or was refused on
 * the way being kept as the reason. A row it no longer lists was removed, or was already gone, and is not asked
 * for again in this call. When the gallery will not answer that last question, nothing is claimed to be gone:
 * the refusal is kept as the reason.
 */
internal fun removeWhatTheTestLeftInTheGallery(
    gallery: GalleryOfThisTest,
    held: List<HeldGalleryRow>,
    names: Set<String>,
): GalleryCleanup {
    val reasons = mutableListOf<String>()
    val attempted = mutableSetOf<Uri>()

    fun remove(uri: Uri, name: String) {
        attempted += uri
        try {
            if (gallery.remove(uri, name) == 0) reasons += "removing $uri, listed as $name, removed nothing"
        } catch (refused: SecurityException) {
            reasons += "removing $uri, listed as $name, was refused: ${refused.message}"
        }
    }

    fun listed(): List<GalleryRow>? = try {
        gallery.list().filter { it.name in names }
    } catch (refused: SecurityException) {
        reasons += "asking whether the gallery still lists rows of this test was refused: ${refused.message}"
        null
    }

    held.forEach { remove(it.uri, it.name) }
    val addressesHeld = held.map { it.uri }.toSet()
    listed()?.filter { it.uri !in addressesHeld }?.forEach { remove(it.uri, checkNotNull(it.name)) }
    val left = listed() ?: return GalleryCleanup(emptyList(), reasons)
    left.filter { it.uri !in attempted }.forEach {
        reasons += "the gallery did not list ${it.uri} as ${it.name} when this test asked it the first time"
    }
    return if (left.isEmpty()) GalleryCleanup(emptyList(), emptyList()) else GalleryCleanup(left, reasons)
}
