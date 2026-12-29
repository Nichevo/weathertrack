package app.weathertrack.core

import app.weathertrack.core.accuracy.ObsHour
import app.weathertrack.core.accuracy.RainReport
import app.weathertrack.core.sources.IssuedSourceHour
import app.weathertrack.core.sources.SourceHour
import app.weathertrack.core.sources.DayScore
import app.weathertrack.core.sources.Sources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesTest {
    @Test fun agreementFollowsTheSpreadOfTheSources() {
        fun hour(vararg temps: Double) = temps.mapIndexed { i, v -> SourceHour("s$i", 7200, v, 0.0, 5.0, 10.0 + i, null) }
        fun blend(rows: List<SourceHour>, weights: List<Double> = rows.map { 1.0 }) = Sources.blend(
            rows, rows.mapIndexed { i, r -> app.weathertrack.core.sources.SourceWeight(r.source, weights[i], weights[i], weights[i], weights[i]) }, 3600).single()
        val close = blend(hour(15.0, 15.5, 15.2, 15.1))
        assertEquals(4, close.tempAgreement!!.level)
        assertEquals(15.0, close.tempAgreement!!.low, 1e-9)
        assertEquals(15.5, close.tempAgreement!!.high, 1e-9)
        assertEquals(4, close.rainAgreement!!.level)
        assertEquals(4, close.windAgreement!!.level)
        assertEquals(null, close.cloudAgreement) // no source gave cloud
        assertEquals(1, blend(hour(10.0, 13.0, 16.0, 19.0)).tempAgreement!!.level)
        // One odd source matters less when it has a poor record, but the range still shows it.
        val odd = hour(15.0, 15.0, 15.0, 20.0)
        assertEquals(2, blend(odd).tempAgreement!!.level)
        assertEquals(4, blend(odd, listOf(1.0, 1.0, 1.0, 0.05)).tempAgreement!!.level)
        assertEquals(20.0, blend(odd, listOf(1.0, 1.0, 1.0, 0.05)).tempAgreement!!.high, 1e-9)
        assertEquals(null, blend(hour(15.0, 15.0)).tempAgreement) // two sources say too little
    }

    @Test fun parsesMultiModelKeys() {
        val body = """{"hourly":{"time":[3600,7200],"temperature_2m_ecmwf_ifs025":[15.0,16.0],"precipitation_ecmwf_ifs025":[0.0,0.4],
            "temperature_2m_gfs_seamless":[14.0,null],"precipitation_gfs_seamless":[1.2,null],"precipitation_probability_gfs_seamless":[80,null]}}"""
        val rows = Sources.parseModels(body, Sources.MODELS.take(2))
        assertEquals(3, rows.size)
        val ec = rows.filter { it.source == "ecmwf_ifs025" }
        assertEquals(5.0, ec[0].rainChance!!, 0.01)
        assertEquals(70.0, ec[1].rainChance!!, 0.01)
        assertEquals(80.0, rows.first { it.source == "gfs_seamless" }.rainChance!!, 0.01)
    }

    @Test fun ensembleChanceIsShareOfWetMembers() {
        val body = """{"hourly":{"time":[3600],"precipitation":[0.0],"precipitation_member01":[0.3],"precipitation_member02":[0.0],"precipitation_member03":[1.0],
            "temperature_2m":[10.0],"temperature_2m_member01":[12.0]}}"""
        val h = Sources.parseEnsemble(body, Sources.ENSEMBLES[0]).single()
        assertEquals("ens_ecmwf_ifs025", h.source)
        assertEquals(50.0, h.rainChance!!, 0.01)
        assertEquals(11.0, h.temperature!!, 0.01)
    }

    @Test fun parsesMetno() {
        val body = """{"properties":{"timeseries":[{"time":"2026-11-22T05:00:00Z","data":{"instant":{"details":{"air_temperature":18.5}},
            "next_1_hours":{"details":{"precipitation_amount":0.6}}}},{"time":"2026-11-30T00:00:00Z","data":{"instant":{"details":{"air_temperature":10}}}}]}}"""
        val h = Sources.parseMetno(body).single()
        assertEquals(java.time.OffsetDateTime.parse("2026-11-22T06:00:00Z").toEpochSecond(), h.time)
        assertEquals(90.0, h.rainChance!!, 0.01)
        // 18.5° was measured at 05:00, so the 06:00 row has no temperature of its own.
        assertEquals(null, h.temperature)
    }

    @Test fun metnoTemperatureStaysAtItsOwnTime() {
        val body = """{"properties":{"timeseries":[
            {"time":"2026-11-22T05:00:00Z","data":{"instant":{"details":{"air_temperature":12}},"next_1_hours":{"details":{"precipitation_amount":0}}}},
            {"time":"2026-11-22T06:00:00Z","data":{"instant":{"details":{"air_temperature":15}},"next_1_hours":{"details":{"precipitation_amount":0}}}}]}}"""
        val h = Sources.parseMetno(body).first { it.time == java.time.OffsetDateTime.parse("2026-11-22T06:00:00Z").toEpochSecond() }
        assertEquals(15.0, h.temperature!!, 0.01)
    }

    @Test fun rainWeightsWaitForRainAndCountWetHoursFairly() {
        val hours = (1L..200L).map { it * 3600 }
        // Almost all dry: only 4 wet hours.
        val wetSet = setOf(50L, 51L, 120L, 121L).map { it * 3600 }.toSet()
        val obs = hours.map { ObsHour(it, 15.0, null, if (it in wetSet) 1.0 else 0.0, null) }
        // "never" always says dry: right on 196 hours, but misses every rain.
        val never = hours.map { IssuedSourceHour("never", it - 6 * 3600, it, 15.0, 0.0, 5.0) }
        // "catches" sees the rain coming, with a few false alarms.
        val catches = hours.map { IssuedSourceHour("catches", it - 6 * 3600, it, 18.0,
            if (it in wetSet || it % (15 * 3600) == 0L) 1.0 else 0.0, if (it in wetSet || it % (15 * 3600) == 0L) 80.0 else 5.0) }
        val scores = Sources.scores(never + catches, obs).associateBy { it.source }
        // Plain Brier favours the dry source; the wet/dry balanced error favours the one that catches rain.
        assertTrue(scores.getValue("never").brier!! < scores.getValue("catches").brier!!)
        assertTrue(scores.getValue("catches").rainError!! < scores.getValue("never").rainError!!)
        assertEquals(4, scores.getValue("catches").wetHours)
        val w = Sources.weights(listOf("never", "catches"), scores.values.toList()).associateBy { it.source }
        // Temperature has 200 hours behind it, so it moves well away from equal...
        assertTrue(w.getValue("never").temp > 0.8)
        // ...but rain, with only 4 wet hours, stays much closer to equal while still leaning the right way.
        assertTrue(w.getValue("catches").rain > 0.5)
        assertTrue(w.getValue("catches").rain < 0.8)
    }

    @Test fun pastHoursAndDaily() {
        val zone = java.time.ZoneOffset.UTC
        val t = java.time.OffsetDateTime.parse("2026-11-22T10:00:00Z").toEpochSecond()
        val obs = listOf(ObsHour(t, 15.0, null, 0.0, null), ObsHour(t + 3600, 16.0, null, 1.0, null))
        val issued = listOf(
            IssuedSourceHour("a", t - 6 * 3600, t, 17.0, 0.0, 5.0),
            IssuedSourceHour("a", t - 2 * 3600, t, 16.0, 0.0, 5.0), // later forecast wins
            IssuedSourceHour("a", t - 600, t, 99.0, 0.0, 5.0), // under an hour ahead: ignored
            IssuedSourceHour("a", t - 2 * 3600, t + 3600, 16.0, 0.0, 5.0),
            IssuedSourceHour("b", t - 2 * 3600, t, 15.0, 2.0, 90.0),
            IssuedSourceHour("b", t - 2 * 3600, t + 7200, 15.0, 2.0, 90.0), // no actual yet
        )
        val past = Sources.pastHours(issued, obs)
        assertEquals(listOf(t + 3600, t), past.map { it.time })
        assertEquals(16.0, past.last().forecasts.getValue("a").temperature!!, 0.01)
        val days = Sources.daily(past, zone).associateBy { it.source }
        assertEquals(2, days.getValue("a").hours)
        assertEquals(0.5, days.getValue("a").tempMae!!, 0.01) // misses of 1 and 0
        assertEquals(0.5, days.getValue("a").wetDryRight!!, 0.01) // dry right, missed the wet hour
        assertEquals(0.0, days.getValue("b").wetDryRight!!, 0.01)
        assertEquals(0.5, days.getValue("a").tempBias!!, 0.01) // ran warm by 1, then spot on

        // Two days in the same week add up; a day in the next week stays apart.
        val d = java.time.LocalDate.parse("2026-11-17") // a Tuesday
        val one = DayScore(d, "a", 10, 10.0, 5.0, 10, 8, 10)
        val week = Sources.weekly(listOf(one, one.copy(date = d.plusDays(1)), one.copy(date = d.plusDays(6))))
        assertEquals(2, week.size)
        assertEquals(java.time.LocalDate.parse("2026-11-23"), week[0].date)
        assertEquals(java.time.LocalDate.parse("2026-11-16"), week[1].date)
        assertEquals(20, week[1].hours)
        assertEquals(0.8, week[1].wetDryRight!!, 0.001)
    }

    @Test fun scoresWeightsAndBlend() {
        val hours = (1L..100L).map { it * 3600 }
        val obs = hours.map { ObsHour(it, 15.0, null, if (it % 7200 == 0L) 1.0 else 0.0, null) }
        val good = hours.map { IssuedSourceHour("good", it - 6 * 3600, it, 15.2, if (it % 7200 == 0L) 1.0 else 0.0, if (it % 7200 == 0L) 90.0 else 5.0) }
        val bad = hours.map { IssuedSourceHour("bad", it - 6 * 3600, it, 18.0, 1.0, 90.0) }
        val reports = listOf(RainReport(hours[10] - 1800, false, null, null))
        val scores = Sources.scores(good + bad, obs, reports)
        assertEquals("good", scores.first().source)
        assertTrue(scores.first().brier!! < scores.last().brier!!)
        assertEquals(1, scores.first { it.source == "good" }.reportsTotal)
        val w = Sources.weights(listOf("good", "bad"), scores).associateBy { it.source }
        assertTrue(w.getValue("good").rain > 0.7)
        assertTrue(w.getValue("good").temp > w.getValue("bad").temp)
        // No record yet: equal weights.
        val eq = Sources.weights(listOf("a", "b"), emptyList())
        assertEquals(0.5, eq[0].rain, 1e-9)
        val blend = Sources.blend(listOf(SourceHour("good", 3600 * 200, 10.0, 0.0, 10.0), SourceHour("bad", 3600 * 200, 20.0, 2.0, 90.0)),
            Sources.weights(listOf("good", "bad"), scores), 3600 * 199).single()
        assertTrue(blend.rainChance!! < 40)
        assertEquals(10.0, blend.chanceLow!!, 0.01)
        assertEquals(90.0, blend.chanceHigh!!, 0.01)
    }

    @Test fun reportedLevelRewardsTheRightAmount() {
        val hours = (1L..10L).map { it * 3600 }
        val obs = hours.map { ObsHour(it, 15.0, null, 0.0, null) }
        // Both say rain is certain; "drizzle" forecasts 0.3 mm in the hour, "downpour" 8 mm.
        val drizzle = hours.map { IssuedSourceHour("drizzle", it - 6 * 3600, it, 15.0, 0.3, 90.0) }
        val downpour = hours.map { IssuedSourceHour("downpour", it - 6 * 3600, it, 15.0, 8.0, 90.0) }
        val reports = listOf(
            RainReport.of(hours[3] - 1800, app.weathertrack.core.accuracy.RainLevel.SPITTING, null, null),
            RainReport.of(hours[5] - 1800, app.weathertrack.core.accuracy.RainLevel.SPITTING, null, null),
        )
        val scores = Sources.scores(drizzle + downpour, obs, reports).associateBy { it.source }
        assertEquals(2, scores.getValue("drizzle").levelRight)
        assertEquals(0, scores.getValue("downpour").levelRight)
        assertEquals(2, scores.getValue("downpour").levelTotal)
        assertEquals(2, scores.getValue("downpour").reportsRight) // wet / dry alone can't tell them apart
        assertTrue(scores.getValue("drizzle").brierWet!! < scores.getValue("downpour").brierWet!!)
    }

    @Test fun oldWetReportsHaveNoLevel() {
        val hours = (1L..4L).map { it * 3600 }
        val obs = hours.map { ObsHour(it, 15.0, null, 0.0, null) }
        val src = hours.map { IssuedSourceHour("a", it - 6 * 3600, it, 15.0, 8.0, 90.0) }
        val s = Sources.scores(src, obs, listOf(RainReport(hours[1] - 1800, true, null, null))).single()
        assertEquals(0, s.levelTotal)
        assertEquals(1, s.reportsTotal)
    }
}

class LowErrorsTest {
    @Test fun lowErrorIsActualMinusForecast() {
        val zone = java.time.ZoneId.of("UTC")
        val d = java.time.LocalDate.of(2026, 10, 1)
        val start = d.atStartOfDay(zone).toEpochSecond()
        val runs = (0 until 24).map { app.weathertrack.core.accuracy.RunHour(start + it * 3600L, 1, 10.0 + it % 5, 0.0) }
        val obs = (0 until 24).map { ObsHour(start + it * 3600L, 8.0 + it % 5, null, 0.0, null) }
        val e = app.weathertrack.core.accuracy.ForecastCheck.lowErrors(runs, obs, zone, d, leads = listOf(1)).single()
        assertEquals(-2.0, e.bias, 1e-9)
    }

}
