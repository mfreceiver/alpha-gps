package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/** [AndroidCameraImageStore] against the device's real picture gallery. */
class AndroidCameraImageStoreDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val store = AndroidCameraImageStore(context)

    /**
     * The store writes into the app's own gallery folder, where a second file that reuses a name is
     * renamed by the gallery. Every file of this run carries this token and is removed afterwards.
     */
    private val token = UUID.randomUUID().toString().substring(0, 8)

    /** What the gallery lists for a photo, without reading the file. */
    private data class Entry(val uri: Uri, val mimeType: String, val pending: Boolean)

    /** A real photo: the gallery looks inside a published file before it lists it as an image. */
    private val photo: ByteArray by lazy {
        val image = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.rgb(200, 40, 60))
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        image.recycle()
        bytes
    }

    @Before
    fun removeWhatEarlierRunsLeftBehind() = removeEntries("DSC0123%")

    @After
    fun removeWhatThisRunRegistered() = removeEntries("%$token%")

    @Test
    fun aWrittenPhotoIsPublishedUnderTheNameAndTypeItWasGivenWith() = runTest {
        val name = "DSC0123-$token.jpg"
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg", "20260924T100000"))

        assertEquals(true, entries()[name]?.pending, "A photo is registered as pending before it is complete")

        destination.write(photo)
        destination.commit()

        val entry = entries()[name]
        assertNotNull(entry, "The finished photo must be listed")
        assertEquals(false, entry.pending, "A committed photo is no longer pending")
        assertEquals("image/jpeg", entry.mimeType)
        assertContentEquals(photo, read(entry), "The stored file must be the bytes that were written")
    }

    @Test
    fun abortingAnIncompletePhotoRemovesItAndNothingElse() = runTest {
        val before = publish("DSC0123-$token-a.jpg")
        val incompleteName = "DSC0123-$token-incomplete.jpg"
        val incomplete = store.create(SonyImageInfo(photo.size.toLong(), incompleteName, "image/jpeg"))
        incomplete.write(photo)
        val after = publish("DSC0123-$token-b.jpg")

        incomplete.abort()

        assertEquals(setOf("DSC0123-$token-a.jpg", "DSC0123-$token-b.jpg"), entries().keys, "Only the incomplete photo goes")
        assertContentEquals(photo, read(before), "The photo finished earlier must be untouched")
        assertContentEquals(photo, read(after), "The photo finished later must be untouched")
    }

    @Test
    fun abortAfterCommitLeavesTheFinishedPhotoAlone() = runTest {
        val name = "DSC0123-$token.jpg"
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg"))
        destination.write(photo)
        destination.commit()

        destination.abort()

        val entry = entries()[name]
        assertNotNull(entry, "A finished photo must survive an abort that arrives after its commit")
        assertContentEquals(photo, read(entry))
    }

    @Test
    fun theConvertedCopyKeepsTheCameraNameAndOnlyLosesTheExtension() =
        convertedCopyIsListedAs(cameraName = "DSC0123.ALBUM$token.HIF", listedName = "DSC0123.ALBUM$token.jpg")

    @Test
    fun aLowercaseCameraExtensionIsSwappedTheSameWay() =
        convertedCopyIsListedAs(cameraName = "DSC0123.ALBUM$token.hif", listedName = "DSC0123.ALBUM$token.jpg")

    /** A photo the camera stores as HEIF reaches the gallery as the JPEG made from it. */
    private fun convertedCopyIsListedAs(cameraName: String, listedName: String) = runTest {
        val heif = HeifTestFixtures.original
        val destination = store.createJpeg(SonyImageInfo(heif.size.toLong(), cameraName, "image/heif", "20260924T100000"))
        var committed = false
        try {
            destination.write(heif)
            destination.prepare()
            destination.commit()
            committed = true

            val entry = entries()[listedName]
            assertNotNull(entry, "The converted copy must be listed as $listedName; the gallery lists ${entries().keys}")
            assertEquals("image/jpeg", entry.mimeType)
            val stream = resolver.openInputStream(entry.uri) ?: error("The stored copy must be readable")
            val image = stream.use { BitmapFactory.decodeStream(it) }
            assertEquals(128, image.width, "The stored file is the decoded HEIF")
            assertEquals(64, image.height)
        } finally {
            if (!committed) destination.abort()
        }
    }

    @Test
    fun aPhotoThatCannotBeConvertedIsNeverRegistered() = runTest {
        val destination = store.createJpeg(SonyImageInfo(4, "DSC0123.BROKEN$token.HIF", "image/heif"))

        try {
            destination.write(byteArrayOf(1, 2, 3, 4))
            assertFailsWith<IOException> { destination.prepare() }
        } finally {
            // What the transfer does with a destination it owns once preparation has failed.
            destination.abort()
        }

        assertEquals(emptyMap(), entries(), "A photo that has no JPEG must not be registered")
    }

    /** Stores [photo] under [name] the way a finished transfer does. */
    private suspend fun publish(name: String): Entry {
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg"))
        destination.write(photo)
        destination.commit()
        return assertNotNull(entries()[name], "$name must be listed once it is committed")
    }

    private fun read(entry: Entry): ByteArray {
        val stream = resolver.openInputStream(entry.uri) ?: error("The stored file must be readable")
        return stream.use { it.readBytes() }
    }

    /**
     * The gallery's view of the photos whose display name matches [namePattern]: display name → row.
     * A plain query hides pending photos even from the app that registered them, so they are asked for.
     */
    private fun entries(namePattern: String = "%$token%"): Map<String, Entry> {
        val entries = linkedMapOf<String, Entry>()
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(namePattern))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.IS_PENDING,
            ),
            query,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0))
                entries[cursor.getString(1)] = Entry(uri, cursor.getString(2), cursor.getInt(3) == 1)
            }
        }
        return entries
    }

    /** Only this test app's own photos can match: the gallery keeps everyone else's hidden. */
    private fun removeEntries(namePattern: String) {
        entries(namePattern).values.forEach { resolver.delete(it.uri, null, null) }
    }
}
