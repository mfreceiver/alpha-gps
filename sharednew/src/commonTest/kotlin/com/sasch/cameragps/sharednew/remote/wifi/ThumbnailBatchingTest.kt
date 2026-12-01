package com.sasch.cameragps.sharednew.remote.wifi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThumbnailBatchingTest {
    @Test
    fun splitsAPageIntoBatchesOfTheConfiguredSizeInOrder() {
        val settled = mutableSetOf<Int>()
        val batches = mutableListOf<List<Int>>()
        while (true) {
            val batch = nextThumbnailBatch(60, settled, 0)
            if (batch.isEmpty()) break
            batches += batch
            settled += batch
        }
        assertEquals(5, batches.size)
        assertTrue(batches.all { it.size == THUMBNAIL_BATCH_SIZE })
        assertEquals((0 until 60).toList(), batches.flatten())
    }

    @Test
    fun lastBatchIsShorterAndEmptyPageHasNone() {
        assertEquals(listOf(10, 11, 12), nextThumbnailBatch(13, (0 until 10).toSet(), 0, 12))
        assertEquals(emptyList(), nextThumbnailBatch(0, emptySet(), 0))
        assertEquals(emptyList(), nextThumbnailBatch(5, (0 until 5).toSet(), 2))
    }

    @Test
    fun focusStartsTheBatchAtTheVisibleAreaThenWrapsAround() {
        assertEquals(listOf(40, 41, 42), nextThumbnailBatch(60, emptySet(), 40, 3))
        assertEquals(listOf(58, 59, 0, 1), nextThumbnailBatch(60, setOf(), 58, 4))
        assertEquals(listOf(41, 42, 43), nextThumbnailBatch(60, setOf(40), 40, 3))
    }

    @Test
    fun outOfRangeFocusIsClamped() {
        assertEquals(listOf(4, 0), nextThumbnailBatch(5, setOf(1, 2, 3), 99, 2))
        assertEquals(listOf(0, 1), nextThumbnailBatch(5, emptySet(), -3, 2))
    }

    @Test
    fun demandedBatchServesVisibleFirstThenMarginAndNeverAnythingElse() {
        assertEquals(
            listOf(3, 4, 5, 6, 7), demandedThumbnailBatch(listOf(5, 3, 4), listOf(6, 7, 2), setOf(2))
        )
        assertEquals(listOf(5, 6), demandedThumbnailBatch(listOf(5), listOf(6, 5, 6), emptySet()))
        assertEquals(emptyList(), demandedThumbnailBatch(emptyList(), emptyList(), emptySet()))
        assertEquals(emptyList(), demandedThumbnailBatch(listOf(1), listOf(2), setOf(1, 2)))
    }

    @Test
    fun demandedBatchIsCappedAndVisibleWinsTheCap() {
        val visible = (0 until 8).toList()
        val margin = (8 until 40).toList()
        assertEquals((0 until THUMBNAIL_BATCH_SIZE).toList(), demandedThumbnailBatch(visible, margin, emptySet()))
        assertEquals(listOf(0, 1), demandedThumbnailBatch(visible, margin, emptySet(), batchSize = 2))
    }

    @Test
    fun windowAddsRowsAfterThenBeforeAndStaysInsideThePage() {
        // 4 columns, rows 2..3 visible (indices 8..15) of a 40-capture page, 2 margin rows.
        val window = thumbnailWindow((8..15).toList(), columns = 4, count = 40)
        assertEquals((8..15).toList(), window.visible)
        assertEquals((16..23).toList() + (7 downTo 0).toList(), window.margin)
        val end = thumbnailWindow((36..39).toList(), columns = 4, count = 40)
        assertEquals((35 downTo 28).toList(), end.margin)
    }

    @Test
    fun windowIgnoresOutOfPageIndicesAndEmptyViewports() {
        assertEquals(ThumbnailWindow(emptyList(), emptyList()), thumbnailWindow(emptyList(), 4, 40))
        assertEquals(ThumbnailWindow(emptyList(), emptyList()), thumbnailWindow(listOf(-1, 99), 4, 40))
        assertEquals(ThumbnailWindow(emptyList(), emptyList()), thumbnailWindow(listOf(1), 0, 40))
        assertEquals(listOf(0, 1), thumbnailWindow(listOf(-1, 0, 1, 1), 4, 2).visible)
    }

    @Test
    fun coversAndGridShareBytesAndVisibleEntriesOutrankPrefetch() {
        val grid = mapOf(1L to 3L, 2L to 4L, 3L to 3L)
        val covers = mapOf(7L to 2L, 8L to 2L)
        val (keptGrid, keptCovers) = cacheThumbnail(
            grid, covers, 4L, 5L, setOf(2L, 4L), setOf(3L), { it }, limit = 10L,
        )
        assertEquals(mapOf(2L to 4L, 4L to 5L), keptGrid)
        assertTrue(keptCovers.isEmpty())
    }

    @Test
    fun oversizedBitmapDoesNotEmptyTheCacheAndVisibleDemandCannotExceedBudget() {
        val covers = mapOf(1L to 4L)
        assertEquals(covers to emptyMap<Long, Long>(), cacheThumbnail(
            covers, emptyMap(), 2L, 6L, setOf(1L, 2L), emptySet(), { it }, limit = 5L,
        ))
        assertEquals(mapOf(2L to 5L) to emptyMap<Long, Long>(), cacheThumbnail(
            covers, emptyMap(), 2L, 5L, setOf(1L, 2L), emptySet(), { it }, limit = 5L,
        ))
    }
}
