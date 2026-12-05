package app.weathertrack.core

import app.weathertrack.core.accuracy.ObsHour
import app.weathertrack.core.accuracy.RainLevel
import app.weathertrack.core.jacket.Verdict
import app.weathertrack.core.kit.KitAdvisor
import app.weathertrack.core.kit.KitItem
import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.outdoor.Garden
import app.weathertrack.core.outdoor.GardenDay
import app.weathertrack.core.outdoor.GardenStatus
import app.weathertrack.core.outdoor.Shelter
import app.weathertrack.core.sources.Area
import app.weathertrack.core.sources.BlendScore
import app.weathertrack.core.sources.Health
import app.weathertrack.core.sources.IssuedSourceHour
import app.weathertrack.core.sources.Sources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class KitGardenBlendTest {
    private val start = 1_800_000_000L - (1_800_000_000L % 3600)
    private fun hour(i: Int, prob: Double = 0.0, rain: Double = 0.0, gust: Double = 15.0, wind: Double = 8.0, feels: Double = 20.0, uv: Double = 1.0, day: Boolean = true) =
        HourPoint(start + i * 3600L, feels, feels, prob, rain, 1, wind, gust, 180.0, uv, 20.0, 60.0, day)

    private fun kit(hours: List<HourPoint>) = KitAdvisor.evaluate(hours, start, start + 3 * 3600)

    @Test fun calmMildDayNeedsNothing() {
        val k = kit((0..5).map { hour(it) })
        assertEquals(Verdict.NO, k.verdict)
        assertEquals("Nothing extra needed", k.headline)
        assertTrue(k.take.isEmpty())
    }

    @Test fun rainInLightWindAllowsUmbrella() {
        val k = kit((0..5).map { hour(it, prob = 80.0, rain = 1.0, gust = 20.0) })
        assertEquals(Verdict.YES, k.call(KitItem.UMBRELLA).level)
        assertEquals(Verdict.YES, k.call(KitItem.RAIN_JACKET).level)
        assertEquals("Rain jacket or umbrella", k.headline)
        assertEquals("Umbrella/jacket", k.shortLabel)
    }

    @Test fun rainInStrongGustsRulesOutUmbrella() {
        val k = kit((0..5).map { hour(it, prob = 80.0, rain = 1.0, gust = 50.0, wind = 30.0, feels = 13.0) })
        val u = k.call(KitItem.UMBRELLA)
        assertTrue(u.blocked)
        assertEquals("Too windy", u.short)
        assertEquals("Rain jacket, not umbrella", k.headline)
        assertEquals("Rain jacket", k.shortLabel)
        // The rain jacket keeps the wind out, so no separate windbreaker.
        assertEquals(Verdict.NO, k.call(KitItem.WINDBREAKER).level)
        assertFalse(k.take.any { it.item == KitItem.UMBRELLA })
    }

    @Test fun coolDryWindMeansWindbreaker() {
        val k = kit((0..5).map { hour(it, gust = 40.0, wind = 28.0, feels = 15.0) })
        assertEquals(Verdict.YES, k.call(KitItem.WINDBREAKER).level)
        assertEquals(Verdict.NO, k.call(KitItem.WARM_JACKET).level)
        assertEquals("Take a windbreaker", k.headline)
    }

    @Test fun warmWindIsJustABreeze() {
        val k = kit((0..5).map { hour(it, gust = 40.0, wind = 28.0, feels = 24.0) })
        assertEquals(Verdict.NO, k.call(KitItem.WINDBREAKER).level)
        assertEquals("Warm breeze", k.call(KitItem.WINDBREAKER).short)
    }

    @Test fun coldStillAirMeansWarmJacketAndHat() {
        val k = kit((0..5).map { hour(it, feels = 3.0) })
        assertEquals(Verdict.YES, k.call(KitItem.WARM_JACKET).level)
        assertEquals("Warm hat", k.call(KitItem.HAT).short)
        assertEquals("Take a warm jacket", k.headline)
    }

    @Test fun highUvMeansSunblockAndHat() {
        val k = kit((0..5).map { hour(it, uv = if (it == 2) 9.0 else 4.0, feels = 26.0) })
        assertEquals(Verdict.YES, k.call(KitItem.SUNBLOCK).level)
        assertEquals(Verdict.YES, k.call(KitItem.HAT).level)
        assertEquals(start + 2 * 3600, k.uvPeakAt)
        assertEquals(start, k.uvFrom)
        assertEquals("Sunblock", k.headline)
    }

    @Test fun nightUvIgnored() {
        val k = kit((0..5).map { hour(it, uv = 7.0, day = false) })
        assertEquals(Verdict.NO, k.call(KitItem.SUNBLOCK).level)
    }

    private val today = LocalDate.of(2026, 1, 20)
    private fun gd(offset: Long, rain: Double, et: Double = 5.0, chance: Double? = null) = GardenDay(today.plusDays(offset), rain, et, chance)

    @Test fun longDrySpellSaysWater() {
        val days = (-20L..-12L).map { gd(it, 15.0) } + (-11L..6L).map { gd(it, 0.0) }
        val o = Garden.outlook(days, today, Shelter.OPEN)!!
        assertTrue(o.status >= GardenStatus.DRY)
        assertTrue(o.waterNow)
        assertEquals(12, o.daysSinceRain)
        assertNull(o.nextRainDate)
    }

    @Test fun wetWeekIsFineAndRainDueHoldsOffWatering() {
        val wet = (-14L..-1L).map { gd(it, 8.0, et = 3.0) }
        assertTrue(Garden.outlook(wet + (0L..6L).map { gd(it, 0.0) }, today)!!.status <= GardenStatus.FINE)
        val dryThenRain = (-14L..-1L).map { gd(it, 0.0) } + listOf(gd(0, 0.0), gd(1, 25.0, chance = 90.0)) + (2L..6L).map { gd(it, 0.0) }
        val o = Garden.outlook(dryThenRain, today, Shelter.OPEN)!!
        assertEquals(today.plusDays(1), o.nextRainDate)
        assertTrue(o.nextRainEnough)
        assertFalse(o.waterNow)
    }

    @Test fun reportedRainCountsWhenModelMissedIt() {
        val days = (-14L..6L).map { gd(it, 0.0, et = 1.0) }
        val without = Garden.outlook(days, today, Shelter.OPEN)!!
        val with = Garden.outlook(days, today, Shelter.OPEN, reports = mapOf(today.minusDays(2) to RainLevel.HEAVY))!!
        assertTrue(with.fill > without.fill)
        assertEquals(2, with.daysSinceRain)
    }

    @Test fun shelterSlowsBothWays() {
        val days = (-14L..6L).map { gd(it, 0.0) }
        assertTrue(Garden.outlook(days, today, Shelter.SHELTERED)!!.pastLossMm < Garden.outlook(days, today, Shelter.OPEN)!!.pastLossMm)
        assertNull(Garden.outlook((-3L..6L).map { gd(it, 0.0) }, today))
    }

    @Test fun blendIsScoredWithoutHindsight() {
        val zone = ZoneId.of("UTC")
        val d0 = LocalDate.of(2026, 1, 1)
        val t0 = d0.atStartOfDay(zone).toEpochSecond()
        val hours = (0 until 24 * 6).map { t0 + it * 3600L }
        val obs = hours.map { ObsHour(it, 15.0, null, 0.0, null, windSpeed = 10.0, cloudCover = 50.0) }
        // "good" is always right, "bad" always 4° warm; main sits between.
        val issued = hours.flatMap { t ->
            listOf(
                IssuedSourceHour("good", t - 6 * 3600, t, 15.0, 0.0, 5.0, 10.0, 50.0),
                IssuedSourceHour("bad", t - 6 * 3600, t, 19.0, 0.0, 5.0, 14.0, 70.0),
                IssuedSourceHour(Sources.MAIN.id, t - 6 * 3600, t, 16.0, 0.0, 5.0, 11.0, 55.0),
            )
        }
        val blend = BlendScore.issued(issued, obs, emptyList(), zone, d0, d0.plusDays(5))
        assertEquals(hours.size, blend.size)
        // Day one has no record yet, so equal weights; by day six the good source dominates.
        val first = blend.first { it.time == t0 + 12 * 3600 }.temperature!!
        val last = blend.first { it.time == t0 + (24 * 5 + 12) * 3600L }.temperature!!
        assertEquals(50.0 / 3, first, 0.01)
        assertTrue(last < first)
        val scores = Sources.scores(issued + blend, obs)
        val ov = BlendScore.overview(scores)
        assertEquals(4, ov.size)
        val temp = ov.first { it.area == Area.TEMP }
        assertNotNull(temp.blend)
        assertEquals("good", temp.bestSource)
        assertTrue(temp.health != Health.TOO_EARLY)
    }

    @Test fun overviewHealthRules() {
        fun sc(src: String, t: Double) = app.weathertrack.core.sources.SourceScore(src, 100, t, 0.9, 0.05, tempHours = 100, rainHours = 100)
        fun health(b: Double) = BlendScore.overview(listOf(sc(BlendScore.KEY, b), sc("x", 1.0), sc(Sources.MAIN.id, 1.5))).first { it.area == Area.TEMP }.health
        assertEquals(Health.GOOD, health(1.0))
        assertEquals(Health.MIXED, health(1.3))
        assertEquals(Health.POOR, health(2.0))
        assertEquals(Health.TOO_EARLY, BlendScore.overview(listOf(sc(BlendScore.KEY, 1.0).copy(tempHours = 5))).first { it.area == Area.TEMP }.health)
    }

    @Test fun parsesGardenDaily() {
        val body = """{"daily":{"time":["2026-01-01","2026-01-02"],"precipitation_sum":[1.5,null],"precipitation_probability_max":[null,40],"et0_fao_evapotranspiration":[4.2,5.0]}}"""
        val days = app.weathertrack.core.openmeteo.OpenMeteoParser.parseGardenDaily(body)
        assertEquals(2, days.size)
        assertEquals(1.5, days[0].rainMm!!, 0.0)
        assertNull(days[1].rainMm)
        assertEquals(40.0, days[1].rainChance!!, 0.0)
        assertTrue(app.weathertrack.core.openmeteo.OpenMeteoUrls.gardenDaily(-36.8, 174.7).contains("past_days=30"))
    }

    @Test fun uvDayCurveTrimsTheNight() {
        val zone = ZoneId.of("UTC")
        val d = LocalDate.of(2026, 1, 20)
        val t0 = d.atStartOfDay(zone).toEpochSecond()
        val hours = (0..23).map { h -> hour(0).copy(time = t0 + h * 3600L, uvIndex = if (h in 7..18) (6 - kotlin.math.abs(h - 13)).coerceAtLeast(1).toDouble() else 0.0) }
        val c = app.weathertrack.core.outdoor.UvBurn.dayCurve(hours, d, zone)
        assertEquals(t0 + 6 * 3600, c.first().first)
        assertEquals(t0 + 19 * 3600, c.last().first)
        assertEquals(6.0, c.maxOf { it.second }, 0.0)
        assertTrue(app.weathertrack.core.outdoor.UvBurn.dayCurve(hours.map { it.copy(uvIndex = 0.0) }, d, zone).isEmpty())
    }

    @Test fun dayGraphSummary() {
        val hours = (0..30).map { i -> hour(i, prob = if (i in 7..9) 70.0 else 5.0, rain = if (i in 7..9) 1.0 else 0.0, feels = 12.0 + (if (i == 8) 9 else i % 5)) }
        val w = app.weathertrack.core.today.DayGraph.window(hours, start + 1800)
        assertEquals(25, w.size) // the current hour plus 24 more (the last one partly)
        val s = app.weathertrack.core.today.DayGraph.summary(w)
        assertEquals(start + 7 * 3600, s.rainFrom)
        assertEquals(start + 10 * 3600, s.rainTo)
        assertEquals(3.0, s.rainMm, 0.001)
        assertEquals(start + 8 * 3600, s.warmestAt)
        assertNull(app.weathertrack.core.today.DayGraph.summary(w.map { it.copy(precipitationProbability = 0.0, precipitation = 0.0) }).rainFrom)
    }
}
