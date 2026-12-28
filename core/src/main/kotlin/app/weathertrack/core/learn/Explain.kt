package app.weathertrack.core.learn

import app.weathertrack.core.comfort.Moisture
import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.outdoor.UvBurn
import app.weathertrack.core.walk.WalkForecast
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One step of a scale: from [from] up to the next step. [colour] is 0xAARRGGBB. */
data class Band(val from: Double, val name: String, val note: String, val colour: Long)

/** A weather value you can tap for its explainer. The first band has no lower limit. */
enum class Measure(val title: String, val chip: String, val unit: String, val what: String, val bands: List<Band>) {
    FEELS(
        "Feels like", "Feels like", "°",
        "How warm it feels on your skin. Wind carries heat away, so it feels cooler; moist air slows sweat drying, so it feels warmer; " +
            "sunshine adds a few degrees.",
        listOf(
            Band(-99.0, "Freezing", "Coat, hat and gloves", 0xFF5B6FD6),
            Band(0.0, "Cold", "A warm coat", 0xFF5B9BEA),
            Band(8.0, "Chilly", "A jacket", 0xFF86C5F0),
            Band(14.0, "Mild", "A light layer", 0xFF8FD8C0),
            Band(18.0, "Comfortable", "Short sleeves for most people", 0xFF74C88A),
            Band(24.0, "Warm", "Shade and water on longer walks", 0xFFF2C84B),
            Band(28.0, "Hot", "Take it slowly", 0xFFF08A3C),
            Band(33.0, "Very hot", "Risk of heat exhaustion", 0xFFD9482B),
        ),
    ),
    DEW(
        "Dew point", "Dew point", "°",
        "The temperature this air would have to cool to before dew forms. It shows how much moisture is really in the air, " +
            "so it tells you how sticky it feels better than humidity % does.",
        listOf(
            Band(-99.0, "Dry", "Crisp. Skin and lips feel dry", 0xFFE9CF94),
            Band(5.0, "Fresh", "Light, easy air", 0xFFA9DFB6),
            Band(10.0, "Comfortable", "Most people don't notice it", 0xFF74C88A),
            Band(14.0, "Slightly humid", "You notice it on a brisk walk", 0xFFD3D24C),
            Band(17.0, "Muggy", "Sweat lingers. Slow down on hills", 0xFFF2A43A),
            Band(20.0, "Oppressive", "Hard work for you and a dog", 0xFFE2602F),
        ),
    ),
    HUMIDITY(
        "Humidity", "Humidity", "%",
        "How full the air is, compared with the most moisture it could hold at this temperature. Warm air can hold more, " +
            "so the figure drops through the day even when the moisture stays the same.",
        listOf(
            Band(0.0, "Very dry", "Washing dries fast", 0xFFE9CF94),
            Band(40.0, "Comfortable", "The range to aim for indoors", 0xFF74C88A),
            Band(60.0, "Damp", "Usual outdoors near the sea", 0xFF9CCDE8),
            Band(80.0, "Very humid", "Washing hardly dries", 0xFF5B9BEA),
            Band(95.0, "Nearly full", "Dew, mist or drizzle likely", 0xFF4A6FC4),
        ),
    ),
    WIND(
        "Wind", "Wind", " km/h",
        "The average speed 10 m above open ground. Gusts are short bursts on top of it. In a sheltered garden or street you'll usually " +
            "feel less. The direction is where the wind comes from.",
        listOf(
            Band(0.0, "Calm", "Smoke goes straight up", 0xFFCFE6F7),
            Band(6.0, "Light", "Leaves rustle", 0xFF9FD3F0),
            Band(20.0, "Moderate", "Small branches move, dust lifts", 0xFF79C9A0),
            Band(30.0, "Fresh", "Small trees sway", 0xFFD3D24C),
            Band(40.0, "Strong", "Umbrellas turn inside out", 0xFFF2A43A),
            Band(62.0, "Gale", "Hard to walk into, twigs break", 0xFFE2602F),
            Band(89.0, "Storm", "Trees and roofs damaged", 0xFF9C2F6B),
        ),
    ),
    RAIN_CHANCE(
        "Chance of rain", "Rain chance", "%",
        "How many times out of 100 it would rain in that hour, given a forecast like this one. It says nothing about how heavy the rain is.",
        listOf(
            Band(0.0, "Unlikely", "Leave the jacket", 0xFFDDE9F8),
            Band(20.0, "Slight", "Probably dry", 0xFFB9D3F5),
            Band(40.0, "Possible", "Dark bars on the day chart start here", 0xFF8FB3E6),
            Band(60.0, "Likely", "Plan for it", 0xFF5B87D6),
            Band(80.0, "Very likely", "Expect to get wet", 0xFF2F5FB8),
        ),
    ),
    RAIN(
        "Rain amount", "Rain", " mm",
        "The depth of rain in an hour. 1 mm is 1 litre on every square metre of ground. These are the same steps as the " +
            "Dry, Spitting, Rain and Heavy buttons.",
        listOf(
            Band(0.0, "Dry", "Nothing to notice", 0xFFDDE9F8),
            Band(0.1, "Spitting", "Paths darken slowly", 0xFFB9D3F5),
            Band(0.5, "Rain", "A jacket or umbrella", 0xFF7FA9E6),
            Band(4.0, "Heavy", "Puddles form quickly", 0xFF3F6FC8),
            Band(10.0, "Downpour", "Drains can overflow", 0xFF5A3FB0),
        ),
    ),
    UV(
        "UV index", "UV", "",
        "How strong the sun's burning rays are. It follows the height of the sun, not the temperature, so a cool clear day can still burn. " +
            "Thin cloud lets most of it through.",
        listOf(
            Band(0.0, "Low", "No protection needed", 0xFF4CAF50),
            Band(3.0, "Moderate", "Cover up in the middle of the day", 0xFFFBC02D),
            Band(6.0, "High", "Hat, sunblock and shade", 0xFFEF6C00),
            Band(8.0, "Very high", "Fair skin burns quickly", 0xFFD32F2F),
            Band(11.0, "Extreme", "Stay out of the midday sun", 0xFF7B1FA2),
        ),
    ),
    PRESSURE(
        "Air pressure", "Pressure", " hPa",
        "The weight of the air above you, as if at sea level. Highs bring sinking air and settled weather; lows bring rising air, cloud and rain. " +
            "Which way it's moving tells you more than the number.",
        listOf(
            Band(0.0, "Deep low", "Stormy", 0xFF7B4FB0),
            Band(990.0, "Low", "Wet and windy", 0xFF5B87D6),
            Band(1005.0, "Changeable", "A bit of everything", 0xFF9CCDE8),
            Band(1015.0, "Settled", "Mostly dry", 0xFF8FD8A8),
            Band(1025.0, "High", "Fine and often calm", 0xFFE7D257),
            Band(1035.0, "Very high", "Clear, with cold nights or fog", 0xFFF2A43A),
        ),
    );

    fun bandIndex(v: Double): Int = bands.indexOfLast { v >= it.from }.coerceAtLeast(0)
    fun band(v: Double): Band = bands[bandIndex(v)]

    /** Where [v] sits along a bar of equal-width bands, 0 to 1. */
    fun position(v: Double): Double {
        val i = bandIndex(v)
        // The open ends are drawn as wide as their neighbour.
        val from = if (i == 0) minOf(bands[1].from - (bands[2].from - bands[1].from), v) else bands[i].from
        val to = bands.getOrNull(i + 1)?.from ?: (bands[i].from + (bands[i].from - bands[i - 1].from))
        val f = ((v - from) / (to - from)).coerceIn(0.04, 0.96)
        return (i + f) / bands.size
    }

    /** "under 5°", "5 to 10°" or "20° and over". */
    fun rangeText(i: Int): String {
        val from = number(bands[i].from)
        val to = bands.getOrNull(i + 1)?.let { number(it.from) }
        return when {
            i == 0 -> "under $to$unit"
            to == null -> "$from$unit and over"
            else -> "$from to $to$unit"
        }
    }

    fun format(v: Double): String = number(if (this == RAIN) (v * 10).roundToInt() / 10.0 else v.roundToInt().toDouble()) + unit

    private fun number(v: Double): String =
        if (v == v.roundToInt().toDouble()) v.roundToInt().toString() else String.format(Locale.US, "%.1f", v)

    fun of(h: HourPoint): Double? = when (this) {
        FEELS -> h.apparentTemperature
        DEW -> h.dewPoint ?: h.temperature?.let { t -> h.humidity?.let { Moisture.dewPoint(t, it) } }
        HUMIDITY -> h.humidity
        WIND -> h.windSpeed
        RAIN_CHANCE -> h.precipitationProbability
        RAIN -> h.precipitation
        UV -> h.uvIndex
        PRESSURE -> h.pressure
    }
}

/** One line of "For you": a short label and what it means. */
data class ForYou(val label: String, val text: String)

/** Your own settings and learned points that the explainers use. */
data class You(
    val petLimit: Double = 24.0,
    val chilly: Double? = null,
    val warm: Double? = null,
    val umbrellaMaxGust: Double = 35.0,
    val skinType: Int = 2,
)

/** How a day compares with the same time of year in the stored history. */
data class HistoryCompare(
    /** Share of those days below this one, 0 to 1. */
    val below: Double,
    val days: Int,
    val sinceYear: Int,
    val low: Double,
    val high: Double,
    /** Days in each equal step from [low] to [high], and the step this day falls in. */
    val bins: List<Int>,
    val bin: Int,
    /** For example "late December". */
    val season: String,
) {
    val text: String get() {
        val n = (below * 10).roundToInt()
        val what = "$season days here since $sinceYear"
        return when {
            n >= 10 -> "Higher than nearly all $what."
            n <= 0 -> "Lower than nearly all $what."
            n == 5 -> "About usual for $what."
            n > 5 -> "Higher than $n in 10 $what."
            else -> "Lower than ${10 - n} in 10 $what."
        }
    }
}

object Explain {
    private fun date(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochSecond(t).atZone(zone).toLocalDate()

    private fun dayWord(d: LocalDate, today: LocalDate) = when (d) {
        today -> "today"
        today.plusDays(1) -> "tomorrow"
        else -> d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    }

    /** "14 to 17°, slightly humid to muggy". */
    fun rangeWords(m: Measure, values: List<Double>): String? {
        val lo = values.minOrNull() ?: return null
        val hi = values.maxOf { it }
        val a = m.format(lo); val b = m.format(hi)
        val num = if (a == b) a else "${a.removeSuffix(m.unit)} to $b"
        val na = m.band(lo).name.lowercase(); val nb = m.band(hi).name.lowercase()
        return if (na == nb) "$num, $na" else "$num, $na to $nb"
    }

    /**
     * What the value means for you: your next walk, then what's particular to this measure.
     * [hours] are the coming hours (each hour's rain and gusts being those that start at its time).
     */
    fun forYou(m: Measure, hours: List<HourPoint>, walks: List<WalkForecast>, you: You, now: Long, zone: ZoneId, clock: (Long) -> String): List<ForYou> {
        val today = date(now, zone)
        val next = hours.filter { it.time + 3600 > now && it.time < now + 24 * 3600L }.sortedBy { it.time }
        val out = mutableListOf<ForYou>()
        walks.firstOrNull { it.end > now }?.let { w ->
            rangeWords(m, w.hours.mapNotNull { m.of(it.point) })?.let { out += ForYou("${w.window.name}, ${dayWord(w.date, today)}", "$it.") }
        }
        when (m) {
            Measure.FEELS -> {
                next.firstOrNull { (it.apparentTemperature ?: -99.0) >= you.petLimit }?.let {
                    out += ForYou("The pup", "Too hot from ${clock(maxOf(it.time, now))}, when it feels like ${you.petLimit.roundToInt()}° or more.")
                } ?: run {
                    if (next.isNotEmpty()) out += ForYou("The pup", "Stays under the ${you.petLimit.roundToInt()}° limit for the next 24 hours.")
                }
                listOfNotNull(
                    you.chilly?.let { "you usually feel chilly at about ${it.roundToInt()}°" },
                    you.warm?.let { "too warm from about ${it.roundToInt()}°" },
                ).takeIf { it.isNotEmpty() }?.let { out += ForYou("Your taps", it.joinToString(" and ").replaceFirstChar(Char::uppercase) + ".") }
            }
            Measure.DEW -> dew(next, now, zone)?.let { out += it }
            Measure.HUMIDITY -> {
                val warm = next.filter { it.temperature != null && it.humidity != null }.maxByOrNull { it.temperature!! }
                val cool = next.filter { it.temperature != null && it.humidity != null }.minByOrNull { it.temperature!! }
                if (warm != null && cool != null && warm.temperature!! - cool.temperature!! >= 3) {
                    out += ForYou("Next 24 hours", "${warm.humidity!!.roundToInt()}% when it's warmest (${warm.temperature.roundToInt()}° at ${clock(warm.time)}) " +
                        "and ${cool.humidity!!.roundToInt()}% when it's coolest (${cool.temperature.roundToInt()}° at ${clock(cool.time)}).")
                }
            }
            Measure.WIND -> {
                val peak = next.filter { it.windGusts != null }.maxByOrNull { it.windGusts!! }
                if (peak != null) {
                    val g = peak.windGusts!!
                    val brolly = next.firstOrNull { (it.windGusts ?: 0.0) >= you.umbrellaMaxGust }
                    out += ForYou("Gusts", "Up to ${g.roundToInt()} km/h around ${clock(peak.time)}. " +
                        (brolly?.let { "Too windy for an umbrella from ${clock(maxOf(it.time, now))}." } ?: "Not enough to trouble an umbrella."))
                }
            }
            Measure.RAIN_CHANCE -> next.filter { it.precipitationProbability != null }.maxByOrNull { it.precipitationProbability!! }?.let {
                if (it.precipitationProbability!! >= 20) out += ForYou("Most likely", "${it.precipitationProbability.roundToInt()}% around ${clock(it.time)} in the next 24 hours.")
                else out += ForYou("Next 24 hours", "Never above ${it.precipitationProbability.roundToInt()}%.")
            }
            Measure.RAIN -> {
                val mm = next.sumOf { it.precipitation ?: 0.0 }
                out += if (mm < 0.2) ForYou("Next 24 hours", "No rain to speak of.")
                else {
                    val peak = next.maxByOrNull { it.precipitation ?: 0.0 }!!
                    ForYou("Next 24 hours", "${Measure.RAIN.format(mm)} in all, so about ${amount(mm)} on each square metre of lawn. Heaviest around ${clock(peak.time)}.")
                }
            }
            Measure.UV -> {
                // The next unbroken stretch of UV 3 or more. Late in the day the next 24 hours hold the end of
                // today's and most of tomorrow's, which are two different things to plan for.
                val high = next.filter { (it.uvIndex ?: 0.0) >= 3 }
                val stretch = high.filterIndexed { i, h -> h.time == high.first().time + i * 3600L }
                val peak = stretch.maxByOrNull { it.uvIndex!! }
                val burn = peak?.uvIndex?.let { UvBurn.minutes(it, you.skinType) }
                if (peak != null && burn != null) {
                    val day = date(stretch.first().time, zone).let { if (it == today) "" else " ${dayWord(it, today)}" }
                    out += ForYou("Your skin", "At the peak$day (UV ${peak.uvIndex!!.roundToInt()} around ${clock(peak.time)}) your skin type burns in about $burn minutes without sunblock.")
                    out += ForYou("Cover up", "UV is 3 or more from ${clock(maxOf(stretch.first().time, now))} to ${clock(stretch.last().time + 3600)}$day.")
                } else if (next.any { it.uvIndex != null }) out += ForYou("Next 24 hours", "It stays below 3, so no sunblock needed.")
            }
            Measure.PRESSURE -> {
                val first = next.firstOrNull { it.pressure != null }
                val later = next.firstOrNull { first != null && it.time >= first.time + 6 * 3600 && it.pressure != null }
                if (first != null && later != null) out += ForYou("Next 6 hours", trend(later.pressure!! - first.pressure!!))
            }
        }
        return out
    }

    private fun amount(litres: Double) = if (litres < 1.5) "1 litre" else "${litres.roundToInt()} litres"

    private fun trend(d: Double): String = when {
        abs(d) < 1 -> "Steady: no big change in the weather from this."
        d <= -5 -> "Falling fast (${abs(d).roundToInt()} hPa): wind and rain often follow."
        d < 0 -> "Falling (${abs(d).roundToInt()} hPa): often turning cloudier or wetter."
        d >= 5 -> "Rising fast (${d.roundToInt()} hPa): clearing, but often windy."
        else -> "Rising (${d.roundToInt()} hPa): often settling down."
    }

    /** Whether the coming night cools to the dew point. */
    private fun dew(next: List<HourPoint>, now: Long, zone: ZoneId): ForYou? {
        val at = Instant.ofEpochSecond(now).atZone(zone)
        val early = at.hour < 5
        // Before 5 am it's about the rest of this night; after that, about the coming one.
        val night = next.filter {
            val t = Instant.ofEpochSecond(it.time).atZone(zone)
            val thisMorning = t.toLocalDate() == at.toLocalDate() && t.hour <= 7
            if (early) thisMorning else !thisMorning && (t.hour >= 20 || t.hour <= 7)
        }
        val cool = night.filter { it.temperature != null && Measure.DEW.of(it) != null }.minByOrNull { it.temperature!! } ?: return null
        val gap = cool.temperature!! - Measure.DEW.of(cool)!!
        val low = cool.temperature.roundToInt()
        val label = if (early) "This morning" else "Tonight"
        return ForYou(label, when {
            gap < 1.5 && cool.temperature <= 1 -> "The low of $low° is at the dew point, so expect frost."
            gap < 1.5 -> "The low of $low° is at the dew point, so expect dew on the grass and maybe mist."
            gap < 4 -> "The low of $low° gets within ${gap.roundToInt()}° of the dew point: some dew by morning."
            else -> "The low of $low° stays ${gap.roundToInt()}° above the dew point, so the grass stays dry."
        })
    }

    private fun season(d: LocalDate): String {
        val part = when { d.dayOfMonth <= 10 -> "early"; d.dayOfMonth <= 20 -> "mid"; else -> "late" }
        val month = d.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        return if (part == "mid") "mid-$month" else "$part $month"
    }

    /**
     * Where [value] on [date] sits among stored days within [window] days of the same date in other
     * years. Null with fewer than [minDays] of them.
     */
    fun compare(history: List<Pair<LocalDate, Double>>, date: LocalDate, value: Double, window: Int = 10, minDays: Int = 60, steps: Int = 14): HistoryCompare? {
        val same = history.filter { (d, _) ->
            // The days around this one aren't history yet, also across New Year.
            if (abs(d.toEpochDay() - date.toEpochDay()) <= window) return@filter false
            val gap = abs(d.dayOfYear - date.dayOfYear)
            minOf(gap, 365 - gap) <= window
        }
        if (same.size < minDays) return null
        val v = same.map { it.second }
        val lo = minOf(v.min(), value); val hi = maxOf(v.max(), value)
        val width = ((hi - lo) / steps).coerceAtLeast(1e-6)
        fun step(x: Double) = ((x - lo) / width).toInt().coerceIn(0, steps - 1)
        val bins = IntArray(steps)
        v.forEach { bins[step(it)]++ }
        val below = (v.count { it < value } + v.count { it == value } / 2.0) / v.size
        return HistoryCompare(below, v.size, same.minOf { it.first.year }, lo, hi, bins.toList(), step(value), season(date))
    }
}
