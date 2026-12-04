package app.weathertrack.core

import app.weathertrack.core.model.Sky
import org.junit.Test
import org.junit.Assert.assertEquals

class SkyTest {
    private val rise = 6 * 3600L
    private val set = 20 * 3600L
    private fun at(h: Double) = (h * 3600).toLong()
    private fun pick(code: Int?, h: Double, temp: Double = 20.0, isDay: Boolean? = null) =
        Sky.pick(code, temp, at(h), rise, set, isDay)

    @Test fun clearPartlyAndOvercastByDay() {
        assertEquals(Sky.CLEAR_DAY, pick(1, 12.0))
        assertEquals(Sky.PARTLY_DAY, pick(2, 12.0))
        assertEquals(Sky.OVERCAST_DAY, pick(3, 12.0))
    }

    @Test fun hotOnlyWhenClearish() {
        assertEquals(Sky.HOT_DAY, pick(0, 14.0, temp = 30.0))
        assertEquals(Sky.OVERCAST_DAY, pick(3, 14.0, temp = 30.0))
    }

    @Test fun goldenNearSunriseAndSunsetWhenClearish() {
        assertEquals(Sky.GOLDEN, pick(1, 19.5))
        assertEquals(Sky.GOLDEN, pick(0, 20.5))
        assertEquals(Sky.GOLDEN, pick(2, 6.25))
        assertEquals(Sky.OVERCAST_DAY, pick(3, 19.5))
    }

    @Test fun nightFollowsSunTimesNotStaleFlag() {
        assertEquals(Sky.CLEAR_NIGHT, pick(0, 22.0, isDay = true))
        assertEquals(Sky.CLOUDY_NIGHT, pick(3, 23.0))
        assertEquals(Sky.CLOUDY_NIGHT, pick(2, 2.0))
    }

    @Test fun wetFogSnowStorm() {
        assertEquals(Sky.RAIN, pick(61, 12.0))
        assertEquals(Sky.RAIN_NIGHT, pick(80, 23.0))
        assertEquals(Sky.FOG, pick(45, 8.0))
        assertEquals(Sky.SNOW, pick(73, 12.0))
        assertEquals(Sky.STORM, pick(95, 23.0))
    }

    @Test fun fallsBackToIsDayWithoutSunTimes() {
        assertEquals(Sky.CLEAR_NIGHT, Sky.pick(0, 15.0, at(12.0), null, null, false))
    }
}
