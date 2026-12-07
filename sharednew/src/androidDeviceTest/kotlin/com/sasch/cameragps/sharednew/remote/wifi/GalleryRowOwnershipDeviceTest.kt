package com.sasch.cameragps.sharednew.remote.wifi

import android.net.Uri
import org.junit.Test
import kotlin.test.assertContentEquals

/** [galleryRowsOfThisTest] decides which gallery rows a test may remove; the gallery itself is not asked here. */
class GalleryRowOwnershipDeviceTest {
    @Test
    fun onlyTheRowsWhoseNamesCarryTheTokenAreTheTestsOwn() {
        val token = "1a2b3c4d"
        val own = listOf(
            row(11, "DSC04123.MIDWAY$token.jpg"),
            row(12, "DSC04123.MIDWAY$token-probe.jpg"),
        )
        val others = listOf(
            row(21, "DSC04123.MIDWAY-probe.jpg"),
            row(22, "DSC04123.MIDWAY1a2b3c4e-probe.jpg"),
            row(23, "DSC04119.jpg"),
            row(24, null),
        )

        assertContentEquals(own.map { it.uri }, galleryRowsOfThisTest(token, own + others))
        assertContentEquals(emptyList(), galleryRowsOfThisTest(token, others))
    }

    private fun row(id: Int, name: String?) =
        GalleryRow(Uri.parse("content://media/external/images/media/$id"), name)
}
