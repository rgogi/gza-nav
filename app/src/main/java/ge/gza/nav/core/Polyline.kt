package ge.gza.nav.core

import kotlin.math.pow
import kotlin.math.roundToLong

/** Encoded polyline format (used by OSRM with `geometries=polyline6`). */
object Polyline {

    fun decode(encoded: String, precision: Int = 6): List<GeoPoint> {
        val factor = 10.0.pow(precision)
        val points = ArrayList<GeoPoint>(encoded.length / 4)
        var index = 0
        var lat = 0L
        var lon = 0L
        while (index < encoded.length) {
            val (dLat, next1) = readValue(encoded, index)
            val (dLon, next2) = readValue(encoded, next1)
            index = next2
            lat += dLat
            lon += dLon
            points.add(GeoPoint(lat / factor, lon / factor))
        }
        return points
    }

    fun encode(points: List<GeoPoint>, precision: Int = 6): String {
        val factor = 10.0.pow(precision)
        val sb = StringBuilder()
        var lastLat = 0L
        var lastLon = 0L
        for (p in points) {
            val lat = (p.lat * factor).roundToLong()
            val lon = (p.lon * factor).roundToLong()
            writeValue(sb, lat - lastLat)
            writeValue(sb, lon - lastLon)
            lastLat = lat
            lastLon = lon
        }
        return sb.toString()
    }

    private fun readValue(s: String, start: Int): Pair<Long, Int> {
        var index = start
        var result = 0L
        var shift = 0
        var b: Int
        do {
            require(index < s.length) { "Truncated polyline" }
            b = s[index++].code - 63
            result = result or ((b and 0x1f).toLong() shl shift)
            shift += 5
        } while (b >= 0x20)
        val value = if ((result and 1L) != 0L) (result shr 1).inv() else (result shr 1)
        return value to index
    }

    private fun writeValue(sb: StringBuilder, value: Long) {
        var v = if (value < 0) (value shl 1).inv() else (value shl 1)
        while (v >= 0x20) {
            sb.append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
            v = v shr 5
        }
        sb.append((v.toInt() + 63).toChar())
    }
}
