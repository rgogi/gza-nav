package ge.gza.nav.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

private const val M_PER_DEG = 111_195.0797

private fun GeoPoint.north(m: Double) = GeoPoint(lat + m / M_PER_DEG, lon)
private fun GeoPoint.east(m: Double) = GeoPoint(lat, lon + m / (M_PER_DEG * cos(Math.toRadians(lat))))

/** Freedom Square, Tbilisi: 1000 m north, turn right, 500 m east, arrive (left side). */
private object TestRoute {
    val start = GeoPoint(41.6934, 44.8015)
    val turn = start.north(1_000.0)
    val end = turn.east(500.0)

    val legA = (0..10).map { start.north(it * 100.0) }
    val legB = (0..5).map { turn.east(it * 100.0) }

    fun osrmJson(): String = """
        {"code":"Ok","routes":[{"distance":1500.0,"duration":108.0,"weight":108.0,
         "legs":[{"summary":"ჭავჭავაძის გამზირი, რუსთაველის გამზირი","distance":1500.0,"duration":108.0,
          "steps":[
           {"distance":1000.0,"duration":72.0,"name":"ჭავჭავაძის გამზირი","mode":"driving","driving_side":"right",
            "geometry":"${enc(legA)}",
            "maneuver":{"bearing_after":0,"bearing_before":0,"location":[${start.lon},${start.lat}],"type":"depart"}},
           {"distance":500.0,"duration":36.0,"name":"რუსთაველის გამზირი","ref":"","mode":"driving",
            "geometry":"${enc(legB)}",
            "maneuver":{"bearing_after":90,"bearing_before":0,"location":[${turn.lon},${turn.lat}],"type":"turn","modifier":"right"}},
           {"distance":0.0,"duration":0.0,"name":"რუსთაველის გამზირი","mode":"driving",
            "geometry":"${enc(listOf(end, end))}",
            "maneuver":{"bearing_after":0,"bearing_before":90,"location":[${end.lon},${end.lat}],"type":"arrive","modifier":"left"}}
          ]}]}],
         "waypoints":[]}
    """.trimIndent()

    fun route(): Route = OsrmParser.parse(osrmJson()).single()

    /** Polyline strings can contain backslashes, which JSON must escape. */
    private fun enc(points: List<GeoPoint>) = Polyline.encode(points).replace("\\", "\\\\")
}

class PolylineTest {
    @Test
    fun decodesReferenceExample() {
        val points = Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", precision = 5)
        assertEquals(3, points.size)
        assertEquals(38.5, points[0].lat, 1e-9)
        assertEquals(-120.2, points[0].lon, 1e-9)
        assertEquals(43.252, points[2].lat, 1e-9)
        assertEquals(-126.453, points[2].lon, 1e-9)
    }

    @Test
    fun roundTripsAtPrecision6() {
        val pts = listOf(GeoPoint(41.716667, 44.783333), GeoPoint(41.641111, 41.636111), GeoPoint(42.266, 42.7))
        val back = Polyline.decode(Polyline.encode(pts))
        pts.zip(back).forEach { (a, b) ->
            assertEquals(a.lat, b.lat, 1e-6)
            assertEquals(a.lon, b.lon, 1e-6)
        }
    }
}

class OsrmParserTest {
    @Test
    fun parsesStepsAndStitchesGeometry() {
        val route = TestRoute.route()
        assertEquals(3, route.steps.size)
        assertEquals(ManeuverKind.DEPART, route.steps[0].maneuver.kind)
        assertEquals(ManeuverKind.TURN, route.steps[1].maneuver.kind)
        assertEquals(Direction.RIGHT, route.steps[1].maneuver.direction)
        assertEquals("რუსთაველის გამზირი", route.steps[1].road)
        assertEquals(ManeuverKind.ARRIVE, route.steps[2].maneuver.kind)
        assertEquals(1_500.0, route.lengthMeters, 0.5)
        assertEquals(1_000.0, route.stepStartMeters[1], 0.5)
        assertEquals(route.lengthMeters, route.stepStartMeters[2], 1e-6)
        assertEquals(17, route.geometry.size) // 11 + 6 + 2, minus the two shared vertices
    }

    @Test
    fun parsesRotaryAndErrors() {
        val json = """
            {"code":"Ok","routes":[{"distance":10,"duration":2,"legs":[{"summary":"","steps":[
              {"distance":10,"duration":2,"name":"","rotary_name":"ჰეროების მოედანი","geometry":"",
               "maneuver":{"location":[44.78,41.72],"type":"rotary","modifier":"straight","exit":3}}]}]}]}
        """.trimIndent()
        val step = OsrmParser.parse(json).single().steps.single()
        assertEquals(ManeuverKind.ROTARY, step.maneuver.kind)
        assertEquals(3, step.maneuver.exitNumber)
        assertEquals("ჰეროების მოედანი", step.rotaryName)

        val error = runCatching { OsrmParser.parse("""{"code":"NoRoute","message":"Impossible route"}""") }
        assertTrue(error.exceptionOrNull() is RoutingException)
        assertEquals("Impossible route", error.exceptionOrNull()?.message)
    }

    @Test
    fun parsesNominatim() {
        val json = """
            [{"place_id":1,"lat":"41.6971","lon":"44.7994","name":"თავისუფლების მოედანი",
              "display_name":"თავისუფლების მოედანი, ძველი თბილისი, თბილისი, 0105, საქართველო"},
             {"place_id":2,"lat":"bad","lon":"44.0","display_name":"x"}]
        """.trimIndent()
        val places = NominatimParser.parse(json)
        assertEquals(1, places.size)
        assertEquals("თავისუფლების მოედანი", places[0].name)
        assertEquals("ძველი თბილისი, თბილისი, 0105", places[0].address)
        assertEquals(41.6971, places[0].location.lat, 1e-9)
    }
}

class NavigationEngineTest {

    private fun drive(engine: NavigationEngine, from: Double, to: Double, step: Double = 13.9): List<NavEvent> {
        val events = ArrayList<NavEvent>()
        var d = from
        while (d <= to) {
            val (p, b) = engine.route.locate(d)
            events += engine.update(p, gpsSpeedMps = 13.9, gpsBearing = b, accuracyMeters = 5.0).second
            d += step
        }
        return events
    }

    @Test
    fun speaksGeorgianPromptsInOrder() {
        val engine = NavigationEngine(TestRoute.route())
        val spoken = drive(engine, 0.0, 1_500.0).filterIsInstance<NavEvent.Speak>().map { it.text }
        assertEquals(
            listOf(
                "იმოძრავეთ ჩრდილოეთით ჭავჭავაძის გამზირზე. გზა მშვიდობისა!",
                "ხუთას მეტრში მოუხვიეთ მარჯვნივ რუსთაველის გამზირზე",
                "ორას მეტრში მოუხვიეთ მარჯვნივ რუსთაველის გამზირზე",
                "მოუხვიეთ მარჯვნივ რუსთაველის გამზირზე",
                "ხუთას მეტრში მიაღწევთ დანიშნულების ადგილს",
                "ორას მეტრში მიაღწევთ დანიშნულების ადგილს",
                "თქვენ მიაღწიეთ დანიშნულების ადგილს, ის მარცხნივ არის",
            ),
            spoken,
        )
    }

    @Test
    fun reportsProgress() {
        val engine = NavigationEngine(TestRoute.route())
        val (p, _) = engine.route.locate(400.0)
        val progress = engine.update(p, 13.9, 0.0, 5.0).first
        assertEquals(0, progress.stepIndex)
        assertEquals(600.0, progress.distanceToManeuver, 1.0)
        assertEquals(1_100.0, progress.remainingMeters, 1.0)
        assertEquals(43.2 + 36.0, progress.remainingSeconds, 0.5)
        assertFalse(progress.offRoute)

        val (q, _) = engine.route.locate(1_200.0)
        val later = engine.update(q, 13.9, 90.0, 5.0).first
        assertEquals(1, later.stepIndex)
        assertEquals(300.0, later.distanceToManeuver, 1.0)
    }

    @Test
    fun detectsLeavingTheRouteOnce() {
        val engine = NavigationEngine(TestRoute.route(), announceStart = false)
        drive(engine, 0.0, 300.0)
        val wrongTurn = TestRoute.start.north(300.0)
        val events = (1..5).flatMap { i ->
            engine.update(wrongTurn.east(150.0 + i * 15), 13.9, 90.0, 5.0).second
        }
        assertEquals(1, events.count { it == NavEvent.OffRoute })

        // Back on the route, then off again: reported again.
        drive(engine, 320.0, 360.0)
        val again = (1..3).flatMap { engine.update(TestRoute.start.north(360.0).east(200.0), 13.9, 90.0, 5.0).second }
        assertEquals(1, again.count { it == NavEvent.OffRoute })
    }

    @Test
    fun chainsCloseManeuvers() {
        // Turn right, then left only 60 m later.
        val a = GeoPoint(41.70, 44.78)
        val b = a.north(600.0)
        val c = b.east(60.0)
        val d = c.north(400.0)
        fun s(kind: ManeuverKind, dir: Direction, at: GeoPoint, geom: List<GeoPoint>, name: String, dist: Double) =
            RouteStep(Maneuver(kind, dir, at), name = name, distanceMeters = dist, durationSeconds = dist / 13.9, geometry = geom)
        val route = Route(
            listOf(
                s(ManeuverKind.DEPART, Direction.NONE, a, listOf(a, b), "", 600.0),
                s(ManeuverKind.TURN, Direction.RIGHT, b, listOf(b, c), "", 60.0),
                s(ManeuverKind.TURN, Direction.LEFT, c, listOf(c, d), "ბარნოვის ქუჩა", 400.0),
                s(ManeuverKind.ARRIVE, Direction.NONE, d, listOf(d, d), "", 0.0),
            ),
            1_060.0, 76.0,
        )
        val engine = NavigationEngine(route, announceStart = false)
        val spoken = drive(engine, 0.0, 700.0).filterIsInstance<NavEvent.Speak>().map { it.text }
        assertTrue(spoken.toString(), spoken.contains("მოუხვიეთ მარჯვნივ, შემდეგ მოუხვიეთ მარცხნივ ბარნოვის ქუჩაზე"))
        // The chained left turn is not announced again in advance, only when it is due.
        assertEquals(spoken.toString(), 1, spoken.count { it == "მოუხვიეთ მარცხნივ ბარნოვის ქუჩაზე" })
    }
}

class GeoUriTest {
    @Test
    fun parsesAssistantIntents() {
        val text = GeoUri.parse("geo:0,0?q=%E1%83%A0%E1%83%A3%E1%83%A1%E1%83%97%E1%83%90%E1%83%95%E1%83%94%E1%83%9A%E1%83%98%E1%83%A1+%E1%83%92%E1%83%90%E1%83%9B%E1%83%96%E1%83%98%E1%83%A0%E1%83%98")!!
        assertEquals("რუსთაველის გამზირი", text.query)
        assertEquals(null, text.point)

        val labelled = GeoUri.parse("geo:0,0?q=41.6934,44.8015(თავისუფლების მოედანი)")!!
        assertEquals(41.6934, labelled.point!!.lat, 1e-9)
        assertEquals("თავისუფლების მოედანი", labelled.label)

        val plain = GeoUri.parse("geo:41.64,41.63")!!
        assertEquals(41.63, plain.point!!.lon, 1e-9)

        assertEquals(null, GeoUri.parse("https://example.com"))
        assertEquals(GeoPoint(41.7151, 44.793), GeoUri.parseCoordinates(" 41.7151, 44.7930 "))
        assertEquals(null, GeoUri.parseCoordinates("რუსთაველი 12"))
    }

    @Test
    fun secondsToManeuverIsProRata() {
        val engine = NavigationEngine(TestRoute.route(), announceStart = false)
        val (p, _) = engine.route.locate(250.0)
        assertEquals(54.0, engine.update(p, 13.9, 0.0, 5.0).first.secondsToManeuver, 0.5)
    }
}
