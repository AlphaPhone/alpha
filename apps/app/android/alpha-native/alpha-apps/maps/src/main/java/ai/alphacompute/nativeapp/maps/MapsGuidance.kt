package ai.alphacompute.nativeapp.maps

import kotlin.math.cos
import kotlin.math.hypot

internal const val MAPS_MAX_FIX_AGE_MS = 30_000L
internal const val MAPS_MAX_FIX_AHEAD_MS = 5_000L

internal fun GeoPoint.valid() = latitude in -90.0..90.0 && longitude in -180.0..180.0

internal fun MapsLocationFix.fresh(now: Long): Boolean =
    point.valid() && capturedAtMs in (now - MAPS_MAX_FIX_AGE_MS)..(now + MAPS_MAX_FIX_AHEAD_MS)

internal fun MapsLocationFix.canGuide(now: Long): Boolean =
    fresh(now) && !isApproximate && accuracyMeters != null && accuracyMeters in 0f..50f

internal enum class GuidanceProgress { ALONG, PASSED, BEYOND, STRAYED, ARRIVED, UNUSABLE }

private data class Position(val distance: Double, val along: Double)

private fun RoutePlan.project(point: GeoPoint): Position {
    val east = 111_195.0 * cos(Math.toRadians(point.latitude))
    var x = MapsProjection.normalizeLongitude(geometry.first().longitude - point.longitude) * east
    var y = (geometry.first().latitude - point.latitude) * 111_195.0
    var length = 0.0
    var nearest = Position(Double.MAX_VALUE, 0.0)
    for (i in 1..geometry.lastIndex) {
        val dx = MapsProjection.normalizeLongitude(geometry[i].longitude - geometry[i - 1].longitude) * east
        val dy = (geometry[i].latitude - geometry[i - 1].latitude) * 111_195.0
        val size = dx * dx + dy * dy
        val t = if (size == 0.0) 0.0 else (-(x * dx + y * dy) / size).coerceIn(0.0, 1.0)
        val distance = hypot(x + t * dx, y + t * dy)
        val segment = kotlin.math.sqrt(size)
        if (distance < nearest.distance) nearest = Position(distance, length + t * segment)
        length += segment
        x += dx
        y += dy
    }
    return nearest
}

internal fun RoutePlan.progress(
    step: Int,
    destination: GeoPoint,
    fix: MapsLocationFix,
    now: Long,
): GuidanceProgress {
    if (!supportsGuidance || !fix.canGuide(now)) return GuidanceProgress.UNUSABLE
    val accuracy = requireNotNull(fix.accuracyMeters)
    val point = fix.point
    if (accuracy <= 30f && MapsProjection.haversineMeters(point, destination) < 25.0) return GuidanceProgress.ARRIVED
    val position = project(point)
    if (position.distance > maxOf(75.0, accuracy * 2.0)) return GuidanceProgress.STRAYED
    val turn = steps.getOrNull(step)?.point ?: return GuidanceProgress.ALONG
    if (MapsProjection.haversineMeters(point, turn) <= 40.0) return GuidanceProgress.PASSED
    return if (position.along - project(turn).along > maxOf(60.0, accuracy * 2.0)) GuidanceProgress.BEYOND
    else GuidanceProgress.ALONG
}
