package com.sasch.cameragps.sharednew.remote.wifi

import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * A photo for the tests of the conversion on the device: a grid of one tile, repeated, with a gap of nothing
 * between the data of the tiles. It is made in the test itself, out of the tile of [HeifTestFixtures.grid].
 *
 * The decoder reads the data of a tile from the file when it decodes that tile, one tile at a time, in the
 * order of the grid. With a gap between the data of the tiles, the place in the file the decoder reads from
 * tells which tile it is at: how far it has read lies beyond the data of a tile from the moment that tile is
 * decoded on. [of] wants a gap that is a good deal longer than anything the decoder reads at a time, so that
 * this holds whatever the runtime buffers.
 *
 * The tile is 128 by 64 pixels of a plain red frame, so the photo is `tilesAcross * 128` wide and
 * `tilesDown * 64` high. Nothing in the photo is big: the file is a little more than the gaps in it.
 */
internal class PaddedGrid private constructor(
    /** The photo, as a file holds it. */
    val bytes: ByteArray,
    /** Where the data of each tile begins in [bytes], from the first tile of the grid on. */
    private val dataBeginsAt: LongArray,
    /** How many tiles the grid has in a row. */
    private val tilesAcross: Int,
) {
    /** How many tiles the grid has. */
    val tileCount: Int get() = dataBeginsAt.size

    /** How wide and how high the photo is, in pixels. */
    val width: Int get() = tilesAcross * TILE_WIDTH
    val height: Int get() = tileCount / tilesAcross * TILE_HEIGHT

    /** The pixel in the middle of the tile with this number, counted from 1 like [tileBeingRead]. */
    fun middleOfTile(tile: Int): Pair<Int, Int> = (
        ((tile - 1) % tilesAcross) * TILE_WIDTH + TILE_WIDTH / 2
        ) to (((tile - 1) / tilesAcross) * TILE_HEIGHT + TILE_HEIGHT / 2)

    /**
     * The length of the file of the photo. The decoder has read the data of every tile once it reads up to here
     * by reading; the reader seeks up to here once before that, at the opening of the photo, to take the length
     * of the file.
     */
    val endOfTheFile: Long get() = bytes.size.toLong()

    /**
     * The tile whose data the decoder has read last when the kernel says it reads the file at [position]: its
     * number in the grid, counted from 1. `null` when it has not come to the data of a tile, and when it has
     * read the file to its end.
     */
    fun tileBeingRead(position: Long): Int? {
        if (position < dataBeginsAt.first() || position >= endOfTheFile) return null
        return dataBeginsAt.count { it <= position }
    }

    /** Where in the file the data of the tile with this number begins, counted from 1 like [tileBeingRead]. */
    fun dataOfTileBeginsAt(tile: Int): Long = dataBeginsAt[tile - 1]

    /**
     * Where in the photo a place in its file is, for the log and for failures: into the data of which tile,
     * before the data of any, or at the end of the file.
     */
    fun placeOf(position: Long): String {
        val tile = tileBeingRead(position)
        return when {
            position >= endOfTheFile -> "the end of the file (byte $endOfTheFile)"
            tile == null -> "byte $position, before the data of any tile"
            else -> "byte $position, into the data of tile $tile of $tileCount"
        }
    }

    companion object {
        /** The tile of the sample, in pixels. */
        private const val TILE_WIDTH = 128
        private const val TILE_HEIGHT = 64

        /** The most that is made of one photo: the file is about as long as its gaps together. */
        private const val THE_MOST_TO_MAKE_OF_ONE = 64L * 1024 * 1024

        /**
         * Makes a photo of `tilesAcross * tilesDown` tiles, with `gap` bytes of nothing between the data of
         * two tiles. This runs in the test process and makes a file of about `tiles * gap` bytes.
         */
        fun of(tilesAcross: Int, tilesDown: Int, gap: Int): PaddedGrid {
            require(tilesAcross >= 1 && tilesDown >= 1 && gap >= 0) { "$tilesAcross by $tilesDown tiles, gap $gap" }
            val tiles = tilesAcross * tilesDown
            require(tiles.toLong() * max(gap, 1) <= THE_MOST_TO_MAKE_OF_ONE) {
                "$tiles tiles with a gap of $gap bytes make too long a file"
            }

            val sample = HeifTestFixtures.grid
            val top = boxesOf(sample, 0, sample.size).associateBy { it.type }
            /** The boxes a box holds, whole and in their order, by their type. */
            fun boxesInside(of: Box, whatItHolds: (Box) -> ByteArray): Map<String, Box> =
                whatItHolds(of).let { boxesOf(it, 0, it.size).associateByTo(linkedMapOf()) { box -> box.type } }
            val meta = boxesInside(top.getValue("meta")) { it.content }
            val ofTheProperties = boxesInside(meta.getValue("iprp")) { it.body }
            // Every property in its order: two of them are of one type, a size, so they are told apart
            // by where they stand and not by their type.
            val ipco = ofTheProperties.getValue("ipco")
            val properties = boxesOf(ipco.body, 0, ipco.body.size)
            val coding = properties.single { it.type == "hvcC" }
            // The grid of the sample and its tiles each have a size of their own: the one of a tile is the one
            // the sample associates with the item of its first tile.
            val sizeOfTheTile = sizeOfTheTileIn(ofTheProperties.getValue("ipma"), properties)
            val tile = dataOfTheTileIn(meta.getValue("iloc"), sample)
            val pixelsOfTheTile = number(sizeOfTheTile.content, 0, 4) to number(sizeOfTheTile.content, 4, 4)
            require(pixelsOfTheTile == TILE_WIDTH.toLong() to TILE_HEIGHT.toLong()) {
                "The tile of the sample is ${pixelsOfTheTile.first} by ${pixelsOfTheTile.second} pixels"
            }

            val width = tilesAcross * TILE_WIDTH
            val height = tilesDown * TILE_HEIGHT
            val sizeOfTheGrid = fullBox("ispe", 0, 0) {
                number(width.toLong(), 4)
                number(height.toLong(), 4)
            }
            val newProperties = box("ipco") {
                bytes(coding.whole)
                bytes(sizeOfTheTile.whole)
                bytes(sizeOfTheGrid)
            }
            // The associations of the properties: one byte per association, the essential bit and then seven
            // bits of the property, counted from one. The grid has the third property, its size; every tile has
            // the first two, the coding and the size of a tile.
            val associations = fullBox("ipma", 0, 0) {
                number((tiles + 1).toLong(), 4)
                number(1, 2)
                number(1, 1)
                number(3, 1)
                for (item in 2..tiles + 1) {
                    number(item.toLong(), 2)
                    number(2, 1)
                    number(0x81, 1)
                    number(2, 1)
                }
            }
            fun item(ofTheItem: Int, type: String, name: String = "") = fullBox("infe", 2, 0) {
                number(ofTheItem.toLong(), 2)
                number(0, 2)
                text(type)
                text(name)
                number(0, 1)
            }
            val descriptions = fullBox("iinf", 0, 0) {
                number((tiles + 1).toLong(), 2)
                bytes(item(1, "grid"))
                for (ofTheTile in 2..tiles + 1) bytes(item(ofTheTile, "hvc1", "red"))
            }
            val references = fullBox("iref", 0, 0) {
                bytes(
                    box("dimg") {
                        number(1, 2)
                        number(tiles.toLong(), 2)
                        for (ofTheTile in 2..tiles + 1) number(ofTheTile.toLong(), 2)
                    },
                )
            }
            val primary = fullBox("pitm", 0, 0) { number(1, 2) }
            val newPropertiesWithAssociations = box("iprp") {
                bytes(newProperties)
                bytes(associations)
            }

            /** Where the data of the grid and of every tile lies: where it begins, and how long it is. */
            fun places(data: List<Pair<Int, Int>>) = fullBox("iloc", 0, 0) {
                number(0x44, 1)
                number(0, 1)
                number((tiles + 1).toLong(), 2)
                data.forEachIndexed { item, (begins, length) ->
                    number((item + 1).toLong(), 2)
                    number(0, 2)
                    number(1, 2)
                    number(begins.toLong(), 4)
                    number(length.toLong(), 4)
                }
            }

            // Where the data of the tiles lies depends on the length of the meta box, and that does not depend
            // on these places: so the meta box is made twice, the first time with places to no purpose.
            val lengthOfTheGrid = 8
            val file = top.getValue("ftyp").whole
            val handler = meta.getValue("hdlr").whole
            var data = listOf(0 to lengthOfTheGrid) + List(tiles) { 0 to tile.size }
            var metaBox = ByteArray(0)
            var begins = LongArray(tiles)
            repeat(2) {
                metaBox = fullBox("meta", 0, 0) {
                    bytes(handler)
                    bytes(primary)
                    bytes(places(data))
                    bytes(descriptions)
                    bytes(references)
                    bytes(newPropertiesWithAssociations)
                }
                val firstTile = (file.size + metaBox.size + 8 + lengthOfTheGrid).toLong()
                begins = LongArray(tiles) { firstTile + it * (tile.size + gap) }
                data = listOf(file.size + metaBox.size + 8 to lengthOfTheGrid) +
                    begins.map { it.toInt() to tile.size }
            }
            // As the decoder reads a grid: its version, its flags, the rows less one, the columns less one, and
            // then the width and the height.
            val theGrid = content {
                number(0, 1)
                number(0, 1)
                number((tilesDown - 1).toLong(), 1)
                number((tilesAcross - 1).toLong(), 1)
                number(width.toLong(), 2)
                number(height.toLong(), 2)
            }
            check(theGrid.size == lengthOfTheGrid)
            val whole = Writing()
                .bytes(file)
                .bytes(metaBox)
                .number(8L + theGrid.size + tiles * tile.size + (tiles - 1) * gap, 4)
                .text("mdat")
                .bytes(theGrid)
            val nothing = ByteArray(gap)
            // `place` counts the tiles from the first one on up to the last, one more in every round.
            for (place in 0 until tiles) {
                check(whole.size().toLong() == begins[place]) {
                    "Tile ${place + 1} lies at ${whole.size()}, not at ${begins[place]}"
                }
                whole.bytes(tile)
                if (place < tiles - 1) whole.bytes(nothing)
            }
            check(whole.size().toLong() == begins.last() + tile.size) {
                "The photo is ${whole.size()} bytes long, not ${begins.last() + tile.size}"
            }
            return PaddedGrid(whole.toByteArray(), begins, tilesAcross)
        }

        /**
         * The box that says how wide and how high a tile of the sample is: the size among the properties the
         * sample associates with the item of its first tile.
         */
        private fun sizeOfTheTileIn(associations: Box, properties: List<Box>): Box {
            val body = associations.body
            require(number(body, 0, 4) == 0L) {
                "The associations of the sample have a version or flags not looked for"
            }
            var at = 4
            val entries = number(body, at, 4).toInt()
            at += 4
            repeat(entries) {
                val item = number(body, at, 2)
                at += 2
                val count = body[at].toInt() and 0xff
                at += 1
                val ofThisItem = body.copyOfRange(at, at + count)
                at += count
                if (item == 2L) {
                    ofThisItem.forEach { association ->
                        val property = properties[(association.toInt() and 0x7f) - 1]
                        if (property.type == "ispe") return property
                    }
                }
            }
            throw IllegalArgumentException("The sample does not say what size the tiles of its grid have")
        }

        /** The data of the first tile of the sample's grid: the item after the grid, which is the second. */
        private fun dataOfTheTileIn(places: Box, sample: ByteArray): ByteArray {
            val body = places.body
            require(number(body, 0, 4) == 0L && body[4] == 0x44.toByte() && body[5] == 0.toByte()) {
                "The places of the data in the sample are laid out in a way not looked for"
            }
            val items = number(body, 6, 2).toInt()
            var at = 8
            repeat(items) {
                val item = number(body, at, 2)
                at += 2
                at += 2
                val extents = number(body, at, 2).toInt()
                at += 2
                repeat(extents) {
                    val begins = number(body, at, 4)
                    at += 4
                    val length = number(body, at, 4)
                    at += 4
                    if (item == 2L) {
                        require(begins + length <= sample.size) { "The data of the tile lies beyond the sample" }
                        return sample.copyOfRange(begins.toInt(), (begins + length).toInt())
                    }
                }
            }
            throw IllegalArgumentException(
                "The sample does not say where the data of the first tile of its grid lies",
            )
        }

        /**
         * Every box between two places in a file, whole with its header. A box is as long as its first four
         * bytes say and that is never less than its header, so every round of the loop moves on by at least
         * eight bytes, up to `to` at the latest.
         */
        private fun boxesOf(data: ByteArray, from: Int, to: Int): List<Box> {
            val found = ArrayList<Box>()
            var at = from
            while (at + 8 <= to) {
                val length = number(data, at, 4)
                require(length in 8..(to - at).toLong()) {
                    "A box of $length bytes at $at, where ${to - at} bytes are left"
                }
                found += Box(data.copyOfRange(at, at + length.toInt()))
                at += length.toInt()
            }
            return found
        }

        /** A number of up to eight bytes, the most significant byte first. */
        private fun number(data: ByteArray, at: Int, bytes: Int): Long {
            var value = 0L
            for (place in 0 until bytes) value = value shl 8 or (data[at + place].toLong() and 0xff)
            return value
        }

        private fun box(type: String, build: Writing.() -> Unit): ByteArray {
            val whatItHolds = content(build)
            return Writing().number(8L + whatItHolds.size, 4).text(type).bytes(whatItHolds).toByteArray()
        }

        private fun fullBox(type: String, version: Int, flags: Int, build: Writing.() -> Unit): ByteArray {
            val whatItHolds = content {
                number(version.toLong(), 1)
                number(flags.toLong(), 3)
                bytes(content(build))
            }
            return Writing().number(8L + whatItHolds.size, 4).text(type).bytes(whatItHolds).toByteArray()
        }

        /** What a box holds, put together by `build`. */
        private fun content(build: Writing.() -> Unit): ByteArray = Writing().apply(build).toByteArray()
    }
}

/** A box of a file, as it lies there: four bytes with its length, four with its type, and then what it holds. */
private class Box(val whole: ByteArray) {
    val type: String get() = String(whole, 4, 4, Charsets.ISO_8859_1)

    /** What the box holds beyond its header; of a full box, its version and flags come first. */
    val body: ByteArray get() = whole.copyOfRange(8, whole.size)

    /** What a full box holds beyond its version and flags. */
    val content: ByteArray get() = whole.copyOfRange(12, whole.size)
}

/** To put a box together byte by byte. */
private class Writing : ByteArrayOutputStream() {
    fun number(value: Long, bytes: Int): Writing {
        for (place in bytes - 1 downTo 0) write((value ushr (place * 8)).toInt())
        return this
    }

    fun bytes(values: ByteArray): Writing {
        write(values, 0, values.size)
        return this
    }

    fun text(value: String): Writing = bytes(value.toByteArray(Charsets.ISO_8859_1))
}
