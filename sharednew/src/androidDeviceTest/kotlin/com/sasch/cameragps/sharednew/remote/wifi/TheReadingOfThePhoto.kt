package com.sasch.cameragps.sharednew.remote.wifi

import java.util.Locale
import kotlin.test.fail

/**
 * The first tile of the grid at which a transfer is cancelled: away from the first questions of the decoder,
 * which come close upon one another while the photo is opened.
 */
internal const val FIRST_TILE_TO_CANCEL_AT = 3

/**
 * How many tiles at the most a decoder that is asked reads on after the question at which the transfer stands
 * cancelled: the round asked for when the answer is already "cancelled" is decoded all the same.
 */
internal const val TILES_READ_ON_AFTER_A_CANCEL = 2

/**
 * How many looks made after a cancellation are kept at the most. A decoder that is not asked, and so reads on
 * to the end of the photo, is looked at some hundreds of times, one that stops short a dozen times; a watcher
 * that has to keep more than this has been looking for far longer than any decoding of these photos takes.
 */
internal const val THE_MOST_LOOKS_KEPT = 4096

/** When the watcher of a transfer cancels it. */
internal enum class Policy {
    /** While the decoder is at a tile of the photo, well away from both ends of the grid. */
    IN_THE_WINDOW,

    /** Once the decoder has read the photo to its end by reading, and is still at work in it. */
    AT_THE_END,

    /** Never. */
    NEVER;

    /**
     * Whether a transfer is cancelled at a look. [tile] is the tile whose data the decoder had read last,
     * counted from 1; `null` when the reading stands nowhere in the data of a tile. [readToTheEnd] is whether
     * the decoder has by now been seen to read the photo to its end by reading, as [TheReadingOfThePhoto]
     * tells it.
     */
    fun cancelsAt(tile: Int?, readToTheEnd: Boolean): Boolean = when (this) {
        IN_THE_WINDOW -> readToTheEnd || (tile != null && tile >= FIRST_TILE_TO_CANCEL_AT)
        AT_THE_END -> readToTheEnd
        NEVER -> false
    }
}

/**
 * The start and finish of one fdinfo query, and the offset it reported. The kernel answered at some
 * point in that interval. [position] is `null` if the file was closed or its descriptor was reused.
 */
internal class Look(val startedAt: Long, val finishedAt: Long, val position: Long?)

internal inline fun measureLook(nanoTime: () -> Long = System::nanoTime, readPosition: () -> Long?): Look {
    val startedAt = nanoTime()
    val position = readPosition()
    return Look(startedAt, nanoTime(), position)
}

/** The observation that prompted the watcher to call cancel(). */
internal class Decision(
    /** The tile whose data the decoder had read last at that look; `null` when the reading stood elsewhere. */
    val tile: Int?,
    /** Where the reading stood at that look. */
    val position: Long,
    /** Where the reading stood at the look before it; `null` when the cancelling look was the first. */
    val positionOfTheLookBefore: Long?,
    /** When the fdinfo query finished, before EOF confirmation and the cancellation call. */
    val observedAt: Long,
)

/**
 * What the watcher of a transfer came to know of how far the decoder has read the photo, made of the answers
 * of the kernel and of the clock alone. Nothing is asked of the kernel here, and no transfer is cancelled
 * save through [cancel]: a test may feed it looks of its own making and see what it makes of them. Every look
 * is handed in as it comes, through [look]. While the watcher runs, this is the watcher thread's alone.
 *
 * Where the kernel says the reading stands is the offset of the photo the decoder has open. The reader moves
 * it with every seek and with every read, and a read moves it by whole pages of the runtime's making, 4 KiB
 * here; it does not say what the decoder has decoded. With 64 KiB of nothing between the data of two tiles
 * the offset tells which tile's data was read last, or that none was. [PaddedGrid] is made for that, and the
 * reference decode of the photo with gaps holds in every run that it holds.
 *
 * EOF confirms the end only when the previous query saw the final tile and [canConfirmEnd] still
 * identifies the decode phase. Opening the file seeks to EOF to measure its length. A jump from an
 * earlier tile to EOF leaves the final tile unobserved, even if the decode eventually succeeds.
 *
 * From the first look after `cancel()` returned on, every look is kept, with its time and its place, up to
 * [THE_MOST_LOOKS_KEPT] of them. The query that finds the photo closed also bounds the last possible gap.
 * Past the sample cap the maximum confirmed tile or EOF offset still records evidence of an overrun,
 * but [Watching.cutOff] prevents the retained prefix from proving a timely stop.
 */
internal class TheReadingOfThePhoto(
    private val photo: PaddedGrid,
    private val policy: Policy,
    private val canConfirmEnd: () -> Boolean = { true },
    private val cancel: () -> Unit,
) {
    /** Where the decoder was first seen reading; `null` when it was never seen. */
    var firstSeenAt: Long? = null
        private set

    /** How many times the decoder was seen. */
    var sightings = 0
        private set

    /** The furthest confirmed reading position, excluding unconfirmed EOF offsets. */
    var furthest = 0L
        private set

    /** Whether the decoder was seen to have read the photo to its end by reading; the class says what that is. */
    var sawTheEnd = false
        private set

    /** Where the reading stood at the look before the one that found it at the end of the file; `null` until then. */
    var cameToTheEndFrom: Long? = null
        private set

    /** The previous position at the latest EOF whose origin or decode phase could not be confirmed. */
    private var unconfirmedEndFrom: Long? = null

    /** Whether a look found the kernel saying nothing of the photo; the photo is not looked at after that. */
    var sawItClose = false
        private set

    /** The observation that prompted the watcher to call cancel(); `null` when it did not. */
    var decision: Decision? = null
        private set

    private var whereTheLookBeforeFoundIt: Long? = null
    private var atConfirmedEnd = false
    private var watchedFor = 0L
    private var seenAtLast = 0L
    private val looks = ArrayList<Look>()
    private var cutOff = false
    private var furthestAfterTheCancel: Long? = null
    private var sawUnconfirmedEndAfterTheCancel = false

    /**
     * Hands in a completed fdinfo query. Returns whether the watcher is to go on looking: `false` once the photo
     * is found closed, for it is not looked for again. When [policy] cancels the transfer at a look, [cancel] is
     * called before this returns, and the look handed in after it is the first of the kept ones.
     */
    fun look(look: Look): Boolean {
        val position = look.position
        if (sawItClose) return false
        if (position == null) {
            // Kept like any other look, from when the keeping has begun: before the first look after the
            // cancellation nothing was kept, and nothing is kept of it.
            if (looks.isNotEmpty()) keep(look)
            sawItClose = true
            return false
        }
        val ofTheLookBefore = whereTheLookBeforeFoundIt
        if (sightings == 0) firstSeenAt = position else watchedFor += look.finishedAt - seenAtLast
        seenAtLast = look.finishedAt
        sightings += 1
        val tile = photo.tileBeingRead(position)
        if (position != photo.endOfTheFile) {
            atConfirmedEnd = false
        } else if (ofTheLookBefore != photo.endOfTheFile) {
            val previousTile = ofTheLookBefore?.let(photo::tileBeingRead)
            atConfirmedEnd = previousTile == photo.tileCount && canConfirmEnd()
            if (atConfirmedEnd) {
                if (!sawTheEnd) cameToTheEndFrom = ofTheLookBefore
                sawTheEnd = true
            } else if (previousTile != null) {
                unconfirmedEndFrom = ofTheLookBefore
            }
        }
        if (position < photo.endOfTheFile || atConfirmedEnd) furthest = maxOf(furthest, position)
        whereTheLookBeforeFoundIt = position
        if (decision != null) {
            if (tile != null || atConfirmedEnd) {
                furthestAfterTheCancel = maxOf(furthestAfterTheCancel ?: position, position)
            } else if (position == photo.endOfTheFile) {
                sawUnconfirmedEndAfterTheCancel = true
            }
            keep(look)
            return true
        }
        if (!policy.cancelsAt(tile, sawTheEnd)) return true
        decision = Decision(tile, position, ofTheLookBefore, look.finishedAt)
        cancel()
        return true
    }

    /** What was seen, as it stands; whole only once the watcher has come to its end. */
    fun watching(trouble: String?): Watching = Watching(
        firstSeenAt,
        sightings,
        furthest,
        sawTheEnd,
        cameToTheEndFrom,
        unconfirmedEndFrom,
        sawItClose,
        decision,
        looks.toList(),
        furthestAfterTheCancel,
        sawUnconfirmedEndAfterTheCancel,
        cutOff,
        if (sightings > 1) watchedFor / (sightings - 1) else 0L,
        trouble,
    )

    private fun keep(look: Look) {
        if (looks.size == THE_MOST_LOOKS_KEPT) cutOff = true else looks += look
    }
}

/** What the watcher saw of the decoder reading the photo. */
internal class Watching(
    /** Where the decoder was first seen reading; `null` when it was never seen. */
    val firstSeenAt: Long?,
    /** How many times the decoder was seen. */
    val sightings: Int,
    /** The furthest confirmed reading position, excluding unconfirmed EOF offsets. */
    val furthest: Long,
    /** Whether the decoder was seen to have read the photo to its end by reading; [TheReadingOfThePhoto] says what that is. */
    val sawTheEnd: Boolean,
    /** Where the reading stood at the look before the one that found it at the end of the file; `null` until then. */
    val cameToTheEndFrom: Long?,
    /** The position before an EOF whose origin or decode phase could not be confirmed. */
    val unconfirmedEndFrom: Long?,
    /** Whether a look found the photo closed. */
    val sawItClose: Boolean,
    /** The observation that prompted the watcher to call cancel(); `null` when it did not. */
    val decision: Decision?,
    /**
     * Every look from the first one after the cancellation returned on, in their order, up to
     * [THE_MOST_LOOKS_KEPT]. The last may be the look that found the photo closed and holds no position
     * then; every look before it found the photo open. Empty when the watcher made no look at the open photo
     * after the cancellation returned.
     */
    val looks: List<Look>,
    /** Greatest tile or confirmed EOF offset after cancellation returned, even beyond the timed sample cap. */
    val furthestAfterTheCancel: Long?,
    /** Whether a post-cancel EOF could have come from a length seek rather than a read. */
    val sawUnconfirmedEndAfterTheCancel: Boolean,
    /** Whether more looks came after the cancellation than are kept. */
    val cutOff: Boolean,
    /** The mean time between two sightings of the reading, in nanoseconds; 0 when it was seen once or never. */
    val meanTimeBetweenTwoSightings: Long,
    /** Why the kernel could not be asked, in its own words; `null` when it could be asked every time. */
    val trouble: String?,
) {
    /** Where the reading stood at the first look after the cancellation returned; `null` when there was no such look at the open photo. */
    val positionOnceTheCancelReturned: Long? = looks.firstOrNull()?.position

    /**
     * The longest possible gap between consecutive post-cancel observations, in nanoseconds. Each gap
     * runs from the previous query's start to the next query's finish, including the query that reports
     * closure. The previous answer could have arrived before the watcher recorded it. Zero for fewer
     * than two queries.
     */
    val longestPauseAfterTheCancel: Long =
        looks.zipWithNext().maxOfOrNull { (before, after) -> after.finishedAt - before.startedAt } ?: 0L

    /** The last kept look that found the photo open; `null` when none did. */
    val lastLookAtTheOpenPhoto: Look? = looks.lastOrNull { it.position != null }

    /**
     * Upper bound on the gap from the last open-file observation to closure, in nanoseconds. Null if
     * those observations were not both recorded after cancellation.
     */
    val fromTheLastLookToTheClose: Long? =
        lastLookAtTheOpenPhoto?.let { last -> looks.last().takeIf { it.position == null }?.let { it.finishedAt - last.startedAt } }
}

/** Whether what the watcher saw of an attempt tells how far the decoder read on once the transfer was cancelled. */
internal sealed interface Verdict {
    /**
     * It tells: the decoder was at [tileWhenTheCancelReturned], counted from 1, once the cancellation was
     * through, and the watcher was with it from there to the closing of the photo.
     */
    class Judged(val tileWhenTheCancelReturned: Int) : Verdict

    /** It does not tell, for [why], in words for the log and for failures. */
    class NotJudged(val why: String) : Verdict
}

/**
 * Whether what the watcher saw of an attempt tells how far the decoder read on once the transfer was
 * cancelled, from [reading] alone.
 *
 * It tells only when the watcher was with the decoder all the way. The decoder was at a tile well away from
 * the end of the photo once the cancellation was through, read at the first look after `cancel()` returned.
 * The watcher saw the decoder close the photo. And from that first look to that close it went without a look
 * at the open photo for less than [shortestRound] at the longest, the last such look to the one that found
 * the photo closed included: a decoder reads the data of a tile in every round, so in a pause of a round or
 * longer one tile may have been read unseen, and a decoder that is not asked may have read on to the end of
 * the photo and closed it.
 *
 * [shortestRound] is the shortest time between two questions of the decoder in a reference decode made with a
 * hook, and the attempts are made without one. So this tells a watcher that kept up from one that was held off
 * for the decoding of a tile only as far as a round with the hook is no shorter than one without it, and as
 * far as the shortest time sampled is the shortest there is. The hook does no more than note the time of a
 * question, so its rounds are the longer, and the boundary leaves a tile to spare.
 */
internal fun judge(reading: Watching, photo: PaddedGrid, shortestRound: Long): Verdict {
    val decision = reading.decision
        ?: return Verdict.NotJudged(
            "the watcher did not cancel the transfer: " + (
                reading.firstSeenAt?.let { "it first saw the decoder at ${photo.placeOf(it)}" }
                    ?: "it never saw the decoder"
                ),
        )
    val through = reading.positionOnceTheCancelReturned
        ?: return Verdict.NotJudged(
            if (reading.sawItClose) "the photo was closed by the time the cancellation was through"
            else "the watcher made no look at the open photo after the cancellation returned",
        )
    val tile = photo.tileBeingRead(through)
        ?: return Verdict.NotJudged("the decoder was at ${photo.placeOf(through)} by the time the cancellation was through")
    if (tile + TILES_READ_ON_AFTER_A_CANCEL + 1 > photo.tileCount) {
        return Verdict.NotJudged(
            "the decoder was at tile $tile of ${photo.tileCount} by the time the cancellation was through, " +
                "too near the end to tell reading on from finishing",
        )
    }
    if (!reading.sawItClose) return Verdict.NotJudged("the watcher did not see the decoder close the photo")
    if (reading.cutOff) {
        return Verdict.NotJudged(
            "the watcher kept $THE_MOST_LOOKS_KEPT looks after the cancellation and no more; whether it lost " +
                "sight of the decoder cannot be told",
        )
    }
    if (reading.sawUnconfirmedEndAfterTheCancel) {
        return Verdict.NotJudged("an unconfirmed EOF interrupted the post-cancel readings")
    }
    if (reading.longestPauseAfterTheCancel >= shortestRound) {
        return Verdict.NotJudged(
            "the possible gap between post-cancel observations was ${millis(reading.longestPauseAfterTheCancel)} ms, " +
                "at least as long as a round (${millis(shortestRound)} ms)",
        )
    }
    return Verdict.Judged(tile)
}

/**
 * Rejects a confirmed tile or EOF offset beyond the allowed boundary, independently of the timing verdict. The first
 * post-cancel query must place the decoder in a tile with a boundary still ahead. An observed overrun
 * is evidence even when missing samples prevent the attempt from proving a timely stop.
 */
private fun assertNoObservedOverrun(reading: Watching, photo: PaddedGrid, line: String) {
    val through = reading.positionOnceTheCancelReturned ?: return
    val tile = photo.tileBeingRead(through) ?: return
    val upTo = tile + TILES_READ_ON_AFTER_A_CANCEL + 1
    if (upTo > photo.tileCount) return
    val furthest = checkNotNull(reading.furthestAfterTheCancel)
    if (furthest < photo.dataOfTileBeginsAt(upTo)) return
    val cancelledAt = reading.decision?.let { "the look that prompted cancel() found the decoder at ${photo.placeOf(it.position)}" }
    val lastLook = reading.lastLookAtTheOpenPhoto?.let { last ->
        "the last retained open-file observation was at ${photo.placeOf(checkNotNull(last.position))}" +
            (reading.fromTheLastLookToTheClose?.let { ", up to ${millis(it)} ms before the observed close" } ?: "")
    }
    fail(
        "The decoder read on to ${photo.placeOf(furthest)} after cancellation returned at " +
            "${photo.placeOf(through)}: expected it to stop short of tile $upTo; $cancelledAt; $lastLook; $line",
    )
}

internal fun judgeAndCheckForOverrun(reading: Watching, photo: PaddedGrid, shortestRound: Long, line: String): Verdict {
    val verdict = judge(reading, photo, shortestRound)
    assertNoObservedOverrun(reading, photo, "$line; ${verdict.described()}")
    return verdict
}

/** Whether the attempt could be judged, for the log. */
internal fun Verdict.described(): String = when (this) {
    is Verdict.Judged -> "judged: the decoder was at tile $tileWhenTheCancelReturned once the cancellation was through"
    is Verdict.NotJudged -> "not judged: $why"
}

/** A number of nanoseconds as milliseconds with three decimals, for the log and for failures. */
internal fun millis(nanoseconds: Long): String = String.format(Locale.ROOT, "%.3f", nanoseconds / 1e6)
