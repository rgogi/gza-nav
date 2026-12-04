package ge.gza.nav.core

import kotlin.math.abs
import kotlin.math.max

/** Where the driver is on the route right now. */
data class Progress(
    /** Position snapped to the route while on it, the raw fix otherwise. */
    val location: GeoPoint,
    /** Travel bearing in degrees. */
    val bearing: Double,
    val distanceAlong: Double,
    /** Step being driven; its maneuver is behind the driver. */
    val stepIndex: Int,
    /** Distance to the maneuver of step [stepIndex] + 1. */
    val distanceToManeuver: Double,
    val remainingMeters: Double,
    val remainingSeconds: Double,
    /** Estimated driving time to the next maneuver. */
    val secondsToManeuver: Double,
    val offRoute: Boolean,
    val arrived: Boolean,
) {
    val nextStepIndex: Int get() = stepIndex + 1
}

sealed interface NavEvent {
    data class Speak(val text: String) : NavEvent
    data object OffRoute : NavEvent
    data object Arrived : NavEvent
}

/**
 * Tracks a vehicle along a [Route]: snaps GPS fixes to the polyline, detects leaving the
 * route and arriving, and decides when to speak which Georgian prompt.
 *
 * Prompts are timed by speed: an early one about 50 s ahead, a second about 16 s ahead and
 * the final one about 5 s before the maneuver, each snapped to a round distance.
 * Not thread-safe; call [update] from one thread.
 */
class NavigationEngine(
    val route: Route,
    private val announceStart: Boolean = true,
    private val config: Config = Config(),
) {
    data class Config(
        val offRouteMeters: Double = 45.0,
        val offRouteFixes: Int = 3,
        val arrivalMeters: Double = 30.0,
        val continueAnnounceMeters: Double = 3_000.0,
        val defaultSpeedMps: Double = 13.9,
    )

    private val geometry = route.geometry
    private val cum = route.cumulativeMeters
    private val steps = route.steps

    private var segment = 0
    private var along = 0.0
    private var bearing = 0.0
    private var speed = config.defaultSpeedMps
    private var offRouteCount = 0
    private var offRouteReported = false
    private var arrived = false
    private var started = false
    private var lastStep = -1
    private var farDone = -1
    private var nearDone = -1
    private var nowDone = -1
    private var chained = -1

    /** Feed one location fix. Returns the new progress and any events to act on, in order. */
    fun update(
        position: GeoPoint,
        gpsSpeedMps: Double? = null,
        gpsBearing: Double? = null,
        accuracyMeters: Double? = null,
    ): Pair<Progress, List<NavEvent>> {
        val events = ArrayList<NavEvent>(2)
        if (gpsSpeedMps != null && gpsSpeedMps >= 0.0) speed = 0.6 * speed + 0.4 * gpsSpeedMps

        val heading = if (gpsSpeedMps != null && gpsSpeedMps > 3.0) gpsBearing else null
        val snap = snap(position, heading)
        val threshold = max(config.offRouteMeters, (accuracyMeters ?: 0.0) * 1.5)
        val onRoute = snap.distance <= threshold

        if (onRoute) {
            segment = snap.segment
            along = snap.along
            bearing = snap.bearing
            offRouteCount = 0
            offRouteReported = false
        } else {
            offRouteCount++
            if (gpsBearing != null) bearing = gpsBearing
            if (offRouteCount >= config.offRouteFixes && !offRouteReported && !arrived) {
                offRouteReported = true
                events += NavEvent.OffRoute
            }
        }

        val stepIndex = stepAt(along)
        val next = stepIndex + 1
        val toManeuver = if (next < steps.size) max(0.0, route.stepStartMeters[next] - along) else 0.0
        val remaining = max(0.0, route.lengthMeters - along)

        if (!started) {
            started = true
            lastStep = stepIndex
            if (announceStart) events += NavEvent.Speak(GeorgianInstructions.start(steps[stepIndex]))
        } else if (stepIndex != lastStep) {
            lastStep = stepIndex
            if (onRoute && next < steps.size && toManeuver > config.continueAnnounceMeters) {
                events += NavEvent.Speak(GeorgianInstructions.continueFor(toManeuver))
            }
        }

        val nearDestination = Geo.distanceMeters(position, route.destination) <=
            config.arrivalMeters + (accuracyMeters ?: 0.0)
        if (!arrived && ((onRoute && remaining <= config.arrivalMeters) || nearDestination)) {
            arrived = true
            events += NavEvent.Speak(GeorgianInstructions.arrival(steps.last()))
            events += NavEvent.Arrived
        } else if (!arrived && onRoute && next < steps.size) {
            announce(next, toManeuver)?.let { events += NavEvent.Speak(it) }
        }

        val progress = Progress(
            location = if (onRoute) snap.point else position,
            bearing = bearing,
            distanceAlong = along,
            stepIndex = stepIndex,
            distanceToManeuver = toManeuver,
            remainingMeters = remaining,
            remainingSeconds = remainingSeconds(stepIndex, along),
            secondsToManeuver = secondsInStep(stepIndex, along),
            offRoute = offRouteReported,
            arrived = arrived,
        )
        return progress to events
    }

    /** Progress at the start, before any fix arrives. */
    fun initialProgress(): Progress = Progress(
        location = geometry.first(),
        bearing = route.locate(0.0).second,
        distanceAlong = 0.0,
        stepIndex = 0,
        distanceToManeuver = if (steps.size > 1) route.stepStartMeters[1] else 0.0,
        remainingMeters = route.lengthMeters,
        remainingSeconds = route.durationSeconds,
        secondsToManeuver = steps[0].durationSeconds,
        offRoute = false,
        arrived = false,
    )

    private fun announce(index: Int, distance: Double): String? {
        val target = steps[index]
        val isArrival = target.maneuver.kind == ManeuverKind.ARRIVE
        val v = max(speed, 5.0)
        val nowAt = max(30.0, v * 5.0)
        val nearAt = niceBelow(v * 16.0, NEAR_OPTIONS)
        val farAt = niceBelow(v * 50.0, FAR_OPTIONS)

        if (nowDone != index && distance <= nowAt) {
            nowDone = index
            nearDone = index
            farDone = index
            if (isArrival) return null // arrival has its own prompt
            val follow = steps.getOrNull(index + 1)
            val gap = if (follow != null) route.stepStartMeters[index + 1] - route.stepStartMeters[index] else 0.0
            val chain = follow != null && gap < max(100.0, v * 8.0)
            if (chain) chained = index + 1
            return GeorgianInstructions.spokenNow(target, if (chain) follow else null)
        }
        if (nearDone != index && distance <= nearAt) {
            nearDone = index
            farDone = index
            if (chained == index) return null // already announced as "… შემდეგ …"
            return if (distance > nowAt + v * 3.0) GeorgianInstructions.spokenAhead(target, distance) else null
        }
        if (farDone != index && distance <= farAt) {
            farDone = index
            if (chained == index) return null
            return if (distance > nearAt + v * 10.0) GeorgianInstructions.spokenAhead(target, distance) else null
        }
        return null
    }

    private fun stepAt(distance: Double): Int {
        val starts = route.stepStartMeters
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= distance + 0.5) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Time left in the current step, pro rata by distance. */
    private fun secondsInStep(stepIndex: Int, distance: Double): Double {
        val start = route.stepStartMeters[stepIndex]
        val end = if (stepIndex + 1 < steps.size) route.stepStartMeters[stepIndex + 1] else route.lengthMeters
        val fraction = if (end > start) ((end - distance) / (end - start)).coerceIn(0.0, 1.0) else 0.0
        return steps[stepIndex].durationSeconds * fraction
    }

    private fun remainingSeconds(stepIndex: Int, distance: Double): Double {
        var seconds = secondsInStep(stepIndex, distance)
        for (j in stepIndex + 1 until steps.size) seconds += steps[j].durationSeconds
        return seconds
    }

    private data class Snap(
        val segment: Int,
        val point: GeoPoint,
        val along: Double,
        val distance: Double,
        val bearing: Double,
    )

    private fun snap(p: GeoPoint, heading: Double?): Snap {
        val lastSegment = geometry.size - 2
        var from = segment
        while (from > 0 && cum[segment] - cum[from] < 50.0) from--
        var to = segment
        while (to < lastSegment && cum[to] - cum[segment] < 1_000.0) to++
        var best = search(p, heading, from, to)
        if (best.distance > config.offRouteMeters && (from > 0 || to < lastSegment)) {
            // Lost the vehicle near the last position (tunnel, GPS jump): look along the whole route.
            val global = search(p, heading, 0, lastSegment)
            if (global.distance < best.distance) best = global
        }
        return best
    }

    private fun search(p: GeoPoint, heading: Double?, from: Int, to: Int): Snap {
        var best: Snap? = null
        var bestScore = Double.MAX_VALUE
        for (i in from..to) {
            val a = geometry[i]
            val b = geometry[i + 1]
            val proj = Geo.projectOntoSegment(p, a, b)
            val length = cum[i + 1] - cum[i]
            val segBearing = if (length > 0.1) Geo.bearingDegrees(a, b) else bearing
            var score = proj.distanceMeters
            if (heading != null && length > 0.1 && abs(Geo.angleDiff(heading, segBearing)) > 100.0) {
                score += 60.0 // prefer the carriageway in our direction of travel
            }
            if (score < bestScore) {
                bestScore = score
                best = Snap(i, proj.point, cum[i] + proj.t * length, proj.distanceMeters, segBearing)
            }
        }
        return best ?: Snap(0, geometry[0], 0.0, Geo.distanceMeters(p, geometry[0]), bearing)
    }

    private companion object {
        val NEAR_OPTIONS = doubleArrayOf(100.0, 150.0, 200.0, 300.0, 400.0, 500.0)
        val FAR_OPTIONS = doubleArrayOf(500.0, 1_000.0, 1_500.0, 2_000.0)

        /** Largest option not above [value], or the smallest option. */
        fun niceBelow(value: Double, options: DoubleArray): Double {
            var result = options[0]
            for (o in options) if (o <= value) result = o
            return result
        }
    }
}
