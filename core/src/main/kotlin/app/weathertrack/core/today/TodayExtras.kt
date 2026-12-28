package app.weathertrack.core.today

import app.weathertrack.core.climate.ClimateDay
import app.weathertrack.core.comfort.AirPoint
import app.weathertrack.core.comfort.ComfortGap
import app.weathertrack.core.comfort.ComfortMap
import app.weathertrack.core.comfort.ComfortZone
import app.weathertrack.core.comfort.Feeling
import app.weathertrack.core.comfort.Moisture
import app.weathertrack.core.learn.Explain
import app.weathertrack.core.learn.HistoryCompare
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.learn.You
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.walk.WalkForecast
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** How today compares with the stored history, for the measures that have one. [what] is e.g. "Today's high of 23°". */
data class HistoryNote(val what: String, val value: Double, val compare: HistoryCompare)

/**
 * The parts of Today that explain the weather: what each value is right now, how today compares with
 * this place's history, and the comfort map. The app draws them; [explain], [scales] and [comfort]
 * put the same things into now.json so the web page and the Windows app show them in the same words.
 */
object TodayExtras {
    /** The value of [m] right now: the current reading where there is one, otherwise this hour's forecast. */
    fun valueNow(m: Measure, f: Forecast, now: Long): Double? {
        val hour = f.hourly.firstOrNull { it.time + 3600 > now }
        return when (m) {
            Measure.FEELS -> f.current?.apparentTemperature
            Measure.WIND -> f.current?.windSpeed
            else -> null
        } ?: hour?.let { m.of(it) }
    }

    /** The air right now, from the current temperature and this hour's moisture. */
    fun airNow(f: Forecast, now: Long): AirPoint? {
        val h = f.hourly.firstOrNull { it.time + 3600 > now } ?: return null
        return AirPoint.of(now, f.current?.temperature ?: h.temperature, Measure.DEW.of(h), h.humidity)
    }

    /** Daily figures for [today] (past hours plus the forecast for the rest) against the same dates in other years. */
    fun historyNotes(days: List<ClimateDay>, past: List<AirPoint>, f: Forecast, zone: ZoneId, today: LocalDate): Map<Measure, HistoryNote> {
        val air = (past + f.hourly.mapNotNull { AirPoint.of(it) }).associateBy { it.time }.values
            .filter { Instant.ofEpochSecond(it.time).atZone(zone).toLocalDate() == today }
        return buildMap {
            f.daily.firstOrNull { it.date == today.toString() }?.temperatureMax?.let { high ->
                Explain.compare(days.mapNotNull { d -> d.tempMax?.let { d.date to it } }, today, high)
                    ?.let { put(Measure.FEELS, HistoryNote("Today's high of ${high.roundToInt()}°", high, it)) }
            }
            // An average needs most of the day behind it.
            if (air.size >= 20) {
                val dew = air.map { it.dewPoint }.average()
                Explain.compare(days.mapNotNull { d -> d.dewPointMean?.let { d.date to it } }, today, dew)
                    ?.let { put(Measure.DEW, HistoryNote("Today's average of ${dew.roundToInt()}°", dew, it)) }
                val rh = air.map { Moisture.humidity(it.temperature, it.dewPoint) }.average()
                Explain.compare(days.mapNotNull { d -> d.humidityMean?.let { d.date to it } }, today, rh)
                    ?.let { put(Measure.HUMIDITY, HistoryNote("Today's average of ${rh.roundToInt()}%", rh, it)) }
            }
        }
    }

    // ---- now.json ----

    private fun one(v: Double) = JsonPrimitive((v * 10).roundToInt() / 10.0)
    private fun colour(c: Long) = String.format(Locale.US, "#%06X", c and 0xFFFFFF)

    /** Every scale with its steps. The same for every place, so it is sent once. */
    fun scales(): JsonArray = buildJsonArray {
        Measure.entries.forEach { m ->
            addJsonObject {
                put("key", m.name); put("title", m.title); put("chip", m.chip); put("what", m.what)
                putJsonArray("bands") {
                    m.bands.forEachIndexed { i, b ->
                        addJsonObject {
                            put("name", b.name); put("note", b.note); put("colour", colour(b.colour)); put("range", m.rangeText(i))
                            // Where the step starts, for the marks under the bar.
                            if (i > 0) {
                                val from = if (b.from % 1.0 == 0.0) b.from.toInt().toString() else b.from.toString()
                                put("from", from + if (m.unit == "°" || m.unit == "%") m.unit else "")
                            }
                        }
                    }
                }
            }
        }
    }

    /** For each value there is a reading for: where it sits on its scale, what it means for you, and how today compares. */
    fun explain(
        f: Forecast, walks: List<WalkForecast>, you: You, history: Map<Measure, HistoryNote>, now: Long, zone: ZoneId, clock: (Long) -> String,
    ): JsonArray = buildJsonArray {
        Measure.entries.forEach { m ->
            val v = valueNow(m, f, now) ?: return@forEach
            addJsonObject {
                put("key", m.name); put("text", m.format(v)); put("band", m.bandIndex(v))
                put("pos", (m.position(v) * 1000).roundToInt() / 1000.0)
                putJsonArray("forYou") {
                    Explain.forYou(m, f.hourly, walks, you, now, zone, clock).forEach { l -> addJsonObject { put("label", l.label); put("text", l.text) } }
                }
                history[m]?.let { h ->
                    putJsonObject("history") {
                        put("text", "${h.what}: ${h.compare.text.replaceFirstChar(Char::lowercase)}")
                        put("days", h.compare.days); put("bin", h.compare.bin)
                        putJsonArray("bins") { h.compare.bins.forEach { add(it) } }
                        put("low", m.format(h.compare.low)); put("high", m.format(h.compare.high)); put("value", m.format(h.value))
                    }
                }
                if (m == Measure.DEW) sameAir(f, v, now)?.let { put("sameAir", it) }
            }
        }
    }

    /** The same moisture read as humidity at three temperatures, to show why dew point is the steadier number. */
    private fun sameAir(f: Forecast, dew: Double, now: Long): JsonArray? {
        val s = DayGraph.summary(DayGraph.window(f.hourly, now))
        val at = listOfNotNull(f.current?.temperature?.let { "now" to it }, s.coolest?.let { "coolest" to it }, s.warmest?.let { "warmest" to it })
        if (at.size < 3) return null
        return buildJsonArray {
            at.forEach { (word, t) ->
                addJsonObject { put("when", "$word, ${t.roundToInt()}°"); put("humidity", "${Moisture.humidity(t, dew).roundToInt()}%") }
            }
        }
    }

    private fun word(g: ComfortGap) = when (g) {
        ComfortGap.IN_ZONE -> "comfortable"
        ComfortGap.COOL -> "cool"
        ComfortGap.WARM -> "warm"
        ComfortGap.MUGGY -> "muggy"
        ComfortGap.WARM_AND_MUGGY -> "hot and muggy"
        ComfortGap.DRY -> "very dry"
    }

    fun zoneNote(z: ComfortZone): String {
        val edges = listOfNotNull(if (z.coolLearned) "cool" else null, if (z.warmLearned) "warm" else null, if (z.muggyLearned) "muggy" else null)
        return if (edges.isEmpty()) "The comfort zone is a standard one for now: it moves to suit you after 3 Chilly or 3 Too warm taps in a year."
        else "Your taps set the ${edges.joinToString(" and ")} edge${if (edges.size > 1) "s" else ""} of your zone."
    }

    /**
     * The comfort map: the air now, the last and next 24 hours as [time, temperature, dew point, what it's like],
     * your zone, your taps, where it gets too hot for the dog, and what the next walks are like.
     */
    fun comfort(
        f: Forecast, past: List<AirPoint>, taps: List<Feeling>, zone: ComfortZone, petLimit: Double, walks: List<WalkForecast>,
        now: Long, tz: ZoneId, clock: (Long) -> String,
    ): JsonObject? {
        val here = airNow(f, now) ?: return null
        val (head, detail) = ComfortMap.verdict(here, zone)
        fun point(a: AirPoint) = buildJsonArray { add(a.time); add(one(a.temperature)); add(one(a.dewPoint)); add(word(ComfortMap.gap(a, zone))) }
        val today = Instant.ofEpochSecond(now).atZone(tz).toLocalDate()
        return buildJsonObject {
            put("head", head); put("detail", detail); put("note", zoneNote(zone))
            putJsonObject("zone") {
                put("coolest", zone.coolest); put("warmest", zone.warmest); put("driest", zone.driest); put("muggiest", zone.muggiest)
                put("label", if (zone.learned) "Your zone" else "Comfort zone")
            }
            put("now", point(here))
            putJsonArray("past") { past.filter { it.time in (now - 24 * 3600L) until now }.sortedBy { it.time }.forEach { add(point(it)) } }
            putJsonArray("next") {
                f.hourly.filter { it.time > now && it.time <= now + 24 * 3600L }.mapNotNull { AirPoint.of(it) }.forEach { add(point(it)) }
            }
            for ((name, kind) in listOf("chilly" to Feeling.Kind.CHILLY, "warm" to Feeling.Kind.WARM)) {
                putJsonArray(name) {
                    taps.filter { it.kind == kind }.sortedByDescending { it.time }.take(100).mapNotNull { AirPoint.of(it) }
                        .forEach { a -> addJsonArray { add(one(a.temperature)); add(one(a.dewPoint)) } }
                }
            }
            put("petLimit", petLimit)
            // The air temperature that feels like the dog's limit, at each dew point: muggier air gets there sooner.
            putJsonArray("petLine") {
                (-20..32 step 2).forEach { d -> addJsonArray { add(one(ComfortMap.temperatureFeeling(petLimit, d.toDouble()))); add(d) } }
            }
            putJsonArray("walks") {
                walks.filter { it.end > now }.take(2).forEach { w ->
                    val words = ComfortMap.stretch(w.hours.mapNotNull { AirPoint.of(it.point) }, zone, clock) ?: return@forEach
                    val hot = w.hours.firstOrNull { (it.point.apparentTemperature ?: -99.0) >= petLimit }?.point?.time
                    val day = when (w.date) {
                        today -> "today"
                        today.plusDays(1) -> "tomorrow"
                        else -> w.date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                    }
                    addJsonObject {
                        put("label", "${w.window.name}, $day")
                        put("text", words.replaceFirstChar(Char::uppercase) + "." + (hot?.let { " Too hot for the pup from ${clock(maxOf(it, now))}." } ?: ""))
                    }
                }
            }
        }
    }
}
