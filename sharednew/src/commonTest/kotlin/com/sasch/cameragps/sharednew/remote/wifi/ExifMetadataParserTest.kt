package com.sasch.cameragps.sharednew.remote.wifi

import com.sasch.cameragps.sharednew.remote.wifi.ExifTestData.ascii
import com.sasch.cameragps.sharednew.remote.wifi.ExifTestData.long
import com.sasch.cameragps.sharednew.remote.wifi.ExifTestData.rational
import com.sasch.cameragps.sharednew.remote.wifi.ExifTestData.short
import com.sasch.cameragps.sharednew.remote.wifi.ExifTestData.tiff
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExifMetadataParserTest {
    @Test
    fun parsesShootingParametersInBothByteOrders() {
        for (little in listOf(true, false)) {
            val exif = assertNotNull(ExifMetadataParser.parse(ExifTestData.jpeg(ExifTestData.sampleExif(little))))
            assertEquals(2.8, exif.apertureF!!, 1e-9)
            assertEquals("f/2.8", exif.apertureText)
            assertEquals("1/250", exif.exposureTimeText)
            assertEquals(400, exif.iso)
            assertEquals("ISO 400", exif.isoText)
            assertEquals("50mm", exif.focalLengthText)
            assertEquals(75, exif.focalLength35mm)
            assertEquals("-0.7 EV", exif.exposureBiasText)
            assertEquals("FE 50mm F1.8", exif.lensModel)
            assertEquals("ILCE-7M4", exif.cameraModel)
            assertEquals(6000, exif.pixelWidth)
            assertEquals(4000, exif.pixelHeight)
        }
    }

    @Test
    fun autoIsoUsesTheExposureIndexTagsInsteadOf65535() {
        val data = tiff(emptyList(), listOf(short(0x8827, 65535), long(0x8832, 1600)))
        assertEquals(1600, ExifMetadataParser.parse(ExifTestData.jpeg(data))!!.iso)
        val none = tiff(emptyList(), listOf(short(0x8827, 65535)))
        assertNull(ExifMetadataParser.parse(ExifTestData.jpeg(none))!!.iso)
    }

    @Test
    fun displayTextCoversSlowShuttersAndExposureBias() {
        fun exposure(num: Long, den: Long) =
            ExifMetadataParser.parse(ExifTestData.jpeg(tiff(emptyList(), listOf(rational(0x829A, num, den)))))!!
        assertEquals("1/8000", exposure(1, 8000).exposureTimeText)
        assertEquals("1/3", exposure(10, 30).exposureTimeText)
        assertEquals("0.5s", exposure(5, 10).exposureTimeText)
        assertEquals("2.5s", exposure(5, 2).exposureTimeText)
        assertEquals("30s", exposure(30, 1).exposureTimeText)
        assertNull(exposure(0, 1).exposureTimeSeconds)
        val zero = PhotoExif(exposureBiasEv = 0.0)
        assertEquals("0 EV", zero.exposureBiasText)
        assertEquals("+1.3 EV", PhotoExif(exposureBiasEv = 4.0 / 3).exposureBiasText)
        assertEquals("-0.3 EV", PhotoExif(exposureBiasEv = -1.0 / 3).exposureBiasText)
        assertEquals("f/16", PhotoExif(apertureF = 16.0).apertureText)
        assertEquals("f/1.4", PhotoExif(apertureF = 1.4).apertureText)
    }

    @Test
    fun zeroDenominatorsAndBlankStringsAreUnknownNotErrors() {
        val data = tiff(
            listOf(ascii(0x0110, "   ")),
            listOf(rational(0x829D, 28, 0), rational(0x920A, 0, 1), ascii(0xA434, "")),
        )
        val exif = ExifMetadataParser.parse(ExifTestData.jpeg(data))!!
        assertNull(exif.apertureF)
        assertNull(exif.focalLengthMm)
        assertNull(exif.lensModel)
        assertNull(exif.cameraModel)
    }

    @Test
    fun missingExifFallsBackToTheFrameHeaderDimensions() {
        val exif = ExifMetadataParser.parse(ExifTestData.jpeg(null, 4000, 3000))!!
        assertEquals(4000, exif.pixelWidth)
        assertEquals(3000, exif.pixelHeight)
        assertNull(exif.apertureF)
        // Exif dimensions win when both are present.
        val data = tiff(emptyList(), listOf(long(0xA002, 1920), long(0xA003, 1080)))
        assertEquals(1920, ExifMetadataParser.parse(ExifTestData.jpeg(data, 4000, 3000))!!.pixelWidth)
    }

    @Test
    fun handBuiltFrameHeadersKeepWidthAndHeightApart() {
        // Two JPEG heads written out byte by byte, with no part of the ExifTestData builder: a
        // landscape and a portrait frame, neither of them square.
        val landscape = ExifMetadataParser.parse(
            byteArrayOf(
                // SOI
                0xff.toByte(), 0xd8.toByte(),
                // APP0 "JFIF", 16 bytes long: version 1.01, no unit, 1x1 density, no thumbnail
                0xff.toByte(), 0xe0.toByte(), 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01,
                0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
                // SOF0, 11 bytes long: precision 8; height 0x1180 = 4480; width 0x1A40 = 6720;
                // one component sampling 1x1
                0xff.toByte(), 0xc0.toByte(), 0x00, 0x0b, 0x08, 0x11, 0x80.toByte(), 0x1a, 0x40, 0x01, 0x01, 0x11, 0x00,
                // SOS with nothing after it: the scan would follow, the head ends here
                0xff.toByte(), 0xda.toByte(), 0x00, 0x02,
            )
        )!!
        assertEquals(6720, landscape.pixelWidth, "landscape frame: width is the pair after the height")
        assertEquals(4480, landscape.pixelHeight, "landscape frame: height is the pair right after the precision")
        assertNull(landscape.cameraModel, "landscape frame: no EXIF, only the frame header")

        val portrait = ExifMetadataParser.parse(
            byteArrayOf(
                // SOI
                0xff.toByte(), 0xd8.toByte(),
                // SOF2 (progressive), 11 bytes long: precision 8; height 0x0708 = 1800;
                // width 0x04B0 = 1200; one component sampling 1x1
                0xff.toByte(), 0xc2.toByte(), 0x00, 0x0b, 0x08, 0x07, 0x08, 0x04, 0xb0.toByte(), 0x01, 0x01, 0x11, 0x00,
                // SOS with nothing after it
                0xff.toByte(), 0xda.toByte(), 0x00, 0x02,
            )
        )!!
        assertEquals(1200, portrait.pixelWidth, "portrait frame: width is the pair after the height")
        assertEquals(1800, portrait.pixelHeight, "portrait frame: height is the pair right after the precision")
    }

    // ---- Hand-built EXIF blocks in front of a valid frame that is not square ------------------

    /** SOF0 of a 4200 x 3000 frame: precision 8, height 0x0BB8, width 0x1068; then SOS, nothing after. */
    private val landscapeFrame = byteArrayOf(
        0xff.toByte(), 0xc0.toByte(), 0x00, 0x0b, 0x08, 0x0b, 0xb8.toByte(), 0x10, 0x68, 0x01, 0x01, 0x11, 0x00,
        0xff.toByte(), 0xda.toByte(), 0x00, 0x02,
    )

    /** SOI, one APP1 segment carrying "Exif\0\0" and [tiff] (its length is 8 + the block), the frame, SOS. */
    private fun exifHead(tiff: ByteArray): ByteArray = byteArrayOf(
        0xff.toByte(), 0xd8.toByte(),
        0xff.toByte(), 0xe1.toByte(), ((tiff.size + 8) shr 8).toByte(), (tiff.size + 8).toByte(),
        0x45, 0x78, 0x69, 0x66, 0x00, 0x00,
    ) + tiff + landscapeFrame

    /** The frame dimensions and nothing else: what a frame with no readable EXIF must report. */
    private val frameOnly = PhotoExif(pixelWidth = 4200, pixelHeight = 3000)

    /** Little endian TIFF whose IFD0 holds a Model "ILCE-7M4" and points its Exif sub-directory to 0x7FFFFFFF. */
    private val brokenSubDirectory = byteArrayOf(
        0x49, 0x49, 0x2a, 0x00, 0x08, 0x00, 0x00, 0x00, // "II", magic 42, IFD0 at 8
        0x02, 0x00, // two entries
        0x10, 0x01, 0x02, 0x00, 0x08, 0x00, 0x00, 0x00, 0x26, 0x00, 0x00, 0x00, // 0x0110 Model, ASCII, 8 bytes, at 38
        0x69, 0x87.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00, 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x7f, // 0x8769 = 0x7FFFFFFF
        0x00, 0x00, 0x00, 0x00, // no further IFD
        0x49, 0x4c, 0x43, 0x45, 0x2d, 0x37, 0x4d, 0x34, 0x00, // "ILCE-7M4\0"
    )

    @Test
    fun anUnreadableExifBlockStillReportsTheFrameDimensionsAndNothingElse() {
        val samples = listOf(
            // Byte-order mark "XX": neither "II" nor "MM".
            "unknown byte order" to byteArrayOf(0x58, 0x58, 0x2a, 0x00, 0x08, 0x00, 0x00, 0x00, 0x7f, 0x3c, 0x00, 0x11, 0x22, 0x33),
            // Little endian, but magic 43 instead of 42.
            "wrong magic" to byteArrayOf(0x49, 0x49, 0x2b, 0x00, 0x08, 0x00, 0x00, 0x00, 0x7f, 0x3c, 0x00, 0x11, 0x22, 0x33),
            // IFD0 announced at 0x7FFFFFFF, far outside the block.
            "first directory out of range" to
                byteArrayOf(0x49, 0x49, 0x2a, 0x00, 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x7f, 0x00, 0x11, 0x22, 0x33, 0x44, 0x55),
        )
        for ((name, tiff) in samples) assertEquals(frameOnly, ExifMetadataParser.parse(exifHead(tiff)), name)
        // An APP1 that is not EXIF at all (the XMP namespace, then "<x/>") is skipped like any other segment.
        val xmp = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xe1.toByte(), 0x00, 0x23,
            0x68, 0x74, 0x74, 0x70, 0x3a, 0x2f, 0x2f, 0x6e, 0x73, 0x2e, 0x61, 0x64, 0x6f, 0x62, 0x65, 0x2e, 0x63, 0x6f,
            0x6d, 0x2f, 0x78, 0x61, 0x70, 0x2f, 0x31, 0x2e, 0x30, 0x2f, 0x00,
            0x3c, 0x78, 0x2f, 0x3e,
        ) + landscapeFrame
        assertEquals(frameOnly, ExifMetadataParser.parse(xmp), "APP1 without the EXIF signature")
    }

    @Test
    fun aBrokenExifSubDirectoryKeepsTheEntriesBeforeItAndTheFrameDimensions() {
        // The model sits in IFD0 and is readable; every shooting parameter lives in the
        // sub-directory the pointer cannot reach, so each of them is unknown.
        val exif = assertNotNull(ExifMetadataParser.parse(exifHead(brokenSubDirectory)))
        assertEquals("ILCE-7M4", exif.cameraModel)
        assertEquals(4200, exif.pixelWidth, "width comes from the frame")
        assertEquals(3000, exif.pixelHeight, "height comes from the frame")
        assertNull(exif.apertureF)
        assertNull(exif.exposureTimeSeconds)
        assertNull(exif.iso)
        assertNull(exif.focalLengthMm)
        assertNull(exif.focalLength35mm)
        assertNull(exif.exposureBiasEv)
        assertNull(exif.lensModel)
    }

    @Test
    fun zeroExifDimensionsFallBackToTheFrameAndRealOnesWin() {
        // Little endian TIFF: IFD0 at 8 with one entry, the Exif sub-directory at 32. That directory
        // holds PixelXDimension (0xA002) and PixelYDimension (0xA003) as LONGs; [x] and [y] are their bytes.
        fun dimensions(x: ByteArray, y: ByteArray) = byteArrayOf(
            0x49, 0x49, 0x2a, 0x00, 0x08, 0x00, 0x00, 0x00,
            0x01, 0x00,
            0x69, 0x87.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00, 0x20, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, // no further IFD, then padding up to 32
            0x02, 0x00,
            0x02, 0xa0.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00,
            *x,
            0x03, 0xa0.toByte(), 0x04, 0x00, 0x01, 0x00, 0x00, 0x00,
            *y,
            0x00, 0x00, 0x00, 0x00,
        )
        val zero = byteArrayOf(0, 0, 0, 0)
        val b8_0b = byteArrayOf(0xb8.toByte(), 0x0b, 0x00, 0x00) // 3000
        val h68_10 = byteArrayOf(0x68, 0x10, 0x00, 0x00) // 4200
        assertEquals(frameOnly, ExifMetadataParser.parse(exifHead(dimensions(zero, zero))), "a zero dimension is unknown, the frame answers")
        assertEquals(
            PhotoExif(pixelWidth = 3000, pixelHeight = 4200),
            ExifMetadataParser.parse(exifHead(dimensions(b8_0b, h68_10))),
            "stored dimensions win over the frame, each on its own side",
        )
        assertEquals(
            PhotoExif(pixelWidth = 4200, pixelHeight = 4200),
            ExifMetadataParser.parse(exifHead(dimensions(zero, h68_10))),
            "only the stored side wins",
        )
    }

    @Test
    fun aHeadCutBeforeTheFrameDimensionsFitLosesBothTogether() {
        val head = exifHead(brokenSubDirectory)
        val marker = head.indexOf(0xc0.toByte()) // SOF0; its segment length follows one byte later
        val dimensionsEnd = marker + 1 + 7 // precision, height and width
        assertEquals(
            PhotoExif(cameraModel = "ILCE-7M4", pixelWidth = 4200, pixelHeight = 3000),
            ExifMetadataParser.parse(head.copyOf(dimensionsEnd)),
            "a head ending right after the width still has both dimensions",
        )
        assertEquals(
            PhotoExif(cameraModel = "ILCE-7M4"),
            ExifMetadataParser.parse(head.copyOf(dimensionsEnd - 1)),
            "one byte short of the width: neither dimension is reported",
        )
        assertEquals(
            PhotoExif(cameraModel = "ILCE-7M4"),
            ExifMetadataParser.parse(head.copyOf(marker)),
            "cut right before the frame header: the EXIF that was complete survives",
        )
        assertEquals(PhotoExif.EMPTY, ExifMetadataParser.parse(head.copyOf(12 + 5)), "cut inside the EXIF block")
    }

    @Test
    fun nonJpegDataIsNotMetadata() {
        assertNull(ExifMetadataParser.parse(byteArrayOf()))
        assertNull(ExifMetadataParser.parse(byteArrayOf(1, 2, 3, 4, 5)))
        assertNull(ExifMetadataParser.parse(ByteArray(100)))
    }

    @Test
    fun skipsOtherSegmentsBeforeTheExifSegment() {
        val app0 = byteArrayOf(0xff.toByte(), 0xe0.toByte(), 0, 16) + "JFIF".encodeToByteArray() +
                byteArrayOf(0, 1, 1, 0, 0, 1, 0, 1, 0, 0)
        val data = ExifTestData.jpeg(ExifTestData.sampleExif(), 6000, 4000, app0)
        assertEquals(400, ExifMetadataParser.parse(data)!!.iso)
    }

    @Test
    fun aHeadCutInsideTheValueAreaKeepsEverythingBeforeTheCut() {
        val full = ExifTestData.jpeg(ExifTestData.sampleExif())
        val exif = ExifMetadataParser.parse(full)!!
        // Cut inside the last out-of-line value (the lens name; SOF + scan data are the final 55
        // bytes): every field before it survives.
        val cut = ExifMetadataParser.parse(full.copyOf(full.size - 55 - 5))!!
        assertEquals(exif.iso, cut.iso)
        assertEquals(exif.apertureF, cut.apertureF)
        assertNull(cut.lensModel)
    }

    @Test
    fun hostileOffsetsAndCountsNeverThrowOrIndexOutOfRange() {
        val hostile = listOf(
            // ExifIFD pointer far outside the data.
            tiff(listOf(long(0x8769, 0xffffffffL)), emptyList()),
            tiff(listOf(long(0x8769, 0x7fffffffL)), emptyList()),
            // Value offsets / counts that overflow Int arithmetic.
            tiff(listOf(ExifTestData.Entry(0x0110, 2, 0x7fffffff, ByteArray(4) { 0x7f })), emptyList()),
            tiff(emptyList(), listOf(ExifTestData.Entry(0x829D, 5, 0x7fffffff, ByteArray(4) { -1 }))),
            tiff(emptyList(), listOf(ExifTestData.Entry(0xA434, 2, -1, ByteArray(4) { -1 }))),
        )
        for (data in hostile) {
            val exif = ExifMetadataParser.parse(ExifTestData.jpeg(data))
            assertNotNull(exif)
            assertTrue(exif.apertureF == null && exif.lensModel == null && exif.cameraModel == null)
        }
        // Entry count 0xFFFF in IFD0.
        val bad = tiff(emptyList(), emptyList())
        bad[8] = 0xff.toByte()
        bad[9] = 0xff.toByte()
        assertNotNull(ExifMetadataParser.parse(ExifTestData.jpeg(bad)))
    }

    @Test
    fun randomCorruptionNeverThrows() {
        val random = Random(1234)
        val base = ExifTestData.jpeg(ExifTestData.sampleExif())
        repeat(2000) {
            val data = base.copyOf(random.nextInt(2, base.size + 1))
            repeat(random.nextInt(1, 6)) { data[random.nextInt(data.size)] = random.nextInt(256).toByte() }
            ExifMetadataParser.parse(data)
        }
    }
}
