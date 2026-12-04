package ge.gza.nav.core

import java.net.URLDecoder

/**
 * Parses navigation targets: `geo:` URIs sent by the Assistant ("ნავიგაცია …") and
 * coordinates typed into search, e.g. "41.7151, 44.7930".
 */
object GeoUri {

    data class Target(val point: GeoPoint?, val query: String?, val label: String?)

    private val COORDINATES = Regex("""^\s*(-?\d{1,2}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)\s*(?:\((.*)\))?\s*$""")

    fun parse(uri: String?): Target? {
        if (uri == null || !uri.startsWith("geo:")) return null
        val body = uri.removePrefix("geo:")
        val coordinates = parseCoordinates(body.substringBefore('?').substringBefore(';'))
        val query = body.substringAfter('?', "")
            .split('&')
            .firstOrNull { it.startsWith("q=") }
            ?.removePrefix("q=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.trim()

        if (!query.isNullOrEmpty()) {
            val match = COORDINATES.find(query)
            if (match != null) {
                val point = GeoPoint(match.groupValues[1].toDouble(), match.groupValues[2].toDouble())
                return Target(point, null, match.groupValues[3].trim().ifEmpty { null })
            }
            return Target(coordinates, query, null)
        }
        return if (coordinates != null) Target(coordinates, null, null) else null
    }

    /** "41.7151,44.7930" → point; "0,0" (meaning "no position") → null. */
    fun parseCoordinates(text: String): GeoPoint? {
        val match = COORDINATES.find(text) ?: return null
        val lat = match.groupValues[1].toDouble()
        val lon = match.groupValues[2].toDouble()
        if (lat == 0.0 && lon == 0.0) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }
}
