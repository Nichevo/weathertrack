package app.weathertrack.core.today

import app.weathertrack.core.comfort.Moisture
import app.weathertrack.core.model.HourPoint
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A day's humidity from its hours: lowest and highest %, and the average dew point. */
data class DayHumidity(val min: Double, val max: Double, val dewPoint: Double?) {
    companion object {
        /** With fewer hours than this left in the day, a range says little. */
        private const val MIN_HOURS = 3

        /** By local date. The forecast starts at the current hour, so today is the rest of today. */
        fun byDate(hours: List<HourPoint>, zone: ZoneId): Map<LocalDate, DayHumidity> =
            hours.filter { it.humidity != null }
                .groupBy { Instant.ofEpochSecond(it.time).atZone(zone).toLocalDate() }
                .filterValues { it.size >= MIN_HOURS }
                .mapValues { (_, hs) ->
                    val dew = hs.mapNotNull { h -> h.dewPoint ?: h.temperature?.let { t -> h.humidity?.takeIf { it > 0 }?.let { Moisture.dewPoint(t, it) } } }
                    DayHumidity(hs.minOf { it.humidity!! }, hs.maxOf { it.humidity!! }, dew.takeIf { it.isNotEmpty() }?.average())
                }
    }
}
