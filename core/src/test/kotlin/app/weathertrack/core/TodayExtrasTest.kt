package app.weathertrack.core

import app.weathertrack.core.climate.ClimateDay
import app.weathertrack.core.comfort.AirPoint
import app.weathertrack.core.comfort.ComfortMap
import app.weathertrack.core.comfort.Feeling
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.learn.You
import app.weathertrack.core.model.CurrentConditions
import app.weathertrack.core.model.DayPoint
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.today.TodayExtras
import app.weathertrack.core.walk.WalkPlanner
import app.weathertrack.core.walk.WalkWindow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** What now.json carries so the web page can show the explainers and the comfort map in the app's own words. */
class TodayExtrasTest {
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 28)
    private val now = today.atTime(15, 0).atZone(zone).toEpochSecond()
    private val clock = { t: Long -> "${java.time.Instant.ofEpochSecond(t).atZone(zone).hour}h" }

    /** From midnight today for two days: coolest at 3 am (15°), warmest at 3 pm (25°), dew point 16°. */
    private val hours = (0 until 48).map { i ->
        val h = i % 24
        val t = 20.0 - 5.0 * kotlin.math.cos((h - 3) * Math.PI / 12)
        HourPoint(today.atStartOfDay(zone).toEpochSecond() + i * 3600L, t, t + 1, if (h == 18) 70.0 else 10.0, if (h == 18) 3.0 else 0.0, 1, 12.0, 25.0, 200.0,
            if (h in 10..15) 7.0 else 0.0, 20.0, null, true, dewPoint = 16.0, pressure = 1015.0 - i * 0.5)
    }
    private val forecast = Forecast(
        -12.0, 170.0, "UTC", 0, CurrentConditions(now, 24.6, 26.2, 0.0, 1, 14.0, 22.0, true, 200.0), hours, emptyList(),
        listOf(DayPoint(today.toString(), now, 1, 25.0, 15.0, 3.0, 70.0, 25.0, 7.0, null, null)),
    )
    private val walks = WalkPlanner.upcoming(hours, listOf(WalkWindow("Evening walk", LocalTime.of(16, 0), LocalTime.of(21, 0))), zone, now, count = 2)
    private val past = hours.filter { it.time < now }.mapNotNull { AirPoint.of(it) }
    /** Sixty years of late Decembers with highs from 18 to 23.9°. */
    private val climate = (1960..2020).flatMap { y -> (20..31).map { d -> ClimateDay(LocalDate.of(y, 12, d), 18.0, 18.0 + (y + d) % 60 / 10.0, 12.0, 70.0, 12.0 + (y + d) % 5, null, null, null) } }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonArray.byKey(k: String) = map { it.jsonObject }.first { it.s("key") == k }

    @Test fun `the scales are sent once with every step`() {
        val scales = TodayExtras.scales()
        assertEquals(Measure.entries.map { it.name }, scales.map { it.jsonObject.s("key") })
        val dew = scales.byKey("DEW")
        assertEquals("Dew point", dew.s("title"))
        val bands = dew["bands"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("Dry", "Fresh", "Comfortable", "Slightly humid", "Muggy", "Oppressive"), bands.map { it.s("name") })
        assertEquals("#E9CF94", bands[0].s("colour"))
        assertEquals("under 5°", bands[0].s("range"))
        assertNull("the first step has no start", bands[0]["from"])
        assertEquals(listOf("5°", "10°", "14°", "17°", "20°"), bands.drop(1).map { it.s("from") })
        assertEquals(listOf("0.1", "0.5", "4", "10"), scales.byKey("RAIN")["bands"]!!.jsonArray.drop(1).map { it.jsonObject.s("from") })
    }

    @Test fun `each value says where it sits and what it means for you`() {
        val notes = TodayExtras.historyNotes(climate, past, forecast, zone, today)
        val e = TodayExtras.explain(forecast, walks, You(), notes, now, zone, clock)
        assertEquals("only what there is a reading for", listOf("FEELS", "DEW", "WIND", "RAIN_CHANCE", "RAIN", "UV", "PRESSURE"), e.map { it.jsonObject.s("key") })
        val feels = e.byKey("FEELS")
        assertEquals("the current reading, not the hour's forecast", "26°", feels.s("text"))
        assertEquals(Measure.FEELS.bandIndex(26.2), feels["band"]!!.jsonPrimitive.int)
        assertTrue(feels["pos"]!!.jsonPrimitive.double in 0.6..0.75)
        val lines = feels["forYou"]!!.jsonArray.map { it.jsonObject }
        assertEquals("Evening walk, today", lines[0].s("label"))
        assertEquals("The pup", lines[1].s("label"))
        assertTrue(lines[1].s("text"), lines[1].s("text").startsWith("Too hot from 15h"))
        val h = feels["history"]!!.jsonObject
        assertEquals("Today's high of 25°: higher than nearly all late December days here since 1960.", h.s("text"))
        assertEquals("25°", h.s("value"))
        assertEquals(14, h["bins"]!!.jsonArray.size)
        assertEquals(13, h["bin"]!!.jsonPrimitive.int)
        assertEquals(h["days"]!!.jsonPrimitive.int, h["bins"]!!.jsonArray.sumOf { it.jsonPrimitive.int })
        val dew = e.byKey("DEW")
        assertEquals("16°", dew.s("text"))
        assertEquals(listOf("now, 25°", "coolest, 15°", "warmest, 25°"), dew["sameAir"]!!.jsonArray.map { it.jsonObject.s("when") })
        assertEquals("the same air reads fuller when it's cooler", listOf("59%", "100%", "57%"), dew["sameAir"]!!.jsonArray.map { it.jsonObject.s("humidity") })
        assertNull(e.byKey("WIND")["history"])
    }

    @Test fun `the comfort map carries the trail the zone and the walks`() {
        val taps = listOf(Feeling(now - 86400, Feeling.Kind.CHILLY, 12.0, 11.0, 5.0, 0.0, 60.0), Feeling(now - 3600, Feeling.Kind.WARM, 27.0, 29.0, 5.0, 0.0, 60.0),
            Feeling(now, Feeling.Kind.POLLEN, 20.0, 20.0, 5.0, 0.0, 60.0))
        val c = TodayExtras.comfort(forecast, past, taps, ComfortMap.STANDARD, 24.0, walks, now, zone, clock)!!
        assertEquals("Hot and muggy right now", c.s("head"))
        assertEquals("Comfort zone", c["zone"]!!.jsonObject.s("label"))
        assertEquals(16.0, c["zone"]!!.jsonObject["coolest"]!!.jsonPrimitive.double, 0.0)
        val here = c["now"]!!.jsonArray
        assertEquals(now, here[0].jsonPrimitive.long)
        assertEquals(24.6, here[1].jsonPrimitive.double, 0.0)
        assertEquals("hot and muggy", here[3].jsonPrimitive.content)
        val before = c["past"]!!.jsonArray; val after = c["next"]!!.jsonArray
        assertEquals(15, before.size)
        assertEquals(24, after.size)
        assertTrue("oldest first, all before now", before.map { it.jsonArray[0].jsonPrimitive.long }.let { t -> t == t.sorted() && t.all { it < now } })
        assertEquals(now + 3600, after[0].jsonArray[0].jsonPrimitive.long)
        assertEquals("muggy", after.first { it.jsonArray[1].jsonPrimitive.double in 17.0..22.0 }.jsonArray[3].jsonPrimitive.content)
        assertEquals("Only Chilly and Too warm taps are drawn", 1 to 1, c["chilly"]!!.jsonArray.size to c["warm"]!!.jsonArray.size)
        assertEquals(12.0, c["chilly"]!!.jsonArray[0].jsonArray[0].jsonPrimitive.double, 0.0)
        // Muggier air reaches the dog's limit at a lower temperature.
        val line = c["petLine"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.double }
        assertEquals(line.sortedDescending(), line)
        val walk = c["walks"]!!.jsonArray.map { it.jsonObject }
        assertEquals("Evening walk, today", walk[0].s("label"))
        assertTrue(walk[0].s("text"), walk[0].s("text").endsWith("Too hot for the pup from 16h."))
        assertEquals("Evening walk, tomorrow", walk[1].s("label"))
        assertNotNull(c["note"])
    }

    @Test fun `no forecast hours means no comfort map`() {
        assertNull(TodayExtras.comfort(forecast.copy(hourly = emptyList()), past, emptyList(), ComfortMap.STANDARD, 24.0, walks, now, zone, clock))
    }

    /**
     * Writes tools/web_test/today_extras.json, which the web page's test uses as the phone's data, when
     * TODAY_EXTRAS_SAMPLE names where to put it. Run it again after changing what [TodayExtras] sends.
     */
    @Test fun `sample for the web test`() {
        val out = System.getenv("TODAY_EXTRAS_SAMPLE") ?: return
        val notes = TodayExtras.historyNotes(climate, past, forecast, zone, today)
        val taps = listOf(Feeling(now - 86400, Feeling.Kind.CHILLY, 12.0, 11.0, 5.0, 0.0, 60.0), Feeling(now - 3600, Feeling.Kind.WARM, 27.0, 29.0, 5.0, 0.0, 60.0))
        java.io.File(out).writeText(buildJsonObject {
            put("scales", TodayExtras.scales())
            put("explain", TodayExtras.explain(forecast, walks, You(), notes, now, zone, clock))
            put("comfort", TodayExtras.comfort(forecast, past, taps, ComfortMap.STANDARD, 24.0, walks, now, zone, clock)!!)
        }.toString())
    }
}
