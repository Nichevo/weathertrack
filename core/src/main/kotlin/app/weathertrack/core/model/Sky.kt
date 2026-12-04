package app.weathertrack.core.model

/**
 * The look of the sky right now, for the 4x2 widget's background. Each value maps to one
 * gradient in the app; all of them are dark enough for white text.
 */
enum class Sky {
    CLEAR_DAY, HOT_DAY, PARTLY_DAY, OVERCAST_DAY, GOLDEN,
    CLEAR_NIGHT, CLOUDY_NIGHT,
    FOG, RAIN, RAIN_NIGHT, SNOW, STORM;

    companion object {
        /** Within this many seconds of sunrise or sunset a clear or partly cloudy sky is [GOLDEN]. */
        const val GOLDEN_S = 45 * 60L
        /** From this temperature a clear or partly cloudy day is [HOT_DAY]. */
        const val HOT_C = 28.0

        /**
         * Picks the sky from the weather code and temperature now, and whether the sun is up at [now]
         * (from today's [sunrise] and [sunset] when known, so a widget drawn from an older download
         * still turns to night on time; otherwise [isDay]).
         */
        fun pick(code: Int?, temperature: Double?, now: Long, sunrise: Long?, sunset: Long?, isDay: Boolean?): Sky {
            val day = if (sunrise != null && sunset != null) now in sunrise until sunset else isDay ?: true
            val nearSun = listOfNotNull(sunrise, sunset).any { kotlin.math.abs(now - it) <= GOLDEN_S }
            return when {
                code == null -> if (day) CLEAR_DAY else CLEAR_NIGHT
                WeatherCodes.isThunder(code) -> STORM
                code in 71..77 || code == 85 || code == 86 -> SNOW
                WeatherCodes.isWet(code) -> if (day) RAIN else RAIN_NIGHT
                code == 45 || code == 48 -> FOG
                code <= 2 && nearSun -> GOLDEN
                code == 3 -> if (day) OVERCAST_DAY else CLOUDY_NIGHT
                !day -> if (code == 2) CLOUDY_NIGHT else CLEAR_NIGHT
                (temperature ?: 0.0) >= HOT_C -> HOT_DAY
                code == 2 -> PARTLY_DAY
                else -> CLEAR_DAY
            }
        }
    }
}
