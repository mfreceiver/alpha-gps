package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore

/** A verified gallery row owned by [AndroidCameraImageStoreDeviceTest], read without opening the file. */
internal data class ImageStoreEntry(
    val uri: Uri,
    val name: String,
    val mimeType: String,
    val pending: Boolean,
    val folder: String = FOLDER_OF_THE_ROWS_OF_A_TEST,
)

/** The gallery answers that [ImageStoreGallery] reads; the real device answers through its [ContentResolver]. */
internal interface ImageStoreGalleryAnswers {
    /** Queries [MediaStore.Images.Media.EXTERNAL_CONTENT_URI] with [projection] and [question]; `null` when unanswered. */
    fun query(projection: Array<String>, question: Bundle): Cursor?
}

/**
 * Whether [actualName] is MediaStore's system auto-renamed form of [expectedName] (`stem (N).ext`, or `stem (N)` when
 * [expectedName] has no extension), where `N` is a canonical positive integer (`1`, `2`, ... with no leading zero).
 */
internal fun isAutoRenamedCopyOf(actualName: String, expectedName: String): Boolean {
    val (stem, suffix) = splitStemAndSuffix(expectedName)
    val prefix = "$stem ("
    val closing = ")$suffix"
    if (!actualName.startsWith(prefix) || !actualName.endsWith(closing)) return false
    if (actualName.length <= prefix.length + closing.length) return false
    val number = actualName.substring(prefix.length, actualName.length - closing.length)
    return number[0] in '1'..'9' && number.all { it in '0'..'9' }
}

/**
 * The root names in [expectedNames] that are not already auto-renamed copies of another name in [expectedNames].
 * Prevents chaining a second `(M)` suffix onto an already auto-renamed copy reserved for cleanup.
 */
internal fun baseNamesForAutoRename(expectedNames: Set<String>): List<String> =
    expectedNames.filterNot { candidate ->
        expectedNames.any { other -> other != candidate && isAutoRenamedCopyOf(candidate, other) }
    }

/** The display names among [rows] that are MediaStore's system auto-renamed copies of [name]. */
internal fun copiesOf(name: String, rows: List<ImageStoreEntry>): Set<String> =
    rows.map { it.name }.filter { isAutoRenamedCopyOf(it, name) }.toSet()

/** Whether [actualName] matches one of [expectedNames] verbatim or as a valid system auto-renamed copy. */
internal fun matchesExpectedOrAutoRenamed(actualName: String, expectedNames: Set<String>): Boolean {
    if (actualName in expectedNames) return true
    return baseNamesForAutoRename(expectedNames).any { isAutoRenamedCopyOf(actualName, it) }
}

private fun splitStemAndSuffix(name: String): Pair<String, String> {
    val lastDot = name.lastIndexOf('.')
    return if (lastDot > 0) name.substring(0, lastDot) to name.substring(lastDot) else name to ""
}

private fun normalizeFolder(rawFolder: String?): String? = rawFolder?.trimEnd('/')

private fun escapeLikeLiteral(value: String): String = buildString(value.length) {
    for (ch in value) {
        if (ch == '\\' || ch == '%' || ch == '_') append('\\')
        append(ch)
    }
}

/**
 * Behavioral gallery reader for [AndroidCameraImageStoreDeviceTest].
 *
 * Every query sends explicit [MediaStore.MediaColumns.DISPLAY_NAME] or [MediaStore.MediaColumns._ID] selection
 * together with [MediaStore.QUERY_ARG_MATCH_PENDING] = [MediaStore.MATCH_INCLUDE] and reads
 * [MediaStore.MediaColumns.RELATIVE_PATH] directly. Because API 35 returns an empty [ContentResolver.EXTRA_HONORED_ARGS]
 * list even when conditions are applied, trust is verified from the returned rows themselves: `null` cursors, rows
 * with unexpected/missing names, rows outside [FOLDER_OF_THE_ROWS_OF_A_TEST], and address lookups returning another
 * URI are rejected with [IllegalStateException] and never fed to cleanup.
 */
internal class ImageStoreGallery(private val answers: ImageStoreGalleryAnswers) {
    constructor(resolver: ContentResolver) : this(
        object : ImageStoreGalleryAnswers {
            override fun query(projection: Array<String>, question: Bundle): Cursor? = resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                question,
                null,
            )
        },
    )

    /**
     * All verified rows matching [expectedNames] (or their system auto-renamed copies) in
     * [FOLDER_OF_THE_ROWS_OF_A_TEST], pending rows included.
     */
    fun rows(expectedNames: Set<String>): List<ImageStoreEntry> {
        check(expectedNames.isNotEmpty()) { "There are no names to ask the gallery about" }
        val cursor = answers.query(ENTRIES_PROJECTION, entriesQuestion(expectedNames))
            ?: throw IllegalStateException("The gallery did not answer the query")
        val observed = cursor.use {
            buildList {
                while (it.moveToNext()) {
                    check(!it.isNull(0)) {
                        "The gallery returned a row without an _ID, so its answer cannot be trusted"
                    }
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
                    val name = it.getString(1)
                    val mimeType = it.getString(2).orEmpty()
                    val pending = it.getInt(3) == 1
                    val folder = normalizeFolder(it.getString(4))
                    check(name != null && matchesExpectedOrAutoRenamed(name, expectedNames)) {
                        "The gallery listed $name at $uri although it was asked only about $expectedNames, " +
                            "so its answer cannot be trusted"
                    }
                    check(folder == FOLDER_OF_THE_ROWS_OF_A_TEST) {
                        "The gallery listed $name at $uri in ${folder ?: "a folder the gallery did not name"}, " +
                            "not in $FOLDER_OF_THE_ROWS_OF_A_TEST, so its answer cannot be trusted"
                    }
                    add(ImageStoreEntry(uri = uri, name = name, mimeType = mimeType, pending = pending, folder = folder))
                }
            }
        }
        return observed
    }

    /**
     * Verified rows keyed by display name. Rejects an answer if two rows unexpectedly claim the same display name.
     */
    fun entries(expectedNames: Set<String>): Map<String, ImageStoreEntry> {
        val observed = linkedMapOf<String, ImageStoreEntry>()
        for (entry in rows(expectedNames)) {
            val previous = observed.put(entry.name, entry)
            check(previous == null) {
                "The gallery listed two rows under the same display name ${entry.name}: ${previous?.uri} and ${entry.uri}"
            }
        }
        return observed
    }

    /**
     * Queries and verifies rows for the names tracked by [galleryRows].
     *
     * A row in the system auto-renamed shape (`stem (N).ext`) that [galleryRows] does not track yet was not made
     * under the control of this test, so it is neither returned nor reserved for cleanup. The only way such a copy
     * becomes a row of this test is [withADuplicateWriteOf].
     */
    fun observeEntries(galleryRows: GalleryRowsRule): Map<String, ImageStoreEntry> {
        val expectedNames = galleryRows.names()
        return entries(expectedNames).filterKeys { it in expectedNames }
    }

    /**
     * Runs [write], the whole controlled duplicate write of [name] by this test, and reserves the system
     * auto-renamed copies (`stem (N).ext`) that MediaStore made of it, so that [GalleryRowsRule] cleans them up
     * through [removeWhatTheTestLeftInTheGallery].
     *
     * [write] has to cover the duplicate from its registration to its end (commit or abort): MediaStore lists a
     * pending duplicate under the requested [name] and gives it the copy name only once it is finished. Only a
     * copy of [name] that is listed after [write] ran and was not listed before is adopted; a row of that shape
     * that was listed before belongs to somebody else and is left alone. [name] has to be tracked by [galleryRows]
     * and must not be an auto-renamed copy itself, so that a second `(M)` level is never reserved: another name is
     * refused and nothing is written. The copies that did appear are reserved even when [write] fails.
     */
    inline fun <R> withADuplicateWriteOf(galleryRows: GalleryRowsRule, name: String, write: () -> R): R {
        val expectedNames = galleryRows.names()
        check(name in baseNamesForAutoRename(expectedNames)) {
            "$name is not a name the test reserved to write again; reserved are $expectedNames"
        }
        val listedBefore = copiesOf(name, rows(expectedNames))
        val ending = runCatching { write() }
        val failure = ending.exceptionOrNull()
        runCatching {
            copiesOf(name, rows(galleryRows.names()))
                .filter { it !in listedBefore }
                .forEach(galleryRows::reserve)
        }.onFailure { problem ->
            if (failure == null) throw problem
            failure.addSuppressed(problem)
        }
        return ending.getOrThrow()
    }

    /**
     * Whether the gallery currently lists a verified row of this test at [uri], pending rows included.
     *
     * Queries [MediaStore.Images.Media.EXTERNAL_CONTENT_URI] with `_ID IN (?)` and
     * [MediaStore.QUERY_ARG_MATCH_PENDING] = [MediaStore.MATCH_INCLUDE], and rejects `null` cursors, rows at another
     * URI, rows with an unexpected/missing name, or rows outside [FOLDER_OF_THE_ROWS_OF_A_TEST].
     */
    fun listed(uri: Uri, expectedNames: Set<String>): Boolean {
        check(expectedNames.isNotEmpty()) { "There are no names to verify $uri against" }
        val id = runCatching { ContentUris.parseId(uri) }.getOrElse { -1L }
        check(id >= 0L && ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id) == uri) {
            "Cannot look up $uri: not a row under ${MediaStore.Images.Media.EXTERNAL_CONTENT_URI}"
        }
        val question = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} IN (?)")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(id.toString()))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val cursor = answers.query(ADDRESS_PROJECTION, question)
            ?: throw IllegalStateException("The gallery did not answer the query by address for $uri")
        var found = false
        cursor.use {
            while (it.moveToNext()) {
                check(!found) {
                    "The gallery returned more than one row for $uri, so its answer cannot be trusted"
                }
                check(!it.isNull(0)) {
                    "The gallery returned a row without an _ID for $uri, so its answer cannot be trusted"
                }
                val rowUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
                val name = it.getString(1)
                val folder = normalizeFolder(it.getString(2))
                check(rowUri == uri) {
                    "The gallery returned $rowUri although it was asked only about $uri, so its answer cannot be trusted"
                }
                check(name != null && matchesExpectedOrAutoRenamed(name, expectedNames)) {
                    "The gallery listed $uri under $name instead of $expectedNames, so its answer cannot be trusted"
                }
                check(folder == FOLDER_OF_THE_ROWS_OF_A_TEST) {
                    "The gallery listed $uri in ${folder ?: "a folder the gallery did not name"}, " +
                        "not in $FOLDER_OF_THE_ROWS_OF_A_TEST, so its answer cannot be trusted"
                }
                found = true
            }
        }
        return found
    }

    private fun entriesQuestion(expectedNames: Set<String>): Bundle {
        val orderedNames = expectedNames.toList()
        val baseNames = baseNamesForAutoRename(expectedNames)
        val args = mutableListOf<String>()
        val clauses = mutableListOf<String>()
        clauses += "${MediaStore.MediaColumns.DISPLAY_NAME} IN (${orderedNames.joinToString { "?" }})"
        args += orderedNames
        baseNames.forEach { baseName ->
            val (stem, suffix) = splitStemAndSuffix(baseName)
            clauses += "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE ?"
            args += "${escapeLikeLiteral(stem)} (%)${escapeLikeLiteral(suffix)}"
            args += "\\"
        }
        return Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, clauses.joinToString(" OR "))
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args.toTypedArray())
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
    }

    internal companion object {
        val ENTRIES_PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )

        val ADDRESS_PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
    }
}
