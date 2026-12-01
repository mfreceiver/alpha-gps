package com.saschl.cameragps.service.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import timber.log.Timber

/** Platform LocationManager plumbing. The shared manager owns delivery and retry policy. */
class PlatformLocationSource internal constructor(
    private val providers: PlatformLocationProviders,
    private val elapsedNow: () -> Long,
    private val wallNow: () -> Long,
) : LocationSource {
    constructor(context: Context) : this(
        AndroidLocationProviders(context), SystemClock::elapsedRealtime, System::currentTimeMillis,
    )

    private val locationChannel = Channel<GeoLocation>(Channel.UNLIMITED)
    override val locations: Flow<GeoLocation> = locationChannel.receiveAsFlow()

    private var registration: (() -> Unit)? = null
    private var generation = 0L

    override fun elapsedRealtimeMillis(): Long = elapsedNow()

    override fun start(): Boolean {
        if (registration != null) return true
        val owner = ++generation
        // Register the first provider that is enabled and accepts the registration. A provider
        // that vanishes between the check and the registration (IllegalArgumentException) falls
        // through to the next one; a denied permission ends the search for all of them.
        for (provider in PROVIDERS) {
            val enabled = try {
                providers.isEnabled(provider)
            } catch (_: SecurityException) {
                false // Location permission is gone; no provider can be used.
            } catch (_: IllegalArgumentException) {
                false // Provider is absent on this device.
            }
            if (!enabled) continue
            registration = try {
                providers.register(provider) { if (owner == generation) locationChannel.trySend(it) }
            } catch (e: SecurityException) {
                Timber.w(e, "Location registration denied")
                return false
            } catch (e: IllegalArgumentException) {
                Timber.w(e, "Location provider unavailable during registration: $provider")
                continue
            }
            break
        }
        if (registration == null) return false

        // A stale candidate must never hide a fresh one. Prefer the most recent fix.
        val now = wallNow()
        val initial = PROVIDERS.mapNotNull { name ->
            try {
                providers.lastKnown(name)?.takeIf { isFresh(it, now) }
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null // Provider is absent on this device.
            }
        }.maxByOrNull { it.elapsedRealtimeMillis ?: it.timestampMillis }
        if (initial != null) locationChannel.trySend(initial)
        return true
    }

    override fun stop() {
        generation++
        val unregister = registration
        registration = null
        try {
            unregister?.invoke()
        } catch (e: SecurityException) {
            Timber.w(e, "Location permission lost during removal")
        }
        while (locationChannel.tryReceive().isSuccess) {
            // Clear fixes buffered for the registration that just ended.
        }
    }

    override fun hasPreciseAuthorization(): Boolean = true

    private companion object {
        private val PROVIDERS = listOf(
            LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
        )
    }
}

internal interface PlatformLocationProviders {
    fun isEnabled(provider: String): Boolean
    fun lastKnown(provider: String): GeoLocation?
    fun register(provider: String, onLocation: (GeoLocation) -> Unit): () -> Unit
}

@SuppressLint("MissingPermission")
private class AndroidLocationProviders(context: Context) : PlatformLocationProviders {
    private val manager = context.getSystemService(LocationManager::class.java)

    override fun isEnabled(provider: String) = manager?.isProviderEnabled(provider) == true

    override fun lastKnown(provider: String) = manager?.getLastKnownLocation(provider)?.toFix()

    override fun register(provider: String, onLocation: (GeoLocation) -> Unit): () -> Unit {
        val locationManager = requireNotNull(manager)
        val listener = LocationListener { onLocation(it.toFix()) }
        // Zero minimum distance lets a stationary phone keep refreshing the fix.
        locationManager.requestLocationUpdates(
            provider, LOCATION_UPDATE_INTERVAL_MS, 0f, listener, Looper.getMainLooper(),
        )
        return { locationManager.removeUpdates(listener) }
    }

    private fun Location.toFix() = GeoLocation(
        latitude, longitude, accuracy.toDouble(), time, elapsedRealtimeNanos / 1_000_000L,
    )
}
