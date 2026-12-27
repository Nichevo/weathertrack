package app.weathertrack.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.weathertrack.WeatherApp
import app.weathertrack.core.alerts.Trigger
import app.weathertrack.core.alerts.TriggerCalculator
import app.weathertrack.core.jacket.JacketCalculator
import app.weathertrack.core.kit.KitAdvisor
import app.weathertrack.core.outdoor.Garden
import app.weathertrack.core.outdoor.Shelter
import app.weathertrack.core.util.runCatchingCancellable
import app.weathertrack.core.walk.WalkForecast
import app.weathertrack.core.walk.WalkPlanner
import app.weathertrack.settings.SettingsRepository
import app.weathertrack.ui.Format
import app.weathertrack.core.jacket.JacketResult
import app.weathertrack.data.PlaceRepository
import app.weathertrack.data.StoredForecast
import app.weathertrack.data.WeatherRepository
import app.weathertrack.data.db.PlaceEntity
import app.weathertrack.data.highBands
import app.weathertrack.data.trustRecord
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeState(
    val place: PlaceEntity? = null,
    val places: List<PlaceEntity> = emptyList(),
    val stored: StoredForecast? = null,
    val windowHours: Int = 3,
    val jacket: JacketResult? = null,
    val triggers: List<Trigger> = emptyList(),
    val walks: List<WalkForecast> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    /** Likely range of daily highs by lead (days ahead), learned from Forecast check. */
    val highBands: Map<Int, app.weathertrack.core.accuracy.Band> = emptyMap(),
    /** What the latest radar frame shows at the place; null if unavailable. */
    val radar: app.weathertrack.core.map.RadarSpot? = null,
    /** How often forecasts here have been right lately. */
    val trust: app.weathertrack.data.TrustRecord? = null,
    /** The user's own report if made in the last 45 minutes. */
    val myReport: app.weathertrack.core.accuracy.RainReport? = null,
    val reportMessage: String? = null,
    val tides: app.weathertrack.core.tides.TideSeries? = null,
    /** How far apart several weather models are, per day. */
    val spread: List<app.weathertrack.core.accuracy.DaySpread> = emptyList(),
    val air: List<app.weathertrack.core.air.AirHour> = emptyList(),
    val warnings: List<app.weathertrack.core.warnings.Warning> = emptyList(),
    /** Next days with likely ranges for the high and the low, from past errors here. */
    val highFan: List<app.weathertrack.core.accuracy.FanPoint> = emptyList(),
    val lowFan: List<app.weathertrack.core.accuracy.FanPoint> = emptyList(),
    /** Every forecast source, their records here and the accuracy-weighted blend. */
    val sources: app.weathertrack.data.SourceView? = null,
    /** What your chilly / too warm / pollen taps say so far. */
    val comfort: List<String> = emptyList(),
    /** Big changes in the forecast for the coming hours since this morning. */
    val changes: List<app.weathertrack.core.sources.ForecastChange> = emptyList(),
    /** Our own pollen estimate for today and tomorrow. */
    val pollen: app.weathertrack.data.PollenView? = null,
    /** What to take for the jacket window (rain jacket, umbrella, windbreaker, warm jacket, hat, sunblock). */
    val kit: app.weathertrack.core.kit.Kit? = null,
    /** What to take on each upcoming walk, by the walk's start time. */
    val walkKits: Map<Long, app.weathertrack.core.kit.Kit> = emptyMap(),
    /** Daily rain and drying for the garden, your rain reports by day, and the outlook worked out from them. */
    val gardenDays: List<app.weathertrack.core.outdoor.GardenDay> = emptyList(),
    val gardenReports: Map<java.time.LocalDate, app.weathertrack.core.accuracy.RainLevel> = emptyMap(),
    val garden: app.weathertrack.core.outdoor.GardenOutlook? = null,
    /** For the comfort map: the last day's air, your Chilly and Too warm taps from the last year, and the zone they set. */
    val pastAir: List<app.weathertrack.core.comfort.AirPoint> = emptyList(),
    val comfortTaps: List<app.weathertrack.core.comfort.Feeling> = emptyList(),
    val comfortZone: app.weathertrack.core.comfort.ComfortZone = app.weathertrack.core.comfort.ComfortMap.STANDARD,
    /** How today compares with the same time of year in the stored history, for the explainers. */
    val historyNotes: Map<app.weathertrack.core.learn.Measure, HistoryNote> = emptyMap(),
)

class HomeViewModel(
    private val weather: WeatherRepository,
    private val placeRepo: PlaceRepository,
    private val updateWidgets: suspend () -> Unit,
    private val settings: SettingsRepository,
    private val forecastCheck: app.weathertrack.data.ForecastCheckRepository,
    private val radarSpot: app.weathertrack.map.RadarSpotChecker,
    private val extras: app.weathertrack.data.ExtrasRepository,
    private val sources: app.weathertrack.data.SourceRepository,
    private val climate: app.weathertrack.data.ClimateRepository,
    private val pc: app.weathertrack.pc.PcSync,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state
    private var refreshJob: Job? = null
    private var refreshingPlace: Long? = null
    private var loadJob: Job? = null
    private var loadedAtMs = 0L

    init {
        viewModelScope.launch {
            placeRepo.ensureDefaults()
            placeRepo.places.collect { list -> _state.update { it.copy(places = list) } }
        }
        viewModelScope.launch {
            placeRepo.selectedId.collect { load() }
        }
        viewModelScope.launch {
            settings.settings.collect {
                recompute()
                // The 4x2 widget shows settings too (second clock, thresholds).
                runCatchingCancellable { updateWidgets() }
            }
        }
    }

    /** Shows the cached forecast immediately, then refreshes if it is older than 20 minutes. */
    fun load() {
        loadJob?.cancel()
        loadedAtMs = System.currentTimeMillis()
        loadJob = viewModelScope.launch {
            placeRepo.ensureDefaults()
            val place = placeRepo.selected() ?: return@launch
            // A download for the place you just left must not hold up this one.
            if (refreshingPlace != place.id && refreshJob?.isActive == true) {
                refreshJob?.cancel()
                _state.update { it.copy(loading = false) }
            }
            val cached = weather.cachedForecast(place)
            _state.update {
                val same = it.place?.id == place.id
                it.copy(
                    place = place, stored = cached, error = null, radar = if (same) it.radar else null,
                    tides = if (same) it.tides else null, spread = if (same) it.spread else emptyList(),
                    air = if (same) it.air else emptyList(), warnings = if (same) it.warnings else emptyList(),
                    highFan = if (same) it.highFan else emptyList(), lowFan = if (same) it.lowFan else emptyList(),
                    sources = if (same) it.sources else null,
                    gardenDays = if (same) it.gardenDays else emptyList(), gardenReports = if (same) it.gardenReports else emptyMap(),
                    garden = if (same) it.garden else null,
                    pastAir = if (same) it.pastAir else emptyList(), historyNotes = if (same) it.historyNotes else emptyMap(),
                    trust = if (same) it.trust else null, highBands = if (same) it.highBands else emptyMap(),
                )
            }
            recompute()
            updateWidgets() // the widget follows the selected place
            if (cached == null || System.currentTimeMillis() - cached.fetchedAtMs > 20 * 60_000) refresh("app")
            loadRadar(place)
            launch { loadExtras(place) }
            launch { loadAir(place) }
            loadBands(place)
        }
    }

    /**
     * Today came back on screen. The app can stay in memory for hours, so pick up the forecast the
     * background refresh has stored since (or fetch one) and work out "the next 3 hours" from now.
     */
    fun onShown() {
        if (loadedAtMs == 0L) return // the first load is on its way
        if (System.currentTimeMillis() - loadedAtMs > 5 * 60_000) load() else recompute()
    }

    private suspend fun loadRadar(place: PlaceEntity) {
        val spot = runCatchingCancellable { radarSpot.check(place.latitude, place.longitude) }.getOrNull()
        if (_state.value.place?.id == place.id) _state.update { it.copy(radar = spot) }
    }

    /** Learns how far off past highs were, so the 7-day rows can show a likely range. */
    private suspend fun loadBands(place: PlaceEntity) {
        val bands = runCatchingCancellable {
            if (!forecastCheck.syncedRecently(place.id)) forecastCheck.sync(place)
            forecastCheck.highBands(place, dayRegimes = dayRegimes(place))
        }.getOrElse { runCatchingCancellable { forecastCheck.highBands(place, dayRegimes = dayRegimes(place)) }.getOrDefault(emptyMap()) }
        if (_state.value.place?.id == place.id) _state.update { it.copy(highBands = bands) }
        loadTrust(place)
        // The check above may have brought in what really happened over the last day.
        loadAir(place)
        loadFans(place)
        loadSources(place)
    }

    /** Each coming day's cloud (low cloud, clear or mixed by day), from the stored forecast. */
    private suspend fun dayRegimes(place: PlaceEntity): Map<java.time.LocalDate, app.weathertrack.core.accuracy.CloudRegime> {
        val f = weather.cachedForecast(place)?.forecast ?: return emptyMap()
        return app.weathertrack.core.accuracy.WindCloud.dayRegimes(
            f.hourly.map { Triple(it.time, it.cloudCoverLow, it.cloudCover) }, Format.zone(place.timezone),
        )
    }

    /** Likely ranges for the coming highs and lows, from how far off past forecasts were here. */
    private suspend fun loadFans(place: PlaceEntity) {
        val FC = app.weathertrack.core.accuracy.ForecastCheck
        val zone = Format.zone(place.timezone)
        val today = java.time.LocalDate.now(zone)
        val result = runCatchingCancellable {
            val fromEpoch = today.minusDays(3 * 365L).atStartOfDay(zone).toEpochSecond()
            val r = forecastCheck.runs(place.id, fromEpoch)
            val o = forecastCheck.observed(place.id, fromEpoch)
            val daily = (weather.cachedForecast(place)?.forecast?.daily).orEmpty()
                .mapNotNull { d -> runCatchingCancellable { java.time.LocalDate.parse(d.date) }.getOrNull()?.let { it to d } }
            // A range needs enough checked days behind it to mean "8 in 10".
            val enough = app.weathertrack.core.accuracy.Band.MIN_BAND_DAYS
            val hi = FC.seasonalHighErrors(r, o, zone, today).filter { it.days >= enough }
            val lo = FC.lowErrors(r, o, zone, today.minusDays(90)).filter { it.days >= enough }
            // A day forecast as low cloud or clear uses past days of the same kind, once there are enough.
            val regimes = dayRegimes(place)
            val byRegime = app.weathertrack.core.accuracy.WindCloud.highErrorsByRegime(r, o, zone, today.minusDays(3 * 365L))
                .mapValues { (_, v) -> v.filter { it.days >= enough } }
            daily.flatMap { (d, dp) ->
                val errs = regimes[d]?.let { byRegime[it] }?.takeIf { it.isNotEmpty() } ?: hi
                FC.fan(listOf(d to dp.temperatureMax), today, errs)
            } to
                FC.fan(daily.map { it.first to it.second.temperatureMin }, today, lo)
        }.getOrNull() ?: return
        if (_state.value.place?.id == place.id) _state.update { it.copy(highFan = result.first, lowFan = result.second) }
    }

    /** Pulls every forecast source (when due), then scores them and blends. */
    private suspend fun loadSources(place: PlaceEntity) {
        runCatchingCancellable { sources.refresh(place, weather.issuedForecast(place), "app") }
        showSources(place)
        // A place the PC was recording: add its record, then score again with it.
        if ((runCatchingCancellable { pc.bring(place) }.getOrNull() ?: 0) > 0) {
            loadTrust(place)
            showSources(place)
        }
    }

    private suspend fun showSources(place: PlaceEntity) {
        val now = System.currentTimeMillis() / 1000
        val view = runCatchingCancellable {
            val from = now - 60 * 86400L
            sources.view(place.id, Format.zone(place.timezone), forecastCheck.observed(place.id, from), forecastCheck.reports(place.id, from))
        }.getOrNull()
        val changes = runCatchingCancellable { sources.changes(place.id, Format.zone(place.timezone)) }.getOrDefault(emptyList())
        if (_state.value.place?.id == place.id) _state.update { it.copy(sources = view, changes = changes) }
    }

    private suspend fun loadExtras(place: PlaceEntity) {
        val tides = runCatchingCancellable { extras.tides(place, portName = settings.current.tidePort) }.getOrNull()
        if (_state.value.place?.id == place.id) _state.update { it.copy(tides = tides) }
        val spread = runCatchingCancellable { extras.spread(place) }.getOrDefault(emptyList())
        if (_state.value.place?.id == place.id) _state.update { it.copy(spread = spread) }
        val warnings = runCatchingCancellable { extras.warnings(place) }.getOrDefault(emptyList())
        if (_state.value.place?.id == place.id) _state.update { it.copy(warnings = warnings) }
        val air = runCatchingCancellable { extras.air(place) }.getOrDefault(emptyList())
        if (_state.value.place?.id == place.id) _state.update { it.copy(air = air) }
        loadGarden(place)
    }

    /** Rain and drying over the last month and next week, plus your Rain/Heavy reports, for the garden card. */
    private suspend fun loadGarden(place: PlaceEntity) {
        val days = runCatchingCancellable { extras.garden(place) }.getOrDefault(emptyList())
        val zone = Format.zone(place.timezone)
        val now = System.currentTimeMillis() / 1000
        val reports = runCatchingCancellable { forecastCheck.reports(place.id, now - 31 * 86400L) }.getOrDefault(emptyList())
            .filter { it.raining }
            .groupBy { java.time.Instant.ofEpochSecond(it.time).atZone(zone).toLocalDate() }
            .mapNotNull { (d, rs) -> rs.map { it.effectiveLevel ?: app.weathertrack.core.accuracy.RainLevel.RAIN }.maxOrNull()?.let { d to it } }
            .toMap()
        if (_state.value.place?.id == place.id) _state.update { it.copy(gardenDays = days, gardenReports = reports) }
        recompute()
    }

    /** The last day's air for the comfort map, and how today compares with this time of year in the history. */
    private suspend fun loadAir(place: PlaceEntity) {
        val now = System.currentTimeMillis() / 1000
        val zone = Format.zone(place.timezone)
        val past = runCatchingCancellable { forecastCheck.pastAir(place.id, now - 25 * 3600L, now) }.getOrDefault(emptyList())
        if (_state.value.place?.id == place.id) _state.update { it.copy(pastAir = past) }
        val f = weather.cachedForecast(place)?.forecast ?: return
        val notes = runCatchingCancellable {
            val days = climate.days(place.id)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { historyNotes(days, past, f, zone) }
        }.getOrDefault(emptyMap())
        if (_state.value.place?.id == place.id) _state.update { it.copy(historyNotes = notes) }
    }

    /** Daily figures for today (past hours plus the forecast for the rest) against the same dates in other years. */
    private fun historyNotes(
        days: List<app.weathertrack.core.climate.ClimateDay>, past: List<app.weathertrack.core.comfort.AirPoint>,
        f: app.weathertrack.core.model.Forecast, zone: java.time.ZoneId,
    ): Map<app.weathertrack.core.learn.Measure, HistoryNote> {
        val explain = app.weathertrack.core.learn.Explain
        val today = java.time.LocalDate.now(zone)
        val air = (past + f.hourly.mapNotNull { app.weathertrack.core.comfort.AirPoint.of(it) }).associateBy { it.time }.values
            .filter { java.time.Instant.ofEpochSecond(it.time).atZone(zone).toLocalDate() == today }
        return buildMap {
            f.daily.firstOrNull { it.date == today.toString() }?.temperatureMax?.let { high ->
                explain.compare(days.mapNotNull { d -> d.tempMax?.let { d.date to it } }, today, high)
                    ?.let { put(app.weathertrack.core.learn.Measure.FEELS, HistoryNote("Today's high of ${Format.temp(high)}", high, it)) }
            }
            // An average needs most of the day behind it.
            if (air.size >= 20) {
                val dew = air.map { it.dewPoint }.average()
                explain.compare(days.mapNotNull { d -> d.dewPointMean?.let { d.date to it } }, today, dew)
                    ?.let { put(app.weathertrack.core.learn.Measure.DEW, HistoryNote("Today's average of ${Format.temp(dew)}", dew, it)) }
                val rh = air.map { app.weathertrack.core.comfort.Moisture.humidity(it.temperature, it.dewPoint) }.average()
                explain.compare(days.mapNotNull { d -> d.humidityMean?.let { d.date to it } }, today, rh)
                    ?.let { put(app.weathertrack.core.learn.Measure.HUMIDITY, HistoryNote("Today's average of ${Format.pct(rh)}", rh, it)) }
            }
        }
    }

    private suspend fun loadTrust(place: PlaceEntity) {
        val cfg = settings.current
        val trust = runCatchingCancellable { forecastCheck.trustRecord(place, cfg.jacketThresholds, cfg.morningTime.hour) }.getOrNull()
        val now = System.currentTimeMillis() / 1000
        val mine = runCatchingCancellable { app.weathertrack.core.accuracy.Feedback.current(forecastCheck.reports(place.id, now - 3600), now) }.getOrNull()
        if (_state.value.place?.id == place.id) _state.update { it.copy(trust = trust, myReport = mine) }
        loadComfort(place)
    }

    /** Saves the user's Dry / Spitting / Rain / Heavy report, with what the forecast and radar said right now. */
    fun report(level: app.weathertrack.core.accuracy.RainLevel) {
        val s = _state.value
        val place = s.place ?: return
        viewModelScope.launch {
            val now = System.currentTimeMillis() / 1000
            val radar = s.radar ?: runCatchingCancellable { radarSpot.check(place.latitude, place.longitude) }.getOrNull()
            runCatchingCancellable { forecastCheck.reportNow(place, level, s.stored?.forecast, radar) }
                .onSuccess {
                    val zone = Format.zone(place.timezone)
                    _state.update { it.copy(reportMessage = "Thanks. Saved \"${level.label.lowercase()}\" at ${Format.time(now, zone)}.") }
                    loadTrust(place)
                }
                .onFailure { e -> _state.update { it.copy(reportMessage = "Couldn't save that: ${e.message}") } }
        }
    }

    /** Saves "Feeling chilly", "Too warm" or "Pollen bothering me" with the weather right now. */
    fun feel(kind: app.weathertrack.core.comfort.Feeling.Kind) {
        val s = _state.value
        val place = s.place ?: return
        viewModelScope.launch {
            val now = System.currentTimeMillis() / 1000
            val f = s.stored?.forecast
            val hour = f?.hourly?.firstOrNull { now >= it.time - 3600 && now < it.time }
            runCatchingCancellable { forecastCheck.feeling(place, kind, hour, f?.current) }
                .onSuccess {
                    val zone = Format.zone(place.timezone)
                    val word = when (kind) {
                        app.weathertrack.core.comfort.Feeling.Kind.CHILLY -> "chilly"
                        app.weathertrack.core.comfort.Feeling.Kind.WARM -> "too warm"
                        app.weathertrack.core.comfort.Feeling.Kind.POLLEN -> "pollen"
                        app.weathertrack.core.comfort.Feeling.Kind.NO_SYMPTOMS -> "no symptoms today"
                    }
                    _state.update { it.copy(reportMessage = "Thanks. Saved \"$word\" at ${Format.time(now, zone)}, with the weather then.") }
                    loadComfort(place)
                }
                .onFailure { e -> _state.update { it.copy(reportMessage = "Couldn't save that: ${e.message}") } }
        }
    }

    private suspend fun loadComfort(place: PlaceEntity) {
        val zone = Format.zone(place.timezone)
        val lines = runCatchingCancellable {
            app.weathertrack.core.comfort.Comfort.summary(forecastCheck.feelings(place.id, System.currentTimeMillis() / 1000 - 3 * 365 * 86400L), zone)
        }.getOrDefault(emptyList())
        if (_state.value.place?.id == place.id) _state.update { it.copy(comfort = lines) }
        val pollen = runCatchingCancellable { forecastCheck.pollen(place, weather.issuedForecast(place)?.forecast) }
            .onFailure { android.util.Log.w("Home", "Pollen estimate failed", it) }.getOrNull()
        if (_state.value.place?.id == place.id) _state.update { it.copy(pollen = pollen) }
        // The comfort map: your taps everywhere, and the zone they set (the standard one with learning switched off).
        runCatchingCancellable {
            val now = System.currentTimeMillis() / 1000
            val taps = forecastCheck.allFeelings(now - 365 * 86400L)
                .filter { it.kind == app.weathertrack.core.comfort.Feeling.Kind.CHILLY || it.kind == app.weathertrack.core.comfort.Feeling.Kind.WARM }
            val map = app.weathertrack.core.comfort.ComfortMap
            val learned = if (settings.current.learnComfort) map.zone(taps, now) else map.STANDARD
            _state.update { it.copy(comfortTaps = taps, comfortZone = learned) }
        }
        // Keep the learned comfort points in settings, where the jacket call, alerts and walks read them.
        runCatchingCancellable {
            val now = System.currentTimeMillis() / 1000
            val m = app.weathertrack.core.comfort.Comfort.model(forecastCheck.allFeelings(now - 400 * 86400L), now)
            fun half(v: Double?) = v?.let { Math.round(it * 2) / 2.0 } ?: Double.NaN
            val chilly = half(m.chilly); val warm = half(m.warm)
            val cur = settings.current
            if (!sameValue(cur.learnedChilly, chilly) || !sameValue(cur.learnedWarm, warm)) {
                settings.update { it.copy(learnedChilly = chilly, learnedWarm = warm) }
                recompute()
            }
        }
    }

    private fun sameValue(a: Double, b: Double) = (a.isNaN() && b.isNaN()) || a == b

    fun refresh(trigger: String = "manual") {
        val place = _state.value.place ?: return
        if (refreshJob?.isActive == true) {
            if (refreshingPlace == place.id) return
            refreshJob?.cancel()
        }
        refreshingPlace = place.id
        refreshJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            launch { loadRadar(place) }
            runCatchingCancellable { weather.refreshForecast(place, trigger) }
                .onSuccess { fresh -> _state.update { if (it.place?.id == place.id) it.copy(stored = fresh, loading = false) else it } }
                .onFailure { e -> _state.update { if (it.place?.id == place.id) it.copy(loading = false, error = e.message ?: "Refresh failed") else it } }
            recompute()
        }
    }

    fun setWindow(hours: Int) {
        _state.update { it.copy(windowHours = hours) }
        recompute()
    }

    fun selectPlace(id: Long) = placeRepo.select(id)

    private fun recompute() {
        val s = _state.value
        val f = s.stored?.forecast ?: return _state.update { it.copy(jacket = null, kit = null, walkKits = emptyMap(), triggers = emptyList(), walks = emptyList()) }
        val now = System.currentTimeMillis() / 1000
        val zone = Format.zone(f.timezone)
        val cfg = settings.current
        val walks = WalkPlanner.upcoming(f.hourly, cfg.walkWindows, zone, now, cfg.walkThresholds, count = 3)
        val today = java.time.LocalDate.now(zone)
        _state.update {
            it.copy(
                kit = KitAdvisor.evaluate(f.hourly, now, now + s.windowHours * 3600L, f.quarterHourly, cfg.kitThresholds, cfg.skinType),
                walkKits = walks.associate { w ->
                    // A walk already under way counts from now; the nowcast only reaches about 8 hours.
                    val from = maxOf(w.start, now)
                    w.start to KitAdvisor.evaluate(f.hourly, from, w.end, f.quarterHourly, cfg.kitThresholds, cfg.skinType)
                },
                garden = Garden.outlook(it.gardenDays, today, Shelter.of(cfg.gardenShelter), it.gardenReports),
                jacket = JacketCalculator.evaluate(f.hourly, now, s.windowHours, f.quarterHourly, cfg.jacketThresholds),
                triggers = TriggerCalculator.evaluate(f.hourly, f.quarterHourly, now, cfg.triggerThresholds) { t ->
                    Format.time(t, zone)
                },
                walks = walks,
            )
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as WeatherApp
                HomeViewModel(
                    app.container.weather, app.container.places, app.container.updateWidgets, app.container.settings,
                    app.container.forecastCheck, app.container.radarSpot, app.container.extras, app.container.sources,
                    app.container.climate, app.container.pc,
                )
            }
        }
    }
}
