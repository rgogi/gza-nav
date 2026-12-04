package ge.gza.nav.core

/** Case endings for road and place names. */
object GeorgianGrammar {

    /** Mkhedruli letters (ა … ჺ). */
    fun isGeorgian(c: Char): Boolean = c in 'ა'..'ჺ'

    fun hasGeorgian(s: String): Boolean = s.any { isGeorgian(it) }

    /**
     * Adds the postposition -ზე ("on/onto") to the last word of a name:
     * "რუსთაველის გამზირი" → "რუსთაველის გამზირზე", "ქუჩა" → "ქუჩაზე", "S1" → "S1-ზე".
     */
    fun onto(name: String): String {
        val n = name.trim()
        if (n.isEmpty()) return n
        val last = n.last()
        return when {
            !isGeorgian(last) -> "$n-ზე"
            last == 'ი' -> n.dropLast(1) + "ზე"
            else -> n + "ზე"
        }
    }

    /** Genitive: "თბილისი" → "თბილისის", "მცხეთა" → "მცხეთის", "E60" → "E60-ის". */
    fun genitive(name: String): String {
        val n = name.trim()
        if (n.isEmpty()) return n
        val last = n.last()
        return when {
            !isGeorgian(last) -> "$n-ის"
            last == 'ი' || last == 'ა' || last == 'ე' -> n.dropLast(1) + "ის"
            else -> n + "ს"
        }
    }

    private val COMPASS = arrayOf(
        "ჩრდილოეთით", "ჩრდილო-აღმოსავლეთით", "აღმოსავლეთით", "სამხრეთ-აღმოსავლეთით",
        "სამხრეთით", "სამხრეთ-დასავლეთით", "დასავლეთით", "ჩრდილო-დასავლეთით",
    )

    /** Heading as an adverb: 0° → "ჩრდილოეთით" (northwards). */
    fun compass(bearing: Int): String {
        val b = ((bearing % 360) + 360) % 360
        return COMPASS[((b + 22.5) / 45.0).toInt() % 8]
    }
}

/**
 * Georgian turn-by-turn wording. All phrases use the polite imperative ("მოუხვიეთ").
 * Screen text carries no distance (the car host draws it); spoken text adds it in words.
 */
object GeorgianInstructions {

    const val ARRIVED = "თქვენ მიაღწიეთ დანიშნულების ადგილს"
    const val REROUTING = "მარშრუტის გადაანგარიშება"
    const val SAFE_TRIP = "გზა მშვიდობისა!"

    /** Cue shown on the car screen, e.g. "მოუხვიეთ მარჯვნივ რუსთაველის გამზირზე". */
    fun text(step: RouteStep): String = phrase(step)

    /** Prompt spoken ahead of a maneuver: "ორას მეტრში მოუხვიეთ მარჯვნივ …". */
    fun spokenAhead(step: RouteStep, distanceMeters: Double): String {
        val inDistance = GeorgianNumbers.inDistance(distanceMeters)
        return if (step.maneuver.kind == ManeuverKind.ARRIVE) {
            "$inDistance მიაღწევთ დანიშნულების ადგილს"
        } else {
            "$inDistance ${phrase(step)}"
        }
    }

    /** Prompt spoken at the maneuver; [then] chains a maneuver that follows right after. */
    fun spokenNow(step: RouteStep, then: RouteStep? = null): String {
        val base = if (step.maneuver.kind == ManeuverKind.ARRIVE) arrival(step) else phrase(step)
        return when {
            then == null -> base
            then.maneuver.kind == ManeuverKind.ARRIVE -> "$base, შემდეგ მიაღწევთ დანიშნულების ადგილს"
            else -> "$base, შემდეგ ${phrase(then)}"
        }
    }

    /** First prompt of a trip. */
    fun start(first: RouteStep): String = "${phrase(first)}. $SAFE_TRIP"

    /** "გააგრძელეთ მოძრაობა ხუთი კილომეტრის განმავლობაში" (continue for 5 km). */
    fun continueFor(distanceMeters: Double): String =
        "გააგრძელეთ მოძრაობა ${GeorgianNumbers.ofDistance(distanceMeters)} განმავლობაში"

    /** Spoken on arrival, with the side of the road if known. */
    fun arrival(step: RouteStep): String = when {
        step.maneuver.direction.isLeft -> "$ARRIVED, ის მარცხნივ არის"
        step.maneuver.direction.isRight -> "$ARRIVED, ის მარჯვნივ არის"
        else -> ARRIVED
    }

    fun phrase(step: RouteStep): String {
        val m = step.maneuver
        val d = m.direction
        val road = step.road
        val onto = if (road.isNotEmpty()) " " + GeorgianGrammar.onto(road) else ""
        val destination = step.firstDestination
        val towards = if (destination.isNotEmpty() && GeorgianGrammar.hasGeorgian(destination)) {
            ", ${GeorgianGrammar.genitive(destination)} მიმართულებით"
        } else {
            ""
        }
        return when (m.kind) {
            ManeuverKind.DEPART -> "იმოძრავეთ ${GeorgianGrammar.compass(m.bearingAfter)}$onto"

            ManeuverKind.ARRIVE -> when {
                d.isLeft -> "დანიშნულების ადგილი მარცხნივ"
                d.isRight -> "დანიშნულების ადგილი მარჯვნივ"
                else -> "დანიშნულების ადგილი"
            }

            ManeuverKind.TURN -> turn(d) + onto

            ManeuverKind.NEW_NAME ->
                if (road.isNotEmpty()) "გააგრძელეთ მოძრაობა$onto" else "გააგრძელეთ პირდაპირ"

            ManeuverKind.CONTINUE -> when (d) {
                Direction.SLIGHT_LEFT, Direction.SLIGHT_RIGHT -> keep(d) + onto
                Direction.STRAIGHT, Direction.NONE -> "გააგრძელეთ პირდაპირ$onto"
                else -> turn(d) + onto
            }

            ManeuverKind.USE_LANE -> keep(d)

            ManeuverKind.MERGE -> "შეუერთდით მოძრაობას$onto"

            ManeuverKind.ON_RAMP ->
                turn(d) + (if (onto.isNotEmpty()) onto else " მაგისტრალზე") + towards

            ManeuverKind.OFF_RAMP ->
                (if (d.isLeft) "გამოიყენეთ გასასვლელი მარცხნივ" else "გამოიყენეთ გასასვლელი მარჯვნივ") +
                    (if (towards.isNotEmpty()) towards else onto)

            ManeuverKind.FORK ->
                "გზაგასაყარზე " + keep(d) + (if (onto.isNotEmpty()) onto else towards)

            ManeuverKind.END_OF_ROAD -> "გზის ბოლოს " + turn(d) + onto

            ManeuverKind.ROUNDABOUT, ManeuverKind.ROTARY -> {
                val place = if (m.kind == ManeuverKind.ROTARY && step.rotaryName.isNotBlank()) {
                    GeorgianGrammar.onto(step.rotaryName)
                } else {
                    "წრიულ მოძრაობაზე"
                }
                val exit = m.exitNumber
                when {
                    exit != null && exit > 0 -> {
                        val leave = if (road.isNotEmpty()) " და გადით${onto}" else ""
                        "$place გამოიყენეთ ${GeorgianNumbers.ordinal(exit)} გასასვლელი$leave"
                    }
                    road.isNotEmpty() -> "$place გადით$onto"
                    else -> "$place გააგრძელეთ მოძრაობა"
                }
            }

            ManeuverKind.ROUNDABOUT_TURN -> "წრიულ მოძრაობაზე " + turn(d) + onto

            ManeuverKind.EXIT_ROUNDABOUT, ManeuverKind.EXIT_ROTARY -> "გადით წრიული მოძრაობიდან$onto"

            ManeuverKind.NOTIFICATION, ManeuverKind.UNKNOWN -> "გააგრძელეთ მარშრუტით"
        }
    }

    private fun turn(d: Direction): String = when (d) {
        Direction.UTURN -> "შემობრუნდით"
        Direction.SHARP_LEFT -> "მკვეთრად მოუხვიეთ მარცხნივ"
        Direction.LEFT -> "მოუხვიეთ მარცხნივ"
        Direction.SLIGHT_LEFT -> "ოდნავ მოუხვიეთ მარცხნივ"
        Direction.SHARP_RIGHT -> "მკვეთრად მოუხვიეთ მარჯვნივ"
        Direction.RIGHT -> "მოუხვიეთ მარჯვნივ"
        Direction.SLIGHT_RIGHT -> "ოდნავ მოუხვიეთ მარჯვნივ"
        Direction.STRAIGHT, Direction.NONE -> "გააგრძელეთ პირდაპირ"
    }

    private fun keep(d: Direction): String = when {
        d.isLeft -> "დაიჭირეთ მარცხნივ"
        d.isRight -> "დაიჭირეთ მარჯვნივ"
        else -> "გააგრძელეთ პირდაპირ"
    }
}
