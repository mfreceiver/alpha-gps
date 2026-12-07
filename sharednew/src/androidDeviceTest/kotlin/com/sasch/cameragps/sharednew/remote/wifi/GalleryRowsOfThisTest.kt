package com.sasch.cameragps.sharednew.remote.wifi

import android.net.Uri

/** A row of the gallery as a test reads it: where it is and under which name the gallery lists it. */
internal data class GalleryRow(val uri: Uri, val name: String?)

/**
 * The rows of [rows] that are a test's own, as the addresses of the rows it may remove: those whose names
 * carry the test's [token]. Whatever else an answer holds belongs to somebody else and is left alone, also
 * when it shares the prefix of the test's photo names.
 */
internal fun galleryRowsOfThisTest(token: String, rows: List<GalleryRow>): List<Uri> =
    rows.filter { it.name?.contains(token) == true }.map { it.uri }
