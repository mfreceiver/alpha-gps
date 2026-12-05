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
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [AndroidCameraImageStore] against the device's real picture gallery. */
class AndroidCameraImageStoreDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val store = AndroidCameraImageStore(context)

    /**
     * The store writes into the app's own gallery folder, where a second file that reuses a name is
     * renamed by the gallery. Every photo of a test carries a token of its own: a test only looks at,
     * and only removes, the photos it asked for. Photos of another test or of an earlier run are never
     * touched, so nothing here needs to know which names the camera uses.
     */
    private val token = UUID.randomUUID().toString().substring(0, 8)

    /** The gallery rows of this test that have been seen; the cleanup removes these and no others. */
    private val seen = mutableListOf<Uri>()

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

    @After
    fun removeWhatThisTestRegistered() {
        // A row created after the last look is not in [seen] yet, so the photos of this test are asked for
        // once more. A row the test removed itself is refused by the gallery and needs no second removal.
        val mine = seen + entries().values.map { it.uri }
        for (uri in mine.distinct()) if (listed(uri)) resolver.delete(uri, null, null)
    }

    @Test
    fun aWrittenPhotoIsPublishedUnderTheNameAndTypeItWasGivenWith() = runTest {
        val name = "DSC0123-$token.jpg"
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg", "20260924T100000"))

        val unfinished = assertNotNull(entries()[name], "A photo is registered as pending before it is complete")
        assertEquals(true, unfinished.pending, "A photo is registered as pending before it is complete")

        destination.write(photo)
        destination.commit()

        val entry = assertNotNull(entries()[name], "The finished photo must be listed")
        assertEquals(unfinished.uri, entry.uri, "Finishing the photo keeps the row it was registered in")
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
        val unfinished =
            assertNotNull(entries()[incompleteName], "$incompleteName must be registered while it is incomplete").uri
        assertTrue(listed(unfinished), "The row of the incomplete photo can be looked at on its own before the abort")
        val after = publish("DSC0123-$token-b.jpg")

        incomplete.abort()

        val remaining = entries()
        assertEquals(
            setOf("DSC0123-$token-a.jpg", "DSC0123-$token-b.jpg"),
            remaining.keys,
            "Only the incomplete photo goes",
        )
        assertEquals(before.uri, remaining.getValue("DSC0123-$token-a.jpg").uri, "The photo finished earlier keeps its row")
        assertEquals(after.uri, remaining.getValue("DSC0123-$token-b.jpg").uri, "The photo finished later keeps its row")
        assertFalse(listed(unfinished), "The row of the incomplete photo is gone")
        assertContentEquals(photo, read(before), "The photo finished earlier must be untouched")
        assertContentEquals(photo, read(after), "The photo finished later must be untouched")
    }

    @Test
    fun abortAfterCommitLeavesTheFinishedPhotoAlone() = runTest {
        val name = "DSC0123-$token.jpg"
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg"))
        destination.write(photo)
        destination.commit()
        val finished = assertNotNull(entries()[name])

        destination.abort()

        val entry = entries()[name]
        assertNotNull(entry, "A finished photo must survive an abort that arrives after its commit")
        assertEquals(finished.uri, entry.uri, "The finished photo keeps its row")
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
        // A photo of this test that must stay listed: an answer without it is a failed question, not "no photos".
        val control = publish("DSC0123-$token-control.jpg")
        val destination = store.createJpeg(SonyImageInfo(4, "DSC0123.BROKEN$token.HIF", "image/heif"))
        destination.write(byteArrayOf(1, 2, 3, 4))

        assertFailsWith<IOException> { destination.prepare() }
        // Looked at before the cleanup: a photo that was registered by mistake and removed afterwards would else pass.
        val registeredWhenPreparationHadFailed = entries()
        destination.abort()

        assertEquals(
            setOf("DSC0123-$token-control.jpg"),
            registeredWhenPreparationHadFailed.keys,
            "A photo that has no JPEG must not be registered",
        )
        assertEquals(
            setOf("DSC0123-$token-control.jpg"),
            entries().keys,
            "The cleanup after a failed conversion leaves only what was there before",
        )
        assertContentEquals(photo, read(control), "The photo that was there before is untouched")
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
     * The gallery's view of the photos of this test: display name → row.
     * A plain query hides pending photos even from the app that registered them, so they are asked for.
     * A question the gallery does not answer as asked is an error: it must not read as "there are no photos".
     */
    private fun entries(): Map<String, Entry> {
        val entries = linkedMapOf<String, Entry>()
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%$token%"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val cursor = resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.IS_PENDING,
            ),
            query,
            null,
        ) ?: error("The gallery did not answer the query")
        cursor.use {
            check(it.extras.containsKey(ContentResolver.EXTRA_HONORED_ARGS)) {
                "The gallery did not apply the conditions of the query, so its answer cannot be trusted"
            }
            while (it.moveToNext()) {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0))
                entries[it.getString(1)] = Entry(uri, it.getString(2), it.getInt(3) == 1)
                seen.add(uri)
            }
        }
        return entries
    }

    /**
     * Whether the gallery still has the row [uri] points at. A row that is gone is refused rather than
     * listed empty, so a refused lookup counts as "not there"; [abortingAnIncompletePhotoRemovesItAndNothingElse]
     * looks the row up the same way before the abort to show that the lookup works.
     */
    private fun listed(uri: Uri): Boolean = try {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 } ?: false
    } catch (_: SecurityException) {
        false
    }
}
