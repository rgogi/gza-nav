package ge.gza.nav.car

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.core.graphics.drawable.IconCompat
import ge.gza.nav.R
import ge.gza.nav.core.Direction
import ge.gza.nav.core.GeorgianInstructions
import ge.gza.nav.core.ManeuverKind
import ge.gza.nav.core.RouteStep
import ge.gza.nav.map.MapRenderer
import java.util.TimeZone
import kotlin.math.roundToInt
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import ge.gza.nav.core.Maneuver as RouteManeuver

/** Conversions from the route model to Car App Library templates. */
object CarUi {

    /** Background of the turn card (day, night). */
    val CARD_COLOR: CarColor = CarColor.createCustom(0xFF174EA6.toInt(), 0xFF0E3A7D.toInt())

    fun icon(context: CarContext, @DrawableRes res: Int, tinted: Boolean = true): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(context, res))
            .apply { if (tinted) setTint(CarColor.DEFAULT) }
            .build()

    /** Distance rounded like the spoken prompts, in metric units. */
    fun distance(meters: Double): Distance = when {
        meters < 100.0 -> Distance.create(((meters / 10.0).roundToInt() * 10).toDouble(), Distance.UNIT_METERS)
        meters < 975.0 -> Distance.create(((meters / 50.0).roundToInt() * 50).toDouble(), Distance.UNIT_METERS)
        meters < 10_000.0 -> Distance.create(meters / 1_000.0, Distance.UNIT_KILOMETERS_P1)
        else -> Distance.create(meters / 1_000.0, Distance.UNIT_KILOMETERS)
    }

    fun arrivalIn(seconds: Double): DateTimeWithZone =
        DateTimeWithZone.create(System.currentTimeMillis() + (seconds * 1_000).toLong(), TimeZone.getDefault())

    fun estimate(meters: Double, seconds: Double): TravelEstimate =
        TravelEstimate.Builder(distance(meters), arrivalIn(seconds))
            .setRemainingTimeSeconds(seconds.toLong().coerceAtLeast(0))
            .build()

    fun step(context: CarContext, step: RouteStep): Step =
        Step.Builder(GeorgianInstructions.text(step))
            .setManeuver(maneuver(context, step.maneuver))
            .apply { if (step.road.isNotEmpty()) setRoad(step.road) }
            .build()

    fun maneuver(context: CarContext, m: RouteManeuver): CarManeuver {
        val type = maneuverType(m)
        return CarManeuver.Builder(type)
            .setIcon(icon(context, maneuverIcon(m), tinted = false))
            .apply { if (type == CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW) setRoundaboutExitNumber(m.exitNumber ?: 1) }
            .build()
    }

    /** Georgia drives on the right, so U-turns go left and roundabouts run counter-clockwise. */
    fun maneuverType(m: RouteManeuver): Int {
        val d = m.direction
        return when (m.kind) {
            ManeuverKind.DEPART -> CarManeuver.TYPE_DEPART
            ManeuverKind.ARRIVE -> when {
                d.isLeft -> CarManeuver.TYPE_DESTINATION_LEFT
                d.isRight -> CarManeuver.TYPE_DESTINATION_RIGHT
                d == Direction.STRAIGHT -> CarManeuver.TYPE_DESTINATION_STRAIGHT
                else -> CarManeuver.TYPE_DESTINATION
            }
            ManeuverKind.NEW_NAME -> CarManeuver.TYPE_NAME_CHANGE
            ManeuverKind.CONTINUE, ManeuverKind.USE_LANE -> when (d) {
                Direction.SLIGHT_LEFT -> CarManeuver.TYPE_KEEP_LEFT
                Direction.SLIGHT_RIGHT -> CarManeuver.TYPE_KEEP_RIGHT
                Direction.STRAIGHT, Direction.NONE -> CarManeuver.TYPE_STRAIGHT
                else -> turnType(d)
            }
            ManeuverKind.TURN, ManeuverKind.END_OF_ROAD, ManeuverKind.ROUNDABOUT_TURN -> turnType(d)
            ManeuverKind.MERGE -> when {
                d.isLeft -> CarManeuver.TYPE_MERGE_LEFT
                d.isRight -> CarManeuver.TYPE_MERGE_RIGHT
                else -> CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED
            }
            ManeuverKind.ON_RAMP -> when (d) {
                Direction.SLIGHT_LEFT -> CarManeuver.TYPE_ON_RAMP_SLIGHT_LEFT
                Direction.LEFT -> CarManeuver.TYPE_ON_RAMP_NORMAL_LEFT
                Direction.SHARP_LEFT -> CarManeuver.TYPE_ON_RAMP_SHARP_LEFT
                Direction.UTURN -> CarManeuver.TYPE_ON_RAMP_U_TURN_LEFT
                Direction.RIGHT -> CarManeuver.TYPE_ON_RAMP_NORMAL_RIGHT
                Direction.SHARP_RIGHT -> CarManeuver.TYPE_ON_RAMP_SHARP_RIGHT
                else -> CarManeuver.TYPE_ON_RAMP_SLIGHT_RIGHT
            }
            ManeuverKind.OFF_RAMP -> when (d) {
                Direction.SLIGHT_LEFT -> CarManeuver.TYPE_OFF_RAMP_SLIGHT_LEFT
                Direction.LEFT, Direction.SHARP_LEFT -> CarManeuver.TYPE_OFF_RAMP_NORMAL_LEFT
                Direction.RIGHT, Direction.SHARP_RIGHT -> CarManeuver.TYPE_OFF_RAMP_NORMAL_RIGHT
                else -> CarManeuver.TYPE_OFF_RAMP_SLIGHT_RIGHT
            }
            ManeuverKind.FORK -> when {
                d.isLeft -> CarManeuver.TYPE_FORK_LEFT
                d.isRight -> CarManeuver.TYPE_FORK_RIGHT
                else -> CarManeuver.TYPE_STRAIGHT
            }
            ManeuverKind.ROUNDABOUT, ManeuverKind.ROTARY ->
                if ((m.exitNumber ?: 0) > 0) {
                    CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
                } else {
                    CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW
                }
            ManeuverKind.EXIT_ROUNDABOUT, ManeuverKind.EXIT_ROTARY -> CarManeuver.TYPE_ROUNDABOUT_EXIT_CCW
            ManeuverKind.NOTIFICATION, ManeuverKind.UNKNOWN -> CarManeuver.TYPE_STRAIGHT
        }
    }

    private fun turnType(d: Direction): Int = when (d) {
        Direction.UTURN -> CarManeuver.TYPE_U_TURN_LEFT
        Direction.SHARP_LEFT -> CarManeuver.TYPE_TURN_SHARP_LEFT
        Direction.LEFT -> CarManeuver.TYPE_TURN_NORMAL_LEFT
        Direction.SLIGHT_LEFT -> CarManeuver.TYPE_TURN_SLIGHT_LEFT
        Direction.SLIGHT_RIGHT -> CarManeuver.TYPE_TURN_SLIGHT_RIGHT
        Direction.RIGHT -> CarManeuver.TYPE_TURN_NORMAL_RIGHT
        Direction.SHARP_RIGHT -> CarManeuver.TYPE_TURN_SHARP_RIGHT
        Direction.STRAIGHT, Direction.NONE -> CarManeuver.TYPE_STRAIGHT
    }

    @DrawableRes
    fun maneuverIcon(m: RouteManeuver): Int {
        val d = m.direction
        return when (m.kind) {
            ManeuverKind.DEPART -> R.drawable.ic_maneuver_depart
            ManeuverKind.ARRIVE -> R.drawable.ic_maneuver_destination
            ManeuverKind.ROUNDABOUT, ManeuverKind.ROTARY, ManeuverKind.EXIT_ROUNDABOUT, ManeuverKind.EXIT_ROTARY ->
                R.drawable.ic_maneuver_roundabout
            ManeuverKind.MERGE -> R.drawable.ic_maneuver_merge
            ManeuverKind.FORK -> when {
                d.isLeft -> R.drawable.ic_maneuver_fork_left
                d.isRight -> R.drawable.ic_maneuver_fork_right
                else -> R.drawable.ic_maneuver_straight
            }
            ManeuverKind.ON_RAMP, ManeuverKind.OFF_RAMP -> when {
                d.isLeft -> R.drawable.ic_maneuver_slight_left
                else -> R.drawable.ic_maneuver_slight_right
            }
            ManeuverKind.CONTINUE, ManeuverKind.USE_LANE -> when (d) {
                Direction.SLIGHT_LEFT -> R.drawable.ic_maneuver_fork_left
                Direction.SLIGHT_RIGHT -> R.drawable.ic_maneuver_fork_right
                else -> directionIcon(d)
            }
            else -> directionIcon(d)
        }
    }

    @DrawableRes
    private fun directionIcon(d: Direction): Int = when (d) {
        Direction.UTURN -> R.drawable.ic_maneuver_uturn
        Direction.SHARP_LEFT -> R.drawable.ic_maneuver_sharp_left
        Direction.LEFT -> R.drawable.ic_maneuver_turn_left
        Direction.SLIGHT_LEFT -> R.drawable.ic_maneuver_slight_left
        Direction.SLIGHT_RIGHT -> R.drawable.ic_maneuver_slight_right
        Direction.RIGHT -> R.drawable.ic_maneuver_turn_right
        Direction.SHARP_RIGHT -> R.drawable.ic_maneuver_sharp_right
        Direction.STRAIGHT, Direction.NONE -> R.drawable.ic_maneuver_straight
    }

    /** Map buttons: pan, recenter, zoom in, zoom out (the host allows four, icons only). */
    fun mapActions(context: CarContext, renderer: MapRenderer): ActionStrip =
        ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(
                Action.Builder()
                    .setIcon(icon(context, R.drawable.ic_my_location))
                    .setOnClickListener { renderer.recenter() }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setIcon(icon(context, R.drawable.ic_zoom_in))
                    .setOnClickListener { renderer.zoomBy(1.0) }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setIcon(icon(context, R.drawable.ic_zoom_out))
                    .setOnClickListener { renderer.zoomBy(-1.0) }
                    .build(),
            )
            .build()
}
