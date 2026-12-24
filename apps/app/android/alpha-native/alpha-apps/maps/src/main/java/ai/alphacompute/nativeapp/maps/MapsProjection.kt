package ai.alphacompute.nativeapp.maps

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
)

data class WorldPixel(
    val x: Double,
    val y: Double,
)

data class TileCoord(
    val z: Int,
    val x: Int,
    val y: Int,
) {
    // spec/app/maps/credits.md, "Under both lies the map two zooms coarser, reaching further past the view for a long drag or a zoom out"
    internal fun ancestor(levels: Int): TileCoord? {
        if (levels !in 1..2 || z - levels < MapsProjection.MIN_ZOOM.toInt()) return null
        return TileCoord(z - levels, x shr levels, y shr levels)
    }
}

data class VisibleTilePlacement(
    val coord: TileCoord,
    val leftPx: Float,
    val topPx: Float,
    val tileSizePx: Float,
)

// spec/app/maps/credits.md, "When the camera settles outside the area the shown copyright covers, the copyright is asked for that view, and within it nothing changes"
internal data class MapsViewport(
    val zoom: Int,
    val north: Double,
    val south: Double,
    val east: Double,
    val west: Double,
) {
    /** The view with one view of margin on each side: the area a copyright is asked for. */
    fun grown(): MapsViewport {
        val tall = north - south
        val wide = east - west
        val wraps = wide < 0.0 || wide * 3.0 >= 360.0
        return MapsViewport(
            zoom = zoom,
            north = (north + tall).coerceAtMost(90.0),
            south = (south - tall).coerceAtLeast(-90.0),
            east = if (wraps) 180.0 else (east + wide).coerceAtMost(180.0),
            west = if (wraps) -180.0 else (west - wide).coerceAtLeast(-180.0),
        )
    }

    fun covers(view: MapsViewport): Boolean =
        view.zoom == zoom && view.north <= north && view.south >= south &&
            (west == -180.0 && east == 180.0 || view.east >= view.west && view.east <= east && view.west >= west)
}

enum class TravelMode(
    val wireName: String,
    val osrmProfile: String,
    val label: String,
    val avgMetersPerSec: Double,
) {
    DRIVE("drive", "driving", "Drive", 13.5),
    WALK("walk", "foot", "Walk", 1.35),
    BICYCLE("bicycle", "cycling", "Cycle", 4.5),
    TRANSIT("transit", "driving", "Transit", 8.0),
    ;

    companion object {
        fun fromWire(raw: String?): TravelMode? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "d", "drive", "driving", "car" -> DRIVE
            "w", "walk", "walking", "foot" -> WALK
            "b", "bicycle", "bike", "cycling" -> BICYCLE
            "r", "transit" -> TRANSIT
            else -> null
        }
    }
}

data class ParsedMapsIntent(
    val targetPoint: GeoPoint? = null,
    val query: String? = null,
    val label: String? = null,
    val zoom: Double? = null,
    val startNavigation: Boolean = false,
    val travelMode: TravelMode = TravelMode.DRIVE,
)

object MapsProjection {
    const val MIN_LAT = -85.05112878
    const val MAX_LAT = 85.05112878
    const val MIN_ZOOM = 2.0
    const val MAX_ZOOM = 19.0
    const val BASE_TILE_SIZE = 256.0
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    fun clampLatitude(lat: Double): Double = lat.coerceIn(MIN_LAT, MAX_LAT)

    fun normalizeLongitude(lng: Double): Double {
        var n = ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (n == -180.0 && lng > 0.0) n = 180.0
        return n
    }

    fun clampZoom(zoom: Double): Double = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun worldSizePx(zoom: Double, tileSize: Double = BASE_TILE_SIZE): Double =
        tileSize * 2.0.pow(clampZoom(zoom))

    fun latLngToWorldPixel(
        point: GeoPoint,
        zoom: Double,
        tileSize: Double = BASE_TILE_SIZE,
    ): WorldPixel {
        val latRad = Math.toRadians(clampLatitude(point.latitude))
        val lng = normalizeLongitude(point.longitude)
        val size = worldSizePx(zoom, tileSize)
        val x = (lng + 180.0) / 360.0 * size
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * size
        return WorldPixel(x = x, y = y)
    }

    fun worldPixelToLatLng(
        px: Double,
        py: Double,
        zoom: Double,
        tileSize: Double = BASE_TILE_SIZE,
    ): GeoPoint {
        val size = worldSizePx(zoom, tileSize)
        val wrappedX = ((px % size) + size) % size
        val clampedY = py.coerceIn(0.0, size)
        val lng = wrappedX / size * 360.0 - 180.0
        val n = PI - 2.0 * PI * clampedY / size
        val lat = Math.toDegrees(atan(sinh(n)))
        return GeoPoint(latitude = clampLatitude(lat), longitude = normalizeLongitude(lng))
    }

    /** The search field covers the top of the map. Exclude only the extra height covered below it. */
    internal fun coveredBottom(topPx: Int, bottomPx: Int): Int = (bottomPx - topPx).coerceAtLeast(0)

    fun latLngToScreenOffset(
        point: GeoPoint,
        center: GeoPoint,
        zoom: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        tileSize: Double = BASE_TILE_SIZE,
    ): Pair<Float, Float> {
        val centerPx = latLngToWorldPixel(center, zoom, tileSize)
        val targetPx = latLngToWorldPixel(point, zoom, tileSize)
        val world = worldSizePx(zoom, tileSize)
        var dx = targetPx.x - centerPx.x
        if (dx > world / 2.0) dx -= world
        if (dx < -world / 2.0) dx += world
        val dy = targetPx.y - centerPx.y
        return (viewportWidthPx / 2f + dx.toFloat()) to (viewportHeightPx / 2f + dy.toFloat())
    }

    fun screenOffsetToLatLng(
        screenX: Float,
        screenY: Float,
        center: GeoPoint,
        zoom: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        tileSize: Double = BASE_TILE_SIZE,
    ): GeoPoint {
        val centerPx = latLngToWorldPixel(center, zoom, tileSize)
        val worldX = centerPx.x + (screenX - viewportWidthPx / 2f)
        val worldY = centerPx.y + (screenY - viewportHeightPx / 2f)
        return worldPixelToLatLng(worldX, worldY, zoom, tileSize)
    }

    fun panCenterByPixels(
        center: GeoPoint,
        zoom: Double,
        deltaX: Float,
        deltaY: Float,
        tileSize: Double = BASE_TILE_SIZE,
    ): GeoPoint {
        val centerPx = latLngToWorldPixel(center, zoom, tileSize)
        return worldPixelToLatLng(centerPx.x - deltaX, centerPx.y - deltaY, zoom, tileSize)
    }

    fun visibleTiles(
        center: GeoPoint,
        zoom: Double,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        renderTileSize: Double = BASE_TILE_SIZE,
        minTileZoom: Int = MIN_ZOOM.toInt(),
        maxTileZoom: Int = MAX_ZOOM.toInt(),
    ): List<VisibleTilePlacement> {
        if (viewportWidthPx <= 0f || viewportHeightPx <= 0f) return emptyList()
        val clampedZoom = clampZoom(zoom)
        val lo = minTileZoom.coerceIn(0, 22)
        val hi = maxTileZoom.coerceIn(lo, 22)
        val tileZoom = floor(clampedZoom).toInt().coerceIn(lo, hi)
        val scale = 2.0.pow(clampedZoom - tileZoom)
        val drawnTilePx = (renderTileSize * scale).toFloat()
        val tileCount = 1 shl tileZoom

        val centerAtTileZoom = latLngToWorldPixel(center, tileZoom.toDouble(), renderTileSize)
        val centerDrawnX = centerAtTileZoom.x * scale
        val centerDrawnY = centerAtTileZoom.y * scale

        val leftWorld = centerDrawnX - viewportWidthPx / 2.0
        val rightWorld = centerDrawnX + viewportWidthPx / 2.0
        val topWorld = centerDrawnY - viewportHeightPx / 2.0
        val bottomWorld = centerDrawnY + viewportHeightPx / 2.0

        val minTileX = floor(leftWorld / drawnTilePx).toInt()
        val maxTileX = floor(rightWorld / drawnTilePx).toInt()
        val minTileY = floor(topWorld / drawnTilePx).toInt().coerceIn(0, tileCount - 1)
        val maxTileY = floor(bottomWorld / drawnTilePx).toInt().coerceIn(0, tileCount - 1)

        val placements = ArrayList<VisibleTilePlacement>()
        for (ty in minTileY..maxTileY) {
            for (tx in minTileX..maxTileX) {
                val wrappedX = ((tx % tileCount) + tileCount) % tileCount
                val left = (tx * drawnTilePx - leftWorld).toFloat()
                val top = (ty * drawnTilePx - topWorld).toFloat()
                placements += VisibleTilePlacement(
                    coord = TileCoord(z = tileZoom, x = wrappedX, y = ty),
                    leftPx = left,
                    topPx = top,
                    tileSizePx = drawnTilePx,
                )
            }
        }
        return placements
    }

    fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLng = Math.toRadians(b.longitude - a.longitude)
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val h = sin(dLat / 2.0).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2.0).pow(2)
        return 2.0 * EARTH_RADIUS_METERS * atan2(sqrt(h), sqrt(1.0 - h))
    }

    fun formatDistance(meters: Double): String {
        val safe = meters.coerceAtLeast(0.0)
        return when {
            safe < 1000.0 -> "${safe.roundToInt()} m"
            safe < 10_000.0 -> String.format(Locale.US, "%.1f km", safe / 1000.0)
            else -> "${(safe / 1000.0).roundToInt()} km"
        }
    }

    fun formatDuration(seconds: Double): String {
        val totalMinutes = (seconds.coerceAtLeast(0.0) / 60.0).roundToInt().coerceAtLeast(1)
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return when {
            hours == 0 -> "$mins min"
            mins == 0 -> "${hours} hr"
            else -> "${hours} hr ${mins} min"
        }
    }

    fun formatCoordinates(point: GeoPoint): String =
        String.format(Locale.US, "%.5f, %.5f", point.latitude, point.longitude)

    fun parseCoordinateQuery(raw: String): GeoPoint? {
        val parts = raw.trim().split(Regex("\\s*,\\s*"))
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lng = parts[1].toDoubleOrNull() ?: return null
        return GeoPoint(lat, lng).takeIf { it.valid() }
    }
}

object MapsIntentParser {
    private val LABELED_COORD_REGEX = Regex("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)\\s*(?:\\((.*)\\))?\\s*$")

    fun parseUri(rawUri: String?): ParsedMapsIntent? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("geo:") -> parseGeoUri(trimmed.substring(4))
            lower.startsWith("google.navigation:") -> parseGoogleNavigationUri(trimmed.substring("google.navigation:".length))
            else -> null
        }
    }

    private fun parseGeoUri(body: String): ParsedMapsIntent? {
        val qIdx = body.indexOf('?')
        val coordPart = (if (qIdx >= 0) body.substring(0, qIdx) else body).trim()
        val queryPart = if (qIdx >= 0) body.substring(qIdx + 1) else ""
        val params = parseQueryParams(queryPart)
        val zoom = params["z"]?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { MapsProjection.clampZoom(it) }

        val basePoint = parseLatLngPair(coordPart)
        if (coordPart.isNotEmpty() && basePoint == null) return null
        val qRaw = params["q"]?.trim().orEmpty()
        if (qRaw.isNotEmpty()) {
            val labeled = LABELED_COORD_REGEX.matchEntire(qRaw)
            if (labeled != null) {
                return ParsedMapsIntent(
                    targetPoint = parseLatLngPair(qRaw.substringBefore('(')) ?: return null,
                    label = labeled.groupValues[3].trim().takeIf { it.isNotEmpty() },
                    zoom = zoom,
                )
            }
            return ParsedMapsIntent(
                targetPoint = basePoint?.takeUnless { it.latitude == 0.0 && it.longitude == 0.0 },
                query = qRaw,
                zoom = zoom,
            )
        }

        if (basePoint == null) return null
        return ParsedMapsIntent(targetPoint = basePoint, zoom = zoom)
    }

    private fun parseGoogleNavigationUri(body: String): ParsedMapsIntent? {
        val params = parseQueryParams(body.trimStart('?'))
        val qRaw = params["q"]?.trim().orEmpty()
        if (qRaw.isEmpty()) return null
        val mode = TravelMode.fromWire(params["mode"]) ?: return null
        val labeled = LABELED_COORD_REGEX.matchEntire(qRaw)
        if (labeled != null) {
            return ParsedMapsIntent(
                targetPoint = parseLatLngPair(qRaw.substringBefore('(')) ?: return null,
                label = labeled.groupValues[3].trim().takeIf { it.isNotEmpty() },
                startNavigation = true,
                travelMode = mode,
            )
        }
        return ParsedMapsIntent(
            query = qRaw,
            startNavigation = true,
            travelMode = mode,
        )
    }

    private fun parseLatLngPair(raw: String): GeoPoint? {
        val parts = raw.substringBefore(';').split(',')
        if (parts.size !in 2..3 || (parts.size == 3 && parts[2].trim().toDoubleOrNull()?.isFinite() != true)) return null
        return MapsProjection.parseCoordinateQuery("${parts[0]},${parts[1]}")
    }

    private fun parseQueryParams(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decode(if (eq >= 0) pair.substring(0, eq) else pair).lowercase(Locale.ROOT)
            if (key.isEmpty()) continue
            val value = if (eq >= 0) decode(pair.substring(eq + 1)) else ""
            out[key] = value
        }
        return out
    }

    private fun decode(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
}
