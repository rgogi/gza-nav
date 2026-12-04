package ge.gza.nav.core

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** A WGS84 coordinate. */
data class GeoPoint(val lat: Double, val lon: Double)

/** Small set of geodesy helpers. Accurate enough for road navigation. */
object Geo {
    const val EARTH_RADIUS_M = 6_371_008.8

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    /** Initial bearing from [a] to [b], degrees clockwise from north, in [0, 360). */
    fun bearingDegrees(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Linear interpolation; fine for the short segments of a road polyline. */
    fun interpolate(a: GeoPoint, b: GeoPoint, t: Double): GeoPoint =
        GeoPoint(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)

    /** Signed smallest difference from bearing [from] to bearing [to], in (-180, 180]. */
    fun angleDiff(from: Double, to: Double): Double {
        var d = (to - from) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    /** Result of projecting a point onto a segment. */
    data class Projection(val point: GeoPoint, val t: Double, val distanceMeters: Double)

    /**
     * Projects [p] onto segment [a]-[b] using a local equirectangular approximation,
     * which is precise to centimetres over the length of a road segment.
     */
    fun projectOntoSegment(p: GeoPoint, a: GeoPoint, b: GeoPoint): Projection {
        val k = cos(Math.toRadians(p.lat))
        val ax = (a.lon - p.lon) * k
        val ay = a.lat - p.lat
        val bx = (b.lon - p.lon) * k
        val by = b.lat - p.lat
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val q = interpolate(a, b, t)
        return Projection(q, t, distanceMeters(p, q))
    }
}

/** Spherical (Web) Mercator in normalized world coordinates: x and y both in [0, 1]. */
object WebMercator {
    private const val MAX_LAT = 85.05112878

    fun x(lon: Double): Double = (lon + 180.0) / 360.0

    fun y(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0
    }

    fun lon(x: Double): Double = x * 360.0 - 180.0

    fun lat(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y))))

    /** Ground resolution in metres per pixel, for 256 px tiles at [zoom]. */
    fun metersPerPixel(lat: Double, zoom: Double): Double =
        156_543.033_92 * cos(Math.toRadians(lat)) / Math.pow(2.0, zoom)
}
