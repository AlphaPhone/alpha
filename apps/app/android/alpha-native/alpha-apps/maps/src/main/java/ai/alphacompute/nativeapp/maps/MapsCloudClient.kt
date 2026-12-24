package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.requestPlatformCloud
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.PfdStreams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object MapsCloudContract {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val PATH_CAPABILITIES = "/api/v1/maps/capabilities"
    const val PATH_PLACES_SEARCH = "/api/v1/maps/places/search"
    const val PATH_PLACES_DETAILS = "/api/v1/maps/places/details"
    const val PATH_ROUTES = "/api/v1/maps/routes"
    const val PATH_TILES_PREFIX = "/api/v1/maps/tiles/"
    const val PATH_TILES_VIEWPORT = "/api/v1/maps/tiles/viewport"
    const val TILE_URL_TEMPLATE = "/api/v1/maps/tiles/{z}/{x}/{y}"
    const val TILE_KEEP_LIMIT_SECONDS = 86_400
    const val TILE_RETRY_LIMIT_MS = 3_000L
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
    val resident: ResidentSession? = null,
    val expectsBinary: Boolean = false,
)

data class CloudProxyResponse(
    val callId: String,
    val status: Int,
    val bodyText: String,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val retryAfter: String? = null,
    val bodyBytes: ByteArray? = null,
    val contentType: String? = null,
    val cacheControl: String? = null,
) {
    val isSuccess: Boolean
        get() = errorCode == null && status in 200..299
}

data class CloudTileConfig(
    val tileSize: Int = 256,
    val minZoom: Int = 0,
    val maxZoom: Int = 22,
    val attribution: String = "",
)

data class MapsCloudSurface(
    val providerId: String,
    val google: Boolean,
    val attribution: String,
    val tiles: CloudTileConfig?,
    val modes: Set<TravelMode> = emptySet(),
    val disclosureLines: List<String> = emptyList(),
) {
    val drawsCloudMap: Boolean get() = tiles != null
    val drawsGoogleMap: Boolean get() = google && tiles != null
}

data class CloudTileAnswer(
    val bytes: ByteArray,
    val maxAgeSeconds: Int,
    val contentType: String? = null,
)

interface MapsCloudBrokerProbe {
    val isConnected: Boolean
    val bindingIdentity: Any? get() = if (isConnected) this else null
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
    private val isCurrent: () -> Boolean = { true },
) : MapsCloudBrokerProbe {
    private val lock = Any()
    private var connection: Binding? = null
    private val attached = MutableStateFlow<Any?>(null)
    internal val bindings = attached.asStateFlow()

    private inner class Binding : ServiceConnection {
        val signal = CompletableDeferred<Boolean>()
        var binder: IBinder? = null

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val trusted = name?.packageName == AlphaBinderContract.CORE_PACKAGE &&
                service?.isBinderAlive == true && AlphaCrossAppIntents.hasTrustedCore(context)
            synchronized(lock) {
                if (connection !== this) return
                binder = service.takeIf { trusted }
                attached.value = binder?.let { Any() }
                signal.complete(trusted)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) {
                if (connection !== this) return
                binder = null
                signal.complete(false)
                attached.value = null
            }
        }

        override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)
    }

    override val isConnected: Boolean get() = bindingIdentity != null
    override val bindingIdentity: Any?
        get() = synchronized(lock) { attached.value?.takeIf { connection?.binder?.isBinderAlive == true } }

    override fun connect() {
        val next = Binding()
        val previous = synchronized(lock) {
            if (isConnected || connection?.signal?.isActive == true) return
            connection.also {
                connection = next
                attached.value = null
            }
        }
        previous?.let(::release)
        val intent = Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER).setPackage(AlphaBinderContract.CORE_PACKAGE)
        val bound = runCatching {
            AlphaCrossAppIntents.hasTrustedCore(context) &&
                context.applicationContext.bindService(intent, next, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        synchronized(lock) {
            if (connection === next) {
                if (bound) return
                connection = null
            }
        }
        release(next)
    }

    override suspend fun awaitConnected(timeoutMs: Long): Boolean {
        connect()
        val current = synchronized(lock) { connection } ?: return false
        if (withTimeoutOrNull(timeoutMs) { current.signal.await() } != true) return false
        return synchronized(lock) { connection === current && isConnected }
    }

    override fun disconnect() {
        val previous = synchronized(lock) {
            connection.also {
                connection = null
                attached.value = null
            }
        }
        previous?.let(::release)
    }

    private fun release(binding: Binding) {
        binding.signal.complete(false)
        runCatching { context.applicationContext.unbindService(binding) }
    }

    override suspend fun request(request: CloudProxyRequest, timeoutMs: Long): CloudProxyResponse? {
        val binding: Binding
        val binder: IBinder
        val token: Any
        synchronized(lock) {
            binding = connection ?: return null
            binder = binding.binder ?: return null
            token = attached.value ?: return null
        }
        fun current() = synchronized(lock) {
            attached.value === token && connection === binding && binding.binder === binder && binder.isBinderAlive && isCurrent()
        }

        val frame = BrokerRequestFrame(
            request.callId,
            request.method,
            request.path,
            request.bodyJson,
            request.headersJson,
            expectsBinary = request.expectsBinary,
        )
        val response = frame.requestPlatformCloud(
            binder, request.queryJson, timeoutMs, MapsCloudContract.MAX_BYTES, request.resident, ::current,
        )
            ?: return null
        return CloudProxyResponse(
            callId = response.callId,
            status = if (response.errorCode == null) response.status else 502,
            bodyText = response.bodyJson,
            errorCode = response.errorCode,
            errorMessage = response.errorMessage,
            retryAfter = response.retryAfter,
            bodyBytes = response.bodyBytes,
            contentType = response.contentType,
            cacheControl = response.cacheControl,
        )
    }
}

enum class MapsDataSource(val label: String) {
    ALPHA_CLOUD("Alpha Cloud"),
    OPENSTREETMAP("OpenStreetMap"),
    DIRECT_GEODESIC("Offline Estimate"),
}

// spec/app/maps/index.md, "The place on the card is saved under a name, renamed under another, or forgotten"
internal fun String.isGoogleProvider(): Boolean {
    val key = trim().lowercase(Locale.ROOT).replace('_', '-').replace('.', '-')
    return key == "google" || key.startsWith("google-") || key == "eliza-cloud-google" || key == "googlemaps" || key == "googleplaces"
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
    val google: Boolean = providerId.isGoogleProvider(),
    val unverifiedReference: Boolean = false,
    val savedId: String? = null,
    val localPin: Boolean = false,
) {
    internal val canRequestDirections get() = !google && !unverifiedReference
    internal val canKeepOrShare get() = !google && !unverifiedReference && providerId != "eliza-cloud"
}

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
    val google: Boolean = attribution.contains("Google Maps", ignoreCase = true),
    val providerId: String = "",
    val mixedProvider: Boolean = false,
) {
    internal val validPreview = distanceMeters.isFinite() && distanceMeters >= 0 &&
        durationSeconds.isFinite() && durationSeconds >= 0 && geometry.size >= 2 && geometry.all { it.valid() } &&
        steps.all { it.point.valid() && it.instruction.isNotBlank() && it.distanceMeters.isFinite() && it.distanceMeters >= 0 }

    // spec/app/maps/navigation.md, "Only the newest request's answer is taken, and a route has at least one turn"
    val supportsGuidance = validPreview && !google && source != MapsDataSource.DIRECT_GEODESIC &&
        (source != MapsDataSource.OPENSTREETMAP || mode != TravelMode.TRANSIT) &&
        distanceMeters > 0 && durationSeconds > 0 && steps.isNotEmpty() && geometry.any { it != geometry.first() }

    internal fun supportsGuidanceOn(activeGoogleProvider: String?): Boolean =
        if (!google) supportsGuidance
        else validPreview && !mixedProvider && activeGoogleProvider != null &&
            activeGoogleProvider.isGoogleProvider() &&
            providerId == activeGoogleProvider &&
            source == MapsDataSource.ALPHA_CLOUD &&
            distanceMeters > 0 && durationSeconds > 0 && steps.isNotEmpty() &&
            geometry.any { it != geometry.first() }
}

data class MapsSearchOutcome(
    val places: List<MapPlace>,
    val source: MapsDataSource,
    val attribution: String,
)

interface MapsHttpGateway {
    suspend fun getText(url: String): String?
}

class AndroidMapsHttpGateway(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : MapsHttpGateway {
    override suspend fun getText(url: String): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val target = URL(url)
            if (target.protocol != "https" || target.userInfo != null || target.port != -1 ||
                target.host !in setOf("nominatim.openstreetmap.org", "router.project-osrm.org")
            ) return@withContext null
            ensureActive()
            conn = open(target)
            conn.requestMethod = "GET"
            conn.connectTimeout = 6_000
            conn.readTimeout = 8_000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", AndroidMapsTileLoader.USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode !in 200..299 || conn.contentLengthLong > MapsCloudContract.MAX_BYTES) {
                return@withContext null
            }
            ensureActive()
            conn.inputStream.use { PfdStreams.readBounded(it, MapsCloudContract.MAX_BYTES) }
                .toString(StandardCharsets.UTF_8)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

/** An explicit search area constrains both provider requests and the places the user sees. */
class MapsSearchArea(val center: GeoPoint, val query: String) {
    private val amenity = amenityFor(query)
    val categorySearch: Boolean get() = amenity != null
    val nominatimQuery: String get() = amenity?.let { "[$it]" } ?: query
    /** Nominatim requires a small bounded viewbox for amenity searches. */
    val halfSpan: Double get() = if (categorySearch) 0.01 else DEFAULT_HALF_SPAN

    fun contains(point: GeoPoint): Boolean =
        center.valid() && point.valid() &&
            abs(point.latitude - center.latitude) <= halfSpan &&
            abs(MapsProjection.normalizeLongitude(point.longitude - center.longitude)) <= halfSpan

    fun constrain(result: MapsSearchOutcome) = result.copy(places = result.places.filter { contains(it.point) })

    companion object {
        const val DEFAULT_HALF_SPAN = 0.25

        internal fun amenityFor(query: String): String? = when (
            query.trim().lowercase(Locale.ROOT).removeSuffix(" near me").removeSuffix(" nearby")
        ) {
            "coffee", "cafe", "café" -> "cafe"
            "food", "restaurant" -> "restaurant"
            "gas station" -> "fuel"
            "pharmacy" -> "pharmacy"
            "groceries" -> "supermarket"
            "gym" -> "fitness_centre"
            else -> null
        }
    }
}

private val placeIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9:._-]{0,255}")
private val selectionHandle = Regex("maps_[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
internal val openPlaceProviders = setOf("osm", "osm-nominatim", "eliza-cloud-osm")

interface MapsRemoteService {
    fun connect()
    fun disconnect()
    suspend fun searchPlaces(query: String, near: GeoPoint?): MapsSearchOutcome
    suspend fun readPlace(id: String): MapPlace? = null
    suspend fun readPlace(id: String, activeGoogleProvider: String?): MapPlace? = readPlace(id)

    /** A supplied search area is a constraint. The map or phone position alone is only a hint. */
    suspend fun searchAround(area: MapsSearchArea): MapsSearchOutcome =
        area.constrain(searchPlaces(area.query, area.center))
    suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan?
}

// spec/app/maps/connection.md, "A wait Cloud names holds every Maps request back until it ends: a rate limit for at most a day, a spent allowance for at most 400 days, and any other wait one minute"
internal class MapsCloudWaiting : IOException()

internal data class MapsCloudWait(val untilElapsedMs: Long, val notice: String)

private fun retryAt(header: String?, now: Long): Long? {
    val value = header?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 } ?: return null
    if (value.all { it in '0'..'9' }) {
        val seconds = value.toLongOrNull() ?: return null
        return if (seconds > (Long.MAX_VALUE - now) / 1_000L) null else now + seconds * 1_000L
    }
    return try {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

internal fun CloudProxyResponse.cloudWait(now: Long, elapsed: Long): MapsCloudWait? {
    if (errorCode != null || status == 502 || (status != 402 && status != 429 && status !in 500..599)) return null
    val body = try {
        JSONObject(bodyText)
    } catch (_: JSONException) {
        null
    }
    val code = body?.opt("error") as? String
    fun timestamp(name: String): Long? = when (val time = body?.opt(name)) {
        is Long -> time
        is Int -> time.toLong()
        else -> null
    }?.takeIf { it in 1L..9_007_199_254_740_991L }
    fun bounded(at: Long?, limit: Long): Long {
        if (at == null || at <= now || at - now > limit * 1_000L) return 60L
        return (at - now + 999L) / 1_000L
    }
    if (status == 402) {
        if (code != "allowance_exhausted") return null
        val seconds = bounded(timestamp("resetsAt"), 34_560_000L)
        return MapsCloudWait(elapsed + seconds * 1_000L, "Maps limit reached · resets in ${(seconds + 86_399) / 86_400}d")
    }
    val until = timestamp("retryAt")?.takeIf { code != null } ?: retryAt(retryAfter, now)
    if (status == 429) {
        val seconds = bounded(until, 86_400L)
        return MapsCloudWait(elapsed + seconds * 1_000L, "Limit reached · retry in ${(seconds + 59) / 60}m")
    }
    if (until == null || (status == 503 && body?.opt("reason") == "google_not_configured")) return null
    return MapsCloudWait(elapsed + 60_000L, "Limit reached · retry later")
}

internal class MapsCategoryProvider(
    val owner: MapsVisits.Visit,
    val available: () -> Boolean,
    val lookup: suspend (String, GeoPoint?) -> MapsSearchOutcome,
)

class HybridMapsRemoteService(
    private val cloudProbe: MapsCloudBrokerProbe,
    private val httpGateway: MapsHttpGateway = AndroidMapsHttpGateway(),
    private val connectAwaitTimeoutMs: Long = MapsCloudContract.CONNECT_AWAIT_TIMEOUT_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val isCurrent: () -> Boolean = { true },
) : MapsRemoteService {

    @Volatile private var visit = Any()
    private val waiting = MutableStateFlow<MapsCloudWait?>(null)
    internal val cloudWait = waiting.asStateFlow()

    // A temporary disconnect ends the request, but does not reset the account's wait.
    @Synchronized
    internal fun forgetAccount() {
        visit = Any()
        waiting.value = null
    }

    internal fun expireWait() {
        val wait = waiting.value ?: return
        if (wait.untilElapsedMs <= elapsedMs()) waiting.compareAndSet(wait, null)
    }

    private fun requireAvailable() {
        expireWait()
        if (waiting.value != null) throw MapsCloudWaiting()
    }

    override fun connect() = cloudProbe.connect()

    override fun disconnect() {
        visit = Any()
        cloudProbe.disconnect()
    }

    private suspend fun requireCurrent(started: Any) {
        currentCoroutineContext().ensureActive()
        if (visit !== started || !isCurrent()) throw CancellationException("Maps visit ended")
    }

    private suspend fun requestCloud(
        started: Any,
        prefix: String,
        path: String,
        body: String?,
        resident: ResidentSession? = null,
        bypassWait: Boolean = false,
        idempotent: Boolean = true,
    ): String? {
        requireCurrent(started)
        if (!bypassWait) requireAvailable()
        val response = try {
            if (cloudProbe.isConnected || (resident == null || body == null) && cloudProbe.awaitConnected(connectAwaitTimeoutMs)) {
                requireCurrent(started)
                if (!bypassWait) requireAvailable()
                val key = UUID.randomUUID()
                val headers = if (idempotent) {
                    """{"content-type":"application/json","Idempotency-Key":"$key"}"""
                } else {
                    """{"content-type":"application/json"}"""
                }
                val request = if (body == null) CloudProxyRequest("$prefix-$key", "GET", path, resident = resident) else CloudProxyRequest(
                    "$prefix-$key", "POST", path, bodyJson = body, resident = resident,
                    headersJson = headers,
                )
                cloudProbe.request(request)?.takeIf { it.callId == request.callId }
            } else null
        } catch (held: MapsCloudWaiting) {
            throw held
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        requireCurrent(started)
        if (response?.isSuccess == true) return response.bodyText
        val wait = response?.cloudWait(nowMs(), elapsedMs())
        if (wait != null) recordWait(started, wait)
        // A named refusal must not send the same query or coordinates to a fallback provider.
        if (!bypassWait) requireAvailable()
        return null
    }

    private fun recordWait(started: Any, wait: MapsCloudWait) {
        synchronized(this) {
            if (visit !== started || !isCurrent()) throw CancellationException("Maps visit ended")
            if (wait.untilElapsedMs > (waiting.value?.untilElapsedMs ?: 0L)) waiting.value = wait
        }
    }

    // spec/app/maps/connection.md, "Only the newest read's answer is taken, while signed in, and a healthy answer installs the provider for that account"
    internal suspend fun loadCapabilities(resident: ResidentSession? = null): MapsCloudSurface? {
        val started = visit
        val body = try {
            requestCloud(started, "maps-coverage", MapsCloudContract.PATH_CAPABILITIES, null, resident, bypassWait = true)
        } catch (_: MapsCloudWaiting) {
            null
        } ?: return null
        return MapsJsonCodec.parseCloudCapabilities(body)
    }

    private suspend fun sendTileRequest(started: Any, coord: TileCoord, resident: ResidentSession?): CloudProxyResponse? {
        return try {
            if (cloudProbe.isConnected || cloudProbe.awaitConnected(connectAwaitTimeoutMs)) {
                requireCurrent(started)
                expireWait()
                if (waiting.value != null) return null
                val key = UUID.randomUUID()
                val request = CloudProxyRequest(
                    callId = "maps-tile-$key",
                    method = "GET",
                    path = "${MapsCloudContract.PATH_TILES_PREFIX}${coord.z}/${coord.x}/${coord.y}",
                    headersJson = """{"Idempotency-Key":"$key"}""",
                    resident = resident,
                    expectsBinary = true,
                )
                cloudProbe.request(request)?.takeIf { it.callId == request.callId }
            } else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun shortTileRetryWaitMs(response: CloudProxyResponse): Long? {
        if (response.errorCode != null || response.status != 503) return null
        val now = nowMs()
        val body = try {
            JSONObject(response.bodyText)
        } catch (_: JSONException) {
            null
        }
        val bodyUntil = when (val time = body?.opt("retryAt")) {
            is Long -> time
            is Int -> time.toLong()
            else -> null
        }?.takeIf { it in 1L..9_007_199_254_740_991L }
        val until = bodyUntil ?: retryAt(response.retryAfter, now) ?: return null
        if (until <= 0L || until - now > MapsCloudContract.TILE_RETRY_LIMIT_MS) return null
        return (until - now).coerceAtLeast(0L)
    }

    // spec/app/maps/connection.md, "A tile is kept only in memory, only as long as Cloud's answer to it allows, and is forgotten with the account"
    // spec/app/maps/connection.md, "A tile Cloud cannot answer yet is asked again once, when the short wait it names ends"
    internal suspend fun fetchCloudTile(coord: TileCoord, resident: ResidentSession? = null): CloudTileAnswer? {
        val started = visit
        requireCurrent(started)
        expireWait()
        if (waiting.value != null) return null
        var response = sendTileRequest(started, coord, resident) ?: return null
        requireCurrent(started)
        if (!response.isSuccess) {
            val retryWaitMs = shortTileRetryWaitMs(response)
            if (retryWaitMs != null) {
                delay(retryWaitMs)
                requireCurrent(started)
                expireWait()
                if (waiting.value != null) return null
                response = sendTileRequest(started, coord, resident) ?: return null
                requireCurrent(started)
            }
        }
        if (response.isSuccess) {
            val bytes = response.bodyBytes?.takeIf { it.isNotEmpty() } ?: return null
            return CloudTileAnswer(
                bytes = bytes,
                maxAgeSeconds = MapsJsonCodec.parseCacheMaxAgeSeconds(response.cacheControl),
                contentType = response.contentType,
            )
        }
        // spec/app/maps/connection.md: a tile's rate limit/503 affects that tile alone; only allowance_exhausted (402) holds Maps.
        if (response.status == 402) {
            response.cloudWait(nowMs(), elapsedMs())?.let { recordWait(started, it) }
        }
        return null
    }

    // spec/app/maps/credits.md, "When the camera settles outside the area the shown copyright covers, the copyright is asked for that view, and within it nothing changes"
    internal suspend fun fetchViewportCopyright(
        zoom: Int,
        north: Double,
        south: Double,
        east: Double,
        west: Double,
        expectedProviderId: String,
        resident: ResidentSession? = null,
    ): String? {
        val started = visit
        val body = try {
            requestCloud(
                started,
                "maps-viewport",
                MapsCloudContract.PATH_TILES_VIEWPORT,
                MapsJsonCodec.buildViewportBody(zoom, north, south, east, west),
                resident,
                idempotent = false,
            )
        } catch (_: MapsCloudWaiting) {
            null
        } ?: return null
        return MapsJsonCodec.parseViewportCopyright(body, expectedProviderId)
    }

    // spec/app/maps/index.md, "A place's details are read from its provider once it is on the card, and shown only while it still is"
    override suspend fun readPlace(id: String): MapPlace? = readPlace(id, null)

    override suspend fun readPlace(id: String, activeGoogleProvider: String?): MapPlace? {
        if (!placeIdPattern.matches(id) || selectionHandle.matches(id) || id.startsWith("coordinates:")) return null
        val body = requestCloud(visit, "maps-details", MapsCloudContract.PATH_PLACES_DETAILS, """{"id":"$id"}""") ?: return null
        return MapsJsonCodec.parseCloudPlace(body, activeGoogleProvider)
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    internal suspend fun watchCategories(
        owner: MapsVisits.Visit, bindings: StateFlow<Any?>, show: (MapsCategoryProvider?) -> Unit,
    ) {
        if (owner.session == null) return
        val started = visit
        bindings.collectLatest { binding ->
            show(null)
            if (started !== visit || !isCurrent() || waiting.value != null) return@collectLatest
            if (binding == null) {
                cloudProbe.connect()
            } else if (binding === cloudProbe.bindingIdentity) {
                val provider = categories(owner) ?: return@collectLatest
                if (binding === cloudProbe.bindingIdentity && provider.available()) show(provider)
            }
        }
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    internal suspend fun categories(owner: MapsVisits.Visit): MapsCategoryProvider? {
        if (owner.session == null || waiting.value != null) return null
        val started = visit
        val body = try {
            requestCloud(started, "maps-coverage", MapsCloudContract.PATH_CAPABILITIES, null, owner.session)
        } catch (_: MapsCloudWaiting) {
            null
        } ?: return null
        val provider = MapsJsonCodec.searchProvider(body) ?: return null
        val binding = cloudProbe.bindingIdentity ?: return null
        fun ready() = started === visit && isCurrent() && cloudProbe.bindingIdentity === binding && waiting.value == null
        if (!ready()) return null
        return MapsCategoryProvider(owner, ::ready) { query, near ->
            if (!ready()) throw IOException()
            val answer = requestCloud(started, "maps-search", MapsCloudContract.PATH_PLACES_SEARCH,
                MapsJsonCodec.buildCloudSearchBody(query, near), owner.session) ?: throw IOException()
            if (!ready()) throw IOException()
            val result = MapsJsonCodec.parseCloudSearchResponse(answer, provider) ?: throw IOException()
            if (near == null) result else MapsSearchArea(near, query).constrain(result)
        }
    }

    override suspend fun searchPlaces(query: String, near: GeoPoint?) = search(query, near, area = null)

    override suspend fun searchAround(area: MapsSearchArea) = search(area.query, area.center, area)

    private suspend fun search(query: String, near: GeoPoint?, area: MapsSearchArea?): MapsSearchOutcome {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) {
            return MapsSearchOutcome(emptyList(), MapsDataSource.OPENSTREETMAP, "")
        }

        val started = visit
        val cloud = requestCloud(started, "maps-search", MapsCloudContract.PATH_PLACES_SEARCH, MapsJsonCodec.buildCloudSearchBody(cleaned, near))
            ?.let { MapsJsonCodec.parseCloudSearchResponse(it) }
        if (cloud != null) {
            if (area == null || cloud.places.isEmpty()) return cloud
            val local = area.constrain(cloud)
            if (local.places.isNotEmpty()) return local
        }

        val url = MapsJsonCodec.buildNominatimSearchUrl(cleaned, near, area)
        requireCurrent(started)
        val nominatimJson = httpGateway.getText(url)
        requireCurrent(started)
        if (!nominatimJson.isNullOrBlank()) {
            val places = MapsJsonCodec.parseNominatimSearchResponse(nominatimJson, near)
            val result = MapsSearchOutcome(places, MapsDataSource.OPENSTREETMAP, "OpenStreetMap Nominatim")
            return area?.constrain(result) ?: result
        }
        if (cloud == null) throw IOException()
        return MapsSearchOutcome(emptyList(), MapsDataSource.OPENSTREETMAP, "OpenStreetMap Nominatim")
    }

    override suspend fun fetchRoute(from: GeoPoint, to: GeoPoint, mode: TravelMode): RoutePlan? {
        if (!from.valid() || !to.valid()) return null
        val started = visit
        requestCloud(started, "maps-route", MapsCloudContract.PATH_ROUTES, MapsJsonCodec.buildCloudRouteBody(from, to, mode))
            ?.let { MapsJsonCodec.parseCloudRouteResponse(it, from, to, mode) }?.let { return it }

        requireCurrent(started)
        val osrmJson = if (mode == TravelMode.TRANSIT) null
            else httpGateway.getText(MapsJsonCodec.buildOsrmRouteUrl(from, to, mode))
        requireCurrent(started)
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
            steps = emptyList(),
            attribution = "Offline geodesic estimate",
            source = MapsDataSource.DIRECT_GEODESIC,
        )
    }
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

    private fun Double.routeNumber() = String.format(Locale.US, "%.6f", this)

    private fun GeoPoint.routePointJson() =
        """{"latitude":${latitude.routeNumber()},"longitude":${longitude.routeNumber()}}"""

    fun buildCloudRouteBody(from: GeoPoint, to: GeoPoint, mode: TravelMode) =
        """{"from":${from.routePointJson()},"to":${to.routePointJson()},"mode":"${mode.wireName}"}"""

    fun buildNominatimSearchUrl(query: String, near: GeoPoint?, area: MapsSearchArea? = null): String {
        val delta = area?.halfSpan ?: MapsSearchArea.DEFAULT_HALF_SPAN
        val center = near?.takeIf { it.valid() && it.longitude - delta >= -180.0 && it.longitude + delta <= 180.0 }
        val term = if (center != null && area != null) area.nominatimQuery else query.trim()
        val encoded = URLEncoder.encode(term, StandardCharsets.UTF_8.name())
        val base = "https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1&limit=8&q=$encoded"
        if (center == null) return base
        val left = center.longitude - delta
        val right = center.longitude + delta
        val top = (center.latitude + delta).coerceAtMost(90.0)
        val bottom = (center.latitude - delta).coerceAtLeast(-90.0)
        val url = String.format(Locale.US, "%s&viewbox=%.5f,%.5f,%.5f,%.5f", base, left, top, right, bottom)
        return if (area != null) "$url&bounded=1" else url
    }

    fun buildOsrmRouteUrl(from: GeoPoint, to: GeoPoint, mode: TravelMode): String {
        require(mode != TravelMode.TRANSIT)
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

    private fun cloudObject(json: String): JSONObject? = try {
        JSONObject(json)
    } catch (_: JSONException) {
        null
    }

    private fun JSONObject.text(key: String) = (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    private fun JSONObject.number(key: String) = (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun JSONObject.googleData() = text("providerId").orEmpty().isGoogleProvider() ||
        text("provider").orEmpty().isGoogleProvider() || text("attribution")?.contains("Google Maps", ignoreCase = true) == true

    private fun JSONObject.openSource(provider: String): Boolean =
        provider in openPlaceProviders && opt("providerId") == provider &&
            (!has("provider") || opt("provider") == provider) &&
            text("attribution")?.contains("Google", ignoreCase = true) == false

    private fun JSONObject.googleSource(provider: String, expectedProvider: String): Boolean =
        provider == expectedProvider && provider.isGoogleProvider() && opt("providerId") == provider &&
            (!has("provider") || opt("provider") == provider)

    private fun JSONObject.point(): GeoPoint? {
        val lat = number("latitude") ?: return null
        val lng = number("longitude") ?: return null
        return GeoPoint(lat, lng).takeIf { it.valid() }
    }

    private fun JSONObject.wholeInt(key: String, default: Int): Int? {
        if (!has(key)) return default
        val raw = opt(key) as? Number ?: return null
        val value = raw.toDouble()
        if (!value.isFinite() || value != floor(value) || value < Int.MIN_VALUE || value > Int.MAX_VALUE) return null
        return value.toInt()
    }

    internal fun parseCloudCapabilities(json: String): MapsCloudSurface? {
        val coverage = cloudObject(json) ?: return null
        if (coverage.opt("available") != true) return null
        val providerId = coverage.text("providerId") ?: return null
        if (coverage.has("provider") && coverage.opt("provider") != providerId) return null
        val caps = coverage.optJSONObject("capabilities") ?: return null
        val rawModes = caps.optJSONArray("modes")
        val modes = buildSet {
            if (rawModes != null) {
                for (i in 0 until rawModes.length()) {
                    val modeStr = rawModes.opt(i) as? String ?: continue
                    TravelMode.fromWire(modeStr)?.let(::add)
                }
            }
        }
        if (modes.isEmpty()) return null
        val sources = coverage.optJSONObject("sources")
        val google = providerId.isGoogleProvider() ||
            sources?.text("data")?.equals("Google Maps", ignoreCase = true) == true ||
            coverage.text("attribution")?.contains("Google Maps", ignoreCase = true) == true
        val tilesObj = coverage.optJSONObject("tiles")
        val tiles = if (caps.opt("map") == true && tilesObj != null) {
            val size = tilesObj.wholeInt("tileSize", 256)
            val minZ = tilesObj.wholeInt("minZoom", 0)
            val maxZ = tilesObj.wholeInt("maxZoom", 22)
            val templateOk = !tilesObj.has("urlTemplate") ||
                tilesObj.text("urlTemplate") == MapsCloudContract.TILE_URL_TEMPLATE
            if (!templateOk || (size != 256 && size != 512) ||
                minZ == null || maxZ == null || minZ !in 0..22 || maxZ !in 0..22 || minZ > maxZ
            ) null else {
                CloudTileConfig(
                    tileSize = size,
                    minZoom = minZ,
                    maxZoom = maxZ,
                    attribution = tilesObj.text("attribution").orEmpty(),
                )
            }
        } else null
        val disclosureLines = buildList {
            val recipients = coverage.optJSONObject("disclosure")?.optJSONArray("recipients")
            if (recipients != null) {
                for (i in 0 until recipients.length()) {
                    val rec = recipients.optJSONObject(i) ?: continue
                    val name = rec.text("name") ?: continue
                    val op = rec.text("operator")
                    add(if (op != null && !op.equals(name, ignoreCase = true)) "$name · $op" else name)
                }
            }
        }
        val attribution = coverage.text("attribution") ?: if (google) "Google Maps" else "Alpha Cloud Maps"
        return MapsCloudSurface(
            providerId = providerId,
            google = google,
            attribution = attribution,
            tiles = tiles,
            modes = modes,
            disclosureLines = disclosureLines,
        )
    }

    internal fun parseCacheMaxAgeSeconds(cacheControl: String?): Int {
        val raw = cacheControl?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
        val parts = raw.split(',').map { it.trim().lowercase(Locale.ROOT) }
        if (parts.any { it == "no-store" || it == "no-cache" || it.startsWith("no-cache=") }) return 0
        for (part in parts) {
            if (part.startsWith("max-age=")) {
                val value = part.removePrefix("max-age=").trim().trim('"')
                if (value.isNotEmpty() && value.all { it in '0'..'9' }) {
                    val seconds = value.toLongOrNull() ?: return 0
                    if (seconds <= 0L) return 0
                    return seconds.coerceAtMost(MapsCloudContract.TILE_KEEP_LIMIT_SECONDS.toLong()).toInt()
                }
                return 0
            }
        }
        return 0
    }

    internal fun buildViewportBody(zoom: Int, north: Double, south: Double, east: Double, west: Double): String =
        """{"zoom":$zoom,"north":${north.routeNumber()},"south":${south.routeNumber()},"east":${east.routeNumber()},"west":${west.routeNumber()}}"""

    internal fun parseViewportCopyright(json: String, expectedProviderId: String): String? {
        val envelope = cloudObject(json) ?: return null
        val provider = envelope.text("providerId") ?: return null
        if (provider != expectedProviderId) return null
        return envelope.text("copyright")
    }

    internal fun parseCloudPlace(json: String, activeGoogleProvider: String? = null): MapPlace? {
        val envelope = cloudObject(json) ?: return null
        val row = envelope.optJSONObject("place") ?: return null
        val provider = envelope.opt("providerId") as? String ?: return null
        if (envelope.openSource(provider)) return openPlace(row, provider)
        if (activeGoogleProvider != null && activeGoogleProvider.isGoogleProvider() &&
            envelope.googleSource(provider, activeGoogleProvider)
        ) {
            return googlePlace(row, provider)
        }
        return null
    }

    private fun openPlace(row: JSONObject, provider: String): MapPlace? {
        if (!row.openSource(provider)) return null
        val id = row.opt("id") as? String ?: return null
        if (listOf("placeId", "providerPlaceId").any { row.has(it) && row.opt(it) != id }) return null
        return MapPlace(
            id = id,
            name = row.text("name")?.takeIf(::validPlaceName) ?: return null,
            address = row.text("address").orEmpty(),
            category = (row.optJSONArray("categories")?.opt(0) as? String).orEmpty(),
            point = row.optJSONObject("coordinate")?.point() ?: return null,
            providerId = provider,
            phone = row.text("phone"),
            website = row.text("website"),
            openingHours = row.text("openingHours"),
            source = MapsDataSource.ALPHA_CLOUD,
        )
    }

    private fun googlePlace(row: JSONObject, provider: String): MapPlace? {
        if (!row.googleSource(provider, provider)) return null
        val id = row.opt("id") as? String ?: return null
        if (!placeIdPattern.matches(id) || selectionHandle.matches(id) || id.startsWith("coordinates:")) return null
        if (listOf("placeId", "providerPlaceId").any { row.has(it) && row.opt(it) != id }) return null
        return MapPlace(
            id = id,
            name = row.text("name")?.takeIf(::validPlaceName) ?: return null,
            address = row.text("address").orEmpty(),
            category = (row.optJSONArray("categories")?.opt(0) as? String).orEmpty(),
            point = row.optJSONObject("coordinate")?.point() ?: return null,
            providerId = provider,
            phone = row.text("phone"),
            website = row.text("website"),
            openingHours = row.text("openingHours"),
            source = MapsDataSource.ALPHA_CLOUD,
            google = true,
        )
    }

    private val osmId = Regex("[NWR][1-9][0-9]{0,18}")

    private fun validSearchId(place: MapPlace): Boolean {
        if (place.providerId == "osm") return osmId.matches(place.id)
        return placeIdPattern.matches(place.id) && !selectionHandle.matches(place.id) && !place.id.startsWith("coordinates:")
    }

    internal fun searchProvider(json: String): String? {
        val coverage = cloudObject(json) ?: return null
        if (coverage.opt("available") != true || coverage.optJSONObject("capabilities")?.opt("search") != true) return null
        val provider = coverage.opt("providerId") as? String ?: return null
        if (coverage.openSource(provider)) return provider
        val surface = parseCloudCapabilities(json) ?: return null
        return provider.takeIf { surface.drawsGoogleMap && coverage.text("attribution") != null }
    }

    fun parseCloudSearchResponse(json: String): MapsSearchOutcome? = parseCloudSearchResponse(json, null)

    internal fun parseCloudSearchResponse(json: String, expectedProvider: String?): MapsSearchOutcome? {
        val envelope = cloudObject(json) ?: return null
        val rows = envelope.optJSONArray("places") ?: return null
        if (expectedProvider != null) {
            val isGoogle = expectedProvider.isGoogleProvider()
            val validEnvelope = if (isGoogle) envelope.googleSource(expectedProvider, expectedProvider)
                else envelope.openSource(expectedProvider)
            if (!validEnvelope) return null
            val attribution = envelope.text("attribution") ?: return null
            val places = linkedMapOf<String, MapPlace>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: return null
                if (row.text("attribution") != attribution) return null
                val place = if (isGoogle) googlePlace(row, expectedProvider) else openPlace(row, expectedProvider)
                if (place == null || !validSearchId(place)) return null
                val previous = places.put(place.id, place)
                if (previous != null && previous != place) return null
            }
            return MapsSearchOutcome(places.values.toList(), MapsDataSource.ALPHA_CLOUD, attribution)
        }
        val attribution = envelope.text("attribution") ?: "Alpha Cloud Maps"
        val defaultProvider = envelope.text("providerId") ?: envelope.text("provider")
        val google = envelope.googleData()
        val items = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val name = row.text("name") ?: return@mapNotNull null
            val point = row.optJSONObject("coordinate")?.point() ?: return@mapNotNull null
            val provider = row.text("providerId") ?: row.text("provider") ?: defaultProvider
            MapPlace(
                id = row.text("id") ?: "cloud-${point.latitude.hashCode()}-${point.longitude.hashCode()}",
                name = name,
                address = row.text("address").orEmpty(),
                category = (row.optJSONArray("categories")?.opt(0) as? String).orEmpty(),
                point = point,
                providerId = provider.orEmpty(),
                phone = row.text("phone"),
                website = row.text("website"),
                openingHours = row.text("openingHours"),
                source = MapsDataSource.ALPHA_CLOUD,
                google = google || row.googleData(),
                unverifiedReference = provider == null,
            )
        }
        return MapsSearchOutcome(items, MapsDataSource.ALPHA_CLOUD, attribution)
    }

    fun parseNominatimSearchResponse(json: String, near: GeoPoint?): List<MapPlace> {
        val places = splitTopLevelObjects(json).mapNotNull { obj ->
            val lat = (BinderJsonCodec.extractStringField(obj, "lat")?.toDoubleOrNull()
                ?: extractNumberField(obj, "lat")) ?: return@mapNotNull null
            val lon = (BinderJsonCodec.extractStringField(obj, "lon")?.toDoubleOrNull()
                ?: extractNumberField(obj, "lon")) ?: return@mapNotNull null
            val point = GeoPoint(lat, lon).takeIf { it.valid() } ?: return@mapNotNull null
            val displayName = BinderJsonCodec.extractStringField(obj, "display_name").orEmpty()
            val name = BinderJsonCodec.extractStringField(obj, "name")
                ?.takeIf { it.isNotBlank() }
                ?: displayName.substringBefore(',').trim().ifBlank { MapsProjection.formatCoordinates(point) }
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
                point = point,
                providerId = "osm-nominatim",
                source = MapsDataSource.OPENSTREETMAP,
            )
        }
        if (near == null || !near.valid()) return places
        val (local, distant) = places.partition {
            abs(it.point.latitude - near.latitude) <= MapsSearchArea.DEFAULT_HALF_SPAN &&
                abs(MapsProjection.normalizeLongitude(it.point.longitude - near.longitude)) <= MapsSearchArea.DEFAULT_HALF_SPAN
        }
        return local + distant
    }

    private fun JSONObject.echoes(key: String, requested: GeoPoint): Boolean {
        val echoed = optJSONObject(key)?.point() ?: return false
        return requested.valid() && echoed.latitude == requested.latitude.routeNumber().toDouble() &&
            echoed.longitude == requested.longitude.routeNumber().toDouble()
    }

    // spec/app/maps/navigation.md, "Only the newest request's answer is taken, and a route has at least one turn"
    fun parseCloudRouteResponse(json: String, from: GeoPoint, to: GeoPoint, requestedMode: TravelMode): RoutePlan? {
        val envelope = cloudObject(json) ?: return null
        val firstRoute = envelope.optJSONArray("routes")?.optJSONObject(0) ?: return null
        if (firstRoute.opt("mode") != requestedMode.wireName ||
            !firstRoute.echoes("from", from) || !firstRoute.echoes("to", to)
        ) return null
        val distance = firstRoute.number("distanceMeters") ?: return null
        val duration = firstRoute.number("durationSeconds") ?: return null
        val attribution = firstRoute.text("attribution") ?: envelope.text("attribution") ?: "Alpha Cloud Maps"
        val points = firstRoute.optJSONArray("geometry") ?: return null
        val geometry = (0 until points.length()).map { points.optJSONObject(it)?.point() ?: return null }
        if (geometry.size < 2) return null

        val rows = firstRoute.optJSONArray("steps") ?: return null
        val envelopeProvider = envelope.text("providerId") ?: envelope.text("provider")
        val routeProvider = firstRoute.text("providerId") ?: firstRoute.text("provider")
        val effectiveProvider = routeProvider ?: envelopeProvider.orEmpty()
        val envelopeGoogle = envelope.googleData()
        val routeGoogle = firstRoute.googleData()
        var anyStepGoogle = false
        var mixedProvider = (envelopeProvider != null && routeProvider != null && envelopeProvider != routeProvider) ||
            (envelopeProvider != null && !envelopeProvider.isGoogleProvider() && (envelopeGoogle || routeGoogle)) ||
            (envelopeGoogle && routeProvider != null && !routeProvider.isGoogleProvider())
        val steps = (0 until rows.length()).map { index ->
            val step = rows.optJSONObject(index) ?: return null
            val stepProvider = step.text("providerId") ?: step.text("provider")
            val stepGoogle = step.googleData()
            if (stepGoogle) anyStepGoogle = true
            if (stepGoogle && !envelopeGoogle && !routeGoogle) mixedProvider = true
            if (stepProvider != null && effectiveProvider.isNotEmpty() && stepProvider != effectiveProvider) mixedProvider = true
            if ((envelopeGoogle || routeGoogle) && stepProvider != null && !stepProvider.isGoogleProvider()) mixedProvider = true
            RouteStep(
                instruction = step.text("instruction") ?: return null,
                maneuver = step.text("maneuver") ?: "straight",
                distanceMeters = step.number("distanceMeters") ?: return null,
                point = step.optJSONObject("coordinate")?.point() ?: return null,
            )
        }
        val google = envelopeGoogle || routeGoogle || anyStepGoogle

        return RoutePlan(
            mode = requestedMode,
            distanceMeters = distance,
            durationSeconds = duration,
            geometry = geometry,
            steps = steps,
            attribution = attribution,
            source = MapsDataSource.ALPHA_CLOUD,
            google = google,
            providerId = effectiveProvider,
            mixedProvider = mixedProvider,
        ).takeIf { it.validPreview }
    }

    private fun JSONArray.lonLat(): GeoPoint? {
        if (length() != 2) return null
        val lon = (opt(0) as? Number)?.toDouble() ?: return null
        val lat = (opt(1) as? Number)?.toDouble() ?: return null
        return GeoPoint(lat, lon).takeIf { it.valid() }
    }

    fun parseOsrmRouteResponse(json: String, requestedMode: TravelMode): RoutePlan? {
        val envelope = cloudObject(json) ?: return null
        if (envelope.text("code") != "Ok") return null
        val stepMode = when (requestedMode) {
            TravelMode.DRIVE -> "driving"
            TravelMode.WALK -> "walking"
            TravelMode.BICYCLE -> "cycling"
            TravelMode.TRANSIT -> return null
        }
        val route = envelope.optJSONArray("routes")?.optJSONObject(0) ?: return null
        val distance = route.number("distance") ?: return null
        val duration = route.number("duration") ?: return null
        val line = route.optJSONObject("geometry") ?: return null
        if (line.text("type") != "LineString") return null
        val coordinates = line.optJSONArray("coordinates") ?: return null
        val geometry = (0 until coordinates.length()).map { coordinates.optJSONArray(it)?.lonLat() ?: return null }

        val legs = route.optJSONArray("legs") ?: return null
        if (legs.length() == 0) return null
        val parsedSteps = mutableListOf<RouteStep>()
        for (i in 0 until legs.length()) {
            val steps = legs.optJSONObject(i)?.optJSONArray("steps") ?: return null
            if (steps.length() == 0) return null
            for (j in 0 until steps.length()) {
                val step = steps.optJSONObject(j) ?: return null
                if (step.opt("mode") != stepMode) return null
                val maneuver = step.optJSONObject("maneuver") ?: return null
                val type = maneuver.text("type") ?: return null
                val modifier = maneuver.text("modifier").orEmpty()
                parsedSteps += RouteStep(
                    instruction = formatOsrmInstruction(type, modifier, step.text("name").orEmpty()),
                    maneuver = modifier.ifBlank { type },
                    distanceMeters = step.number("distance") ?: return null,
                    point = maneuver.optJSONArray("location")?.lonLat() ?: return null,
                )
            }
        }

        return RoutePlan(
            mode = requestedMode,
            distanceMeters = distance,
            durationSeconds = duration,
            geometry = geometry,
            steps = parsedSteps,
            attribution = "Routing by OSRM / OpenStreetMap",
            source = MapsDataSource.OPENSTREETMAP,
        ).takeIf { it.validPreview }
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

    internal fun extractNumberField(json: String, key: String): Double? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)""")
        val match = pattern.find(json) ?: return null
        return match.groupValues[1].toDoubleOrNull()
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
