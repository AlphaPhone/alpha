package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object MapsCloudContract {
    const val ACTION_PLATFORM_BROKER = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER"
    const val PLATFORM_BROKER_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaPlatformBroker"
    const val CLOUD_CALLBACK_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaCloudCallback"

    const val TRANSACTION_CLOUD_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 0
    const val CALLBACK_ON_RESPONSE = IBinder.FIRST_CALL_TRANSACTION + 0
    const val CALLBACK_ON_ERROR = IBinder.FIRST_CALL_TRANSACTION + 1

    const val PATH_CAPABILITIES = "/api/v1/maps/capabilities"
    const val PATH_PLACES_SEARCH = "/api/v1/maps/places/search"
    const val PATH_PLACES_DETAILS = "/api/v1/maps/places/details"
    const val PATH_ROUTES = "/api/v1/maps/routes"
    const val CONNECT_AWAIT_TIMEOUT_MS = 1_500L
    const val DEFAULT_TIMEOUT_MS = 8_000L
}

data class CloudProxyRequest(
    val callId: String,
    val method: String,
    val path: String,
    val queryJson: String = "{}",
    val headersJson: String = """{"content-type":"application/json"}""",
    val bodyJson: String? = null,
)

data class CloudProxyResponse(
    val callId: String,
    val status: Int,
    val bodyText: String,
    val errorCode: String? = null,
    val errorMessage: String? = null,
) {
    val isSuccess: Boolean
        get() = errorCode == null && status in 200..299
}

interface MapsCloudBrokerProbe {
    val isConnected: Boolean
    fun connect()
    fun disconnect()
    suspend fun awaitConnected(timeoutMs: Long = MapsCloudContract.CONNECT_AWAIT_TIMEOUT_MS): Boolean = isConnected
    suspend fun request(
        request: CloudProxyRequest,
        timeoutMs: Long = MapsCloudContract.DEFAULT_TIMEOUT_MS,
    ): CloudProxyResponse?
}

class AndroidMapsPlatformBrokerProbe(
    private val context: Context,
) : MapsCloudBrokerProbe {
    private val lock = Any()
    private var connection: ServiceConnection? = null
    private var bindSignal: CompletableDeferred<Boolean>? = null
    @Volatile
    private var remoteBinder: IBinder? = null
    @Volatile
    private var bound: Boolean = false

    override val isConnected: Boolean
        get() = bound && remoteBinder?.isBinderAlive == true

    override fun connect() {
        val signal: CompletableDeferred<Boolean>
        val conn: ServiceConnection
        val previous: ServiceConnection?
        synchronized(lock) {
            if (isConnected) return
            if (bound && bindSignal?.isActive == true) return
            signal = CompletableDeferred()
            bindSignal = signal
            conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    synchronized(lock) {
                        remoteBinder = service
                        bound = service != null
                        signal.complete(service != null)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    synchronized(lock) {
                        remoteBinder = null
                        bound = false
                        signal.complete(false)
                    }
                }

                override fun onBindingDied(name: ComponentName?) {
                    synchronized(lock) {
                        remoteBinder = null
                        bound = false
                        signal.complete(false)
                    }
                }

                override fun onNullBinding(name: ComponentName?) {
                    synchronized(lock) {
                        remoteBinder = null
                        bound = false
                        signal.complete(false)
                    }
                }
            }
            previous = connection
            connection = conn
        }
        if (previous != null) {
            runCatching { context.applicationContext.unbindService(previous) }
        }
        val intent = Intent(MapsCloudContract.ACTION_PLATFORM_BROKER).apply {
            setPackage(AlphaBinderContract.CORE_PACKAGE)
        }
        val ok = runCatching {
            context.applicationContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        synchronized(lock) {
            if (ok) {
                bound = true
            } else {
                bound = false
                if (connection === conn) {
                    connection = null
                }
                signal.complete(false)
                runCatching { context.applicationContext.unbindService(conn) }
            }
        }
    }

    override suspend fun awaitConnected(timeoutMs: Long): Boolean {
        if (isConnected) return true
        if (!bound) {
            connect()
        }
        if (isConnected) return true
        val signal = synchronized(lock) { bindSignal } ?: return isConnected
        val connected = withTimeoutOrNull(timeoutMs.coerceAtLeast(0L)) { signal.await() } == true
        return connected && isConnected
    }

    override fun disconnect() {
        val connToUnbind: ServiceConnection?
        synchronized(lock) {
            connToUnbind = connection
            connection = null
            remoteBinder = null
            bound = false
            bindSignal?.complete(false)
            bindSignal = null
        }
        if (connToUnbind != null) {
            runCatching { context.applicationContext.unbindService(connToUnbind) }
        }
    }

    override suspend fun request(request: CloudProxyRequest, timeoutMs: Long): CloudProxyResponse? {
        val binder = remoteBinder ?: return null
        if (!binder.isBinderAlive) return null

        val deferred = CompletableDeferred<CloudProxyResponse?>()
        val callbackStub = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                return when (code) {
                    MapsCloudContract.CALLBACK_ON_RESPONSE -> {
                        data.enforceInterface(MapsCloudContract.CLOUD_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val status = data.readInt()
                        data.readString()
                        val inlineBytes = data.createByteArray()
                        val pfd = if (data.readInt() != 0) {
                            ParcelFileDescriptor.CREATOR.createFromParcel(data)
                        } else {
                            null
                        }
                        val bytes = when {
                            pfd != null -> readPfd(pfd)
                            inlineBytes != null -> inlineBytes
                            else -> ByteArray(0)
                        }
                        deferred.complete(
                            CloudProxyResponse(
                                callId = callId,
                                status = status,
                                bodyText = String(bytes, StandardCharsets.UTF_8),
                            ),
                        )
                        true
                    }
                    MapsCloudContract.CALLBACK_ON_ERROR -> {
                        data.enforceInterface(MapsCloudContract.CLOUD_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val failCode = data.readString().orEmpty()
                        val message = data.readString().orEmpty()
                        deferred.complete(
                            CloudProxyResponse(
                                callId = callId,
                                status = 502,
                                bodyText = "",
                                errorCode = failCode,
                                errorMessage = message,
                            ),
                        )
                        true
                    }
                    else -> super.onTransact(code, data, reply, flags)
                }
            }
        }

        val dispatched = withContext(Dispatchers.IO) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                val bodyBytes = request.bodyJson?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
                data.writeInterfaceToken(MapsCloudContract.PLATFORM_BROKER_DESCRIPTOR)
                data.writeString(request.callId)
                data.writeString(request.method)
                data.writeString(request.path)
                data.writeString(request.queryJson)
                data.writeString(request.headersJson)
                data.writeByteArray(bodyBytes)
                data.writeInt(0)
                data.writeString(null)
                data.writeString(null)
                data.writeStrongBinder(callbackStub)
                val ok = binder.transact(MapsCloudContract.TRANSACTION_CLOUD_REQUEST, data, reply, 0)
                if (ok) reply.readException()
                ok
            } catch (_: RemoteException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
        if (!dispatched) return null
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private fun readPfd(pfd: ParcelFileDescriptor): ByteArray = pfd.use { descriptor ->
        FileInputStream(descriptor.fileDescriptor).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            var total = 0
            val maxBytes = 2 * 1024 * 1024
            while (total < maxBytes) {
                val read = input.read(buf)
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
            out.toByteArray()
        }
    }
}

enum class MapsDataSource(val label: String) {
    ALPHA_CLOUD("Alpha Cloud"),
    OPENSTREETMAP("OpenStreetMap"),
    DIRECT_GEODESIC("Offline Estimate"),
}

data class MapPlace(
    val id: String,
    val name: String,
    val address: String = "",
    val category: String = "",
    val point: GeoPoint,
    val providerId: String = "",
    val phone: String? = null,
    val website: String? = null,
    val openingHours: String? = null,
    val source: MapsDataSource = MapsDataSource.OPENSTREETMAP,
)

data class RouteStep(
    val instruction: String,
    val maneuver: String,
    val distanceMeters: Double,
    val point: GeoPoint,
)

data class RoutePlan(
    val mode: TravelMode,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val geometry: List<GeoPoint>,
    val steps: List<RouteStep>,
    val attribution: String,
    val source: MapsDataSource,
)

data class MapsSearchOutcome(
    val places: List<MapPlace>,
    val source: MapsDataSource,
    val attribution: String,
)

interface MapsHttpGateway {
    suspend fun getText(url: String): String?
}

class AndroidMapsHttpGateway : MapsHttpGateway {
    override suspend fun getText(url: String): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", AndroidMapsTileLoader.USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

interface MapsRemoteService {
    fun connect()
    fun disconnect()
    suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome
    suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan?
}

class HybridMapsRemoteService(
    private val cloudProbe: MapsCloudBrokerProbe,
    private val httpGateway: MapsHttpGateway = AndroidMapsHttpGateway(),
    private val connectAwaitTimeoutMs: Long = MapsCloudContract.CONNECT_AWAIT_TIMEOUT_MS,
) : MapsRemoteService {

    override fun connect() = cloudProbe.connect()

    override fun disconnect() = cloudProbe.disconnect()

    override suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) {
            return MapsSearchOutcome(emptyList(), MapsDataSource.OPENSTREETMAP, "")
        }

        val cloudReady = cloudProbe.isConnected || cloudProbe.awaitConnected(connectAwaitTimeoutMs)
        if (cloudReady) {
            val body = MapsJsonCodec.buildCloudSearchBody(cleaned, near)
            val resp = runCatching {
                cloudProbe.request(
                    CloudProxyRequest(
                        callId = nextCallId("maps-search"),
                        method = "POST",
                        path = MapsCloudContract.PATH_PLACES_SEARCH,
                        bodyJson = body,
                    ),
                )
            }.getOrNull()
            if (resp?.isSuccess == true) {
                val parsed = MapsJsonCodec.parseCloudSearchResponse(resp.bodyText)
                if (parsed != null) return parsed
            }
        }

        val url = MapsJsonCodec.buildNominatimSearchUrl(cleaned, near)
        val nominatimJson = httpGateway.getText(url)
        if (!nominatimJson.isNullOrBlank()) {
            val places = MapsJsonCodec.parseNominatimSearchResponse(nominatimJson)
            return MapsSearchOutcome(
                places = places,
                source = MapsDataSource.OPENSTREETMAP,
                attribution = "OpenStreetMap Nominatim",
            )
        }
        return MapsSearchOutcome(emptyList(), MapsDataSource.OPENSTREETMAP, "OpenStreetMap Nominatim")
    }

    override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? {
        val cloudReady = cloudProbe.isConnected || cloudProbe.awaitConnected(connectAwaitTimeoutMs)
        if (cloudReady) {
            val body = MapsJsonCodec.buildCloudRouteBody(from, to, mode)
            val resp = runCatching {
                cloudProbe.request(
                    CloudProxyRequest(
                        callId = nextCallId("maps-route"),
                        method = "POST",
                        path = MapsCloudContract.PATH_ROUTES,
                        bodyJson = body,
                    ),
                )
            }.getOrNull()
            if (resp?.isSuccess == true) {
                val parsed = MapsJsonCodec.parseCloudRouteResponse(resp.bodyText, mode)
                if (parsed != null) return parsed
            }
        }

        val osrmUrl = MapsJsonCodec.buildOsrmRouteUrl(from, to, mode)
        val osrmJson = httpGateway.getText(osrmUrl)
        if (!osrmJson.isNullOrBlank()) {
            val parsed = MapsJsonCodec.parseOsrmRouteResponse(osrmJson, mode)
            if (parsed != null) return parsed
        }

        val straightMeters = MapsProjection.haversineMeters(from, to)
        val estSeconds = (straightMeters / mode.avgMetersPerSec).coerceAtLeast(60.0)
        return RoutePlan(
            mode = mode,
            distanceMeters = straightMeters,
            durationSeconds = estSeconds,
            geometry = listOf(from, to),
            steps = listOf(
                RouteStep(
                    instruction = "Head toward destination (direct line estimate; routing server unreachable)",
                    maneuver = "depart",
                    distanceMeters = straightMeters,
                    point = from,
                ),
                RouteStep(
                    instruction = "Arrive at destination",
                    maneuver = "arrive",
                    distanceMeters = 0.0,
                    point = to,
                ),
            ),
            attribution = "Offline geodesic estimate",
            source = MapsDataSource.DIRECT_GEODESIC,
        )
    }

    private fun nextCallId(prefix: String): String =
        "$prefix-${UUID.randomUUID().toString().take(8)}"
}

object MapsJsonCodec {
    fun buildCloudSearchBody(query: String, near: GeoPoint?, limit: Int = 10): String = buildString {
        append("""{"query":"""").append(BinderJsonCodec.escape(query)).append("""","limit":""")
        append(limit)
        if (near != null) {
            append(""","near":{"latitude":""")
            append(String.format(Locale.US, "%.6f", near.latitude))
            append(""","longitude":""")
            append(String.format(Locale.US, "%.6f", near.longitude))
            append('}')
        }
        append('}')
    }

    fun buildCloudRouteBody(from: GeoPoint, to: GeoPoint, mode: TravelMode): String {
        return """{"from":{"latitude":${String.format(Locale.US, "%.6f", from.latitude)},"longitude":${String.format(Locale.US, "%.6f", from.longitude)}},"to":{"latitude":${String.format(Locale.US, "%.6f", to.latitude)},"longitude":${String.format(Locale.US, "%.6f", to.longitude)}},"mode":"${mode.wireName}"}"""
    }

    fun buildNominatimSearchUrl(query: String, near: GeoPoint?): String {
        val encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
        val base = "https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1&limit=8&q=$encoded"
        if (near == null) return base
        val delta = 0.25
        val left = MapsProjection.normalizeLongitude(near.longitude - delta)
        val right = MapsProjection.normalizeLongitude(near.longitude + delta)
        val top = MapsProjection.clampLatitude(near.latitude + delta)
        val bottom = MapsProjection.clampLatitude(near.latitude - delta)
        return String.format(Locale.US, "%s&viewbox=%.5f,%.5f,%.5f,%.5f", base, left, top, right, bottom)
    }

    fun buildOsrmRouteUrl(from: GeoPoint, to: GeoPoint, mode: TravelMode): String {
        return String.format(
            Locale.US,
            "https://router.project-osrm.org/route/v1/%s/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=true",
            mode.osrmProfile,
            from.longitude,
            from.latitude,
            to.longitude,
            to.latitude,
        )
    }

    fun parseCloudSearchResponse(json: String): MapsSearchOutcome? {
        val placesArray = extractArrayBlock(json, "places") ?: return null
        val attribution = BinderJsonCodec.extractStringField(json, "attribution") ?: "Alpha Cloud Maps"
        val defaultProvider = BinderJsonCodec.extractStringField(json, "providerId") ?: "alpha-cloud"
        val items = splitTopLevelObjects(placesArray).mapNotNull { obj ->
            val name = BinderJsonCodec.extractStringField(obj, "name") ?: return@mapNotNull null
            val coordObj = extractObjectBlock(obj, "coordinate") ?: return@mapNotNull null
            val lat = extractNumberField(coordObj, "latitude") ?: return@mapNotNull null
            val lng = extractNumberField(coordObj, "longitude") ?: return@mapNotNull null
            val id = BinderJsonCodec.extractStringField(obj, "id")
                ?: "cloud-${lat.hashCode()}-${lng.hashCode()}"
            val address = BinderJsonCodec.extractStringField(obj, "address").orEmpty()
            val providerId = BinderJsonCodec.extractStringField(obj, "providerId") ?: defaultProvider
            val categories = BinderJsonCodec.extractStringArrayField(obj, "categories")
            MapPlace(
                id = id,
                name = name,
                address = address,
                category = categories.firstOrNull().orEmpty(),
                point = GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lng)),
                providerId = providerId,
                phone = BinderJsonCodec.extractStringField(obj, "phone"),
                website = BinderJsonCodec.extractStringField(obj, "website"),
                openingHours = BinderJsonCodec.extractStringField(obj, "openingHours"),
                source = MapsDataSource.ALPHA_CLOUD,
            )
        }
        return MapsSearchOutcome(
            places = items,
            source = MapsDataSource.ALPHA_CLOUD,
            attribution = attribution,
        )
    }

    fun parseNominatimSearchResponse(json: String): List<MapPlace> {
        return splitTopLevelObjects(json).mapNotNull { obj ->
            val lat = (BinderJsonCodec.extractStringField(obj, "lat")?.toDoubleOrNull()
                ?: extractNumberField(obj, "lat")) ?: return@mapNotNull null
            val lon = (BinderJsonCodec.extractStringField(obj, "lon")?.toDoubleOrNull()
                ?: extractNumberField(obj, "lon")) ?: return@mapNotNull null
            val displayName = BinderJsonCodec.extractStringField(obj, "display_name").orEmpty()
            val name = BinderJsonCodec.extractStringField(obj, "name")
                ?.takeIf { it.isNotBlank() }
                ?: displayName.substringBefore(',').trim().ifBlank { MapsProjection.formatCoordinates(GeoPoint(lat, lon)) }
            val address = if (displayName.startsWith("$name,")) {
                displayName.removePrefix("$name,").trim()
            } else {
                displayName
            }
            val placeId = BinderJsonCodec.extractStringField(obj, "place_id")
                ?: extractNumberField(obj, "place_id")?.toLong()?.toString()
                ?: "osm-${lat.hashCode()}-${lon.hashCode()}"
            val category = BinderJsonCodec.extractStringField(obj, "type", "category").orEmpty()
            MapPlace(
                id = "osm-$placeId",
                name = name,
                address = address,
                category = category.replace('_', ' '),
                point = GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lon)),
                providerId = "osm-nominatim",
                source = MapsDataSource.OPENSTREETMAP,
            )
        }
    }

    fun parseCloudRouteResponse(json: String, requestedMode: TravelMode): RoutePlan? {
        val routesArray = extractArrayBlock(json, "routes") ?: return null
        val firstRoute = splitTopLevelObjects(routesArray).firstOrNull() ?: return null
        val distance = extractNumberField(firstRoute, "distanceMeters") ?: return null
        val duration = extractNumberField(firstRoute, "durationSeconds") ?: return null
        val attribution = BinderJsonCodec.extractStringField(firstRoute, "attribution")
            ?: BinderJsonCodec.extractStringField(json, "attribution")
            ?: "Alpha Cloud Maps"

        val geomArray = extractArrayBlock(firstRoute, "geometry").orEmpty()
        val geometry = splitTopLevelObjects(geomArray).mapNotNull { ptObj ->
            val lat = extractNumberField(ptObj, "latitude") ?: return@mapNotNull null
            val lng = extractNumberField(ptObj, "longitude") ?: return@mapNotNull null
            GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lng))
        }
        if (geometry.size < 2) return null

        val stepsArray = extractArrayBlock(firstRoute, "steps").orEmpty()
        val steps = splitTopLevelObjects(stepsArray).mapNotNull { stepObj ->
            val instruction = BinderJsonCodec.extractStringField(stepObj, "instruction") ?: return@mapNotNull null
            val coordObj = extractObjectBlock(stepObj, "coordinate")
            val lat = coordObj?.let { extractNumberField(it, "latitude") } ?: geometry.first().latitude
            val lng = coordObj?.let { extractNumberField(it, "longitude") } ?: geometry.first().longitude
            val stepMeters = extractNumberField(stepObj, "distanceMeters") ?: 0.0
            val maneuver = BinderJsonCodec.extractStringField(stepObj, "maneuver") ?: "straight"
            RouteStep(
                instruction = instruction,
                maneuver = maneuver,
                distanceMeters = stepMeters,
                point = GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lng)),
            )
        }

        return RoutePlan(
            mode = requestedMode,
            distanceMeters = distance,
            durationSeconds = duration,
            geometry = geometry,
            steps = steps.ifEmpty {
                listOf(
                    RouteStep("Follow highlighted route", "depart", distance, geometry.first()),
                    RouteStep("Arrive at destination", "arrive", 0.0, geometry.last()),
                )
            },
            attribution = attribution,
            source = MapsDataSource.ALPHA_CLOUD,
        )
    }

    fun parseOsrmRouteResponse(json: String, requestedMode: TravelMode): RoutePlan? {
        val routesArray = extractArrayBlock(json, "routes") ?: return null
        val firstRoute = splitTopLevelObjects(routesArray).firstOrNull() ?: return null
        val distance = extractNumberField(firstRoute, "distance") ?: return null
        val duration = extractNumberField(firstRoute, "duration") ?: return null

        val geomObj = extractObjectBlock(firstRoute, "geometry") ?: return null
        val coordsArray = extractArrayBlock(geomObj, "coordinates") ?: return null
        val geometry = parseLonLatPairs(coordsArray)
        if (geometry.size < 2) return null

        val legsArray = extractArrayBlock(firstRoute, "legs").orEmpty()
        val parsedSteps = mutableListOf<RouteStep>()
        for (legObj in splitTopLevelObjects(legsArray)) {
            val stepsArray = extractArrayBlock(legObj, "steps") ?: continue
            for (stepObj in splitTopLevelObjects(stepsArray)) {
                val maneuverObj = extractObjectBlock(stepObj, "maneuver") ?: continue
                val type = BinderJsonCodec.extractStringField(maneuverObj, "type").orEmpty()
                val modifier = BinderJsonCodec.extractStringField(maneuverObj, "modifier").orEmpty()
                val roadName = BinderJsonCodec.extractStringField(stepObj, "name").orEmpty()
                val stepDist = extractNumberField(stepObj, "distance") ?: 0.0
                val locArray = extractArrayBlock(maneuverObj, "location").orEmpty()
                val point = parseSingleLonLat(locArray) ?: geometry.first()
                parsedSteps += RouteStep(
                    instruction = formatOsrmInstruction(type, modifier, roadName),
                    maneuver = modifier.ifBlank { type.ifBlank { "straight" } },
                    distanceMeters = stepDist,
                    point = point,
                )
            }
        }

        return RoutePlan(
            mode = requestedMode,
            distanceMeters = distance,
            durationSeconds = duration,
            geometry = geometry,
            steps = parsedSteps.ifEmpty {
                listOf(
                    RouteStep("Start route", "depart", distance, geometry.first()),
                    RouteStep("Arrive at destination", "arrive", 0.0, geometry.last()),
                )
            },
            attribution = "Routing by OSRM / OpenStreetMap",
            source = MapsDataSource.OPENSTREETMAP,
        )
    }

    internal fun formatOsrmInstruction(type: String, modifier: String, roadName: String): String {
        val roadSuffix = if (roadName.isNotBlank()) " onto $roadName" else ""
        return when (type.lowercase(Locale.ROOT)) {
            "depart" -> if (roadName.isNotBlank()) "Start on $roadName" else "Depart toward route"
            "arrive" -> "Arrive at destination"
            "roundabout", "rotary" -> if (roadName.isNotBlank()) "Take roundabout onto $roadName" else "Enter roundabout"
            "merge" -> "Merge$roadSuffix"
            "on ramp", "off ramp" -> "Take ramp$roadSuffix"
            else -> {
                val dir = modifier.replace('_', ' ').trim()
                when {
                    dir.isNotEmpty() -> "${dir.replaceFirstChar { it.uppercase() }}$roadSuffix"
                    roadName.isNotBlank() -> "Continue on $roadName"
                    else -> "Continue straight"
                }
            }
        }
    }

    private fun parseLonLatPairs(arrayContent: String): List<GeoPoint> {
        val pairRegex = Regex("""\[\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*]""")
        return pairRegex.findAll(arrayContent).mapNotNull { match ->
            val lon = match.groupValues[1].toDoubleOrNull() ?: return@mapNotNull null
            val lat = match.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
            GeoPoint(MapsProjection.clampLatitude(lat), MapsProjection.normalizeLongitude(lon))
        }.toList()
    }

    private fun parseSingleLonLat(arrayContent: String): GeoPoint? {
        val numRegex = Regex("""-?\d+(?:\.\d+)?""")
        val nums = numRegex.findAll(arrayContent).mapNotNull { it.value.toDoubleOrNull() }.toList()
        if (nums.size < 2) return null
        return GeoPoint(MapsProjection.clampLatitude(nums[1]), MapsProjection.normalizeLongitude(nums[0]))
    }

    internal fun extractNumberField(json: String, key: String): Double? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)""")
        val match = pattern.find(json) ?: return null
        return match.groupValues[1].toDoubleOrNull()
    }

    internal fun extractArrayBlock(json: String, key: String): String? =
        extractDelimitedBlock(json, key, '[', ']')

    internal fun extractObjectBlock(json: String, key: String): String? =
        extractDelimitedBlock(json, key, '{', '}')

    private fun extractDelimitedBlock(json: String, key: String, open: Char, close: Char): String? {
        val keyRegex = Regex(""""${Regex.escape(key)}"\s*:\s*""")
        val match = keyRegex.find(json) ?: return null
        val start = match.range.last + 1
        if (start >= json.length || json[start] != open) return null
        var inString = false
        var escaped = false
        var depth = 0
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                open -> depth += 1
                close -> {
                    depth -= 1
                    if (depth == 0) {
                        return json.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    internal fun splitTopLevelObjects(json: String): List<String> {
        val objects = mutableListOf<String>()
        var inString = false
        var escaped = false
        var depth = 0
        var start = -1
        for (i in json.indices) {
            val ch = json[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth += 1
                }
                '}' -> {
                    if (depth > 0) {
                        depth -= 1
                        if (depth == 0 && start >= 0) {
                            objects += json.substring(start, i + 1)
                            start = -1
                        }
                    }
                }
            }
        }
        return objects
    }
}
