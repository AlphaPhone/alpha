package ai.alphacompute.nativeapp.maps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

class AndroidMapsLocationTracker(
    private val context: Context,
    private val onLocationFix: (point: GeoPoint, accuracyMeters: Float?) -> Unit,
) {
    private val locationManager: LocationManager? =
        context.applicationContext.getSystemService(LocationManager::class.java)
    private val fixLock = Any()
    private var latestFix: GeoPoint? = null
    private var pendingFixWaiters = mutableListOf<CompletableDeferred<GeoPoint?>>()

    private var active = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            deliver(location)
        }

        @Deprecated("Deprecated in Android framework")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    fun readLastKnownLocation(): Pair<GeoPoint, Float?>? {
        if (!hasLocationPermission()) return null
        val lm = locationManager ?: return null
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }.distinct()

        var bestLast: Location? = null
        for (provider in providers) {
            val candidate = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (bestLast == null || candidate.time > bestLast.time) {
                bestLast = candidate
            }
        }
        val chosen = bestLast ?: return null
        val point = GeoPoint(
            latitude = MapsProjection.clampLatitude(chosen.latitude),
            longitude = MapsProjection.normalizeLongitude(chosen.longitude),
        )
        val accuracy = if (chosen.hasAccuracy()) chosen.accuracy else null
        synchronized(fixLock) {
            latestFix = point
            pendingFixWaiters.forEach { it.complete(point) }
            pendingFixWaiters.clear()
        }
        return point to accuracy
    }

    suspend fun awaitInitialLocation(timeoutMs: Long = 1_500L): GeoPoint? {
        if (!hasLocationPermission()) return null
        synchronized(fixLock) {
            latestFix?.let { return it }
        }
        readLastKnownLocation()?.first?.let { return it }
        start()
        val waiter = synchronized(fixLock) {
            latestFix?.let { return it }
            CompletableDeferred<GeoPoint?>().also { pendingFixWaiters.add(it) }
        }
        return try {
            withTimeoutOrNull(timeoutMs.coerceAtLeast(0L)) { waiter.await() }
        } finally {
            synchronized(fixLock) {
                pendingFixWaiters.remove(waiter)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (active || !hasLocationPermission()) return
        val lm = locationManager ?: return

        readLastKnownLocation()?.let { (point, accuracy) ->
            onLocationFix(point, accuracy)
        }

        val liveProviders = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }
        var registeredAny = false
        for (provider in liveProviders) {
            val enabled = runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)
            if (!enabled) continue
            val ok = runCatching {
                lm.requestLocationUpdates(
                    provider,
                    2_500L,
                    5f,
                    listener,
                    Looper.getMainLooper(),
                )
                true
            }.getOrDefault(false)
            if (ok) registeredAny = true
        }
        active = registeredAny
    }

    fun stop() {
        val lm = locationManager ?: return
        if (active) {
            runCatching { lm.removeUpdates(listener) }
        }
        active = false
        synchronized(fixLock) {
            pendingFixWaiters.forEach { it.complete(null) }
            pendingFixWaiters.clear()
        }
    }

    private fun deliver(location: Location) {
        val point = GeoPoint(
            latitude = MapsProjection.clampLatitude(location.latitude),
            longitude = MapsProjection.normalizeLongitude(location.longitude),
        )
        val accuracy = if (location.hasAccuracy()) location.accuracy else null
        synchronized(fixLock) {
            latestFix = point
            pendingFixWaiters.forEach { it.complete(point) }
            pendingFixWaiters.clear()
        }
        onLocationFix(point, accuracy)
    }
}
