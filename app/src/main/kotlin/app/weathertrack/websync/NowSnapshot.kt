package app.weathertrack.websync

import app.weathertrack.AppContainer
import app.weathertrack.core.accuracy.Feedback
import app.weathertrack.core.accuracy.RainAdjust
import app.weathertrack.core.accuracy.RainLevel
import app.weathertrack.core.alerts.TriggerCalculator
import app.weathertrack.core.climate.ClimateDay
import app.weathertrack.core.comfort.AirPoint
import app.weathertrack.core.comfort.ComfortMap
import app.weathertrack.core.comfort.ComfortZone
import app.weathertrack.core.comfort.Feeling
import app.weathertrack.core.jacket.JacketCalculator
import app.weathertrack.core.kit.Kit
import app.weathertrack.core.kit.KitAdvisor
import app.weathertrack.core.model.WeatherCodes
import app.weathertrack.core.outdoor.Garden
import app.weathertrack.core.outdoor.Shelter
import app.weathertrack.core.pc.PcRecord
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.learn.You
import app.weathertrack.core.sources.Sources
import app.weathertrack.core.today.HistoryNote
import app.weathertrack.core.today.DayHumidity
import app.weathertrack.core.today.TodayExtras
import app.weathertrack.core.util.runCatchingCancellable
import app.weathertrack.core.walk.WalkPlanner
import app.weathertrack.data.db.PlaceEntity
import app.weathertrack.data.highBands
import app.weathertrack.data.trustRecord
import app.weathertrack.ui.Format
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.LocalDate
import kotlin.math.round

/**
 * now.json for the web page: what Today shows, for every saved place, worked out the same way the
 * app does (kit, walks, alerts, garden, how sure, the blend). Times are epoch seconds; fetchedAt and
 * generatedAt are epoch milliseconds. Only stored data is used, apart from the garden, spread and
 * warnings, which the app caches and refreshes at most every few hours.
 */
object NowSnapshot {
    suspend fun build(c: AppContainer): String {
        val now = System.currentTimeMillis() / 1000
        val cfg = c.settings.current
        val selected = c.places.selected()?.id
        val places = c.places.all()
        // Your Chilly and Too warm taps everywhere, and the comfort zone they set, as Today shows them.
        val taps = runCatchingCancellable {
            c.forecastCheck.allFeelings(now - 365 * 86400L).filter { it.kind == Feeling.Kind.CHILLY || it.kind == Feeling.Kind.WARM }
        }.getOrDefault(emptyList())
        val comfortZone = if (cfg.learnComfort) ComfortMap.zone(taps, now) else ComfortMap.STANDARD
        val placeJson = places.mapNotNull { p -> runCatchingCancellable { place(c, p, now, taps, comfortZone) }.getOrNull() }
        return buildJsonObject {
            put("version", 1)
            put("generatedAt", System.currentTimeMillis())
            put("selectedPlaceId", selected ?: -1L)
            putJsonObject("settings") {
                putJsonArray("walkWindows") {
                    cfg.walkWindows.forEach { w -> addJsonObject { put("name", w.name); put("start", w.start.toString()); put("end", w.end.toString()) } }
                }
                put("hotFeelsLike", cfg.hotFeelsLike); put("coldFeelsLike", cfg.coldFeelsLike); put("petHotFeelsLike", cfg.petHotFeelsLike)
                put("heatingBase", cfg.heatingBase); put("coolingBase", cfg.coolingBase)
            }
            putJsonArray("places") { placeJson.forEach { add(it) } }
            // The scales behind the explainers: the same for every place.
            put("scales", TodayExtras.scales())
            putJsonObject("sourceLabels") {
                (Sources.ALL.map { Sources.key(it) } + app.weathertrack.core.sources.BlendScore.KEY).forEach { put(it, Sources.label(it)) }
            }
        }.toString()
    }

    /** Stored history near today's date, per place. It only changes when the day does, and reading it all is slow. */
    private val nearToday = java.util.concurrent.ConcurrentHashMap<Long, Pair<LocalDate, List<ClimateDay>>>()

    private suspend fun historyNear(c: AppContainer, placeId: Long, today: LocalDate): List<ClimateDay> {
        nearToday[placeId]?.takeIf { it.first == today }?.let { return it.second }
        val near = c.climate.days(placeId).filter { d ->
            val gap = kotlin.math.abs(d.date.dayOfYear - today.dayOfYear)
            minOf(gap, 366 - gap) <= 12
        }
        nearToday[placeId] = today to near
        return near
    }

    private suspend fun place(c: AppContainer, p: PlaceEntity, now: Long, taps: List<Feeling>, comfortZone: ComfortZone): JsonObject {
        val cfg = c.settings.current
        val stored = c.weather.cachedForecast(p)
        val f = stored?.forecast
        val zone = Format.zone(p.timezone ?: f?.timezone)
        val today = LocalDate.now(zone)
        // Everything that reads the database or the network first; the JSON builders below can't suspend.
        val trust = if (f == null) null else runCatchingCancellable { c.forecastCheck.trustRecord(p, cfg.jacketThresholds, cfg.morningTime.hour) }.getOrNull()
        val band0 = if (f == null) null else runCatchingCancellable { c.forecastCheck.highBands(p)[0] }.getOrNull()
        // A place the PC records is only fetched every 6 hours here, and these go with it.
        val maxAge = if (p.id != c.places.selected()?.id && c.pc.covers(p)) PcRecord.OTHERS_EVERY_MS else null
        val spread = if (f == null) null else runCatchingCancellable { c.extras.spread(p, "background", maxAge) }.getOrNull()
        val warnings = if (f == null) null else runCatchingCancellable { c.extras.warnings(p, "background") }.getOrNull()
        val garden = if (f == null) null else runCatchingCancellable {
            val days = c.extras.garden(p, "background", maxAge)
            val reports = c.forecastCheck.reports(p.id, now - 31 * 86400L).filter { it.raining }
                .groupBy { Instant.ofEpochSecond(it.time).atZone(zone).toLocalDate() }
                .mapNotNull { (d, rs) -> rs.map { it.effectiveLevel ?: RainLevel.RAIN }.maxOrNull()?.let { d to it } }
                .toMap()
            Garden.outlook(days, today, Shelter.of(cfg.gardenShelter), reports)
        }.getOrNull()
        // For the explainers and the comfort map: the last day's air, and how today compares with other years.
        val pastAir: List<AirPoint> = if (f == null) emptyList() else runCatchingCancellable { c.forecastCheck.pastAir(p.id, now - 25 * 3600L, now) }.getOrDefault(emptyList())
        val notes: Map<Measure, HistoryNote> = if (f == null) emptyMap() else runCatchingCancellable {
            TodayExtras.historyNotes(historyNear(c, p.id, today), pastAir, f, zone, today)
        }.getOrDefault(emptyMap())
        val withSources = f != null && c.places.savesSources(p.id)
        val sourceView = if (!withSources) null else runCatchingCancellable {
            val from = now - 60 * 86400L
            c.sources.view(p.id, zone, c.forecastCheck.observed(p.id, from), c.forecastCheck.reports(p.id, from))
        }.getOrNull()
        val changes = if (!withSources) null else runCatchingCancellable { c.sources.changes(p.id, zone) }.getOrNull()
        return buildJsonObject {
            put("id", p.id); put("name", p.name); put("region", p.region ?: ""); put("country", p.country ?: "")
            put("lat", p.latitude); put("lon", p.longitude); put("timezone", zone.id); put("isDevice", p.isDeviceLocation)
            put("sortOrder", p.sortOrder)
            // For the Windows app, which records every place but the selected one.
            put("savesSources", c.places.savesSources(p.id))
            if (f == null) return@buildJsonObject
            stored?.fetchedAtMs?.let { put("fetchedAt", it) }
            f.current?.let { cur ->
                putJsonObject("current") {
                    put("t", cur.time); num("temp", cur.temperature); num("feels", cur.apparentTemperature); num("mm", cur.precipitation)
                    cur.weatherCode?.let { put("code", it) }; put("text", WeatherCodes.describe(cur.weatherCode))
                    num("wind", cur.windSpeed); num("gust", cur.windGusts); num("dir", cur.windDirection)
                    cur.isDay?.let { put("isDay", it) }
                }
            }
            putJsonArray("hourly") {
                f.hourly.filter { it.time >= now - 24 * 3600 && it.time <= now + 48 * 3600 }.forEach { h ->
                    addJsonObject {
                        put("t", h.time); num("temp", h.temperature); num("feels", h.apparentTemperature)
                        num("chance", h.precipitationProbability); num("mm", h.precipitation); h.weatherCode?.let { put("code", it) }
                        num("wind", h.windSpeed); num("gust", h.windGusts); num("dir", h.windDirection); num("uv", h.uvIndex)
                        num("cloud", h.cloudCover); num("low", h.cloudCoverLow); num("mid", h.cloudCoverMid); num("high", h.cloudCoverHigh)
                        num("hum", h.humidity); num("dew", h.dewPoint); num("sun", h.shortwaveRadiation); h.isDay?.let { put("isDay", it) }
                    }
                }
            }
            putJsonArray("quarter") {
                f.quarterHourly.filter { it.time >= now - 900 && it.time <= now + 8 * 3600 }.forEach { q ->
                    addJsonObject { put("t", q.time); num("mm", q.precipitation) }
                }
            }
            val humidity = DayHumidity.byDate(f.hourly, zone)
            putJsonArray("daily") {
                f.daily.forEach { d ->
                    addJsonObject {
                        put("date", d.date); d.weatherCode?.let { put("code", it) }; put("text", WeatherCodes.describe(d.weatherCode))
                        num("max", d.temperatureMax); num("min", d.temperatureMin); num("mm", d.precipitationSum)
                        num("chance", d.precipitationProbabilityMax); num("gust", d.windGustsMax); num("uv", d.uvIndexMax)
                        humidity[LocalDate.parse(d.date)]?.let { num("humMin", it.min); num("humMax", it.max); num("dew", it.dewPoint) }
                        d.sunrise?.let { put("sunrise", it) }; d.sunset?.let { put("sunset", it) }
                    }
                }
            }
            val kit = KitAdvisor.evaluate(f.hourly, now, now + 3 * 3600L, f.quarterHourly, cfg.kitThresholds, cfg.skinType)
            put("kit", kitJson(kit))
            val jacket = JacketCalculator.evaluate(f.hourly, now, 3, f.quarterHourly, cfg.jacketThresholds)
            putJsonObject("rain") {
                num("maxChance", jacket.maxRainProbability); num("totalMm", jacket.totalRainMm); put("windowEnd", jacket.windowEnd)
                jacket.rainStartsAt?.let { put("startsAt", it) }; jacket.rainEndsAt?.let { put("endsAt", it) }
            }
            val walks = WalkPlanner.upcoming(f.hourly, cfg.walkWindows, zone, now, cfg.walkThresholds, count = 3)
            putJsonArray("walks") {
                walks.forEach { w ->
                    addJsonObject {
                        put("name", w.window.name); put("date", w.date.toString()); put("start", w.start); put("end", w.end)
                        put("rating", w.rating.name); w.bestHour?.let { put("bestHour", it) }
                        num("feelsMin", w.feelsMin); num("feelsMax", w.feelsMax); num("rainMax", w.rainChanceMax)
                        num("humMin", w.humidityMin); num("humMax", w.humidityMax); num("cloudLow", w.cloudLow); num("cloudMid", w.cloudMid)
                        putJsonArray("issues") {
                            w.issues.forEach { i -> addJsonObject { put("kind", i.kind.name); put("rating", i.rating.name); put("text", i.text) } }
                        }
                        val k = KitAdvisor.evaluate(f.hourly, maxOf(w.start, now), w.end, f.quarterHourly, cfg.kitThresholds, cfg.skinType)
                        put("kit", kitJson(k))
                    }
                }
            }
            val you = You(
                petLimit = cfg.petHotFeelsLike.toDouble(),
                chilly = cfg.learnedChilly.takeIf { cfg.learnComfort && !it.isNaN() }, warm = cfg.learnedWarm.takeIf { cfg.learnComfort && !it.isNaN() },
                umbrellaMaxGust = cfg.umbrellaMaxGust.toDouble(), skinType = cfg.skinType,
            )
            runCatching { TodayExtras.explain(f, walks, you, notes, now, zone) { Format.time(it, zone) } }.getOrNull()?.let { put("explain", it) }
            runCatching { TodayExtras.comfort(f, pastAir, taps, comfortZone, cfg.petHotFeelsLike.toDouble(), walks, now, zone) { Format.time(it, zone) } }
                .getOrNull()?.let { put("comfort", it) }
            putJsonArray("alerts") {
                TriggerCalculator.evaluate(f.hourly, f.quarterHourly, now, cfg.triggerThresholds) { t -> Format.time(t, zone) }.forEach { t ->
                    addJsonObject { put("kind", t.kind.name); put("at", t.at); num("value", t.value); put("text", t.text) }
                }
            }
            // How sure: the rain chance against how often it rained here when forecasts said the same.
            trust?.let { tr ->
                putJsonObject("sure") {
                    val chance = jacket.maxRainProbability
                    num("chance", chance)
                    Feedback.calibrated(tr.reliability, chance)?.let { (share, hours) -> num("happened", share * 100); put("hours", hours) }
                    num("adjusted", RainAdjust.adjusted(chance, tr.reliability))
                    put("jacketRight", tr.jacket.right); put("jacketDecided", tr.jacket.decided)
                    put("reports", tr.reports.reports); put("reportsRight", tr.reports.forecastRight); put("reportsJudged", tr.reports.forecastJudged)
                    putJsonArray("reliability") {
                        tr.reliability.forEach { r ->
                            addJsonObject { put("label", r.label); num("forecast", r.forecastMean); num("observed", r.observedShare?.times(100)); put("hours", r.hours) }
                        }
                    }
                    band0?.let { b ->
                        val high = f.daily.firstOrNull { it.date == today.toString() }?.temperatureMax
                        if (high != null && b.days >= app.weathertrack.core.accuracy.Band.MIN_BAND_DAYS) {
                            num("high", high); num("highLow", high + b.low); num("highHigh", high + b.high); put("highDays", b.days)
                        }
                    }
                }
            }
            spread?.takeIf { it.isNotEmpty() }?.let { sp ->
                putJsonArray("spread") {
                    sp.take(3).forEach { d ->
                        addJsonObject {
                            put("date", d.date); put("models", d.models); num("highMin", d.highMin); num("highMax", d.highMax)
                            num("rainMin", d.rainMin); num("rainMax", d.rainMax); put("disagree", d.highsDisagree || d.rainDisagrees)
                        }
                    }
                }
            }
            warnings?.let { ws ->
                putJsonArray("warnings") {
                    ws.forEach { w ->
                        addJsonObject {
                            put("event", w.event); put("headline", w.headline); put("severity", w.severity); put("colour", w.colour ?: "")
                            w.onset?.let { put("onset", it) }; w.expires?.let { put("expires", it) }; put("area", w.areaDesc)
                        }
                    }
                }
            }
            garden?.let { g ->
                putJsonObject("garden") {
                    put("status", g.status.name); put("label", g.status.label); put("summary", g.summary); num("fill", g.fill)
                    g.daysSinceRain?.let { put("daysSinceRain", it) }; g.lastRainDate?.let { put("lastRainDate", it.toString()) }
                    num("lastRainMm", g.lastRainMm); num("pastRainMm", g.pastRainMm); num("pastLossMm", g.pastLossMm); put("pastDays", g.pastDays)
                    g.nextRainDate?.let { put("nextRainDate", it.toString()) }; num("nextRainMm", g.nextRainMm); num("nextRainChance", g.nextRainChance)
                    put("nextRainEnough", g.nextRainEnough); put("waterNow", g.waterNow); num("fillIn3Days", g.fillIn3Days)
                }
            }
            if (withSources) {
                sourceView?.let { v ->
                    putJsonObject("sources") {
                        putJsonArray("weights") {
                            v.weights.forEach { w ->
                                addJsonObject {
                                    put("source", w.source); put("label", Sources.label(w.source))
                                    num("temp", w.temp); num("rain", w.rain); num("wind", w.wind); num("cloud", w.cloud)
                                }
                            }
                        }
                        putJsonArray("scores") {
                            v.scores.forEach { s ->
                                addJsonObject {
                                    put("source", s.source); put("label", Sources.label(s.source)); put("hours", s.hours)
                                    num("tempMae", s.tempMae); num("wetDryRight", s.wetDryRight); num("brier", s.brier)
                                }
                            }
                        }
                        putJsonArray("overview") {
                            v.overview.forEach { a ->
                                addJsonObject {
                                    put("area", a.area.label); put("health", a.health.label); num("blend", a.blend); num("best", a.best)
                                    put("bestSource", a.bestSource?.let { Sources.label(it) } ?: ""); num("main", a.main); put("hours", a.hours)
                                }
                            }
                        }
                        put("overviewDays", v.overviewDays)
                        putJsonArray("blend") {
                            v.blend.filter { it.time > now - 3600 && it.time <= now + 48 * 3600 }.forEach { b ->
                                addJsonObject {
                                    put("t", b.time); num("temp", b.temperature); num("chance", b.rainChance); num("chanceLow", b.chanceLow)
                                    num("chanceHigh", b.chanceHigh); put("n", b.sources); num("wind", b.windSpeed); num("cloud", b.cloudCover)
                                    // Lowest, highest and how closely they agree (1 to 4). Rain is for the hour ending at t.
                                    putJsonObject("agree") {
                                        listOf("temp" to b.tempAgreement, "rain" to b.rainAgreement, "wind" to b.windAgreement, "cloud" to b.cloudAgreement)
                                            .forEach { (key, a) ->
                                                if (a != null) putJsonArray(key) {
                                                    add(kotlinx.serialization.json.JsonPrimitive(round(a.low * 10) / 10))
                                                    add(kotlinx.serialization.json.JsonPrimitive(round(a.high * 10) / 10))
                                                    add(kotlinx.serialization.json.JsonPrimitive(a.level))
                                                }
                                            }
                                    }
                                }
                            }
                        }
                    }
                }
                changes?.let { ch ->
                    putJsonArray("changes") { ch.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.text(zone))) } }
                }
            }
        }
    }

    private fun kitJson(k: Kit): JsonObject = buildJsonObject {
        put("headline", k.headline); put("short", k.shortLabel); put("verdict", k.verdict.name); put("start", k.start); put("end", k.end)
        num("maxGust", k.maxGustKmh); num("minFeels", k.minFeelsLike); num("maxUv", k.maxUv)
        k.uvPeakAt?.let { put("uvPeakAt", it) }; k.uvFrom?.let { put("uvFrom", it) }; k.uvTo?.let { put("uvTo", it) }
        putJsonArray("calls") {
            k.calls.forEach { c ->
                addJsonObject {
                    put("item", c.item.name); put("label", c.item.label); put("icon", c.item.icon); put("level", c.level.name)
                    put("short", c.short); put("why", c.why); put("blocked", c.blocked)
                }
            }
        }
    }

    /** Puts a number rounded to 2 places, leaving out missing and not-a-number values (JSON has no NaN). */
    private fun JsonObjectBuilder.num(key: String, v: Double?) {
        if (v == null || v.isNaN() || v.isInfinite()) return
        put(key, round(v * 100) / 100)
    }
}
