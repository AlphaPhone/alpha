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
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

data class MapsLocationFix(
    val point: GeoPoint,
    val accuracyMeters: Float?,
    val isApproximate: Boolean,
    val capturedAtMs: Long = 0L,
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
    val shareWithBeaconDb: Boolean = false,
)

internal object MapsInitialLocationPolicy {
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

internal enum class MapsLocationAccess {
    DENIED, DISABLED, APPROXIMATE, PRECISE;

    val allowed get() = this == PRECISE || this == APPROXIMATE
}

internal class AndroidMapsLocationTracker(
    context: Context,
    private val onLocationFix: (MapsLocationFix) -> Unit,
    private val onAccess: (MapsLocationAccess) -> Unit,
    private val onLiveFix: ((MapsLocationFix, Long) -> Unit)? = null,
) {
    private class Visit
    private class Request(val visit: Visit?, val fix: MapsLocationFixPolicy? = null)

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val changes = Channel<Request>(Channel.CONFLATED)
    @Volatile private var wanted = Request(null)
    private var registered: Visit? = null
    private var registeredAccess: MapsLocationAccess? = null
    private var manager: LocationManager? = null
    private val listeners = mutableListOf<LocationListener>()
    private val signals = mutableListOf<CancellationSignal>()
    private var fallback: Job? = null
    private var latestFix: MapsLocationFix? = null
    private var lastPrecise: Long? = null

    var access: MapsLocationAccess? = null
        private set
    private var listening = false

    init {
        worker.launch {
            var handled: Request? = null
            try {
                for (request in changes) {
                    if (wanted !== request) continue
                    val fresh = handled !== request
                    handled = request
                    if (fresh) cancelRequests()
                    if (registered !== request.visit) unregister()
                    val visit = request.visit ?: continue
                    val lm = runCatching { appContext.getSystemService(LocationManager::class.java) }.getOrNull()
                    val grant = readAccess(lm)
                    if (wanted.visit !== visit) continue
                    if (registeredAccess != grant) {
                        if (!fresh) cancelRequests()
                        unregister()
                    }
                    if (grant.allowed && lm != null && listeners.isEmpty()) register(lm, visit, grant)
                    val active = listeners.isNotEmpty()
                    mainHandler.post {
                        if (wanted.visit === visit) {
                            listening = active
                            if (access != grant) {
                                access = grant
                                onAccess(grant)
                            }
                        }
                    }
                    if (fresh && request.fix != null && wanted === request && grant.allowed && lm != null) {
                        requestFix(lm, visit, grant, request, request.fix)
                    }
                }
            } finally {
                cancelRequests()
                unregister()
                worker.cancel()
            }
        }
    }

    fun watching(fine: Boolean) = listening && access?.allowed == true && fine == (access == MapsLocationAccess.PRECISE)

    private fun submit(request: Request) {
        wanted = request
        changes.trySend(request)
    }

    fun start() {
        access = null
        listening = false
        submit(Request(Visit()))
    }

    fun refresh() {
        if (wanted.visit == null) start() else changes.trySend(wanted)
    }

    fun requestFreshFix(policy: MapsLocationFixPolicy) {
        val visit = wanted.visit ?: return
        submit(Request(visit, policy))
    }

    fun cancelFreshFixRequests() {
        val visit = wanted.visit ?: return
        if (wanted.fix != null) submit(Request(visit))
    }

    fun stop() {
        access = null
        listening = false
        submit(Request(null))
    }

    fun close() {
        stop()
        changes.close()
    }

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun readAccess(lm: LocationManager?): MapsLocationAccess = runCatching {
        val fine = hasFineLocationPermission()
        when {
            !fine && ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED -> MapsLocationAccess.DENIED
            lm?.isLocationEnabled != true -> MapsLocationAccess.DISABLED
            fine -> MapsLocationAccess.PRECISE
            else -> MapsLocationAccess.APPROXIMATE
        }
    }.getOrDefault(MapsLocationAccess.DENIED)

    private fun valid(visit: Visit, grant: MapsLocationAccess): Boolean {
        if (wanted.visit !== visit) return false
        if (readAccess(manager) == grant) return wanted.visit === visit
        mainHandler.post { if (wanted.visit === visit) start() }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun register(lm: LocationManager, visit: Visit, grant: MapsLocationAccess) {
        manager = lm
        registered = visit
        registeredAccess = grant
        for (provider in eligibleLiveProviders(lm, grant == MapsLocationAccess.PRECISE)) {
            if (wanted.visit !== visit) return
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    val source = this
                    worker.launch {
                        if (source in listeners && valid(visit, grant)) {
                            deliverLocation(visit, grant, location, provider, live = true)
                        }
                    }
                }

                @Deprecated("Deprecated in Android framework")
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

                override fun onProviderEnabled(provider: String) = Unit

                override fun onProviderDisabled(provider: String) {
                    val source = this
                    worker.launch { if (source in listeners) valid(visit, grant) }
                }
            }
            runCatching {
                lm.requestLocationUpdates(provider, MIN_UPDATE_TIME_MS, MIN_UPDATE_DISTANCE_METERS, listener, Looper.getMainLooper())
                listeners.add(listener)
            }
        }
    }

    private fun unregister() {
        val lm = manager
        registered = null
        registeredAccess = null
        manager = null
        latestFix = null
        lastPrecise = null
        for (listener in listeners) runCatching { lm?.removeUpdates(listener) }
        listeners.clear()
    }

    private fun cancelRequests() {
        fallback?.cancel()
        fallback = null
        for (signal in signals) runCatching { signal.cancel() }
        signals.clear()
    }

    @SuppressLint("MissingPermission")
    private fun requestFix(
        lm: LocationManager,
        visit: Visit,
        grant: MapsLocationAccess,
        request: Request,
        policy: MapsLocationFixPolicy,
    ) {
        val fine = grant == MapsLocationAccess.PRECISE
        readLastKnownLocation(lm, fine)?.let {
            if (wanted === request && valid(visit, grant)) deliverFix(visit, it, request)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            for (provider in eligibleLiveProviders(lm, fine)) {
                if (wanted !== request) return
                val signal = CancellationSignal()
                runCatching {
                    lm.getCurrentLocation(provider, signal, { task -> worker.launch { task.run() } }) { location ->
                        if (signals.remove(signal) && location != null && wanted === request && valid(visit, grant)) {
                            deliverLocation(visit, grant, location, provider, request = request)
                        }
                    }
                    signals.add(signal)
                }
            }
        }
        if (!policy.allowNetworkFallback || recentPrecise() || wanted !== request) return
        fallback = worker.launch {
            delay(policy.networkGraceMs.coerceAtLeast(0L))
            if (wanted !== request || recentPrecise() || !valid(visit, grant)) return@launch
            val sample = if (policy.shareWithBeaconDb) {
                withContext(Dispatchers.IO) {
                    queryBeaconDbNetworkLocation(lm, request, grant)?.copy(capturedAtMs = SystemClock.elapsedRealtime())
                }
            } else readLastKnownLocation(lm, fine)
            if (sample != null && wanted === request && sample != latestFix && !recentPrecise() && valid(visit, grant)) {
                deliverFix(visit, sample, request)
            }
        }
    }

    private fun recentPrecise(): Boolean {
        val taken = lastPrecise ?: return false
        return SystemClock.elapsedRealtime() - taken in -MAPS_MAX_FIX_AHEAD_MS..MAPS_MAX_FIX_AGE_MS
    }

    @SuppressLint("MissingPermission")
    private fun readLastKnownLocation(lm: LocationManager, fine: Boolean): MapsLocationFix? {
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
            if (ageMs !in -MAPS_MAX_FIX_AHEAD_MS..MAPS_MAX_FIX_AGE_MS) continue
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
            capturedAtMs = SystemClock.elapsedRealtime() - bestAgeMs,
        )
        return sample.takeIf { it.fresh(SystemClock.elapsedRealtime()) }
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

    private fun deliverLocation(
        visit: Visit,
        grant: MapsLocationAccess,
        location: Location,
        provider: String,
        request: Request? = null,
        live: Boolean = false,
    ) {
        val age = locationAgeMs(location)
        if (age !in -MAPS_MAX_FIX_AHEAD_MS..MAPS_MAX_FIX_AGE_MS) return
        val sample = MapsLocationFix(
            point = GeoPoint(
                latitude = MapsProjection.clampLatitude(location.latitude),
                longitude = MapsProjection.normalizeLongitude(location.longitude),
            ),
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            isApproximate = !isPreciseLocation(location, grant == MapsLocationAccess.PRECISE, provider),
            capturedAtMs = SystemClock.elapsedRealtime() - age,
        )
        deliverFix(visit, sample, request, if (live) location.elapsedRealtimeNanos else null)
    }

    private fun deliverFix(visit: Visit, sample: MapsLocationFix, request: Request? = null, liveNanos: Long? = null) {
        if (!sample.fresh(SystemClock.elapsedRealtime()) || latestFix?.let { it.capturedAtMs > sample.capturedAtMs } == true) return
        if (sample.isApproximate && lastPrecise?.let { sample.capturedAtMs - it < NETWORK_GRACE_MS } == true) return
        latestFix = sample
        if (!sample.isApproximate) {
            lastPrecise = sample.capturedAtMs
            fallback?.cancel()
            fallback = null
        }
        mainHandler.post {
            if (wanted.visit !== visit || request != null && wanted !== request ||
                !sample.fresh(SystemClock.elapsedRealtime()) || access?.allowed != true ||
                !sample.isApproximate && access != MapsLocationAccess.PRECISE
            ) return@post
            if (liveNanos != null && onLiveFix != null) onLiveFix(sample, liveNanos) else onLocationFix(sample)
        }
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
    private suspend fun queryBeaconDbNetworkLocation(lm: LocationManager, request: Request, grant: MapsLocationAccess): MapsLocationFix? {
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
            if (wanted !== request || readAccess(lm) != grant || !currentCoroutineContext().isActive) return null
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
        const val NETWORK_GRACE_MS = 4_000L
        private const val WIFI_MAX_AGE_MS = 360_000L
    }
}
