package com.sasch.cameragps.sharednew.remote.wifi

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [AndroidCameraImageStore] against the device's real picture gallery. */
class AndroidCameraImageStoreDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val store = AndroidCameraImageStore(context)
    private val storeGallery = ImageStoreGallery(resolver)

    /**
     * Every test run mints a full UUID token and reserves its exact display names beforehand in [galleryRows].
     * Queries only inspect those reserved names (and MediaStore's `stem (N).ext` auto-renames in
     * [FOLDER_OF_THE_ROWS_OF_A_TEST]), and cleanup goes exclusively through [GalleryRowsRule] so unrelated gallery
     * rows are never touched.
     */
    private val token = UUID.randomUUID().toString()

    @get:Rule
    internal val galleryRows = GalleryRowsRule(GalleryOfTheDevice(resolver))

    /** A real photo: the gallery looks inside a published file before it lists it as an image. */
    private val photo: ByteArray by lazy {
        val image = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.rgb(200, 40, 60))
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        image.recycle()
        bytes
    }

    @Test
    fun aWrittenPhotoIsPublishedUnderTheNameAndTypeItWasGivenWith() = runTest {
        val name = "DSC0123-$token.jpg"
        galleryRows.reserve(name)
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg", "20260924T100000"))

        val unfinished = assertNotNull(entries()[name], "A photo is registered as pending before it is complete")
        assertEquals(true, unfinished.pending, "A photo is registered as pending before it is complete")
        assertEquals(FOLDER_OF_THE_ROWS_OF_A_TEST, unfinished.folder)
        assertTrue(listed(unfinished.uri), "The pending row must also be visible to the address lookup")

        destination.write(photo)
        destination.commit()

        val entry = assertNotNull(entries()[name], "The finished photo must be listed")
        assertEquals(unfinished.uri, entry.uri, "Finishing the photo keeps the row it was registered in")
        assertEquals(false, entry.pending, "A committed photo is no longer pending")
        assertEquals("image/jpeg", entry.mimeType)
        assertTrue(listed(entry.uri), "The committed row must stay visible to the address lookup")
        assertContentEquals(photo, read(entry), "The stored file must be the bytes that were written")
    }

    @Test
    fun abortingAnIncompletePhotoRemovesItAndNothingElse() = runTest {
        val beforeName = "DSC0123-$token-a.jpg"
        val incompleteName = "DSC0123-$token-incomplete.jpg"
        val afterName = "DSC0123-$token-b.jpg"
        galleryRows.reserve(beforeName)
        galleryRows.reserve(incompleteName)
        galleryRows.reserve(afterName)

        val before = publish(beforeName)
        val incomplete = store.create(SonyImageInfo(photo.size.toLong(), incompleteName, "image/jpeg"))
        incomplete.write(photo)
        val unfinished =
            assertNotNull(entries()[incompleteName], "$incompleteName must be registered while it is incomplete").uri
        assertTrue(listed(unfinished), "The row of the incomplete photo can be looked at on its own before the abort")
        val after = publish(afterName)

        incomplete.abort()

        val remaining = entries()
        assertEquals(
            setOf(beforeName, afterName),
            remaining.keys,
            "Only the incomplete photo goes",
        )
        assertEquals(before.uri, remaining.getValue(beforeName).uri, "The photo finished earlier keeps its row")
        assertEquals(after.uri, remaining.getValue(afterName).uri, "The photo finished later keeps its row")
        assertFalse(listed(unfinished), "The row of the incomplete photo is gone")
        assertContentEquals(photo, read(before), "The photo finished earlier must be untouched")
        assertContentEquals(photo, read(after), "The photo finished later must be untouched")
    }

    @Test
    fun abortAfterCommitLeavesTheFinishedPhotoAlone() = runTest {
        val name = "DSC0123-$token.jpg"
        galleryRows.reserve(name)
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
        galleryRows.reserve(listedName)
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
        val controlName = "DSC0123-$token-control.jpg"
        val brokenName = "DSC0123.BROKEN$token.jpg"
        galleryRows.reserve(controlName)
        galleryRows.reserve(brokenName)

        // A photo of this test that must stay listed: an answer without it is a failed question, not "no photos".
        val control = publish(controlName)
        val destination = store.createJpeg(SonyImageInfo(4, "DSC0123.BROKEN$token.HIF", "image/heif"))
        destination.write(byteArrayOf(1, 2, 3, 4))

        assertFailsWith<IOException> { destination.prepare() }
        // Looked at before the cleanup: a photo that was registered by mistake and removed afterwards would else pass.
        val registeredWhenPreparationHadFailed = entries()
        destination.abort()

        assertEquals(
            setOf(controlName),
            registeredWhenPreparationHadFailed.keys,
            "A photo that has no JPEG must not be registered",
        )
        assertEquals(
            setOf(controlName),
            entries().keys,
            "The cleanup after a failed conversion leaves only what was there before",
        )
        assertContentEquals(photo, read(control), "The photo that was there before is untouched")
    }

    @Test
    fun pendingPhotoIsVisibleToBothNameAndAddressQueries() = runTest {
        val name = "DSC0123-$token-pending.jpg"
        galleryRows.reserve(name)
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg"))
        try {
            destination.write(photo)
            val observed = entries()
            val pendingRow = assertNotNull(observed[name], "The pending row must be returned by entries()")
            assertTrue(pendingRow.pending, "The uncommitted row must still be marked IS_PENDING = 1")
            assertEquals(FOLDER_OF_THE_ROWS_OF_A_TEST, pendingRow.folder)
            assertTrue(listed(pendingRow.uri), "The pending row must be returned by listed(uri)")
        } finally {
            destination.abort()
        }
    }

    @Test
    fun independentPhotosInSameFolderAreInvisibleToEntriesAndSurviveCleanup() = runTest {
        val ownName = "DSC_0123-$token-own.jpg"
        val independentControls = listOf(
            "INDEPENDENT-${UUID.randomUUID()}.jpg",
            "other-$token.jpg",
            "DSC_0123-$token-own-extra.jpg",
            "DSCX0123-$token-own (1).jpg",
        )
        galleryRows.reserve(ownName)

        val insertedControls = mutableListOf<Pair<Uri, String>>()
        try {
            independentControls.forEach { controlName ->
                insertedControls += insertIndependentPhoto(controlName) to controlName
            }
            val own = publish(ownName)

            val observed = entries()
            assertEquals(setOf(ownName), observed.keys, "entries() must not return unrelated photos in the same folder")
            assertTrue(listed(own.uri))

            val cleanup = galleryRows.cleanUp()
            assertTrue(cleanup.clean, cleanup.describe())
            assertTrue(entries().isEmpty(), "Cleanup must remove this test's own row")
            assertFalse(listed(own.uri), "This test's own URI must be gone after cleanup")

            insertedControls.forEach { (controlUri, controlName) ->
                assertTrue(
                    storeGallery.listed(controlUri, setOf(controlName)),
                    "Cleanup must leave independent photo $controlName in the same folder intact",
                )
                assertContentEquals(
                    photo,
                    readUri(controlUri),
                    "The bytes of independent photo $controlName must remain untouched",
                )
            }
        } finally {
            var removalFailure: Throwable? = null
            insertedControls.forEach { (controlUri, controlName) ->
                runCatching {
                    resolver.delete(
                        controlUri,
                        "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                        arrayOf(controlName),
                    )
                    assertFalse(
                        storeGallery.listed(controlUri, setOf(controlName)),
                        "Independent control photo $controlName must be removed after verification",
                    )
                }.onFailure { failure ->
                    if (removalFailure == null) removalFailure = failure else removalFailure.addSuppressed(failure)
                }
            }
            removalFailure?.let { throw it }
        }
    }

    @Test
    fun duplicateWriteAutoRenamedByMediaStoreIsObservedAndCleanedUp() = runTest {
        val name = "DSC_0123-$token.jpg"
        val foreignName = "DSC_0123-$token (1).jpg"
        val madeWhileTheWriteRan = "DSC_0123-$token (3).jpg"
        galleryRows.reserve(name)

        val first = publish(name)
        // Listed before the duplicate write and made in the gallery itself, not through the product: it has the
        // shape of a copy the gallery makes of $name, and it is somebody else's all the same.
        val foreignUri = insertIndependentPhoto(foreignName)
        // The gallery lists a pending duplicate under the name it was asked for and gives it the `stem (N).ext`
        // name only once it is finished, so the controlled duplicate write runs from the registration to the commit.
        var madeWhileTheWriteRanUri: Uri? = null

        /** The rows of the shape of a copy of $name that this test made in the gallery itself, and holds nothing of. */
        fun somebodyElses(): List<Pair<String, Uri>> =
            listOfNotNull(foreignName to foreignUri, madeWhileTheWriteRanUri?.let { madeWhileTheWriteRan to it })

        try {
            storeGallery.withADuplicateWriteOf(
                galleryRows,
                name,
                register = { store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg")) },
            ) { destination ->
                try {
                    // Of the shape of a copy the gallery makes of $name, and not listed before the write: it is made
                    // in the gallery itself while the write runs, and it is somebody else's all the same.
                    madeWhileTheWriteRanUri = insertIndependentPhoto(madeWhileTheWriteRan)
                    destination.write(photo)
                    destination.commit()
                } finally {
                    // Does nothing once the photo is finished; removes it when writing or committing failed.
                    destination.abort()
                }
            }
            val observed = entries()
            assertEquals(
                2,
                observed.size,
                "Both the original photo and MediaStore's auto-renamed copy must be observed; saw ${observed.keys}",
            )
            val originalEntry = assertNotNull(observed[name], "The original photo must remain listed under $name")
            assertEquals(first.uri, originalEntry.uri)

            val renamedEntry = observed.values.single { it.name != name }
            assertTrue(
                isAutoRenamedCopyOf(renamedEntry.name, name),
                "Expected MediaStore auto-renamed form of $name, got ${renamedEntry.name}",
            )
            assertNotEquals(first.uri, renamedEntry.uri)
            assertTrue(
                somebodyElses().none { it.second == renamedEntry.uri },
                "The gallery gives the duplicate a row of its own",
            )
            assertEquals(FOLDER_OF_THE_ROWS_OF_A_TEST, renamedEntry.folder)
            assertEquals(false, renamedEntry.pending)
            assertContentEquals(photo, read(renamedEntry), "The auto-renamed copy must hold the written bytes")
            assertTrue(listed(renamedEntry.uri), "The auto-renamed row must be visible to listed(uri)")
            assertTrue(
                renamedEntry.name in galleryRows.names(),
                "The validated auto-renamed name must be reserved for GalleryRowsRule cleanup",
            )

            val cleanup = galleryRows.cleanUp()
            assertTrue(cleanup.clean, cleanup.describe())
            assertTrue(entries().isEmpty(), "Cleanup must remove both the original and auto-renamed rows")
            assertFalse(listed(first.uri))
            assertFalse(listed(renamedEntry.uri))
            assertEquals(2, somebodyElses().size, "Both rows that are somebody else's were made while the test ran")
            somebodyElses().forEach { (listedAs, uri) ->
                assertTrue(
                    storeGallery.listed(uri, setOf(listedAs)),
                    "Cleanup must leave the row of the same shape $listedAs intact",
                )
                assertContentEquals(photo, readUri(uri), "The bytes of $listedAs must be untouched")
            }
        } finally {
            somebodyElses().reversed().forEach { (listedAs, uri) ->
                resolver.delete(
                    uri,
                    "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                    arrayOf(listedAs),
                )
                assertFalse(
                    storeGallery.listed(uri, setOf(listedAs)),
                    "The row of the same shape $listedAs must be removed after verification",
                )
            }
        }
    }

    @Test
    fun nonSystemRenamedPhotoInSameFolderIsRejectedAndSurvivesCleanup() = runTest {
        val ownName = "DSC_0123-$token.jpg"
        val nonSystemRename = "DSC_0123-$token (abc).jpg"
        galleryRows.reserve(ownName)

        val own = publish(ownName)
        val foreignUri = insertIndependentPhoto(nonSystemRename)
        try {
            val failure = assertFailsWith<IllegalStateException> { entries() }
            assertTrue(
                failure.message.orEmpty().contains("cannot be trusted"),
                "Unexpected failure message: ${failure.message}",
            )
            assertEquals(setOf(ownName), galleryRows.names(), "Rejected non-system rename must not be reserved")

            val cleanup = galleryRows.cleanUp()
            assertTrue(cleanup.clean, cleanup.describe())
            assertFalse(listed(own.uri), "This test's own row must be removed by cleanup")
            assertTrue(
                storeGallery.listed(foreignUri, setOf(nonSystemRename)),
                "Cleanup must leave the non-system renamed photo intact",
            )
            assertContentEquals(photo, readUri(foreignUri))
        } finally {
            resolver.delete(
                foreignUri,
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                arrayOf(nonSystemRename),
            )
            assertFalse(
                storeGallery.listed(foreignUri, setOf(nonSystemRename)),
                "The independent control photo must be removed after verification",
            )
        }
    }

    /** Stores [photo] under [name] the way a finished transfer does. */
    private suspend fun publish(name: String): ImageStoreEntry {
        galleryRows.reserve(name)
        val destination = store.create(SonyImageInfo(photo.size.toLong(), name, "image/jpeg"))
        destination.write(photo)
        destination.commit()
        return assertNotNull(entries()[name], "$name must be listed once it is committed")
    }

    private fun read(entry: ImageStoreEntry): ByteArray = readUri(entry.uri)

    private fun readUri(uri: Uri): ByteArray {
        val stream = resolver.openInputStream(uri) ?: error("The stored file must be readable")
        return stream.use { it.readBytes() }
    }

    private fun entries(): Map<String, ImageStoreEntry> = storeGallery.observeEntries(galleryRows)

    private fun listed(uri: Uri): Boolean = storeGallery.listed(uri, galleryRows.names())

    private fun insertIndependentPhoto(name: String): Uri {
        val uri = checkNotNull(
            resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER_OF_THE_ROWS_OF_A_TEST)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                },
            ),
        )
        try {
            checkNotNull(resolver.openOutputStream(uri, "w")).use { it.write(photo) }
            check(
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                ) == 1,
            )
            return uri
        } catch (failure: Throwable) {
            resolver.delete(uri, "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name))
            throw failure
        }
    }
}
