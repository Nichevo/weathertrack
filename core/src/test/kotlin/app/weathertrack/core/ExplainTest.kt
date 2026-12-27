package app.weathertrack.core

import app.weathertrack.core.learn.Explain
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.learn.You
import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.walk.WalkPlanner
import app.weathertrack.core.walk.WalkWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class ExplainTest {
    private val zone = ZoneId.of("UTC")
    private val start = LocalDate.of(2026, 12, 28).atTime(15, 0).atZone(zone).toEpochSecond()
    private val clock = { t: Long -> "${java.time.Instant.ofEpochSecond(t).atZone(zone).hour}h" }

    /** From 3 pm: 22° falling to 15° by 5 am, then back up. */
    private fun hours(dew: Double = 15.0) = (0 until 24).map { i ->
        val t = if (i <= 14) 22.0 - i * 0.5 else 15.0 + (i - 14)
        HourPoint(start + i * 3600L, t, t, if (i == 18) 70.0 else 10.0, if (i == 18) 3.0 else 0.0, 1, 10.0, if (i >= 20) 40.0 else 20.0, 0.0,
            if (i in 18..22) 7.0 else 0.0, 20.0, 70.0, true, dewPoint = dew, pressure = 1015.0 - i)
    }

    private fun lines(m: Measure, dew: Double = 15.0, you: You = You()) = hours(dew).let { h ->
        val walks = WalkPlanner.upcoming(h, listOf(WalkWindow("Evening walk", LocalTime.of(16, 0), LocalTime.of(21, 0))), zone, start, count = 1)
        Explain.forYou(m, h, walks, you, start, zone, clock)
    }

    @Test fun `every scale is in order and starts open`() {
        Measure.entries.forEach { m ->
            assertEquals(m.name, m.bands.map { it.from }.sorted(), m.bands.map { it.from })
            assertTrue(m.name, m.rangeText(0).startsWith("under "))
            m.bands.indices.forEach { i -> assertEquals(i, m.bandIndex(m.bands[i].from)) }
            val ps = m.bands.map { m.position(it.from + 0.01) }
            assertEquals(m.name, ps.sorted(), ps)
            assertTrue(m.name, ps.all { it in 0.0..1.0 } && m.position(-200.0) in 0.0..1.0 && m.position(5000.0) in 0.0..1.0)
        }
    }

    @Test fun `ranges and values read plainly`() {
        assertEquals("under 5°", Measure.DEW.rangeText(0))
        assertEquals("5 to 10°", Measure.DEW.rangeText(1))
        assertEquals("20° and over", Measure.DEW.rangeText(5))
        assertEquals("0.5 to 4 mm", Measure.RAIN.rangeText(2))
        assertEquals("1.3 mm", Measure.RAIN.format(1.26))
        assertEquals("18 km/h", Measure.WIND.format(17.6))
        assertEquals("Slightly humid", Measure.DEW.band(16.0).name)
        assertEquals("14 to 18°, slightly humid to muggy", Explain.rangeWords(Measure.DEW, listOf(14.2, 18.0)))
        assertNull(Explain.rangeWords(Measure.DEW, emptyList()))
    }

    @Test fun `the walk comes first`() {
        val l = lines(Measure.DEW)
        assertEquals("Evening walk, today", l[0].label)
        assertEquals("15°, slightly humid.", l[0].text)
    }

    @Test fun `dew forms when the night reaches the dew point`() {
        assertTrue(lines(Measure.DEW, dew = 15.0).last().text.contains("expect dew"))
        assertTrue(lines(Measure.DEW, dew = 8.0).last().text.contains("stays dry"))
    }

    @Test fun `each measure has its own line`() {
        assertTrue(lines(Measure.FEELS).any { it.label == "The pup" && it.text.startsWith("Too hot from 14h") }
            || lines(Measure.FEELS).any { it.text.startsWith("Stays under") })
        assertTrue(lines(Measure.WIND).any { it.text.contains("Too windy for an umbrella from 11h") })
        assertTrue(lines(Measure.RAIN).any { it.text.startsWith("3 mm in all, so about 3 litres") })
        assertTrue(lines(Measure.RAIN_CHANCE).any { it.text.startsWith("70% around 9h") })
        assertTrue(lines(Measure.UV).any { it.label == "Cover up" && it.text == "UV is 3 or more from 9h to 14h." })
        assertTrue(lines(Measure.PRESSURE).any { it.text.startsWith("Falling fast (6 hPa)") })
        assertTrue(lines(Measure.HUMIDITY).size == 2)
        assertTrue(lines(Measure.FEELS, you = You(chilly = 12.0, warm = 25.0)).any { it.text == "You usually feel chilly at about 12° and too warm from about 25°." })
    }

    @Test fun `compares with the same time of year only`() {
        val day = LocalDate.of(2026, 12, 28)
        val history = (2000..2025).flatMap { y -> (0 until 365).map { d ->
            val date = LocalDate.of(y, 1, 1).plusDays(d.toLong())
            date to if (date.monthValue in listOf(12, 1)) (y - 2000).toDouble() else 100.0
        } }
        val c = Explain.compare(history, day, 20.5)!!
        assertEquals("Higher than 8 in 10 late December days here since 2000.", c.text)
        assertEquals(c.days, c.bins.sum())
        assertEquals(25.0, c.high, 0.0)
        assertTrue(c.days in 500..560)
        assertNull(Explain.compare(history.take(40), day, 20.0))
        assertEquals("Lower than nearly all late December days here since 2000.", Explain.compare(history, day, -5.0)!!.text)
    }
}
