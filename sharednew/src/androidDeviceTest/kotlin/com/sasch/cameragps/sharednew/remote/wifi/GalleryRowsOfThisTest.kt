package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore

/**
 * The folder of the gallery where the rows of a test are made. A row under a name of the test is the test's only
 * when it lies there as well: the same name in another folder is somebody else's.
 */
internal const val FOLDER_OF_THE_ROWS_OF_A_TEST = "Pictures/Alpha GPS"

/** A row of the gallery as a test reads it: where it is, in which folder, and under which name the gallery lists it. */
internal data class GalleryRow(val uri: Uri, val name: String?, val folder: String? = FOLDER_OF_THE_ROWS_OF_A_TEST)

/** A row that a test made in the gallery itself: the address it was given and the name it asked for. */
internal class HeldGalleryRow(val uri: Uri, val name: String)

/** Whether the gallery lists the row under one of exactly these names; a row without a name is under none. */
internal fun GalleryRow.isUnder(names: Set<String>): Boolean = name != null && name in names

/** Whether the row lies where the rows of a test are made; a row whose folder the gallery does not name does not. */
internal val GalleryRow.liesWhereTheRowsOfATestAreMade: Boolean
    get() = folder == FOLDER_OF_THE_ROWS_OF_A_TEST

/** That the gallery did not answer a question at all; a refusal to answer is a [SecurityException]. */
internal class GalleryDidNotAnswer(message: String) : IllegalStateException(message)

/**
 * What a test asks of the gallery about the rows it may have left there. Those who answer decide nothing: the
 * rows are chosen by [removeWhatTheTestLeftInTheGallery].
 */
internal interface GalleryBackend {
    /** Registers a pending photo under [name] and gives the address the gallery gave it. */
    fun insertPending(name: String): Uri

    /**
     * Removes the row at [uri] while the gallery lists it under [name]; how many rows that removed. The gallery
     * says so with [SecurityException] when it refuses.
     */
    fun remove(uri: Uri, name: String): Int

    /**
     * The rows the gallery lists under exactly these names, pending ones included, each with its folder. The
     * gallery says so with [SecurityException] when it refuses; that it did not answer at all is said with
     * [GalleryDidNotAnswer], and an answer that says nothing about these names with another [IllegalStateException].
     */
    fun list(names: Set<String>): List<GalleryRow>

    /**
     * The rows the gallery keeps at exactly these addresses, whatever the names it lists them under and whether
     * they are pending, each with its folder. The gallery says so with [SecurityException] when it refuses; that
     * it did not answer at all is said with [GalleryDidNotAnswer], and an answer about other addresses with
     * another [IllegalStateException].
     */
    fun rowsAt(addresses: Set<Uri>): List<GalleryRow>
}

/** The answers a gallery gives; the gallery of the device gives them through its content resolver. */
internal interface GalleryAnswers {
    /** Registers what [values] describe; `null` when the gallery would not. */
    fun insert(values: ContentValues): Uri?

    /** The rows that answer [question]; `null` when the gallery does not answer at all. */
    fun rows(question: Bundle): Cursor?

    /** Removes the rows at [uri] that meet [where]; the gallery refuses with [SecurityException]. */
    fun remove(uri: Uri, where: String, args: Array<String>): Int
}

/**
 * [GalleryBackend] on the gallery of the device: it asks, it does not decide. A photo is asked for by its whole
 * name, with the pending rows included; a row is asked for by its address the same way, and it is removed by its
 * address only while the gallery lists it under the whole name it is known by. Every answer is read off the
 * rows it lists: an answer about rows that were not asked about is not used.
 */
internal class GalleryOfTheDevice(private val answers: GalleryAnswers) : GalleryBackend {
    constructor(resolver: ContentResolver) : this(
        object : GalleryAnswers {
            override fun insert(values: ContentValues): Uri? =
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)

            override fun rows(question: Bundle): Cursor? = resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                ),
                question,
                null,
            )

            override fun remove(uri: Uri, where: String, args: Array<String>): Int = resolver.delete(uri, where, args)
        },
    )

    override fun insertPending(name: String): Uri = checkNotNull(
        answers.insert(
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER_OF_THE_ROWS_OF_A_TEST)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            },
        ),
    ) { "The gallery would not register a photo under $name" }

    override fun remove(uri: Uri, name: String): Int =
        answers.remove(uri, "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name))

    override fun list(names: Set<String>): List<GalleryRow> {
        check(names.isNotEmpty()) { "There are no names to ask the gallery about" }
        val rows = rowsAnswering(questionBy(MediaStore.MediaColumns.DISPLAY_NAME, names)) ?: throw GalleryDidNotAnswer(
            "The gallery did not answer the query",
        )
        // The gallery reports none of the arguments of a question as applied in its extras on API 35, so that is
        // read off its answer instead: a row under another name means the names were not applied, and then the
        // answer says nothing about this test.
        check(rows.all { it.isUnder(names) }) {
            "The gallery listed a row under another name although it was asked only about the names of this test, " +
                "so its answer cannot be trusted; it listed $rows"
        }
        return rows
    }

    override fun rowsAt(addresses: Set<Uri>): List<GalleryRow> {
        check(addresses.isNotEmpty()) { "There are no addresses to ask the gallery about" }
        val rows = rowsAnswering(
            questionBy(
                MediaStore.MediaColumns._ID,
                addresses.mapTo(linkedSetOf()) { ContentUris.parseId(it).toString() },
            ),
        ) ?: throw GalleryDidNotAnswer("The gallery did not answer the query by addresses")
        check(rows.all { it.uri in addresses }) {
            "The gallery listed a row at another address although it was asked only about the addresses this test " +
                "holds, so its answer cannot be trusted; it listed $rows"
        }
        return rows
    }

    /** Asks for the rows whose [column] is one of [values], the pending ones included; `null` when there is no answer. */
    private fun questionBy(column: String, values: Set<String>): Bundle = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "$column IN (${values.joinToString { "?" }})")
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values.toTypedArray())
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
    }

    /** What the gallery answered, or `null` when it did not; a row comes with its address, its name and its folder. */
    private fun rowsAnswering(question: Bundle): List<GalleryRow>? = answers.rows(question)?.let(::rowsOf)

    /**
     * The rows of an answer. The gallery names the folder of a row it still has to publish with a closing slash
     * (`Pictures/Alpha GPS/`); that is the same folder as the one the row was made in, so the slash is not kept.
     */
    private fun rowsOf(cursor: Cursor): List<GalleryRow> = cursor.use {
        generateSequence {
            if (it.moveToNext()) {
                GalleryRow(
                    ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)),
                    it.getString(1),
                    it.getString(2)?.trimEnd('/'),
                )
            } else {
                null
            }
        }.toList()
    }
}

/** How removing a test's rows from the gallery ended. */
internal class GalleryCleanup(val leftBehind: List<GalleryRow>, val reasons: List<String>) {
    /**
     * Whether the gallery's own answer says that nothing of the test is left there. What the gallery refused to
     * do, or did not answer, before that answer does not count once the answer shows that the rows are gone.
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
 * Removes what a test left in the gallery, and says what the gallery's own answer makes of it.
 *
 * A row whose address the test holds is removed once in this call, under the name it was given; so is a row the
 * gallery lists under a name of the test, in the folder where the rows of a test are made, and the test does not
 * hold the address of, and only that: a row under another name is somebody else's, also when that name has a
 * name of the test in it, and a row in another folder is not removed either. A removal that removed nothing, or
 * was refused, is kept as the reason.
 *
 * A row is asked for once in this call, by its address and under one whole name: the address the test holds it at
 * comes first, and that name is the one the test gave it. A row the gallery lists twice over, or under another
 * name of the test at an address the test holds, is not asked for again, and what came of it names both names.
 *
 * Then the gallery is asked again, by the names of the test and by the addresses the test holds, and its answers
 * settle the matter: a row it still lists under a name of the test was left behind, whatever the removal said
 * before, and so is a row it keeps at an address of the test under another name: that row was changed by
 * somebody, and it is not removed a second time. A row it no longer has was removed, or was already gone, and is
 * not asked for again in this call. When the gallery will not answer one of those last questions, nothing is
 * claimed to be gone, whether it listed rows before that or not: those rows are still reported as left behind,
 * next to that reason and the ones kept on the way.
 */
internal fun removeWhatTheTestLeftInTheGallery(
    gallery: GalleryBackend,
    held: List<HeldGalleryRow>,
    names: Set<String>,
): GalleryCleanup {
    val reasons = mutableListOf<String>()
    /** The name each address was asked for removal under so far; an address is asked for once in this call. */
    val askedUnder = linkedMapOf<Uri, String>()
    val addressesHeld = held.map { it.uri }.toSet()

    /** Whether one of the last questions went unanswered; the gallery then did not say that anything is gone. */
    var anAnswerIsMissing = false

    fun remove(uri: Uri, name: String) {
        val askedAs = askedUnder[uri]
        if (askedAs != null) {
            if (askedAs != name) {
                reasons += "$uri was asked for under another name as well, $name: it is removed once, as $askedAs"
            }
            return
        }
        askedUnder[uri] = name
        try {
            if (gallery.remove(uri, name) == 0) reasons += "removing $uri, listed as $name, removed nothing"
        } catch (refused: SecurityException) {
            reasons += "removing $uri, listed as $name, was refused: ${refused.message}"
        }
    }

    /**
     * What the gallery lists under the names of the test; `null` when that cannot be known. A refusal keeps the
     * gallery's own reason, an answer that is not there keeps what was wrong with it; both tell the two questions
     * apart by naming the one that was asked. Of the first question that is only a reason on the way: the last
     * answer says whether anything is left. Of the last question it is more, and the caller keeps track of that.
     */
    fun listed(question: String): List<GalleryRow>? = try {
        gallery.list(names).filter { it.isUnder(names) }
    } catch (refused: SecurityException) {
        reasons += "$question was refused: ${refused.message}"
        null
    } catch (unanswered: RuntimeException) {
        reasons += "$question got no answer: $unanswered"
        null
    }

    /**
     * What the gallery keeps at the addresses this test holds, whatever the names it lists them under; `null`
     * when that cannot be known.
     */
    fun keptAtTheHeldAddresses(): List<GalleryRow>? = try {
        gallery.rowsAt(addressesHeld).filter { it.uri in addressesHeld }
    } catch (refused: SecurityException) {
        reasons += "asking what the gallery keeps at the addresses this test holds was refused: ${refused.message}"
        anAnswerIsMissing = true
        null
    } catch (unanswered: RuntimeException) {
        reasons += "asking what the gallery keeps at the addresses this test holds got no answer: $unanswered"
        anAnswerIsMissing = true
        null
    }

    held.forEach { remove(it.uri, it.name) }
    listed("asking which rows of this test the gallery lists")
        ?.forEach { row ->
            val name = checkNotNull(row.name)
            when {
                // Held, so asked for above under the name the test gave it; that name is kept, however it is listed.
                row.uri in addressesHeld -> remove(row.uri, name)
                row.liesWhereTheRowsOfATestAreMade -> remove(row.uri, name)
                else -> {
                    reasons += "$name at ${row.uri} lies in ${row.folder ?: "a folder the gallery did not name"}, " +
                        "not in $FOLDER_OF_THE_ROWS_OF_A_TEST where the rows of a test are made, so it was left alone"
                }
            }
        }
    val left = listed("asking whether the gallery still lists rows of this test")
        ?.distinctBy { it.uri }
        ?: return GalleryCleanup(emptyList(), reasons).also { anAnswerIsMissing = true }
    // What the gallery keeps at the addresses of the test is not known when it will not say: what the answer
    // before did list is still what the test left behind, next to that reason.
    val keptUnderAnotherName = (if (held.isEmpty()) emptyList() else keptAtTheHeldAddresses() ?: emptyList())
        .distinctBy { it.uri }
        .filter { kept -> left.none { it.uri == kept.uri } }
    keptUnderAnotherName.forEach {
        val madeAs = held.first { made -> made.uri == it.uri }.name
        reasons += "the gallery keeps ${it.uri} under another name than the $madeAs this test made it under: ${it.name}"
    }
    val leftBehind = left + keptUnderAnotherName
    leftBehind.filter { it.uri !in askedUnder }.forEach {
        reasons += "the gallery did not list ${it.uri} as ${it.name} when this test asked it the first time"
    }
    // What was only refused, or removed nothing, on the way does not count once the gallery itself lists nothing;
    // an answer that is missing counts as long as it is missing, also when nothing was listed before it.
    return if (leftBehind.isEmpty() && !anAnswerIsMissing) {
        GalleryCleanup(emptyList(), emptyList())
    } else {
        GalleryCleanup(leftBehind, reasons)
    }
}
