package ge.gza.nav.core

import kotlin.math.max
import kotlin.math.roundToInt

/** A distance rounded the way a person would say it. */
sealed class SpokenDistance {
    data class Meters(val value: Int) : SpokenDistance()

    /** Kilometres counted in halves, so 3 means 1.5 km. */
    data class Kilometers(val halves: Int) : SpokenDistance()
}

/**
 * Georgian numerals and distance phrases.
 *
 * Georgian counts in twenties: ოცი = 20, ორმოცი = 2×20, ოთხმოცდაათი = 4×20 + 10.
 * A numeral in front of a noun loses its final -ი in the dative, which postpositions such
 * as -ში build on ("ორას მეტრში" = in 200 metres), and keeps it in the genitive
 * ("ხუთი კილომეტრის განმავლობაში" = for five kilometres). Text-to-speech engines rarely get
 * this right from digits, so spoken prompts use the words built here.
 */
object GeorgianNumbers {

    private val UNITS = arrayOf(
        "ნული", "ერთი", "ორი", "სამი", "ოთხი", "ხუთი", "ექვსი", "შვიდი", "რვა", "ცხრა", "ათი",
        "თერთმეტი", "თორმეტი", "ცამეტი", "თოთხმეტი", "თხუთმეტი", "თექვსმეტი", "ჩვიდმეტი",
        "თვრამეტი", "ცხრამეტი",
    )

    /** Stems for 20, 40, 60, 80. */
    private val SCORES = arrayOf("", "ოც", "ორმოც", "სამოც", "ოთხმოც")

    /** Stems for 100 … 900. */
    private val HUNDREDS = arrayOf(
        "", "ას", "ორას", "სამას", "ოთხას", "ხუთას", "ექვსას", "შვიდას", "რვაას", "ცხრაას",
    )

    /** Full (nominative) cardinal: 245 → "ორას ორმოცდახუთი". */
    fun cardinal(n: Int): String {
        require(n >= 0) { "Negative numbers are not supported" }
        return when {
            n < 20 -> UNITS[n]
            n < 100 -> {
                val score = n / 20
                val rest = n % 20
                if (rest == 0) SCORES[score] + "ი" else SCORES[score] + "და" + UNITS[rest]
            }
            n < 1_000 -> {
                val rest = n % 100
                if (rest == 0) HUNDREDS[n / 100] + "ი" else HUNDREDS[n / 100] + " " + cardinal(rest)
            }
            n < 1_000_000 -> {
                val thousands = n / 1_000
                val rest = n % 1_000
                val head = if (thousands == 1) "ათას" else cardinal(thousands) + " ათას"
                if (rest == 0) head + "ი" else head + " " + cardinal(rest)
            }
            else -> n.toString()
        }
    }

    /** Drops the final -ი of the last word: "ორასი" → "ორას", "რვა" stays "რვა". */
    fun reduce(word: String): String = if (word.endsWith("ი")) word.dropLast(1) else word

    /** Form used before a noun in the dative: 200 → "ორას" (as in "ორას მეტრში"). */
    fun attributive(n: Int): String = reduce(cardinal(n))

    /** Ordinal: 1 → "პირველი", 2 → "მეორე", 8 → "მერვე". */
    fun ordinal(n: Int): String = when {
        n == 1 -> "პირველი"
        n in 2..20 -> {
            val c = cardinal(n)
            val stem = if (c.endsWith("ი") || c.endsWith("ა")) c.dropLast(1) else c
            "მე" + stem + "ე"
        }
        else -> "მე-$n"
    }

    /** Rounds a distance for speech: 10 m steps below 100 m, 50 m below 1 km, 0.5 km below 10 km. */
    fun roundForSpeech(meters: Double): SpokenDistance {
        val m = meters.coerceAtLeast(0.0)
        return when {
            m < 95.0 -> SpokenDistance.Meters(max(10, (m / 10.0).roundToInt() * 10))
            m < 975.0 -> SpokenDistance.Meters(max(100, (m / 50.0).roundToInt() * 50))
            m < 9_750.0 -> SpokenDistance.Kilometers(max(2, (m / 500.0).roundToInt()))
            else -> SpokenDistance.Kilometers((m / 1_000.0).roundToInt() * 2)
        }
    }

    /** "in N metres": 200 → "ორას მეტრში", 1500 → "ერთნახევარ კილომეტრში". */
    fun inDistance(meters: Double): String = when (val d = roundForSpeech(meters)) {
        is SpokenDistance.Meters -> attributive(d.value) + " მეტრში"
        is SpokenDistance.Kilometers -> reduce(kilometres(d.halves)) + " კილომეტრში"
    }

    /** Genitive, for "over N metres": 5000 → "ხუთი კილომეტრის". */
    fun ofDistance(meters: Double): String = when (val d = roundForSpeech(meters)) {
        is SpokenDistance.Meters -> cardinal(d.value) + " მეტრის"
        is SpokenDistance.Kilometers -> kilometres(d.halves) + " კილომეტრის"
    }

    private fun kilometres(halves: Int): String {
        val whole = halves / 2
        val half = halves % 2 == 1
        return when {
            !half -> cardinal(whole)
            whole == 0 -> "ნახევარი"
            else -> reduce(cardinal(whole)) + "ნახევარი" // ერთნახევარი, ორნახევარი …
        }
    }

    /** Short display form with digits: "200 მ", "1,5 კმ", "12 კმ". */
    fun display(meters: Double): String {
        val m = meters.coerceAtLeast(0.0)
        return when {
            m < 100.0 -> "${(m / 10.0).roundToInt() * 10} მ"
            m < 975.0 -> "${(m / 50.0).roundToInt() * 50} მ"
            m < 9_950.0 -> {
                val tenths = (m / 100.0).roundToInt()
                if (tenths % 10 == 0) "${tenths / 10} კმ" else "${tenths / 10},${tenths % 10} კმ"
            }
            else -> "${(m / 1_000.0).roundToInt()} კმ"
        }
    }
}
