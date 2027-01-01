package app.weathertrack.core

import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.today.DayHumidity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class DayHumidityTest {
    private val zone = ZoneId.of("Pacific/Auckland")

    private fun hour(at: LocalDateTime, humidity: Double?, dew: Double? = 12.0) = HourPoint(
        at.atZone(zone).toEpochSecond(), 20.0, null, null, null, null, null, null, null, null, null, humidity, null, dewPoint = dew,
    )

    @Test fun `lowest and highest by the place's own date`() {
        val from = LocalDateTime.of(2027, 1, 1, 22, 0) // two hours left of the day: too few to say
        val days = DayHumidity.byDate((0 until 26L).map { hour(from.plusHours(it), 60.0 + it) }, zone)
        assertEquals(setOf(LocalDate.of(2027, 1, 2)), days.keys)
        val d = days.getValue(LocalDate.of(2027, 1, 2))
        assertEquals(62.0, d.min, 0.0)
        assertEquals(85.0, d.max, 0.0)
        assertEquals(12.0, d.dewPoint!!, 1e-9)
    }

    @Test fun `hours without humidity are left out, and a missing dew point is worked out`() {
        val from = LocalDateTime.of(2027, 1, 2, 9, 0)
        val hours = listOf(50.0, null, 50.0, 50.0).mapIndexed { i, h -> hour(from.plusHours(i.toLong()), h, dew = null) }
        assertEquals(9.3, DayHumidity.byDate(hours, zone).getValue(LocalDate.of(2027, 1, 2)).dewPoint!!, 0.1)
        assertNull(DayHumidity.byDate(hours.take(3), zone)[LocalDate.of(2027, 1, 2)])
    }
}
