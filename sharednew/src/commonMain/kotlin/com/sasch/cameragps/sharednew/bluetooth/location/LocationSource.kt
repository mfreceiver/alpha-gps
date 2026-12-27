package com.sasch.cameragps.sharednew.bluetooth.location

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * A platform-neutral location fix.
 */
data class GeoLocation(
    val latitude: Double,
    val longitude: Double,
    /** Horizontal accuracy in meters; `< 0` means invalid (iOS convention). */
    val horizontalAccuracyMeters: Double,
    /** Epoch millis of the fix. */
    val timestampMillis: Long,
    /** Platform monotonic time of the fix, in the same time base as the source clock. */
    val elapsedRealtimeMillis: Long? = null,
)

/**
 * Platform location provider.
 */
interface LocationSource {

    /** Hot stream of fixes while started. Emissions may come from any thread/looper. */
    val locations: Flow<GeoLocation>

    /** A platform registration was denied. Remains set until an explicit authorization refresh. */
    val authorizationDenied: StateFlow<Boolean>? get() = null
    fun refreshAuthorization() = Unit

    /**
     * Start delivering fixes. Idempotent. Android also fires its one-shot
     * last-known seed here.
     * Returns `false` if updates could not be started (e.g. no provider enabled).
     */
    fun start(): Boolean

    fun stop()

    fun elapsedRealtimeMillis(): Long? = null

    /** Age in the monotonic time base when the fix carries a platform timestamp. */
    fun isFresh(location: GeoLocation, nowMillis: Long): Boolean {
        val elapsed = elapsedRealtimeMillis()
        val fixElapsed = location.elapsedRealtimeMillis
        val age = if (elapsed != null && fixElapsed != null) {
            elapsed - fixElapsed
        } else {
            nowMillis - location.timestampMillis
        }
        return age <= MAX_LOCATION_FIX_AGE_MS
    }

    /** Whether the platform currently grants precise location authorization. */
    fun hasPreciseAuthorization(): Boolean
}

internal const val MAX_LOCATION_FIX_AGE_MS = 30_000L
