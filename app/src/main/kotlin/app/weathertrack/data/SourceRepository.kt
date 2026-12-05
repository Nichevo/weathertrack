package app.weathertrack.data

import android.util.Log
import app.weathertrack.core.accuracy.ObsHour
import app.weathertrack.core.accuracy.RainReport
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.sources.BlendHour
import app.weathertrack.core.sources.BlendScore
import app.weathertrack.core.sources.DayScore
import app.weathertrack.core.sources.Drift
import app.weathertrack.core.sources.ForecastChange
import app.weathertrack.core.sources.Lead
import app.weathertrack.core.sources.Settled
import app.weathertrack.core.sources.PastHour
import app.weathertrack.core.sources.IssuedSourceHour
import app.weathertrack.core.sources.SourceHour
import app.weathertrack.core.sources.SourceScore
import app.weathertrack.core.sources.SourceWeight
import app.weathertrack.core.sources.Sources
import app.weathertrack.data.db.PlaceEntity
import app.weathertrack.data.db.RawPullDao
import app.weathertrack.data.db.SourceDayDao
import app.weathertrack.data.db.SourceDayEntity
import app.weathertrack.data.db.RawPullEntity
import app.weathertrack.data.db.SourceHourDao
import app.weathertrack.data.db.SourceHourEntity
import app.weathertrack.data.net.HttpFetcher
import app.weathertrack.data.net.HttpResult
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId

/** The latest forecast from every source, how each has done here, and the accuracy-weighted blend. */
data class SourceView(
    val latest: List<SourceHour>,
    val scores: List<SourceScore>,
    val weights: List<SourceWeight>,
    val blend: List<BlendHour>,
    /** The last 7 days hour by hour: what happened and what each source said. Newest first. */
    val past: List<PastHour> = emptyList(),
    /** The last 7 days, per source and day. */
    val days: List<DayScore> = emptyList(),
    /** Earlier days summed per source and week (Monday start). */
    val weeks: List<DayScore> = emptyList(),
    /** Each source's record and blend weights by how far ahead the forecast was made. */
    val leadScores: Map<Lead, List<SourceScore>> = emptyMap(),
    val leadWeights: Map<Lead, List<SourceWeight>> = emptyMap(),
    /** How our blend did in each area over the last [OVERVIEW_DAYS] days, against the best single source and the plain forecast. */
    val overview: List<app.weathertrack.core.sources.AreaHealth> = emptyList(),
    val overviewDays: Int = 0,
)

/**
 * Pulls the same place from several forecast sources, stores every hour as issued (and the raw
 * responses), and scores each source against what happened.
 */
class SourceRepository(
    private val http: HttpFetcher, private val rawDao: RawPullDao, private val dao: SourceHourDao, private val dayDao: SourceDayDao,
) {
    private val lock = Mutex()

    /**
     * Fetches sources that are due (models hourly, MET Norway every 3 hours as its terms ask).
     * [main] is the app's own stored forecast, recorded as issued when it was fetched, not now.
     * [force] (the Refresh button) re-pulls the Open-Meteo sources if the last pull is over 10 minutes old.
     */
    suspend fun refresh(place: PlaceEntity, main: StoredForecast?, trigger: String, force: Boolean = false) = lock.withLock {
        val now = System.currentTimeMillis() / 1000
        suspend fun due(key: String, everyS: Long) = (dao.lastIssued(place.id, key) ?: 0L) < now - if (force) minOf(everyS, FORCE_MIN_S) else everyS
        val pulls = supervisorScope {
            val jobs = mutableListOf<Deferred<Pair<Long, List<SourceHour>>>>()
            if (main != null) {
                val issued = main.fetchedAtMs / 1000
                if (issued > (dao.lastIssued(place.id, Sources.MAIN.id) ?: 0L)) jobs += async {
                    issued to main.forecast.hourly.map {
                        SourceHour(Sources.MAIN.id, it.time, it.temperature, it.precipitation, it.precipitationProbability, it.windSpeed, it.cloudCover)
                    }
                }
            }
            if (due(Sources.MODELS.first().id, HOUR - 300)) jobs += async {
                now to fetch(place, "source_models", trigger, Sources.modelsUrl(place.latitude, place.longitude, Sources.MODELS),
                    fallback = Sources.modelsUrl(place.latitude, place.longitude, Sources.MODELS_SAFE, windCloud = false)) { body ->
                    Sources.parseModels(body, Sources.MODELS)
                }
            }
            Sources.ENSEMBLES.forEach { e ->
                if (due(Sources.key(e), 3 * HOUR - 300)) jobs += async {
                    now to fetch(place, "source_ensemble_${e.id}", trigger, Sources.ensembleUrl(place.latitude, place.longitude, e),
                        fallback = Sources.ensembleUrl(place.latitude, place.longitude, e, windCloud = false)) { Sources.parseEnsemble(it, e) }
                }
            }
            // MET Norway asks for no more than one pull per 3 hours here, so Refresh doesn't hurry it.
            if ((dao.lastIssued(place.id, Sources.METNO.id) ?: 0L) < now - 3 * HOUR) jobs += async {
                now to fetch(place, "source_metno", trigger, Sources.metnoUrl(place.latitude, place.longitude)) { Sources.parseMetno(it) }
            }
            // One source failing (network, parse or database) must not lose the others.
            jobs.mapNotNull { j -> runCatching { j.await() }.onFailure { Log.w("Sources", "A source failed", it) }.getOrNull() }
        }
        val rows = pulls.flatMap { (issuedAt, hours) ->
            hours.filter { it.time in (issuedAt - HOUR)..(issuedAt + KEEP_AHEAD_H * HOUR) }
                .map { SourceHourEntity(placeId = place.id, source = it.source, issuedAt = issuedAt, time = it.time,
                    temperature = it.temperature, precipitation = it.precipitation, rainChance = it.rainChance,
                    windSpeed = it.windSpeed, cloudCover = it.cloudCover) }
        }
        if (rows.isNotEmpty()) dao.insertAll(rows)
        runCatching { dao.prune(now - ALL_RUNS_DAYS * 86400, now - KEEP_DAYS * 86400) }.onFailure { Log.w("Sources", "Prune failed", it) }
    }

    private suspend fun fetch(
        place: PlaceEntity, endpoint: String, trigger: String, url: String, fallback: String? = null,
        parse: (String) -> List<SourceHour>,
    ): List<SourceHour> {
        var r = runCatching { http.get(url) }.getOrNull() ?: return emptyList()
        rawDao.insert(raw(place, endpoint, r, trigger))
        if (r.status == 400 && fallback != null) {
            // A model this API doesn't know (any more): keep the core three.
            r = runCatching { http.get(fallback) }.getOrNull() ?: return emptyList()
            rawDao.insert(raw(place, endpoint, r, trigger))
        }
        if (r.status != 200) { Log.w("Sources", "$endpoint HTTP ${r.status}"); return emptyList() }
        return runCatching { parse(r.body) }.onFailure { Log.w("Sources", "$endpoint parse failed", it) }.getOrDefault(emptyList())
    }

    private fun raw(place: PlaceEntity, endpoint: String, r: HttpResult, trigger: String) = RawPullEntity(
        source = if (endpoint == "source_metno") "metno" else WeatherRepository.SOURCE, endpoint = endpoint, placeId = place.id,
        latitude = place.latitude, longitude = place.longitude, url = r.url,
        fetchedAt = r.fetchedAtMs, httpStatus = r.status, durationMs = r.durationMs, trigger = trigger, body = r.body,
    )

    /** Latest issued hour per source and time, from [from] on. */
    suspend fun latest(placeId: Long, from: Long, hours: Int = KEEP_AHEAD_H): List<SourceHour> =
        dao.between(placeId, from, from + hours * HOUR)
            .groupBy { it.source to it.time }.values.map { v -> v.maxBy { it.issuedAt } }
            .map { SourceHour(it.source, it.time, it.temperature, it.precipitation, it.rainChance, it.windSpeed, it.cloudCover) }

    suspend fun issued(placeId: Long, from: Long, to: Long): List<IssuedSourceHour> =
        dao.forScoring(placeId, from, to, MIN_LEAD_H * HOUR, (KEEP_AHEAD_H + 1L) * HOUR - 1).map {
            IssuedSourceHour(it.source, it.issuedAt, it.time, it.temperature, it.precipitation, it.rainChance, it.windSpeed, it.cloudCover)
        }

    /**
     * Everything the Sources screen and Today need, scored over the last [days] days. Also saves each
     * source's daily record, which is kept after the hourly rows are cleared.
     */
    suspend fun view(placeId: Long, zone: ZoneId, obs: List<ObsHour>, reports: List<RainReport>, days: Long = 60): SourceView {
        val now = System.currentTimeMillis() / 1000
        val latest = latest(placeId, now - HOUR)
        val issued = issued(placeId, now - days * 86400, now)
        val scores = Sources.scores(issued, obs, reports, MIN_LEAD_H.toInt(), MAX_LEAD_H.toInt())
        val keys = latest.map { it.source }.distinct()
        val weights = Sources.weights(keys, scores)
        val leadScores = Sources.leadScores(issued, obs, reports)
        val leadWeights = Sources.leadWeights(keys, weights, leadScores)

        val today = LocalDate.now(zone)
        // The blend scored as a source of its own, rebuilt day by day from weights known at the time.
        val overviewFrom = today.minusDays(OVERVIEW_DAYS - 1)
        val blendIssued = runCatching {
            BlendScore.issued(issued, obs, reports, zone, overviewFrom, today, MIN_LEAD_H.toInt(), MAX_LEAD_H.toInt())
        }.onFailure { Log.w("Sources", "Scoring the blend failed", it) }.getOrDefault(emptyList())
        val overview = runCatching {
            val fromEpoch = overviewFrom.atStartOfDay(zone).toEpochSecond()
            val splitEpoch = today.minusDays(2).atStartOfDay(zone).toEpochSecond()
            val recentIssued = issued.filter { it.time >= fromEpoch } + blendIssued
            val all = Sources.scores(recentIssued, obs, reports, MIN_LEAD_H.toInt(), MAX_LEAD_H.toInt())
            val last3 = Sources.scores(blendIssued.filter { it.time >= splitEpoch }, obs, reports.filter { it.time >= splitEpoch }, MIN_LEAD_H.toInt(), MAX_LEAD_H.toInt())
            val before = Sources.scores(blendIssued.filter { it.time < splitEpoch }, obs, reports.filter { it.time < splitEpoch }, MIN_LEAD_H.toInt(), MAX_LEAD_H.toInt())
            BlendScore.overview(all, last3.firstOrNull(), before.firstOrNull())
        }.getOrDefault(emptyList())
        val past = Sources.pastHours(issued + blendIssued, obs, MIN_LEAD_H.toInt(), MAX_LEAD_H.toInt())
        // Days near the edge of the hourly window may be partly cleared already, so only recent days are (re)written.
        val fresh = today.minusDays(SUMMARY_DAYS)
        runCatching {
            dayDao.upsert(Sources.daily(past, zone).filter { !it.date.isBefore(fresh) }.map {
                SourceDayEntity(placeId, it.date.toString(), it.source, it.hours, it.tempAbsSum, it.tempErrSum, it.tempN, it.rainRight, it.rainN,
                    it.windAbsSum, it.windN, it.cloudAbsSum, it.cloudN)
            })
        }.onFailure { Log.w("Sources", "Saving daily records failed", it) }
        val stored = runCatching { dayDao.since(placeId, today.minusYears(3).toString()) }.getOrDefault(emptyList()).map {
            DayScore(LocalDate.parse(it.date), it.source, it.hours, it.tempAbsSum, it.tempErrSum, it.tempN, it.rainRight, it.rainN,
                it.windAbsSum ?: 0.0, it.windN ?: 0, it.cloudAbsSum ?: 0.0, it.cloudN ?: 0)
        }
        val weekStart = today.minusDays(RECENT_DAYS - 1)
        val recentFrom = weekStart.atStartOfDay(zone).toEpochSecond()
        return SourceView(
            latest, scores, weights, Sources.blend(latest, weights, now - HOUR, byLead = leadWeights, now = now),
            past = past.filter { it.time > recentFrom },
            days = stored.filter { !it.date.isBefore(weekStart) },
            weeks = Sources.weekly(stored.filter { it.date.isBefore(weekStart) }),
            leadScores = leadScores, leadWeights = leadWeights,
            overview = overview, overviewDays = OVERVIEW_DAYS.toInt(),
        )
    }

    /** How far ahead each source's forecasts settled, over the last week (every run is kept that long). */
    suspend fun settled(placeId: Long, obs: List<ObsHour>): List<Settled> {
        val now = System.currentTimeMillis() / 1000
        val runs = dao.forScoring(placeId, now - ALL_RUNS_DAYS * 86400, now, HOUR, (KEEP_AHEAD_H + 1L) * HOUR - 1).map {
            IssuedSourceHour(it.source, it.issuedAt, it.time, it.temperature, it.precipitation, it.rainChance, it.windSpeed, it.cloudCover)
        }
        return Drift.settled(runs, obs)
    }

    /** Big changes in the app's own forecast for the coming hours since this morning's run. */
    suspend fun changes(placeId: Long, zone: ZoneId): List<ForecastChange> {
        val now = System.currentTimeMillis() / 1000
        val runs = dao.runsOf(placeId, Sources.MAIN.id, now, now + 18 * HOUR).map {
            IssuedSourceHour(it.source, it.issuedAt, it.time, it.temperature, it.precipitation, it.rainChance, it.windSpeed, it.cloudCover)
        }
        return Drift.changes(runs, now, Drift.baseline(now, zone))
    }

    companion object {
        private const val HOUR = 3600L
        /** Hours ahead stored from each pull: enough for "tomorrow" without filling the phone. */
        const val KEEP_AHEAD_H = 48
        /** Forecast leads that count towards a source's record. */
        private const val MIN_LEAD_H = 1L
        private const val MAX_LEAD_H = 30L
        /** Days of past hours that keep every run (for "settled at"); earlier ones keep one per lead group. */
        private const val ALL_RUNS_DAYS = 7L
        /** Days of past source hours kept (scores look back 60). */
        private const val KEEP_DAYS = 62L
        private const val FORCE_MIN_S = 600L
        /** Days shown hour by hour and day by day; earlier ones are shown by week. */
        private const val RECENT_DAYS = 7L
        /** Days the Sources overview judges the blend on. */
        const val OVERVIEW_DAYS = 14L
        /** Days whose daily record is rewritten from the hourly rows (later observations can fill gaps). */
        private const val SUMMARY_DAYS = 50L
    }
}
