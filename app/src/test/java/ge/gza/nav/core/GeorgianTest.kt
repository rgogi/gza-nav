package ge.gza.nav.core

import org.junit.Assert.assertEquals
import org.junit.Test

class GeorgianNumbersTest {

    @Test
    fun cardinalsFollowTheVigesimalSystem() {
        val expected = mapOf(
            0 to "ნული", 1 to "ერთი", 8 to "რვა", 11 to "თერთმეტი", 19 to "ცხრამეტი",
            20 to "ოცი", 21 to "ოცდაერთი", 35 to "ოცდათხუთმეტი", 40 to "ორმოცი",
            50 to "ორმოცდაათი", 60 to "სამოცი", 75 to "სამოცდათხუთმეტი", 80 to "ოთხმოცი",
            99 to "ოთხმოცდაცხრამეტი", 100 to "ასი", 150 to "ას ორმოცდაათი", 200 to "ორასი",
            250 to "ორას ორმოცდაათი", 800 to "რვაასი", 900 to "ცხრაასი", 1000 to "ათასი",
            1500 to "ათას ხუთასი", 2000 to "ორი ათასი", 2024 to "ორი ათას ოცდაოთხი",
        )
        expected.forEach { (n, words) -> assertEquals("cardinal($n)", words, GeorgianNumbers.cardinal(n)) }
    }

    @Test
    fun attributiveDropsFinalI() {
        assertEquals("ორას", GeorgianNumbers.attributive(200))
        assertEquals("ერთ", GeorgianNumbers.attributive(1))
        assertEquals("რვა", GeorgianNumbers.attributive(8))
        assertEquals("ორმოცდაათ", GeorgianNumbers.attributive(50))
        assertEquals("ას", GeorgianNumbers.attributive(100))
    }

    @Test
    fun ordinals() {
        val expected = listOf(
            "პირველი", "მეორე", "მესამე", "მეოთხე", "მეხუთე", "მეექვსე", "მეშვიდე", "მერვე",
            "მეცხრე", "მეათე", "მეთერთმეტე", "მეთორმეტე",
        )
        expected.forEachIndexed { i, words -> assertEquals(words, GeorgianNumbers.ordinal(i + 1)) }
        assertEquals("მეოცე", GeorgianNumbers.ordinal(20))
    }

    @Test
    fun spokenDistances() {
        assertEquals("ორმოცდაათ მეტრში", GeorgianNumbers.inDistance(48.0))
        assertEquals("ას მეტრში", GeorgianNumbers.inDistance(97.0))
        assertEquals("ორას მეტრში", GeorgianNumbers.inDistance(193.8))
        assertEquals("ხუთას მეტრში", GeorgianNumbers.inDistance(499.6))
        assertEquals("ცხრაას ორმოცდაათ მეტრში", GeorgianNumbers.inDistance(960.0))
        assertEquals("ერთ კილომეტრში", GeorgianNumbers.inDistance(980.0))
        assertEquals("ერთნახევარ კილომეტრში", GeorgianNumbers.inDistance(1_480.0))
        assertEquals("ორ კილომეტრში", GeorgianNumbers.inDistance(2_100.0))
        assertEquals("რვანახევარ კილომეტრში", GeorgianNumbers.inDistance(8_400.0))
        assertEquals("თორმეტ კილომეტრში", GeorgianNumbers.inDistance(12_300.0))
        assertEquals("ხუთი კილომეტრის", GeorgianNumbers.ofDistance(5_100.0))
        assertEquals("ორნახევარი კილომეტრის", GeorgianNumbers.ofDistance(2_600.0))
        assertEquals("სამასი მეტრის", GeorgianNumbers.ofDistance(310.0))
    }

    @Test
    fun displayDistances() {
        assertEquals("80 მ", GeorgianNumbers.display(83.0))
        assertEquals("250 მ", GeorgianNumbers.display(240.0))
        assertEquals("1 კმ", GeorgianNumbers.display(990.0))
        assertEquals("1,5 კმ", GeorgianNumbers.display(1_520.0))
        assertEquals("23 კმ", GeorgianNumbers.display(23_400.0))
    }
}

class GeorgianGrammarTest {

    @Test
    fun ontoAddsZe() {
        assertEquals("რუსთაველის გამზირზე", GeorgianGrammar.onto("რუსთაველის გამზირი"))
        assertEquals("აღმაშენებლის ხეივანზე", GeorgianGrammar.onto("აღმაშენებლის ხეივანი"))
        assertEquals("ლესელიძის ქუჩაზე", GeorgianGrammar.onto("ლესელიძის ქუჩა"))
        assertEquals("მტკვრის სანაპიროზე", GeorgianGrammar.onto("მტკვრის სანაპირო"))
        assertEquals("ს1-ზე", GeorgianGrammar.onto("ს1"))
        assertEquals("E60-ზე", GeorgianGrammar.onto("E60"))
    }

    @Test
    fun genitive() {
        assertEquals("თბილისის", GeorgianGrammar.genitive("თბილისი"))
        assertEquals("მცხეთის", GeorgianGrammar.genitive("მცხეთა"))
        assertEquals("ახალციხის", GeorgianGrammar.genitive("ახალციხე"))
        assertEquals("მესტიის", GeorgianGrammar.genitive("მესტია"))
        assertEquals("Tbilisi-ის", GeorgianGrammar.genitive("Tbilisi"))
    }

    @Test
    fun compass() {
        assertEquals("ჩრდილოეთით", GeorgianGrammar.compass(0))
        assertEquals("ჩრდილოეთით", GeorgianGrammar.compass(350))
        assertEquals("აღმოსავლეთით", GeorgianGrammar.compass(95))
        assertEquals("სამხრეთ-დასავლეთით", GeorgianGrammar.compass(225))
    }
}

class GeorgianInstructionsTest {

    private fun step(
        kind: ManeuverKind,
        direction: Direction = Direction.NONE,
        name: String = "",
        exit: Int? = null,
        rotaryName: String = "",
        destinations: String = "",
        bearingAfter: Int = 0,
    ) = RouteStep(
        maneuver = Maneuver(kind, direction, GeoPoint(41.7, 44.8), bearingAfter = bearingAfter, exitNumber = exit),
        name = name,
        rotaryName = rotaryName,
        destinations = destinations,
    )

    @Test
    fun turns() {
        val right = step(ManeuverKind.TURN, Direction.RIGHT, "რუსთაველის გამზირი")
        assertEquals("მოუხვიეთ მარჯვნივ რუსთაველის გამზირზე", GeorgianInstructions.text(right))
        assertEquals(
            "ორას მეტრში მოუხვიეთ მარჯვნივ რუსთაველის გამზირზე",
            GeorgianInstructions.spokenAhead(right, 205.0),
        )
        assertEquals("ოდნავ მოუხვიეთ მარცხნივ", GeorgianInstructions.text(step(ManeuverKind.TURN, Direction.SLIGHT_LEFT)))
        assertEquals("შემობრუნდით", GeorgianInstructions.text(step(ManeuverKind.TURN, Direction.UTURN)))
    }

    @Test
    fun departAndArrive() {
        val depart = step(ManeuverKind.DEPART, name = "ჭავჭავაძის გამზირი", bearingAfter = 92)
        assertEquals("იმოძრავეთ აღმოსავლეთით ჭავჭავაძის გამზირზე", GeorgianInstructions.text(depart))
        assertEquals(
            "იმოძრავეთ აღმოსავლეთით ჭავჭავაძის გამზირზე. გზა მშვიდობისა!",
            GeorgianInstructions.start(depart),
        )
        val arrive = step(ManeuverKind.ARRIVE, Direction.RIGHT)
        assertEquals("დანიშნულების ადგილი მარჯვნივ", GeorgianInstructions.text(arrive))
        assertEquals("თქვენ მიაღწიეთ დანიშნულების ადგილს, ის მარჯვნივ არის", GeorgianInstructions.arrival(arrive))
        assertEquals("ხუთას მეტრში მიაღწევთ დანიშნულების ადგილს", GeorgianInstructions.spokenAhead(arrive, 490.0))
    }

    @Test
    fun roundabouts() {
        val roundabout = step(ManeuverKind.ROUNDABOUT, name = "წერეთლის გამზირი", exit = 2)
        assertEquals(
            "წრიულ მოძრაობაზე გამოიყენეთ მეორე გასასვლელი და გადით წერეთლის გამზირზე",
            GeorgianInstructions.text(roundabout),
        )
        val rotary = step(ManeuverKind.ROTARY, name = "ვახუშტი ბაგრატიონის ხიდი", exit = 3, rotaryName = "ჰეროების მოედანი")
        assertEquals(
            "ჰეროების მოედანზე გამოიყენეთ მესამე გასასვლელი და გადით ვახუშტი ბაგრატიონის ხიდზე",
            GeorgianInstructions.text(rotary),
        )
    }

    @Test
    fun highways() {
        val exit = step(ManeuverKind.OFF_RAMP, Direction.SLIGHT_RIGHT, destinations = "ს1: თბილისი, მცხეთა")
        assertEquals("გამოიყენეთ გასასვლელი მარჯვნივ, თბილისის მიმართულებით", GeorgianInstructions.text(exit))
        val ramp = step(ManeuverKind.ON_RAMP, Direction.SLIGHT_RIGHT, destinations = "ს1: ბათუმი")
        assertEquals("ოდნავ მოუხვიეთ მარჯვნივ მაგისტრალზე, ბათუმის მიმართულებით", GeorgianInstructions.text(ramp))
        val fork = step(ManeuverKind.FORK, Direction.SLIGHT_LEFT, name = "ს1")
        assertEquals("გზაგასაყარზე დაიჭირეთ მარცხნივ ს1-ზე", GeorgianInstructions.text(fork))
    }

    @Test
    fun chainingAndContinue() {
        val right = step(ManeuverKind.TURN, Direction.RIGHT)
        val left = step(ManeuverKind.TURN, Direction.LEFT, "გორგასლის ქუჩა")
        assertEquals(
            "მოუხვიეთ მარჯვნივ, შემდეგ მოუხვიეთ მარცხნივ გორგასლის ქუჩაზე",
            GeorgianInstructions.spokenNow(right, left),
        )
        assertEquals(
            "გააგრძელეთ მოძრაობა თვრამეტი კილომეტრის განმავლობაში",
            GeorgianInstructions.continueFor(18_200.0),
        )
    }
}
