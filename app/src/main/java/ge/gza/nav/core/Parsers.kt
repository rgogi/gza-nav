package ge.gza.nav.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RoutingException(message: String) : Exception(message)

/** A search result. */
data class Place(
    val name: String,
    val address: String,
    val location: GeoPoint,
)

private fun JsonObject.str(key: String): String = this[key]?.let {
    if (it is JsonObject || it is JsonArray) null else it.jsonPrimitive.contentOrNull
} ?: ""

private fun JsonObject.dbl(key: String): Double = this[key]?.let {
    if (it is JsonObject || it is JsonArray) null else it.jsonPrimitive.doubleOrNull
} ?: 0.0

/** Parses responses of the OSRM HTTP API (`/route/v1/driving/...?steps=true&geometries=polyline6`). */
object OsrmParser {

    fun parse(json: String): List<Route> {
        val root = Json.parseToJsonElement(json).jsonObject
        val code = root.str("code")
        if (code != "Ok") {
            throw RoutingException(root.str("message").ifEmpty { code.ifEmpty { "routing failed" } })
        }
        val routes = root["routes"]?.jsonArray ?: return emptyList()
        return routes.mapNotNull { r ->
            val route = r.jsonObject
            val legs = route["legs"]?.jsonArray ?: JsonArray(emptyList())
            val steps = legs.flatMap { leg ->
                leg.jsonObject["steps"]?.jsonArray?.map { parseStep(it.jsonObject) } ?: emptyList()
            }
            if (steps.isEmpty()) {
                null
            } else {
                Route(
                    steps = steps,
                    distanceMeters = route.dbl("distance"),
                    durationSeconds = route.dbl("duration"),
                    summary = legs.joinToString(", ") { it.jsonObject.str("summary") }.trim(',', ' '),
                )
            }
        }
    }

    private fun parseStep(s: JsonObject): RouteStep {
        val m = s["maneuver"]?.jsonObject ?: JsonObject(emptyMap())
        val loc = m["location"]?.jsonArray
        val location = if (loc != null && loc.size >= 2) {
            GeoPoint(loc[1].jsonPrimitive.doubleOrNull ?: 0.0, loc[0].jsonPrimitive.doubleOrNull ?: 0.0)
        } else {
            GeoPoint(0.0, 0.0)
        }
        val encoded = s.str("geometry")
        return RouteStep(
            maneuver = Maneuver(
                kind = kindOf(m.str("type")),
                direction = directionOf(m.str("modifier")),
                location = location,
                bearingBefore = m.dbl("bearing_before").toInt(),
                bearingAfter = m.dbl("bearing_after").toInt(),
                exitNumber = m["exit"]?.jsonPrimitive?.intOrNull,
            ),
            name = s.str("name"),
            ref = s.str("ref"),
            destinations = s.str("destinations"),
            rotaryName = s.str("rotary_name"),
            distanceMeters = s.dbl("distance"),
            durationSeconds = s.dbl("duration"),
            geometry = if (encoded.isNotEmpty()) Polyline.decode(encoded, 6) else listOf(location),
        )
    }

    fun kindOf(type: String): ManeuverKind = when (type) {
        "depart" -> ManeuverKind.DEPART
        "arrive" -> ManeuverKind.ARRIVE
        "turn" -> ManeuverKind.TURN
        "new name" -> ManeuverKind.NEW_NAME
        "continue" -> ManeuverKind.CONTINUE
        "merge" -> ManeuverKind.MERGE
        "on ramp" -> ManeuverKind.ON_RAMP
        "off ramp" -> ManeuverKind.OFF_RAMP
        "fork" -> ManeuverKind.FORK
        "end of road" -> ManeuverKind.END_OF_ROAD
        "use lane" -> ManeuverKind.USE_LANE
        "roundabout" -> ManeuverKind.ROUNDABOUT
        "rotary" -> ManeuverKind.ROTARY
        "roundabout turn" -> ManeuverKind.ROUNDABOUT_TURN
        "exit roundabout" -> ManeuverKind.EXIT_ROUNDABOUT
        "exit rotary" -> ManeuverKind.EXIT_ROTARY
        "notification" -> ManeuverKind.NOTIFICATION
        else -> ManeuverKind.UNKNOWN
    }

    fun directionOf(modifier: String): Direction = when (modifier) {
        "uturn" -> Direction.UTURN
        "sharp right" -> Direction.SHARP_RIGHT
        "right" -> Direction.RIGHT
        "slight right" -> Direction.SLIGHT_RIGHT
        "straight" -> Direction.STRAIGHT
        "slight left" -> Direction.SLIGHT_LEFT
        "left" -> Direction.LEFT
        "sharp left" -> Direction.SHARP_LEFT
        else -> Direction.NONE
    }
}

/** Parses Nominatim `/search?format=jsonv2` responses. */
object NominatimParser {

    fun parse(json: String): List<Place> {
        val root = Json.parseToJsonElement(json)
        if (root !is JsonArray) return emptyList()
        return root.mapNotNull { e ->
            val o = e.jsonObject
            val lat = o.str("lat").toDoubleOrNull() ?: return@mapNotNull null
            val lon = o.str("lon").toDoubleOrNull() ?: return@mapNotNull null
            val parts = o.str("display_name").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val name = o.str("name").ifBlank { parts.firstOrNull() ?: "" }
            val rest = parts.filter { it != name }.take(3)
            Place(name = name, address = rest.joinToString(", "), location = GeoPoint(lat, lon))
        }
    }
}
