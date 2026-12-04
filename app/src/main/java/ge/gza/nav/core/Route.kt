package ge.gza.nav.core

/** What the driver has to do at a maneuver point (mirrors OSRM maneuver types). */
enum class ManeuverKind {
    DEPART, ARRIVE, TURN, NEW_NAME, CONTINUE, MERGE, ON_RAMP, OFF_RAMP, FORK, END_OF_ROAD,
    USE_LANE, ROUNDABOUT, ROTARY, ROUNDABOUT_TURN, EXIT_ROUNDABOUT, EXIT_ROTARY, NOTIFICATION, UNKNOWN;

    val isRoundabout: Boolean get() = this == ROUNDABOUT || this == ROTARY
}

/** Direction modifier of a maneuver. */
enum class Direction {
    UTURN, SHARP_RIGHT, RIGHT, SLIGHT_RIGHT, STRAIGHT, SLIGHT_LEFT, LEFT, SHARP_LEFT, NONE;

    val isLeft: Boolean get() = this == SHARP_LEFT || this == LEFT || this == SLIGHT_LEFT
    val isRight: Boolean get() = this == SHARP_RIGHT || this == RIGHT || this == SLIGHT_RIGHT
}

data class Maneuver(
    val kind: ManeuverKind,
    val direction: Direction,
    val location: GeoPoint,
    val bearingBefore: Int = 0,
    val bearingAfter: Int = 0,
    /** Roundabout exit to take, counted from 1. */
    val exitNumber: Int? = null,
)

/** One instruction: the maneuver at its start, then the road travelled until the next one. */
data class RouteStep(
    val maneuver: Maneuver,
    /** Name of the road after the maneuver, e.g. "რუსთაველის გამზირი". */
    val name: String = "",
    /** Road reference, e.g. "ს1" or "E60". */
    val ref: String = "",
    /** Signposted destinations, e.g. "ს1: თბილისი, გორი". */
    val destinations: String = "",
    /** Name of a large named roundabout, e.g. "ჰეროების მოედანი". */
    val rotaryName: String = "",
    val distanceMeters: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val geometry: List<GeoPoint> = emptyList(),
) {
    /** Best label for the road: its name, else its reference number. */
    val road: String
        get() = when {
            name.isNotBlank() -> name.substringBefore(';').trim()
            ref.isNotBlank() -> ref.substringBefore(';').trim()
            else -> ""
        }

    /** First signposted destination without the road number, e.g. "თბილისი". */
    val firstDestination: String
        get() {
            if (destinations.isBlank()) return ""
            val afterRef = if (destinations.contains(':')) destinations.substringAfter(':') else destinations
            return afterRef.split(',', ';').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        }
}

/**
 * A drivable route. The full polyline is stitched from the step geometries so that each
 * maneuver sits exactly on a polyline vertex, which keeps progress tracking consistent.
 */
class Route(
    val steps: List<RouteStep>,
    /** Distance reported by the router. */
    val distanceMeters: Double,
    /** Duration reported by the router. */
    val durationSeconds: Double,
    /** Main roads used, e.g. "ს1, ჭავჭავაძის გამზირი". */
    val summary: String = "",
) {
    val geometry: List<GeoPoint>
    val cumulativeMeters: DoubleArray
    val stepStartIndex: IntArray
    val stepStartMeters: DoubleArray

    init {
        require(steps.isNotEmpty()) { "A route needs at least one step" }
        val points = ArrayList<GeoPoint>()
        val starts = IntArray(steps.size)
        steps.forEachIndexed { i, step ->
            val g = step.geometry.ifEmpty { listOf(step.maneuver.location) }
            if (points.isNotEmpty() && Geo.distanceMeters(points.last(), g.first()) < 0.5) {
                starts[i] = points.size - 1
                for (j in 1 until g.size) points.add(g[j])
            } else {
                starts[i] = points.size
                points.addAll(g)
            }
        }
        if (points.size == 1) points.add(points[0])
        geometry = points
        cumulativeMeters = DoubleArray(points.size)
        for (k in 1 until points.size) {
            cumulativeMeters[k] = cumulativeMeters[k - 1] + Geo.distanceMeters(points[k - 1], points[k])
        }
        stepStartIndex = starts
        stepStartMeters = DoubleArray(steps.size) { cumulativeMeters[starts[it]] }
    }

    /** Polyline length, used for all progress maths. */
    val lengthMeters: Double get() = cumulativeMeters.last()

    val destination: GeoPoint get() = geometry.last()

    /** Point and travel bearing at [distance] metres from the start (clamped to the route). */
    fun locate(distance: Double): Pair<GeoPoint, Double> {
        val d = distance.coerceIn(0.0, lengthMeters)
        var lo = 0
        var hi = cumulativeMeters.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (cumulativeMeters[mid] <= d) lo = mid else hi = mid
        }
        val a = geometry[lo]
        val b = geometry[hi]
        val seg = cumulativeMeters[hi] - cumulativeMeters[lo]
        val t = if (seg <= 0.0) 0.0 else (d - cumulativeMeters[lo]) / seg
        return Geo.interpolate(a, b, t) to Geo.bearingDegrees(a, b)
    }
}
