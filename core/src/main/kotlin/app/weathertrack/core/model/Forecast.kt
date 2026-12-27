package app.weathertrack.core.model

/** One hourly forecast step. Times are epoch seconds (UTC). Any value may be missing. */
data class HourPoint(
    val time: Long,
    val temperature: Double?,
    val apparentTemperature: Double?,
    val precipitationProbability: Double?,
    val precipitation: Double?,
    val weatherCode: Int?,
    val windSpeed: Double?,
    val windGusts: Double?,
    val windDirection: Double?,
    val uvIndex: Double?,
    val cloudCover: Double?,
    val humidity: Double?,
    val isDay: Boolean?,
    val cloudCoverLow: Double? = null,
    val cloudCoverMid: Double? = null,
    val cloudCoverHigh: Double? = null,
    /** Sunlight on a flat surface, W/m² (mean over the preceding hour). */
    val shortwaveRadiation: Double? = null,
    val dewPoint: Double? = null,
    /** Air pressure at sea level, hPa. */
    val pressure: Double? = null,
)

/** One 15-minute step, used for the short-term rain nowcast. */
data class QuarterHourPoint(
    /** When the step starts: [precipitation] falls between this and 15 minutes later. */
    val time: Long,
    val precipitation: Double?,
)

/** One day. [date] is ISO yyyy-MM-dd in the place's local time zone. */
data class DayPoint(
    val date: String,
    val time: Long,
    val weatherCode: Int?,
    val temperatureMax: Double?,
    val temperatureMin: Double?,
    val precipitationSum: Double?,
    val precipitationProbabilityMax: Double?,
    val windGustsMax: Double?,
    val uvIndexMax: Double?,
    val sunrise: Long?,
    val sunset: Long?,
    /** Reference evapotranspiration (how much water a lawn loses), mm. */
    val et0: Double? = null,
)

data class CurrentConditions(
    val time: Long,
    val temperature: Double?,
    val apparentTemperature: Double?,
    val precipitation: Double?,
    val weatherCode: Int?,
    val windSpeed: Double?,
    val windGusts: Double?,
    val isDay: Boolean?,
    /** Where the wind comes from, degrees. */
    val windDirection: Double? = null,
)

data class Forecast(
    val latitude: Double,
    val longitude: Double,
    val timezone: String,
    val utcOffsetSeconds: Int,
    val current: CurrentConditions?,
    val hourly: List<HourPoint>,
    val quarterHourly: List<QuarterHourPoint>,
    val daily: List<DayPoint>,
) {
    /**
     * The same forecast with each hour's rain, rain chance and gusts being those of the hour that starts
     * at its time. Open-Meteo gives them for the hour that has just ended, so without this "3 pm" would
     * show the rain from 2 to 3 pm and "the next 3 hours" would count rain already past. For showing and
     * for deciding what to take; stored forecasts and the accuracy checks keep Open-Meteo's own times.
     */
    fun startingHours(): Forecast {
        val byTime = hourly.associateBy { it.time }
        return copy(hourly = hourly.map { h ->
            val next = byTime[h.time + 3600]
            h.copy(precipitation = next?.precipitation, precipitationProbability = next?.precipitationProbability, windGusts = next?.windGusts)
        })
    }
}

/** A place found by the geocoding search. */
data class GeoPlace(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val country: String?,
    val countryCode: String?,
    val admin1: String?,
    val timezone: String?,
)
