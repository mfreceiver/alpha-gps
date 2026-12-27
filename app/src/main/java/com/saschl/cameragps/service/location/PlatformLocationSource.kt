package com.saschl.cameragps.service.location

import android.annotation.SuppressLint
import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants.LOCATION_UPDATE_INTERVAL_MS
import com.sasch.cameragps.sharednew.bluetooth.location.GeoLocation
import com.sasch.cameragps.sharednew.bluetooth.location.LocationSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import timber.log.Timber

/** Platform provider selection and recovery; the shared manager owns fix delivery. */
class PlatformLocationSource internal constructor(
    private val providers: PlatformLocationProviders,
    private val elapsedNow: () -> Long,
    private val wallNow: () -> Long,
    private val scheduler: LocationRetryScheduler = MainLocationRetryScheduler(),
    private val registrationPermission: () -> String? = { null },
) : LocationSource {
    constructor(context: Context) : this(
        AndroidLocationProviders(context), SystemClock::elapsedRealtime, System::currentTimeMillis,
        registrationPermission = {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                Manifest.permission.ACCESS_FINE_LOCATION else Manifest.permission.ACCESS_COARSE_LOCATION
        },
    )

    private val locationChannel = Channel<GeoLocation>(Channel.UNLIMITED)
    override val locations: Flow<GeoLocation> = locationChannel.receiveAsFlow()

    private val denied = MutableStateFlow(false)
    override val authorizationDenied: StateFlow<Boolean> = denied
    override fun refreshAuthorization() { denied.value = false }

    private val lock = Any()
    private var registration: (() -> Unit)? = null
    private var retry: (() -> Unit)? = null
    private var generation = 0L
    private var active = false
    private var registeredPermission: String? = null

    /** Permission level used when the current registration began. */
    fun requiredPermission(): String? = synchronized(lock) { registeredPermission ?: registrationPermission() }
    private var retryDelayMs = INITIAL_RETRY_MS
    private var recoveryInProgress = false
    private var recoveryStartedAt = 0L

    override fun elapsedRealtimeMillis(): Long = elapsedNow()

    override fun start(): Boolean = synchronized(lock) {
        if (active) return true
        active = true
        registeredPermission = registrationPermission()
        if (!registerProvider()) {
            active = false
            registeredPermission = null
            return false
        }

        // A stale candidate must never hide a fresh one. Prefer the most recent fix.
        val now = wallNow()
        val initial = PROVIDERS.mapNotNull { name ->
            try {
                providers.lastKnown(name)?.takeIf { isFresh(it, now) }
            } catch (e: SecurityException) {
                Timber.w(e, "Location permission lost while reading last known fix")
                denied.value = true
                generation++
                active = false
                removeRegistration()
                registeredPermission = null
                return false
            } catch (_: IllegalArgumentException) {
                null
            }
        }.maxByOrNull { it.elapsedRealtimeMillis ?: it.timestampMillis }
        if (initial != null) locationChannel.trySend(initial)
        true
    }

    // Caller holds lock. A security failure retires recovery until the owner starts again.
    private fun registerProvider(excluded: String? = null, after: String? = null): Boolean {
        val start = after?.let { (PROVIDERS.indexOf(it) + 1) % PROVIDERS.size } ?: 0
        for (offset in PROVIDERS.indices) {
            val provider = PROVIDERS[(start + offset) % PROVIDERS.size]
            if (provider == excluded) continue
            try {
                if (!providers.isEnabled(provider)) continue
                val owner = ++generation
                registration = providers.register(provider, { fix ->
                    synchronized(lock) {
                        if (active && owner == generation) {
                            if (recoveryInProgress && elapsedNow() - recoveryStartedAt >= MAX_RETRY_MS && isFresh(fix, wallNow())) {
                                recoveryInProgress = false
                                retryDelayMs = INITIAL_RETRY_MS
                            }
                            locationChannel.trySend(fix)
                        }
                    }
                }, {
                    synchronized(lock) {
                        if (active && owner == generation) providerInvalid(provider)
                    }
                })
                return true
            } catch (e: SecurityException) {
                Timber.w(e, "Location registration denied")
                denied.value = true
                generation++
                active = false
                return false
            } catch (e: IllegalArgumentException) {
                generation++
                Timber.w(e, "Location provider unavailable during registration: $provider")
            }
        }
        return false
    }

    private fun providerInvalid(provider: String) {
        generation++
        removeRegistration()
        if (!active) return
        if (recoveryInProgress) {
            scheduleRetry(after = provider)
        } else {
            recoveryInProgress = true
            recoveryStartedAt = elapsedNow()
            if (!registerProvider(excluded = provider, after = provider) && active) scheduleRetry(after = provider)
        }
    }

    private fun scheduleRetry(after: String) {
        val owner = generation
        val delay = retryDelayMs
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_MS)
        retry = scheduler.schedule(delay) {
            synchronized(lock) {
                if (!active || owner != generation) return@synchronized
                retry = null
                if (!registerProvider(after = after) && active) {
                    scheduleRetry(after = after)
                }
            }
        }
    }

    private fun removeRegistration() {
        val unregister = registration
        registration = null
        try {
            unregister?.invoke()
        } catch (e: SecurityException) {
            Timber.w(e, "Location permission lost during removal")
            denied.value = true
            active = false
        }
    }

    override fun stop() = synchronized(lock) {
        active = false
        registeredPermission = null
        generation++
        retry?.invoke()
        retry = null
        removeRegistration()
        retryDelayMs = INITIAL_RETRY_MS
        recoveryInProgress = false
        while (locationChannel.tryReceive().isSuccess) {
            // Clear fixes buffered for the registration that just ended.
        }
    }

    override fun hasPreciseAuthorization(): Boolean = providers.hasPreciseAuthorization()

    private companion object {
        private const val INITIAL_RETRY_MS = 5_000L
        private const val MAX_RETRY_MS = 60_000L
        private val PROVIDERS = listOf(
            LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
        )
    }
}

internal fun interface LocationRetryScheduler {
    fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit
}

private class MainLocationRetryScheduler : LocationRetryScheduler {
    private val handler = Handler(Looper.getMainLooper())
    override fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit {
        val runnable = Runnable(task)
        handler.postDelayed(runnable, delayMillis)
        return { handler.removeCallbacks(runnable) }
    }
}

internal interface PlatformLocationProviders {
    fun hasPreciseAuthorization(): Boolean
    fun isEnabled(provider: String): Boolean
    fun lastKnown(provider: String): GeoLocation?
    fun register(provider: String, onLocation: (GeoLocation) -> Unit, onInvalid: () -> Unit): () -> Unit
}

@SuppressLint("MissingPermission")
private class AndroidLocationProviders(context: Context) : PlatformLocationProviders {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val appContext = context.applicationContext

    override fun hasPreciseAuthorization(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun isEnabled(provider: String) = manager?.isProviderEnabled(provider) == true

    override fun lastKnown(provider: String) = manager?.getLastKnownLocation(provider)?.toFix()

    override fun register(provider: String, onLocation: (GeoLocation) -> Unit, onInvalid: () -> Unit): () -> Unit {
        val locationManager = requireNotNull(manager)
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = onLocation(location.toFix())
            override fun onProviderDisabled(provider: String) = onInvalid()
            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {
                @Suppress("DEPRECATION")
                if (status == android.location.LocationProvider.OUT_OF_SERVICE) onInvalid()
            }
        }
        // Zero minimum distance lets a stationary phone keep refreshing the fix.
        locationManager.requestLocationUpdates(
            provider, LOCATION_UPDATE_INTERVAL_MS, 0f, listener, Looper.getMainLooper(),
        )
        return { locationManager.removeUpdates(listener) }
    }

    private fun Location.toFix() = GeoLocation(
        latitude, longitude, if (hasAccuracy()) accuracy.toDouble() else 0.0, time, elapsedRealtimeNanos / 1_000_000L,
    )
}
