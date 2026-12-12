package ai.alphacompute.nativeapp.maps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityWcdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class MapsLocationFix(
    val point: GeoPoint,
    val accuracyMeters: Float?,
    val isApproximate: Boolean,
)

internal object MapsNetworkLocationCodec {
    const val ENDPOINT = "https://api.beacondb.net/v1/geolocate"
    const val USER_AGENT = "AlphaPhone-NetworkLocation/1"
    const val MAX_WIFI = 40
    const val MAX_CELLS = 8
    const val MAX_RESPONSE_BYTES = 4096

    private val macPattern = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")
    private val latPattern = Regex(""""lat"\s*:\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)""")
    private val lngPattern = Regex(""""lng"\s*:\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)""")
    private val accPattern = Regex(""""accuracy"\s*:\s*(\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)""")

    data class WifiObservation(
        val bssid: String,
        val rssi: Int,
        val ageMs: Long,
    )

    data class CellObservation(
        val radio: String,
        val mcc: Int,
        val mnc: Int,
        val area: Long,
        val cellId: Long,
        val signal: Int,
    )

    class QueryBuilder {
        val wifi = mutableListOf<WifiObservation>()
        val cells = mutableListOf<CellObservation>()

        fun addWifi(bssid: String?, ssid: String?, rssi: Int, ageMs: Long): Boolean {
            if (bssid == null || wifi.size >= MAX_WIFI) return false
            val mac = bssid.lowercase(Locale.ROOT)
            if (!macPattern.matches(mac) || mac == "00:00:00:00:00:00") return false
            val firstOctet = mac.substring(0, 2).toIntOrNull(16) ?: return false
            if ((firstOctet and 0x02) != 0) return false
            val cleanedSsid = ssid.orEmpty().replace("\"", "")
            if (cleanedSsid.isEmpty() || cleanedSsid.lowercase(Locale.ROOT).endsWith("_nomap")) return false
            if (wifi.any { it.bssid == mac }) return false
            wifi += WifiObservation(mac, rssi, ageMs.coerceAtLeast(0L))
            return true
        }

        fun addCell(radio: String, mcc: Int, mnc: Int, area: Long, cellId: Long, signal: Int): Boolean {
            if (cells.size >= MAX_CELLS) return false
            if (radio != "gsm" && radio != "wcdma" && radio != "lte") return false
            if (mcc !in 1..999 || mnc !in 0..999) return false
            if (area <= 0L || area >= 0xFFFFFFFL || cellId <= 0L || cellId >= 0xFFFFFFFL) return false
            cells += CellObservation(radio, mcc, mnc, area, cellId, signal)
            return true
        }

        fun hasRadioSignals(): Boolean = wifi.size >= 2 || cells.isNotEmpty()

        fun buildJson(): String = buildString {
            append("""{"considerIp":true,"fallbacks":{"ipf":true,"lacf":true}""")
            if (hasRadioSignals()) {
                if (wifi.isNotEmpty()) {
                    append(""","wifiAccessPoints":[""")
                    wifi.forEachIndexed { index, entry ->
                        if (index > 0) append(',')
                        append("""{"macAddress":"""").append(entry.bssid)
                            .append("""","signalStrength":""").append(entry.rssi)
                            .append(""","age":""").append(entry.ageMs).append('}')
                    }
                    append(']')
                }
                if (cells.isNotEmpty()) {
                    append(""","cellTowers":[""")
                    cells.forEachIndexed { index, cell ->
                        if (index > 0) append(',')
                        append("""{"radioType":"""").append(cell.radio)
                            .append("""","mobileCountryCode":""").append(cell.mcc)
                            .append(""","mobileNetworkCode":""").append(cell.mnc)
                            .append(""","locationAreaCode":""").append(cell.area)
                            .append(""","cellId":""").append(cell.cellId)
                            .append(""","signalStrength":""").append(cell.signal).append('}')
                    }
                    append(']')
                }
            }
            append('}')
        }
    }

    fun parseResponse(body: String?): MapsLocationFix? {
        if (body == null || body.length > MAX_RESPONSE_BYTES) return null
        val lat = latPattern.find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
        val lng = lngPattern.find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
        val acc = accPattern.find(body)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lng.isFinite() || !acc.isFinite()) return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0 || acc <= 0.0 || acc > 100_000.0) return null
        return MapsLocationFix(
            point = GeoPoint(
                latitude = MapsProjection.clampLatitude(lat),
                longitude = MapsProjection.normalizeLongitude(lng),
            ),
            accuracyMeters = acc.toFloat(),
            isApproximate = true,
        )
    }
}

internal data class MapsLocationFixPolicy(
    val allowNetworkFallback: Boolean,
    val networkGraceMs: Long,
)

internal object MapsInitialLocationPolicy {
    fun forInitialSearch(
        hasLocationPermission: Boolean,
        isLocationEnabled: Boolean,
    ): MapsLocationFixPolicy? {
        if (!hasLocationPermission || !isLocationEnabled) return null
        return MapsLocationFixPolicy(
            allowNetworkFallback = true,
            networkGraceMs = AndroidMapsLocationTracker.INITIAL_SEARCH_NETWORK_GRACE_MS,
        )
    }

    fun forStartupSync(
        hasLocationPermission: Boolean,
        isLocationEnabled: Boolean,
    ): MapsLocationFixPolicy? {
        if (!hasLocationPermission || !isLocationEnabled) return null
        return MapsLocationFixPolicy(
            allowNetworkFallback = true,
            networkGraceMs = AndroidMapsLocationTracker.NETWORK_GRACE_MS,
        )
    }
}

class AndroidMapsLocationTracker(
    private val context: Context,
    private val onLocationFix: (point: GeoPoint, accuracyMeters: Float?, isApproximate: Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val locationManager: LocationManager? =
        appContext.getSystemService(LocationManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val fixLock = Any()
    private var latestFix: GeoPoint? = null
    private var latestPreciseFixElapsedMs: Long = Long.MIN_VALUE
    private var pendingFixWaiters = mutableListOf<CompletableDeferred<GeoPoint?>>()

    private val providerListeners = LinkedHashMap<String, LocationListener>()
    private val activeSignals = mutableListOf<CancellationSignal>()
    private val freshFixGeneration = AtomicLong(0L)
    private val gpsReceivedForRequest = AtomicBoolean(false)
    private var networkFallbackJob: Job? = null

    fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    fun hasCoarseLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(): Boolean =
        hasFineLocationPermission() || hasCoarseLocationPermission()

    fun isLocationEnabled(): Boolean {
        val lm = locationManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { lm.isLocationEnabled }.getOrDefault(false)
        } else {
            runCatching {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }.getOrDefault(false)
        }
    }

    @SuppressLint("MissingPermission")
    fun readLastKnownLocation(maxAgeMs: Long = MAX_LAST_KNOWN_AGE_MS): MapsLocationFix? {
        if (!hasLocationPermission() || !isLocationEnabled()) return null
        val lm = locationManager ?: return null
        val fine = hasFineLocationPermission()
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (fine) {
                add(LocationManager.GPS_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }.distinct()

        var bestLast: Location? = null
        var bestAgeMs = Long.MAX_VALUE
        for (provider in providers) {
            val candidate = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            val ageMs = locationAgeMs(candidate)
            if (ageMs < -MAX_FUTURE_SKEW_MS || ageMs > maxAgeMs) continue
            if (bestLast == null || ageMs < bestAgeMs) {
                bestLast = candidate
                bestAgeMs = ageMs
            }
        }
        val chosen = bestLast ?: return null
        val isApproximate = !isPreciseLocation(chosen, fine)
        val sample = MapsLocationFix(
            point = GeoPoint(
                latitude = MapsProjection.clampLatitude(chosen.latitude),
                longitude = MapsProjection.normalizeLongitude(chosen.longitude),
            ),
            accuracyMeters = if (chosen.hasAccuracy()) chosen.accuracy else null,
            isApproximate = isApproximate,
        )
        recordFix(sample.point, isApproximate = isApproximate)
        return sample
    }

    suspend fun awaitInitialLocation(timeoutMs: Long = DEFAULT_INITIAL_LOCATION_TIMEOUT_MS): GeoPoint? {
        val policy = MapsInitialLocationPolicy.forInitialSearch(
            hasLocationPermission = hasLocationPermission(),
            isLocationEnabled = isLocationEnabled(),
        ) ?: return null
        synchronized(fixLock) {
            latestFix?.let { return it }
        }
        readLastKnownLocation()?.point?.let { return it }
        start()
        requestFreshFix(
            allowNetworkFallback = policy.allowNetworkFallback,
            networkGraceMs = policy.networkGraceMs,
        )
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
    fun start(): Boolean {
        if (!hasLocationPermission() || !isLocationEnabled()) return false
        val lm = locationManager ?: return false
        val fine = hasFineLocationPermission()

        val liveProviders = eligibleLiveProviders(lm, fine)
        for (provider in liveProviders) {
            if (providerListeners.containsKey(provider)) continue
            val providerListener = createProviderListener(provider)
            val registered = runCatching {
                lm.requestLocationUpdates(
                    provider,
                    MIN_UPDATE_TIME_MS,
                    MIN_UPDATE_DISTANCE_METERS,
                    providerListener,
                    Looper.getMainLooper(),
                )
                true
            }.getOrDefault(false)
            if (registered) {
                providerListeners[provider] = providerListener
            }
        }
        return providerListeners.isNotEmpty()
    }

    @SuppressLint("MissingPermission")
    fun requestFreshFix(
        allowNetworkFallback: Boolean = true,
        networkGraceMs: Long = NETWORK_GRACE_MS,
    ): Boolean {
        if (!hasLocationPermission() || !isLocationEnabled()) return false
        val lm = locationManager ?: return false
        val fine = hasFineLocationPermission()

        cancelFreshFixRequests()
        start()

        val generation = freshFixGeneration.incrementAndGet()
        gpsReceivedForRequest.set(false)

        readLastKnownLocation(maxAgeMs = FRESH_LAST_KNOWN_AGE_MS)?.let { fresh ->
            if (!fresh.isApproximate) {
                gpsReceivedForRequest.set(true)
            }
            deliverFix(fresh)
        }

        val liveProviders = eligibleLiveProviders(lm, fine)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mainExecutor = ContextCompat.getMainExecutor(appContext)
            for (provider in liveProviders) {
                val signal = CancellationSignal()
                synchronized(activeSignals) {
                    activeSignals.add(signal)
                }
                val ok = runCatching {
                    lm.getCurrentLocation(provider, signal, mainExecutor) { location ->
                        synchronized(activeSignals) {
                            activeSignals.remove(signal)
                        }
                        if (location != null) {
                            deliverLocation(location, providerHint = provider)
                        }
                    }
                    true
                }.getOrDefault(false)
                if (!ok) {
                    synchronized(activeSignals) {
                        activeSignals.remove(signal)
                    }
                }
            }
        }

        if (allowNetworkFallback && !gpsReceivedForRequest.get()) {
            networkFallbackJob = fallbackScope.launch {
                delay(networkGraceMs.coerceAtLeast(0L))
                if (freshFixGeneration.get() != generation || gpsReceivedForRequest.get()) return@launch
                if (!hasLocationPermission() || !isLocationEnabled()) return@launch
                val fallbackFix = queryBeaconDbNetworkLocation() ?: return@launch
                if (freshFixGeneration.get() != generation || gpsReceivedForRequest.get()) return@launch
                if (hasRecentPreciseFix()) return@launch
                mainHandler.post {
                    if (freshFixGeneration.get() == generation && !gpsReceivedForRequest.get() && !hasRecentPreciseFix()) {
                        deliverFix(fallbackFix)
                    }
                }
            }
        }
        return true
    }

    fun cancelFreshFixRequests() {
        freshFixGeneration.incrementAndGet()
        networkFallbackJob?.cancel()
        networkFallbackJob = null
        val signalsToCancel = synchronized(activeSignals) {
            val copy = activeSignals.toList()
            activeSignals.clear()
            copy
        }
        for (signal in signalsToCancel) {
            runCatching { signal.cancel() }
        }
    }

    fun stop() {
        cancelFreshFixRequests()
        val lm = locationManager
        if (lm != null && providerListeners.isNotEmpty()) {
            for (listener in providerListeners.values) {
                runCatching { lm.removeUpdates(listener) }
            }
        }
        providerListeners.clear()
        synchronized(fixLock) {
            pendingFixWaiters.forEach { it.complete(null) }
            pendingFixWaiters.clear()
        }
    }

    fun close() {
        stop()
        fallbackScope.cancel()
    }

    private fun eligibleLiveProviders(lm: LocationManager, fine: Boolean): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(LocationManager.FUSED_PROVIDER)
        }
        if (fine) {
            add(LocationManager.GPS_PROVIDER)
        }
        add(LocationManager.NETWORK_PROVIDER)
    }.distinct().filter { provider ->
        runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)
    }

    private fun createProviderListener(provider: String): LocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            deliverLocation(location, providerHint = provider)
        }

        @Deprecated("Deprecated in Android framework")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit
    }

    private fun deliverLocation(location: Location, providerHint: String? = null) {
        val fine = hasFineLocationPermission()
        val isApproximate = !isPreciseLocation(location, fine, providerHint)
        if (!isApproximate) {
            gpsReceivedForRequest.set(true)
            networkFallbackJob?.cancel()
            networkFallbackJob = null
        }
        val sample = MapsLocationFix(
            point = GeoPoint(
                latitude = MapsProjection.clampLatitude(location.latitude),
                longitude = MapsProjection.normalizeLongitude(location.longitude),
            ),
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            isApproximate = isApproximate,
        )
        deliverFix(sample)
    }

    private fun deliverFix(sample: MapsLocationFix) {
        recordFix(sample.point, isApproximate = sample.isApproximate)
        onLocationFix(sample.point, sample.accuracyMeters, sample.isApproximate)
    }

    private fun recordFix(point: GeoPoint, isApproximate: Boolean) {
        val nowElapsed = SystemClock.elapsedRealtime()
        synchronized(fixLock) {
            latestFix = point
            if (!isApproximate) {
                latestPreciseFixElapsedMs = nowElapsed
            }
            pendingFixWaiters.forEach { it.complete(point) }
            pendingFixWaiters.clear()
        }
    }

    private fun hasRecentPreciseFix(): Boolean {
        val lastPrecise = synchronized(fixLock) { latestPreciseFixElapsedMs }
        if (lastPrecise == Long.MIN_VALUE) return false
        return (SystemClock.elapsedRealtime() - lastPrecise) <= FRESH_LAST_KNOWN_AGE_MS
    }

    private fun isPreciseLocation(location: Location, fine: Boolean, providerHint: String? = null): Boolean {
        if (!fine) return false
        val provider = location.provider ?: providerHint
        val isGpsOrFused = provider == LocationManager.GPS_PROVIDER ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && provider == LocationManager.FUSED_PROVIDER)
        if (!isGpsOrFused) return false
        return !location.hasAccuracy() || location.accuracy <= 250f
    }

    private fun locationAgeMs(location: Location): Long {
        if (location.elapsedRealtimeNanos > 0L) {
            return (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
        }
        return if (location.time > 0L) {
            System.currentTimeMillis() - location.time
        } else {
            Long.MAX_VALUE
        }
    }

    @SuppressLint("MissingPermission")
    private fun queryBeaconDbNetworkLocation(): MapsLocationFix? {
        val builder = MapsNetworkLocationCodec.QueryBuilder()
        runCatching { collectWifiObservations(builder) }
        runCatching { collectCellObservations(builder) }
        val payload = builder.buildJson().toByteArray(StandardCharsets.UTF_8)
        var connection: HttpsURLConnection? = null
        return try {
            connection = (URI.create(MapsNetworkLocationCodec.ENDPOINT).toURL().openConnection() as HttpsURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 8_000
                useCaches = false
                instanceFollowRedirects = false
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", MapsNetworkLocationCodec.USER_AGENT)
                setFixedLengthStreamingMode(payload.size)
            }
            connection.outputStream.use { it.write(payload) }
            if (connection.responseCode != 200) return null
            val responseText = connection.inputStream.use { readBounded(it) }
            MapsNetworkLocationCodec.parseResponse(responseText)
        } catch (_: Throwable) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectWifiObservations(builder: MapsNetworkLocationCodec.QueryBuilder) {
        if (!hasFineLocationPermission()) return
        val hasWifiState = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_WIFI_STATE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasWifiState) return
        val wifi = appContext.getSystemService(WifiManager::class.java) ?: return
        val results = wifi.scanResults ?: return
        val nowMs = SystemClock.elapsedRealtime()
        for (scan in results) {
            val ageMs = nowMs - (scan.timestamp / 1_000L)
            if (ageMs > WIFI_MAX_AGE_MS) continue
            builder.addWifi(scan.BSSID, scan.SSID, scan.level, ageMs)
        }
    }

    @SuppressLint("MissingPermission")
    private fun collectCellObservations(builder: MapsNetworkLocationCodec.QueryBuilder) {
        if (!hasFineLocationPermission()) return
        val telephony = appContext.getSystemService(TelephonyManager::class.java) ?: return
        val cells = telephony.allCellInfo ?: return
        for (info in cells) {
            when (info) {
                is CellInfoLte -> {
                    val id: CellIdentityLte = info.cellIdentity
                    builder.addCell(
                        radio = "lte",
                        mcc = id.mccString?.toIntOrNull() ?: -1,
                        mnc = id.mncString?.toIntOrNull() ?: -1,
                        area = id.tac.toLong(),
                        cellId = id.ci.toLong(),
                        signal = info.cellSignalStrength.dbm,
                    )
                }
                is CellInfoWcdma -> {
                    val id: CellIdentityWcdma = info.cellIdentity
                    builder.addCell(
                        radio = "wcdma",
                        mcc = id.mccString?.toIntOrNull() ?: -1,
                        mnc = id.mncString?.toIntOrNull() ?: -1,
                        area = id.lac.toLong(),
                        cellId = id.cid.toLong(),
                        signal = info.cellSignalStrength.dbm,
                    )
                }
                is CellInfoGsm -> {
                    val id: CellIdentityGsm = info.cellIdentity
                    builder.addCell(
                        radio = "gsm",
                        mcc = id.mccString?.toIntOrNull() ?: -1,
                        mnc = id.mncString?.toIntOrNull() ?: -1,
                        area = id.lac.toLong(),
                        cellId = id.cid.toLong(),
                        signal = info.cellSignalStrength.dbm,
                    )
                }
            }
        }
    }

    private fun readBounded(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (true) {
            val count = input.read(buf)
            if (count <= 0) break
            out.write(buf, 0, count)
            if (out.size() > MapsNetworkLocationCodec.MAX_RESPONSE_BYTES) break
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    companion object {
        const val MIN_UPDATE_TIME_MS = 1_000L
        const val MIN_UPDATE_DISTANCE_METERS = 0f
        const val FRESH_LAST_KNOWN_AGE_MS = 30_000L
        const val MAX_LAST_KNOWN_AGE_MS = 120_000L
        const val MAX_FUTURE_SKEW_MS = 5_000L
        const val NETWORK_GRACE_MS = 4_000L
        const val INITIAL_SEARCH_NETWORK_GRACE_MS = 150L
        const val DEFAULT_INITIAL_LOCATION_TIMEOUT_MS = 2_000L
        private const val WIFI_MAX_AGE_MS = 360_000L
    }
}
