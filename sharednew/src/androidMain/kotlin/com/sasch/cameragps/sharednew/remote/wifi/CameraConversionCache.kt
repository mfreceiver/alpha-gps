package com.sasch.cameragps.sharednew.remote.wifi

import java.io.File

/**
 * AlphaGPS uses a single app process. The first use in that process reclaims conversion files from
 * the previous process before any destination can create new ones.
 */
internal class CameraConversionCache {
    private val initialized = mutableSetOf<File>()

    @Synchronized
    fun directory(cacheDir: File): File {
        val directory = File(cacheDir, "camera-jpeg-conversion")
        check(directory.isDirectory || directory.mkdirs()) { "Could not create camera conversion cache" }
        if (directory !in initialized) {
            removeConversionFiles(directory)
            // Builds before the dedicated directory wrote the same temp files at the cache root.
            removeConversionFiles(cacheDir)
            initialized.add(directory)
        }
        return directory
    }

    private fun removeConversionFiles(directory: File) {
        directory.listFiles { file -> file.isFile && conversionFile.matches(file.name) }
            ?.forEach { it.delete() }
    }

    private companion object {
        val conversionFile = Regex("""(?:alpha-heif--?\d+\.hif|alpha-jpeg--?\d+\.jpg)""")
    }
}
