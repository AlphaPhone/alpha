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

class AndroidMapsLocationTracker(
    private val context: Context,
    private val onLocationFix: (point: GeoPoint, accuracyMeters: Float?) -> Unit,
) {
    private val locationManager: LocationManager? =
        context.applicationContext.getSystemService(LocationManager::class.java)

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
    fun start() {
        if (active || !hasLocationPermission()) return
        val lm = locationManager ?: return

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
        bestLast?.let(::deliver)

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
    }

    private fun deliver(location: Location) {
        val point = GeoPoint(
            latitude = MapsProjection.clampLatitude(location.latitude),
            longitude = MapsProjection.normalizeLongitude(location.longitude),
        )
        val accuracy = if (location.hasAccuracy()) location.accuracy else null
        onLocationFix(point, accuracy)
    }
}
