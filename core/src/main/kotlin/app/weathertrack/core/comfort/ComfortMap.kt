package app.weathertrack.core.comfort

import app.weathertrack.core.model.HourPoint
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/** Moisture in the air: humidity and dew point from each other (Magnus formula over water). */
object Moisture {
    private const val A = 17.62
    private const val B = 243.12

    /** Water vapour pressure (hPa) of air with this dew point. */
    fun vapourPressure(dewPoint: Double): Double = 6.112 * exp(A * dewPoint / (B + dewPoint))

    fun dewPoint(temperature: Double, humidity: Double): Double {
        val g = ln(humidity.coerceIn(1.0, 100.0) / 100) + A * temperature / (B + temperature)
        return B * g / (A - g)
    }

    /** Relative humidity (%) of air at [temperature] with this dew point. */
    fun humidity(temperature: Double, dewPoint: Double): Double =
        (100 * vapourPressure(dewPoint) / vapourPressure(temperature)).coerceIn(0.0, 100.0)
}

/** The air at a moment: how warm it is and how much moisture is in it. */
data class AirPoint(val time: Long, val temperature: Double, val dewPoint: Double) {
    companion object {
        /** Uses the dew point when there is one, otherwise works it out from the humidity. */
        fun of(time: Long, temperature: Double?, dewPoint: Double?, humidity: Double?): AirPoint? {
            val t = temperature ?: return null
            val d = dewPoint ?: humidity?.let { Moisture.dewPoint(t, it) } ?: return null
            return AirPoint(time, t, minOf(d, t))
        }

        fun of(h: HourPoint) = of(h.time, h.temperature, h.dewPoint, h.humidity)
        fun of(f: Feeling) = of(f.time, f.temperature, null, f.humidity)
    }
}

/** The temperatures and dew points that suit you. */
data class ComfortZone(
    val coolest: Double,
    val warmest: Double,
    val driest: Double,
    val muggiest: Double,
    /** Which edges came from your own taps rather than the standard zone. */
    val coolLearned: Boolean = false,
    val warmLearned: Boolean = false,
    val muggyLearned: Boolean = false,
) {
    val learned get() = coolLearned || warmLearned || muggyLearned
}

enum class ComfortGap { IN_ZONE, COOL, WARM, MUGGY, WARM_AND_MUGGY, DRY }

/** The comfort map: temperature across, dew point up, with a zone set by your Chilly and Too warm taps. */
object ComfortMap {
    val STANDARD = ComfortZone(coolest = 16.0, warmest = 23.0, driest = 5.0, muggiest = 15.0)
    /** The zone starts and stops this far inside where you usually tap Chilly or Too warm. */
    private const val MARGIN = 1.0
    private const val MIN_WIDTH = 3.0

    private fun median(v: List<Double>): Double = v.sorted().let { s ->
        if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /**
     * Your zone from the last [days] days of taps. Each edge needs [Comfort.MIN_TAPS] taps, and keeps
     * the standard value until then:
     * - the cool edge is just above the temperature where you usually tap Chilly;
     * - the warm edge is just below where you usually tap Too warm;
     * - the muggy edge comes down if you tap Too warm at temperatures that suit you otherwise, since
     *   then it's the moisture.
     */
    fun zone(taps: List<Feeling>, now: Long, days: Int = 365): ComfortZone {
        val recent = taps.filter { it.time >= now - days * 86400L }
        val chilly = recent.filter { it.kind == Feeling.Kind.CHILLY }.mapNotNull { it.temperature }
        val warm = recent.filter { it.kind == Feeling.Kind.WARM }
        val warmAir = warm.mapNotNull { AirPoint.of(it) }
        val sticky = warmAir.filter { it.temperature < STANDARD.warmest && it.dewPoint > STANDARD.coolest - 6 }
        // Too warm on a mild, moist day is about the moisture, so it doesn't pull the warm edge down.
        val stickyTimes = sticky.map { it.time }.toSet()
        val hot = warm.filter { it.time !in stickyTimes }.mapNotNull { it.temperature }

        val enough = Comfort.MIN_TAPS
        var cool = if (chilly.size >= enough) median(chilly) + MARGIN else null
        var top = if (hot.size >= enough) median(hot) - MARGIN else null
        // Taps that contradict each other aren't trusted yet.
        if ((top ?: STANDARD.warmest) - (cool ?: STANDARD.coolest) < MIN_WIDTH) { cool = null; top = null }
        val muggy = if (sticky.size >= enough) (median(sticky.map { it.dewPoint }) - MARGIN).coerceIn(STANDARD.driest + MIN_WIDTH, STANDARD.muggiest) else null
        return ComfortZone(
            cool ?: STANDARD.coolest, top ?: STANDARD.warmest, STANDARD.driest, muggy ?: STANDARD.muggiest,
            coolLearned = cool != null, warmLearned = top != null, muggyLearned = muggy != null,
        )
    }

    fun gap(a: AirPoint, z: ComfortZone): ComfortGap = when {
        a.temperature < z.coolest -> ComfortGap.COOL
        a.temperature > z.warmest && a.dewPoint > z.muggiest -> ComfortGap.WARM_AND_MUGGY
        a.temperature > z.warmest -> ComfortGap.WARM
        a.dewPoint > z.muggiest -> ComfortGap.MUGGY
        a.dewPoint < z.driest -> ComfortGap.DRY
        else -> ComfortGap.IN_ZONE
    }

    /** "2°", or "less than 1°". */
    private fun degrees(v: Double) = abs(v).let { if (it < 1) "less than 1°" else "about ${it.roundToInt()}°" }

    /** A headline and one line of detail for the air now. */
    fun verdict(a: AirPoint, z: ComfortZone): Pair<String, String> {
        val whose = if (z.learned) "you like" else "most people like"
        return when (gap(a, z)) {
            ComfortGap.IN_ZONE -> "Comfortable right now" to "Temperature and moisture are both in ${if (z.learned) "your" else "the usual"} comfort zone."
            ComfortGap.COOL -> "Cooler than $whose right now" to "It's ${degrees(z.coolest - a.temperature)} below the comfort zone."
            ComfortGap.WARM -> "Warmer than $whose right now" to "It's ${degrees(a.temperature - z.warmest)} above the comfort zone. The air isn't too moist."
            ComfortGap.MUGGY -> "Muggier than $whose right now" to "The temperature is right. The dew point is ${degrees(a.dewPoint - z.muggiest)} too high."
            ComfortGap.WARM_AND_MUGGY -> "Hot and muggy right now" to
                "It's ${degrees(a.temperature - z.warmest)} too warm, and the dew point is ${degrees(a.dewPoint - z.muggiest)} too high."
            ComfortGap.DRY -> "Mild with very dry air" to "The temperature is right. The dew point is ${degrees(z.driest - a.dewPoint)} below the comfort zone."
        }
    }

    /** What the hours of a walk (or any stretch) are like, for example "comfortable from 8 AM". */
    fun stretch(hours: List<AirPoint>, z: ComfortZone, clock: (Long) -> String): String? {
        val h = hours.sortedBy { it.time }
        if (h.isEmpty()) return null
        val good = h.filter { gap(it, z) == ComfortGap.IN_ZONE }
        val other = h.filter { gap(it, z) != ComfortGap.IN_ZONE }.groupingBy { gap(it, z) }.eachCount().maxByOrNull { it.value }?.key
        val word = when (other) {
            ComfortGap.COOL -> "cool"
            ComfortGap.WARM -> "warm"
            ComfortGap.MUGGY -> "muggy"
            ComfortGap.WARM_AND_MUGGY -> "hot and muggy"
            ComfortGap.DRY -> "very dry"
            else -> null
        } ?: return "comfortable throughout"
        if (good.isEmpty()) return "$word throughout"
        val from = good.first().time
        val to = good.last().time + 3600
        return when {
            // A break in the middle: don't claim one clean stretch.
            good.size < ((to - from) / 3600).toInt() -> "comfortable for ${good.size} of ${h.size} hours, otherwise $word"
            from == h.first().time -> "comfortable until ${clock(to)}, then $word"
            to >= h.last().time + 3600 -> "$word at first, comfortable from ${clock(from)}"
            else -> "comfortable from ${clock(from)} to ${clock(to)}, otherwise $word"
        }
    }

    /**
     * The air temperature at which it feels like [limit] with this dew point, in the shade with a light
     * breeze ([windKmh]). Muggier air reaches the limit at a lower temperature. This is the apparent
     * temperature formula (Steadman) without sun.
     */
    fun temperatureFeeling(limit: Double, dewPoint: Double, windKmh: Double = 10.0): Double =
        limit + 4.0 + 0.7 * windKmh / 3.6 - 0.33 * Moisture.vapourPressure(dewPoint)
}
