package com.sasch.cameragps.sharednew.remote.wifi

import com.diamondedge.logging.logging
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal enum class LiveViewTrigger { Initial, RetryButton, CatalogClosed }

@OptIn(ExperimentalAtomicApi::class)
private val liveViewSequence = AtomicLong(0)

@OptIn(ExperimentalAtomicApi::class)
internal class WifiLiveViewDiagnostics(attempt: Int, val trigger: LiveViewTrigger) {
    private val log = logging("WifiLiveViewDiagnostics")
    private val prefix = "Wi-Fi live view attempt=$attempt stream=${liveViewSequence.addAndFetch(1)}"
    private val started = TimeSource.Monotonic.markNow()
    private var lastFrame: TimeMark? = null

    init {
        event("start trigger=$trigger")
    }

    fun event(message: String) {
        log.i { "$prefix elapsedMs=${started.elapsedNow().inWholeMilliseconds} $message" }
    }

    fun frame(frame: WifiLiveViewFrame) {
        if (lastFrame == null) event("firstFrame=${frame.image.width}x${frame.image.height}")
        lastFrame = TimeSource.Monotonic.markNow()
    }

    fun end(category: String, ptpReady: Boolean) {
        event("end=$category lastFrameAgeMs=${lastFrame?.elapsedNow()?.inWholeMilliseconds} ptpReady=$ptpReady")
    }
}
