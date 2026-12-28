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
        assertTrue(lines(Measure.UV).any { it.label == "Cover up" && it.text == "UV is 3 or more from 9h to 14h tomorrow." })
        assertTrue(lines(Measure.PRESSURE).any { it.text.startsWith("Falling fast (6 hPa)") })
        assertTrue(lines(Measure.HUMIDITY).size == 2)
        assertTrue(lines(Measure.FEELS, you = You(chilly = 12.0, warm = 25.0)).any { it.text == "You usually feel chilly at about 12° and too warm from about 25°." })
    }

    @Test fun `the rest of today's sun and tomorrow's are not one stretch`() {
        // 3 pm with UV 4, an hour more of it today, and tomorrow's from 9 am.
        val h = hours().mapIndexed { i, p -> p.copy(uvIndex = if (i <= 1) 4.0 else if (i in 18..22) 7.0 else 0.0) }
        val l = Explain.forYou(Measure.UV, h, emptyList(), You(), start, zone, clock)
        assertEquals("UV is 3 or more from 15h to 17h.", l.first { it.label == "Cover up" }.text)
        assertTrue(l.first { it.label == "Your skin" }.text.startsWith("At the peak (UV 4 around 15h)"))
        assertTrue(lines(Measure.UV).first { it.label == "Your skin" }.text.startsWith("At the peak tomorrow (UV 7 around"))
    }

    @Test fun `tonight means the coming night`() {
        // 6 am, coldest right now: the dew line is about the night ahead, not the one just ending.
        val six = LocalDate.of(2026, 12, 28).atTime(6, 0).atZone(zone).toEpochSecond()
        val h = (0 until 24).map { i -> HourPoint(six + i * 3600L, if (i == 0) 5.0 else 14.0, 14.0, 0.0, 0.0, 1, 10.0, 20.0, 0.0, 0.0, 20.0, 70.0, true, dewPoint = 5.0) }
        val l = Explain.forYou(Measure.DEW, h, emptyList(), You(), six, zone, clock).last()
        assertEquals("Tonight", l.label)
        assertTrue(l.text, l.text.startsWith("The low of 14°"))
        // 2 am: about the rest of this night.
        val two = six - 4 * 3600
        val early = (0 until 24).map { i -> h[0].copy(time = two + i * 3600L, temperature = if (i == 20) 2.0 else 9.0) }
        val m = Explain.forYou(Measure.DEW, early, emptyList(), You(), two, zone, clock).last()
        assertEquals("This morning", m.label)
        assertTrue(m.text, m.text.startsWith("The low of 9°"))
    }

    @Test fun `last week is not history, also across New Year`() {
        // 3 January: the last days of December just gone are left out, like the first days of this January.
        val history = (2000..2026).flatMap { y -> (0 until 365).map { d -> LocalDate.of(y, 1, 1).plusDays(d.toLong()).let { it to if (y == 2026 && it.monthValue == 12) 99.0 else 10.0 } } }
        val c = Explain.compare(history, LocalDate.of(2027, 1, 3), 10.0)!!
        assertEquals(10.0, c.high, 0.0)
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
