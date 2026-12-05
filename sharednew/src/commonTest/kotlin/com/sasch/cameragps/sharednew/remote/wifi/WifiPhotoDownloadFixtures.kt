package com.sasch.cameragps.sharednew.remote.wifi

/**
 * A download that keeps the camera's file as it is, named by its handle.
 *
 * Tests spell the format out through this helper instead of relying on the production default of
 * [WifiPhotoDownload]: a planned, saved or requested download is compared against a value that
 * says what it keeps, so that a change of the default is reported by the tests that observe what
 * the app plans, and is not absorbed by their expectations.
 */
internal fun originalFile(handle: Long) =
    WifiPhotoDownload(handle, format = WifiPhotoDownloadFormat.Original)
