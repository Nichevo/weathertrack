package app.weathertrack.core.sources

import app.weathertrack.core.accuracy.ObsHour
import app.weathertrack.core.accuracy.RainReport
import java.time.LocalDate
import java.time.ZoneId

/** The four things the blend is weighted on, as the Sources screen names them. */
enum class Area(val label: String) { RAIN("Rain"), TEMP("Temp"), WIND("Wind"), CLOUD("Cloud") }

enum class Health(val label: String) { GOOD("Going well"), MIXED("Mixed"), POOR("Struggling"), TOO_EARLY("Too early to say") }

/**
 * How the blend did in one area. Misses are "lower is better": rain is the rain-chance error with wet
 * and dry hours counted equally, the rest are the mean miss (°, km/h, cloud points).
 */
data class AreaHealth(
    val area: Area,
    val health: Health,
    val blend: Double?,
    val bestSource: String?,
    val best: Double?,
    /** The plain Open-Meteo forecast (the main screens today). */
    val main: Double?,
    val hours: Int,
    /** Blend's miss in the last 3 days against the days before: negative is better. Null if either is thin. */
    val trend: Double?,
    /** Rain only: share of hours the blend got wet or dry right, and of your reports. */
    val wetDryRight: Double? = null,
    val reportsRight: Int = 0,
    val reportsTotal: Int = 0,
)

/**
 * Scores the blend as if it were a source of its own. For each past day the blend is rebuilt from what
 * every source said for that day's hours, using only weights learned from the days before it, so the
 * blend gets no credit for hindsight.
 */
object BlendScore {
    const val KEY = "blend"
    /** Hours below which an area is "too early to say". */
    const val MIN_HOURS = 24

    fun issued(
        issued: List<IssuedSourceHour>, obs: List<ObsHour>, reports: List<RainReport>,
        zone: ZoneId, from: LocalDate, to: LocalDate, minLeadH: Int = 1, maxLeadH: Int = 30,
    ): List<IssuedSourceHour> {
        val rows = issued.filter { it.source != KEY }
        val keys = rows.map { it.source }.distinct()
        if (keys.isEmpty()) return emptyList()
        val out = mutableListOf<IssuedSourceHour>()
        var day = from
        while (!day.isAfter(to)) {
            val start = day.atStartOfDay(zone).toEpochSecond()
            val end = day.plusDays(1).atStartOfDay(zone).toEpochSecond()
            // Weights from what was known before the day began: only hours already over by then.
            val before = rows.filter { it.time < start }
            val w = Sources.weights(keys, Sources.scores(before, obs.filter { it.time < start }, reports.filter { it.time < start }, minLeadH, maxLeadH))
                .associateBy { it.source }
            rows.filter { it.time in start until end && (it.time - it.issuedAt) / 3600 in minLeadH..maxLeadH }
                .groupBy { it.time }
                .forEach { (time, hs) ->
                    // Each source's latest forecast for the hour, as the source scores use.
                    val latest = hs.groupBy { it.source }.values.map { v -> v.maxBy { it.issuedAt } }
                    fun mix(value: (IssuedSourceHour) -> Double?, weight: (SourceWeight) -> Double): Double? {
                        var sum = 0.0; var ws = 0.0
                        latest.forEach { h -> val v = value(h) ?: return@forEach; val ww = w[h.source]?.let(weight) ?: return@forEach; sum += v * ww; ws += ww }
                        return if (ws > 0) sum / ws else null
                    }
                    out += IssuedSourceHour(
                        KEY, latest.maxOf { it.issuedAt }, time,
                        temperature = mix({ it.temperature }, { it.temp }),
                        precipitation = mix({ it.precipitation }, { it.rain }),
                        rainChance = mix({ it.rainChance }, { it.rain }),
                        windSpeed = mix({ it.windSpeed }, { it.wind }),
                        cloudCover = mix({ it.cloudCover }, { it.cloud }),
                    )
                }
            day = day.plusDays(1)
        }
        return out
    }

    fun miss(sc: SourceScore?, area: Area): Double? = when (area) {
        Area.RAIN -> sc?.rainError
        Area.TEMP -> sc?.tempMae
        Area.WIND -> sc?.windMae
        Area.CLOUD -> sc?.cloudMae
    }

    fun hours(sc: SourceScore?, area: Area): Int = when (area) {
        Area.RAIN -> sc?.rainHours ?: 0
        Area.TEMP -> sc?.tempHours ?: 0
        Area.WIND -> sc?.windHours ?: 0
        Area.CLOUD -> sc?.cloudHours ?: 0
    }

    /** Differences smaller than this don't count as better or worse. */
    private fun slack(area: Area) = when (area) {
        Area.RAIN -> 0.005
        Area.TEMP -> 0.05
        Area.WIND -> 0.3
        Area.CLOUD -> 1.0
    }

    /**
     * One verdict per area from [scores] (which must include the blend under [KEY]). [recent] and
     * [earlier] are the blend's scores over the last few days and the days before, for the trend.
     */
    fun overview(scores: List<SourceScore>, recent: SourceScore? = null, earlier: SourceScore? = null): List<AreaHealth> {
        val blend = scores.firstOrNull { it.source == KEY }
        val singles = scores.filter { it.source != KEY }
        val main = singles.firstOrNull { it.source == Sources.MAIN.id }
        return Area.entries.map { a ->
            val b = miss(blend, a)
            val n = hours(blend, a)
            val bestSc = singles.filter { hours(it, a) >= MIN_HOURS }.minByOrNull { miss(it, a) ?: Double.MAX_VALUE }
            val best = miss(bestSc, a)
            val m = miss(main, a)
            val s = slack(a)
            val health = when {
                b == null || n < MIN_HOURS -> Health.TOO_EARLY
                m != null && b > m * 1.05 + s -> Health.POOR
                best == null || b <= best * 1.05 + s -> Health.GOOD
                else -> Health.MIXED
            }
            val r = miss(recent, a)?.takeIf { hours(recent, a) >= 12 }
            val e = miss(earlier, a)?.takeIf { hours(earlier, a) >= 12 }
            AreaHealth(
                a, health, b, bestSc?.source, best, m, n,
                trend = if (r != null && e != null) (r - e).takeIf { kotlin.math.abs(it) > s } ?: 0.0 else null,
                wetDryRight = if (a == Area.RAIN) blend?.wetDryRight else null,
                reportsRight = if (a == Area.RAIN) blend?.reportsRight ?: 0 else 0,
                reportsTotal = if (a == Area.RAIN) blend?.reportsTotal ?: 0 else 0,
            )
        }
    }
}
