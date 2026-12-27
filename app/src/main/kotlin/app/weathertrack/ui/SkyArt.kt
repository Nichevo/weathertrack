package app.weathertrack.ui

import app.weathertrack.R
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.model.Sky
import java.time.Instant
import java.time.ZoneId

/** The picture for a sky (drawn by tools/widget_skies), behind the 4x2 widget and the top of Today. */
fun Sky.drawable(): Int = when (this) {
    Sky.CLEAR_DAY -> R.drawable.widget_sky_clear_day
    Sky.HOT_DAY -> R.drawable.widget_sky_hot_day
    Sky.PARTLY_DAY -> R.drawable.widget_sky_partly_day
    Sky.OVERCAST_DAY -> R.drawable.widget_sky_overcast_day
    Sky.GOLDEN -> R.drawable.widget_sky_golden
    Sky.CLEAR_NIGHT -> R.drawable.widget_sky_clear_night
    Sky.CLOUDY_NIGHT -> R.drawable.widget_sky_cloudy_night
    Sky.FOG -> R.drawable.widget_sky_fog
    Sky.RAIN -> R.drawable.widget_sky_rain
    Sky.RAIN_NIGHT -> R.drawable.widget_sky_rain_night
    Sky.SNOW -> R.drawable.widget_sky_snow
    Sky.STORM -> R.drawable.widget_sky_storm
}

/** The sky at [now] for a stored forecast; a clear day when there is none yet. */
fun skyNow(f: Forecast?, now: Long, zone: ZoneId): Sky {
    val c = f?.current ?: return Sky.CLEAR_DAY
    val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate().toString()
    val day = f.daily.firstOrNull { it.date == today }
    return Sky.pick(c.weatherCode, c.temperature, now, day?.sunrise, day?.sunset, c.isDay)
}
