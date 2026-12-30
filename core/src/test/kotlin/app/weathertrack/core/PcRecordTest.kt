package app.weathertrack.core

import app.weathertrack.core.openmeteo.OpenMeteoParser
import app.weathertrack.core.pc.PcRecord
import app.weathertrack.core.sources.SourceHour
import app.weathertrack.core.sources.SourceWeight
import app.weathertrack.core.sources.Sources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.Instant
import kotlin.math.roundToInt

/**
 * The PC's rows (desktop/recorder) have to mean what the phone's do. Its tests turn the answers in
 * desktop/recorder/tests/data into rows; here the phone's own parsers read the same answers.
 */
class PcRecordTest {
    private val data = File("../desktop/recorder/tests/data")
    private fun text(name: String) = File(data, name).readText().replace("\r\n", "\n")
    private fun csv(name: String) = text(name).lineSequence()

    private val issued = 1_798_412_656L

    @Test fun forecastHoursMatchThePhones() {
        val mine = OpenMeteoParser.parseForecast(text("forecast.json")).hourly
        val theirs = PcRecord.forecastRows(csv("forecast_hour.csv"), 10_000)
        val expected = mine.filter { it.time >= issued - 1800 }
        assertEquals(expected.size, theirs.size)
        assertTrue(theirs.size > 40)
        expected.zip(theirs).forEach { (m, t) ->
            assertEquals(listOf(m.time, m.temperature, m.apparentTemperature, m.precipitationProbability, m.precipitation, m.weatherCode, m.windSpeed,
                m.windGusts, m.windDirection, m.uvIndex, m.cloudCover, m.humidity, m.cloudCoverLow, m.cloudCoverMid, m.cloudCoverHigh),
                listOf(t.validTime, t.temperature, t.apparentTemperature, t.precipitationProbability, t.precipitation, t.weatherCode, t.windSpeed,
                    t.windGusts, t.windDirection, t.uvIndex, t.cloudCover, t.humidity, t.cloudCoverLow, t.cloudCoverMid, t.cloudCoverHigh))
            assertEquals(((m.time - issued) / 3600.0).roundToInt(), t.leadHours)
            assertEquals(3L to issued, t.placeId to t.issuedAt)
            assertTrue(t.pullId < 0)
        }
    }

    @Test fun forecastDaysMatchThePhones() {
        val f = OpenMeteoParser.parseForecast(text("forecast.json"))
        val today = Instant.ofEpochSecond(issued + f.utcOffsetSeconds).atZone(ZoneOffset.UTC).toLocalDate()
        val theirs = text("forecast_day.csv").trim().lines().drop(1).map { it.split(',') }
        assertEquals(f.daily.size, theirs.size)
        f.daily.zip(theirs).forEach { (m, t) ->
            assertEquals(m.date, t[3])
            assertEquals((LocalDate.parse(m.date).toEpochDay() - today.toEpochDay()).toString(), t[4])
            assertEquals(m.weatherCode, t[5].toIntOrNull())
            assertEquals(listOf(m.temperatureMax, m.temperatureMin, m.precipitationSum, m.precipitationProbabilityMax, m.windGustsMax, m.uvIndexMax),
                t.drop(6).map { it.toDoubleOrNull() })
        }
    }

    @Test fun everySourceMatchesThePhones() {
        val main = OpenMeteoParser.parseForecast(text("forecast.json")).hourly.map {
            SourceHour(Sources.MAIN.id, it.time, it.temperature, it.precipitation, it.precipitationProbability, it.windSpeed, it.cloudCover)
        }
        val mine = (main + Sources.parseModels(text("models.json"), Sources.MODELS) + Sources.parseEnsemble(text("ensemble.json"), Sources.ENSEMBLES[1]) +
            Sources.parseMetno(text("metno.json"))).filter { it.time in (issued - 3600)..(issued + 48 * 3600) }
        val theirs = PcRecord.sourceRows(csv("source_hour.csv"), 0, 0)
        assertEquals(mine.map { it.source to it.time }, theirs.map { it.source to it.time })
        assertEquals(10, theirs.map { it.source }.distinct().size)
        mine.zip(theirs).forEach { (m, t) ->
            val at = "${m.source} ${m.time}"
            fun same(a: Double?, b: Double?) { if (a == null || b == null) assertEquals(at, a, b) else assertEquals(at, a, b, 1e-9) }
            same(m.temperature, t.temperature); same(m.precipitation, t.precipitation); same(m.rainChance, t.rainChance)
            same(m.windSpeed, t.windSpeed); same(m.cloudCover, t.cloudCover)
        }
    }

    /** The Windows app works out how sure each hour is itself (confidence.rs), with the phone's weights. */
    @Test fun thePcIsAsSureAsThePhone() {
        val main = OpenMeteoParser.parseForecast(text("forecast.json")).hourly.map {
            SourceHour(Sources.MAIN.id, it.time, it.temperature, it.precipitation, it.precipitationProbability, it.windSpeed, it.cloudCover)
        }
        val latest = main + Sources.parseModels(text("models.json"), Sources.MODELS) + Sources.parseEnsemble(text("ensemble.json"), Sources.ENSEMBLES[1]) +
            Sources.parseMetno(text("metno.json"))
        val pc = Json.parseToJsonElement(text("confidence.json")).jsonObject
        fun JsonObject.d(key: String) = getValue(key).jsonPrimitive.double
        val weights = pc.getValue("weights").jsonArray.map { it.jsonObject }.map { w ->
            SourceWeight(w.getValue("source").jsonPrimitive.content, w.d("temp"), w.d("rain"), w.d("wind"), w.d("cloud"))
        }
        val theirs = pc.getValue("hours").jsonArray.map { it.jsonObject }
        val mine = Sources.blend(latest, weights, issued - 3600, hours = 50)
        assertEquals(mine.map { it.time }, theirs.map { it.getValue("t").jsonPrimitive.content.toLong() })
        assertTrue(mine.size > 40)
        mine.zip(theirs).forEach { (m, t) ->
            val at = m.time.toString()
            assertEquals(at, m.sources, t.getValue("n").jsonPrimitive.int)
            mapOf("temp" to m.temperature, "chance" to m.rainChance, "chanceLow" to m.chanceLow, "chanceHigh" to m.chanceHigh,
                "wind" to m.windSpeed, "cloud" to m.cloudCover).forEach { (key, v) -> if (v != null) assertEquals("$at $key", v, t.d(key), 0.00501) }
            val agree = t.getValue("agree").jsonObject
            val levels = mapOf("temp" to m.tempAgreement, "rain" to m.rainAgreement, "wind" to m.windAgreement, "cloud" to m.cloudAgreement)
            assertEquals(at, levels.filterValues { it != null }.keys, agree.keys)
            levels.forEach { (key, a) ->
                val (low, high, level) = (agree[key] ?: return@forEach).jsonArray.map { it.jsonPrimitive.double }
                assertEquals("$at $key", a!!.level, level.toInt())
                assertEquals("$at $key", a.low, low, 0.0501)
                assertEquals("$at $key", a.high, high, 0.0501)
            }
        }
    }

    @Test fun asksTheSameQuestions() {
        val (lat, lon) = -10.12345 to 170.5
        assertEquals(listOf(
            Sources.modelsUrl(lat, lon, Sources.MODELS), Sources.modelsUrl(lat, lon, Sources.MODELS_SAFE, windCloud = false),
            Sources.ensembleUrl(lat, lon, Sources.ENSEMBLES[1]), Sources.ensembleUrl(lat, lon, Sources.ENSEMBLES[1], windCloud = false),
            Sources.metnoUrl(lat, lon),
        ), text("urls.txt").trim().lines())
    }

    private val now = 1_798_412_656_000L
    private fun status(active: Boolean = true, at: Long = now) =
        PcRecord.status("""{"version":1,"active":$active,"places":[{"id":2,"lat":-12.0,"lon":170.0,"sources":true,"forecastAt":$at}]}""")

    @Test fun leavesAPlaceToThePcOnlyWhileItReallyRecords() {
        assertTrue(PcRecord.covers(status(), 2, -12.0, 170.0, now))
        assertTrue("moved a little", PcRecord.covers(status(), 2, -12.1, 170.0, now))
        assertFalse("not recorded there", PcRecord.covers(status(), 3, -12.0, 170.0, now))
        assertFalse("another place with the same number", PcRecord.covers(status(), 2, -13.0, 170.0, now))
        assertFalse("turned off", PcRecord.covers(status(active = false), 2, -12.0, 170.0, now))
        assertTrue("one round missed", PcRecord.covers(status(at = now - 2 * 3600_000L), 2, -12.0, 170.0, now))
        assertFalse("off or asleep for three hours", PcRecord.covers(status(at = now - 3 * 3600_000L), 2, -12.0, 170.0, now))
        assertFalse("never had a forecast", PcRecord.covers(status(at = 0), 2, -12.0, 170.0, now))
        assertFalse("no PC", PcRecord.covers(null, 2, -12.0, 170.0, now))
        assertNull(PcRecord.status("<html>"))
    }

    @Test fun looksForThePcHourlyOnlyWhileOneRecords() {
        val hour = 3600_000L
        assertTrue("recording", PcRecord.lookEveryMs(status(), now) < hour)
        assertTrue("asleep overnight: still hourly, to hand back when it wakes", PcRecord.lookEveryMs(status(at = now - 10 * hour), now) < hour)
        assertTrue("gone for weeks", PcRecord.lookEveryMs(status(at = now - 8 * 24 * hour), now) > 5 * hour)
        assertTrue("turned off", PcRecord.lookEveryMs(status(active = false), now) > 5 * hour)
        assertTrue("no PC", PcRecord.lookEveryMs(null, now) > 5 * hour)
    }

    @Test fun coveredPlacesAreFetchedEverySixHours() {
        val hour = 3600_000L
        assertTrue(PcRecord.due(null, now))
        assertFalse(PcRecord.due(now - 5 * hour, now))
        assertTrue("an hourly run a few minutes early counts", PcRecord.due(now - 6 * hour + 10 * 60_000, now))
        assertTrue("the clock was changed", PcRecord.due(now + hour, now))
    }

    @Test fun picksAPlacesFiles() {
        fun part(day: String, place: Int, lat: Double) = """"${day}_$place":{"path":"/pc/$day/$place","place":$place,"lat":$lat,"lon":170.0,"rows":1,"fp":"f","bytes":1,"at":1}"""
        val m = """{"tables":{"source_hour":{"parts":{${part("2026-12-01", 2, -12.0)},${part("2026-12-27", 2, -12.0)},${part("2026-12-28", 2, -12.0)},
            ${part("2026-12-28", 3, -12.0)},${part("2026-12-26", 2, 50.0)}}}}}"""
        assertEquals(listOf("2026-12-28", "2026-12-27"), PcRecord.parts(m, "source_hour", 2, -12.0, 170.0, "2026-12-20").map { it.day })
        assertEquals(emptyList<Any>(), PcRecord.parts(m, "forecast_hour", 2, -12.0, 170.0, "2026-12-20"))
    }

    @Test fun oldHoursKeepOnlyTheLatestRunPerLeadGroup() {
        val h = 3600L
        val t = 1_000 * h
        val lines = sequenceOf("id,place_id,source,issued_at,time,temperature,precipitation,rain_chance,wind_speed,cloud_cover") +
            listOf(1L, 2L, 3L, 5L, 6L, 30L).asSequence().map { lead -> "-$lead,2,gfs_seamless,${t - lead * h},$t,1.5,,70,," }
        assertEquals(setOf(-1L, -5L, -30L), PcRecord.sourceRows(lines, 0, t + 1).map { it.id }.toSet())
        assertEquals(6, PcRecord.sourceRows(lines, 0, t).size)
        assertEquals(0, PcRecord.sourceRows(lines, t + 1, t + 1).size)
        val r = PcRecord.sourceRows(lines, 0, 0).first()
        assertEquals(listOf(1.5, null, 70.0), listOf(r.temperature, r.precipitation, r.rainChance))
    }
}
