package app.weathertrack.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.weathertrack.core.alerts.Trigger
import app.weathertrack.core.alerts.TriggerKind
import app.weathertrack.core.jacket.JacketResult
import app.weathertrack.core.jacket.Verdict
import app.weathertrack.core.model.DayPoint
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.model.WeatherCodes
import app.weathertrack.ui.Format
import app.weathertrack.core.accuracy.Band
import app.weathertrack.core.accuracy.Confidence
import app.weathertrack.ui.accuracy.ConfidenceTag
import app.weathertrack.ui.theme.ClearBlueContainer
import app.weathertrack.ui.theme.JacketAmber
import app.weathertrack.ui.theme.JacketAmberContainer
import app.weathertrack.ui.theme.OnClearBlueContainer
import app.weathertrack.ui.theme.OnJacketAmberContainer
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import app.weathertrack.core.comfort.ComfortMap
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.learn.You
import app.weathertrack.core.tides.Tides
import app.weathertrack.core.today.DayGraph
import app.weathertrack.core.today.DayHumidity
import kotlinx.coroutines.launch
import java.time.ZoneId
import kotlin.math.roundToInt

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit = {},
    vm: HomeViewModel = viewModel(factory = HomeViewModel.Factory),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val health = (androidx.compose.ui.platform.LocalContext.current.applicationContext as app.weathertrack.WeatherApp).container.health
    var stopped by remember { mutableStateOf(emptyList<app.weathertrack.core.health.HealthProblem>()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.onShown()
        stopped = runCatching { health.shown() }.getOrDefault(emptyList())
    }
    val onReport: (app.weathertrack.core.accuracy.RainLevel) -> Unit = vm::report
    val forecast = state.stored?.forecast
    val zone = Format.zone(forecast?.timezone ?: state.place?.timezone)
    val appSettings = (androidx.compose.ui.platform.LocalContext.current.applicationContext as app.weathertrack.WeatherApp)
        .container.settings.settings.collectAsStateWithLifecycle().value
    val skinType = appSettings.skinType
    // A second clock for a saved place in another time zone (chosen in Settings).
    val clock = state.places.firstOrNull { it.id == appSettings.clockPlaceId }?.let { p -> p.name to Format.zone(p.timezone) }

    val now = System.currentTimeMillis() / 1000
    val folds = rememberTodayFolds()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val headerShown by remember { derivedStateOf { list.firstVisibleItemIndex == 0 } }
    var explaining by remember { mutableStateOf<Measure?>(null) }
    StatusBarIcons(light = headerShown || isSystemInDarkTheme())

    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalExplain provides { explaining = it }) {
            LazyColumn(
                Modifier.fillMaxSize(), state = list,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "sky") {
                    val soon = state.triggers.any { it.kind == TriggerKind.RAIN_SOON }
                    SkyHeader(
                        forecast, zone,
                        // "Rain soon" has its own chip, which says when.
                        line = if (soon) null else forecast?.let { f ->
                            state.jacket?.let { rainNowText(it, state.radar, zone, state.myReport) } ?: rainAhead(f, zone)
                        },
                        clock = clock?.let { (name, other) -> secondClock(name, other) },
                        placePicker = { PlacePicker(state, onSelect = vm::selectPlace) },
                        onRefresh = { vm.refresh() }, onExplain = { explaining = it },
                    ) {
                        if (state.triggers.isNotEmpty()) Box(Modifier.padding(top = 6.dp)) { TriggerRow(state.triggers) }
                    }
                }
                state.error?.let { err ->
                    section("error") {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                            Text(err, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
                if (stopped.isNotEmpty()) section("health") {
                    HealthCard(stopped, onOpenSettings, onHide = { health.hide(it); stopped = stopped.filterNot { p -> p.kind == it } })
                }
                if (state.warnings.isNotEmpty()) section("warnings") { WarningsCard(state.warnings, zone) }

                // 1. The next hours.
                if (forecast != null) {
                    section("clouds") { CloudLines(forecast, zone) }
                    if (state.changes.isNotEmpty()) section("changes") { ChangeLines(state.changes, zone) }
                    section("chart") {
                        Fold(folds, "chart", "Next 24 hours", rainAhead(forecast, zone)) { DayChart(forecast, appSettings.walkWindows, zone) }
                    }
                    section("hours") {
                        val gust = DayGraph.window(forecast.hourly, now).filter { it.windGusts != null }.maxByOrNull { it.windGusts!! }
                        Fold(folds, "hours", "Hour by hour",
                            gust?.let { "Strongest gusts ${Format.kmh(it.windGusts)} around ${Format.hour(it.time, zone)}" } ?: "Temperature, wind and rain") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { CardTitle("Hour by hour"); HourStrip(forecast, zone) }
                        }
                    }
                }

                // 2. What to do: what to take, how it is now, the week and the walks.
                val kit = state.kit
                val jacket = state.jacket
                if (jacket == null || kit == null) section("waiting") {
                    Text(if (state.loading) "Getting the forecast…" else "No forecast yet. Tap refresh to try again.")
                } else {
                    section("take") {
                        Fold(folds, "take", "What to take", "${kit.headline}, next ${state.windowHours} hours") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                CardTitle("What to take")
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                    listOf(3, 6).forEachIndexed { i, h ->
                                        SegmentedButton(
                                            selected = state.windowHours == h,
                                            onClick = { vm.setWindow(h) },
                                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                                        ) { Text("Next $h hours") }
                                    }
                                }
                                KitCard(kit, rainNowText(jacket, state.radar, zone, state.myReport), state.windowHours, zone)
                            }
                        }
                    }
                    section("report") {
                        Fold(folds, "report", "How is it right now?", state.reportMessage ?: "Say if it's raining, or if you're chilly or too warm") {
                            ReportRow(state.reportMessage, onReport = onReport, onFeel = vm::feel, comfort = state.comfort)
                        }
                    }
                }
                if (forecast != null) section("week") {
                    val today = java.time.LocalDate.now(zone)
                    val tomorrow = forecast.daily.firstOrNull { it.date == today.plusDays(1).toString() }
                    Fold(folds, "week", "Next 7 days", tomorrow?.let {
                        "Tomorrow ${Format.temp(it.temperatureMin)} to ${Format.temp(it.temperatureMax)}, " +
                            "${WeatherCodes.describe(it.weatherCode).replaceFirstChar(Char::lowercase)}, rain ${Format.pct(it.precipitationProbabilityMax)}"
                    } ?: "Highs, lows and rain") {
                        val spreadByDate = state.spread.associateBy { it.date }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                CardTitle("Next 7 days")
                                val humidity = remember(forecast.hourly, zone) { DayHumidity.byDate(forecast.hourly, zone) }
                                forecast.daily.forEach { d -> DayRow(d, bandFor(state.highBands, today, d.date), spreadByDate[d.date], humidity[java.time.LocalDate.parse(d.date)]) }
                            }
                        }
                    }
                }
                state.walks.firstOrNull()?.let { first ->
                    section("walks") {
                        val best = first.bestHour?.let { ", best from ${Format.time(it, zone)}" } ?: ""
                        Fold(folds, "walks", "Walks", "${walkDayLabel(first, zone, now)}: ${ratingLabel(first.rating).replaceFirstChar(Char::lowercase)}$best") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                CardTitle("Walks")
                                state.walks.forEach { w -> WalkCard(w, zone, now, kitLine(state.walkKits[w.start], zone)) }
                            }
                        }
                    }
                }
                forecast?.let { f -> airNow(f, now)?.let { f to it } }?.let { (f, air) ->
                    section("comfort") {
                        Fold(folds, "comfort", "Comfort map", ComfortMap.verdict(air, state.comfortZone).first) {
                            ComfortMapCard(f, state.pastAir, state.comfortTaps, state.comfortZone, appSettings.petHotFeelsLike.toDouble(), state.walks, zone)
                        }
                    }
                }

                // 3. How sure, and everything else.
                if (state.jacket != null) section("sure") { Fold(folds, "sure", "How sure is this?", surePreview(state, zone)) { SureCard(state, zone) } }
                state.sources?.let { v ->
                    val next = v.blend.filter { it.time > now && it.time <= now + 6 * 3600 }
                    if (next.isNotEmpty()) section("sources") {
                        Fold(folds, "sources", "All sources", "Blend: up to ${Format.pct(next.maxOf { it.rainChance ?: 0.0 })} chance of rain in 6 hours") { SourcesCard(v, zone) }
                    }
                }
                if (state.highFan.isNotEmpty() || forecast != null) section("ranges") {
                    Fold(folds, "ranges", "Next days: likely range", "How far off the highs, lows and rain could be") { NextDaysCheckCard(state, forecast) }
                }
                if (forecast != null) {
                    state.tides?.let { t ->
                        val p = state.place
                        val tide = Tides.now(t, now)
                        if (p != null && tide != null) section("tide") {
                            Fold(folds, "tide", "Tide", (if (tide.rising) "Coming in" else "Going out") +
                                (tide.next?.let { ", ${if (it.high) "high" else "low"} at ${Format.time(it.time, zone)}" } ?: "")) {
                                TideCard(t, zone, p.latitude, p.longitude)
                            }
                        }
                    }
                    section("outside") {
                        val today = forecast.daily.firstOrNull { it.date == java.time.LocalDate.now(zone).toString() }
                        Fold(folds, "outside", "Outside today", listOfNotNull(
                            today?.uvIndexMax?.let { "UV peak ${Format.uv(it)}" }, today?.sunset?.let { "sunset ${Format.time(it, zone)}" },
                        ).joinToString(", ").ifEmpty { "Sun, UV and air" }) {
                            OutdoorCard(forecast, state.air, skinType, zone, state.pollen, appSettings.walkWindows)
                        }
                    }
                    section("garden") {
                        Fold(folds, "garden", "Garden", state.garden?.status?.label ?: "Soil water, rain and washing") {
                            GardenCard(state.garden, forecast, app.weathertrack.core.outdoor.Shelter.of(appSettings.gardenShelter).label, zone)
                        }
                    }
                }
                state.stored?.let { s ->
                    section("updated") {
                        Text(
                            "Updated ${Format.ago(s.fetchedAtMs)} · Open-Meteo · stored as pull #${s.pullId}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.TopCenter)) {
            if (!headerShown) MiniBar(state.place?.name ?: "Today", forecast) { scope.launch { list.animateScrollToItem(0) } }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().then(if (headerShown) Modifier.statusBarsPadding() else Modifier))
        }
    }

    val open = explaining
    if (open != null && forecast != null) {
        val you = You(
            petLimit = appSettings.petHotFeelsLike.toDouble(),
            chilly = appSettings.learnedChilly.takeIf { appSettings.learnComfort && !it.isNaN() },
            warm = appSettings.learnedWarm.takeIf { appSettings.learnComfort && !it.isNaN() },
            umbrellaMaxGust = appSettings.umbrellaMaxGust.toDouble(), skinType = skinType,
        )
        ExplainSheet(open, forecast, state.walks, you, state.historyNotes, zone, onClose = { explaining = null })
    }
}

/** A row of Today, inset from the edges. The sky at the top is the only thing that runs edge to edge. */
private fun LazyListScope.section(key: String, content: @Composable () -> Unit) =
    item(key = key) { Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { content() } }

/** White status bar icons while the sky picture is behind them; put back when Today closes. */
@Composable
private fun StatusBarIcons(light: Boolean) {
    val view = LocalView.current
    val dark = isSystemInDarkTheme()
    DisposableEffect(light, dark) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = !light
        onDispose { bars?.isAppearanceLightStatusBars = !dark }
    }
}

/** "Rain likely 9:00 AM to 12:00 PM, about 4 mm", or that none is, for the next 24 hours. */
private fun rainAhead(f: Forecast, zone: ZoneId): String {
    val s = DayGraph.summary(DayGraph.window(f.hourly, System.currentTimeMillis() / 1000))
    val from = s.rainFrom; val to = s.rainTo
    if (from == null || to == null) return "No rain likely in the next 24 hours"
    return "Rain likely ${Format.time(from, zone)} to ${Format.time(to, zone)}" + if (s.rainMm >= 0.5) ", about ${s.rainMm.roundToInt().coerceAtLeast(1)} mm" else ", light"
}

private fun surePreview(state: HomeState, zone: ZoneId): String {
    val today = java.time.LocalDate.now(zone).toString()
    val high = state.stored?.forecast?.daily?.firstOrNull { it.date == today }?.temperatureMax
    val band = state.highBands[0]?.takeIf { it.confidence != Confidence.UNKNOWN }
    val spread = state.spread.firstOrNull { it.date == today && it.models >= 2 }
    return listOfNotNull(
        if (high != null && band != null) "High likely ${Format.range(high + band.low, high + band.high, Format::temp, " to ")}" else null,
        spread?.let { if (it.rainDisagrees || it.highsDisagree) "models disagree" else "models agree" },
    ).joinToString(", ").replaceFirstChar(Char::uppercase).ifEmpty { "How often forecasts like this are right here" }
}

/**
 * The "raining now / rain from" line. The 15-minute forecast is a model, so when a recent radar
 * frame is available it decides whether it is raining at the spot right now.
 */
private fun rainNowText(
    j: JacketResult, radar: app.weathertrack.core.map.RadarSpot?, zone: ZoneId,
    mine: app.weathertrack.core.accuracy.RainReport? = null,
): String? {
    val until = j.rainEndsAt?.let { " until about ${Format.time(it, zone)}" } ?: ""
    val seen = radar?.let { " (radar ${Format.time(it.time, zone)})" } ?: ""
    return when {
        mine != null -> when (mine.effectiveLevel) {
            null -> "Raining"
            app.weathertrack.core.accuracy.RainLevel.DRY -> "Dry"
            app.weathertrack.core.accuracy.RainLevel.SPITTING -> "Spitting"
            app.weathertrack.core.accuracy.RainLevel.RAIN -> "Raining"
            app.weathertrack.core.accuracy.RainLevel.HEAVY -> "Raining heavily"
        } + " (you reported at ${Format.time(mine.time, zone)})" +
            if (!mine.raining && j.rainStartsAt != null && j.rainStartsAt!! > mine.time) ". Rain forecast from about ${Format.time(j.rainStartsAt!!, zone)}" else ""
        radar == null -> j.rainStartsAt?.let { if (j.rainingNow) "Raining now$until" else "Rain likely from about ${Format.time(it, zone)}$until" }
        radar.wetHere -> "Raining here now$seen" + if (j.rainingNow) until else ""
        j.rainingNow -> if (radar.wetNearby) "Showers nearby, dry right here$seen" else "Dry here on radar$seen, though the forecast shows rain"
        j.rainStartsAt != null -> "Rain likely from about ${Format.time(j.rainStartsAt!!, zone)}$until" +
            if (radar.wetNearby) ". Showers nearby on radar" else ""
        radar.wetNearby -> "Showers nearby on radar$seen"
        else -> null
    }
}

/** Dry / Spitting / Rain / Heavy buttons: the report is stored with what the forecast and radar said. */
@Composable
private fun ReportRow(
    message: String?, onReport: (app.weathertrack.core.accuracy.RainLevel) -> Unit,
    onFeel: (app.weathertrack.core.comfort.Feeling.Kind) -> Unit = {}, comfort: List<String> = emptyList(),
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CardTitle("How is it right now?")
        app.weathertrack.ui.RainLevelButtons(onPick = onReport)
        // How you feel: saved with the weather at the time, so the app can learn your chilly point and pollen pattern.
        Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("I'm:", style = MaterialTheme.typography.bodyMedium)
            androidx.compose.material3.AssistChip(onClick = { onFeel(app.weathertrack.core.comfort.Feeling.Kind.CHILLY) }, label = { Text("🥶 Chilly") })
            androidx.compose.material3.AssistChip(onClick = { onFeel(app.weathertrack.core.comfort.Feeling.Kind.WARM) }, label = { Text("🥵 Too warm") })
            androidx.compose.material3.AssistChip(onClick = { onFeel(app.weathertrack.core.comfort.Feeling.Kind.POLLEN) }, label = { Text("🤧 Pollen") })
            androidx.compose.material3.AssistChip(onClick = { onFeel(app.weathertrack.core.comfort.Feeling.Kind.NO_SYMPTOMS) }, label = { Text("🙂 No symptoms today") })
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        comfort.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The forecast's key numbers next to how often forecasts like them have been right here. */
@Composable
private fun SureCard(state: HomeState, zone: ZoneId) {
    val j = state.jacket ?: return
    val trust = state.trust
    val today = java.time.LocalDate.now(zone).toString()
    val high = state.stored?.forecast?.daily?.firstOrNull { it.date == today }?.temperatureMax
    val band = state.highBands[0]
    val cal = trust?.let { app.weathertrack.core.accuracy.Feedback.calibrated(it.reliability, j.maxRainProbability) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CardTitle("How sure is this?")
            // Rain chance against what actually happened when forecasts said the same.
            val chance = j.maxRainProbability
            if (chance != null) {
                if (cal != null) {
                    val (happened, hours) = cal
                    val diff = happened * 100 - chance
                    Text("Rain: forecast up to ${Format.pct(chance)} by ${Format.time(j.windowEnd, zone)}. " +
                        "When it has said that here, it rained ${Format.pct(happened * 100)} of the time ($hours hours).")
                    trust?.let { tr -> app.weathertrack.core.accuracy.RainAdjust.adjusted(chance, tr.reliability) }?.let { adj ->
                        Text("Adjusted for here: about ${Format.pct(adj)}", fontWeight = FontWeight.Medium)
                    }
                    val tip = when {
                        diff <= -15 -> "Rain is less likely than the forecast suggests."
                        diff >= 15 -> "Rain is more likely than the forecast suggests."
                        else -> null
                    }
                    tip?.let { Text(it, fontWeight = FontWeight.SemiBold) }
                } else {
                    Text("Rain: forecast up to ${Format.pct(chance)}. Not enough stored forecasts yet to check how reliable that is here.",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (high != null && band != null && band.confidence != Confidence.UNKNOWN) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("High ${Format.temp(high)}, likely ${Format.range(high + band.low, high + band.high, Format::temp, " to ")}  ",
                        Modifier.weight(1f))
                    app.weathertrack.ui.accuracy.ConfidenceTag(band.confidence)
                }
                band.regime?.let { reg ->
                    Text("Range from ${band.days} past ${reg.label.lowercase()}, since cloud like today's changes how far off highs run.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Several models side by side: when they disagree, the forecast is less certain.
            val spreadToday = state.spread.firstOrNull { it.date == today }
            val spreadTomorrow = state.spread.firstOrNull { it.date == java.time.LocalDate.now(zone).plusDays(1).toString() }
            listOfNotNull(spreadToday?.let { "Today" to it }, spreadTomorrow?.let { "Tomorrow" to it }).forEach { (label, sp) ->
                if (sp.models < 2) return@forEach
                val split = sp.rainDisagrees || sp.highsDisagree
                Text(
                    "$label, ${sp.models} models: high ${Format.temp(sp.highMin)} to ${Format.temp(sp.highMax)}, " +
                        "rain ${spreadMm(sp.rainMin)} to ${spreadMm(sp.rainMax)}" + if (split) " (they disagree)" else " (they agree)",
                    fontWeight = if (split) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            trust?.jacket?.takeIf { it.decided > 0 }?.let { js ->
                Text("Morning take-or-not call (rain, wind, cold) right on ${js.right} of ${js.decided} mornings lately (${Format.pct((js.share ?: 0.0) * 100)}).")
            }
            trust?.reports?.takeIf { it.reports > 0 }?.let { r ->
                val parts = listOfNotNull(
                    r.forecastShare?.let { "forecast agreed ${r.forecastRight} of ${r.forecastJudged}" },
                    r.radarShare?.let { "radar agreed ${r.radarRight} of ${r.radarJudged}" },
                )
                Text("Your ${r.reports} reports: ${parts.joinToString(", ")}.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun spreadMm(v: Double?) = when {
    v == null -> "–"
    v < 0.95 -> if (v < 0.05) "0" else "<1 mm"
    else -> "${v.roundToInt()} mm"
}

/** The band for a day [date] ahead of [today]; between learned leads, the next longer one is used. */
private fun bandFor(bands: Map<Int, Band>, today: java.time.LocalDate, date: String): Band? {
    val lead = runCatching { java.time.temporal.ChronoUnit.DAYS.between(today, java.time.LocalDate.parse(date)).toInt() }.getOrNull() ?: return null
    if (lead < 0) return null
    return bands.keys.filter { it >= lead }.minOrNull()?.let { bands[it] }
}

@Composable
private fun PlacePicker(state: HomeState, onSelect: (Long) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        // White, because it sits on the sky picture.
        TextButton(onClick = { open = true }, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
            Icon(Icons.Filled.LocationOn, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text(state.place?.name ?: "Choose a place", style = MaterialTheme.typography.titleLarge)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = "Change place")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.places.forEach { p ->
                DropdownMenuItem(
                    text = { Text(listOfNotNull(p.name, p.region ?: p.country).distinct().joinToString(", ")) },
                    onClick = { open = false; onSelect(p.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriggerRow(triggers: List<Trigger>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        triggers.forEach { t ->
            val (bg, fg) = when (t.kind) {
                TriggerKind.RAIN_SOON -> Color(0xFF1E5AA8) to Color.White
                TriggerKind.TOO_HOT -> Color(0xFFFFDAD6) to Color(0xFF8C1D18)
                TriggerKind.TOO_COLD -> ClearBlueContainer to OnClearBlueContainer
            }
            Box(
                Modifier.clip(RoundedCornerShape(16.dp)).background(bg).padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(t.text, color = fg, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** The cloud layers now, and what low cloud or a clear night will do to the temperature. */
@Composable
private fun CloudLines(f: Forecast, zone: ZoneId) {
    val now = System.currentTimeMillis() / 1000
    val hour = f.hourly.firstOrNull { it.time + 3600 > now }
    val layers = app.weathertrack.core.cloud.CloudStory.layers(hour)
    val lines = app.weathertrack.core.cloud.CloudStory.lines(f.hourly, now, zone)
    if (layers == null && lines.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        layers?.let { Text("Cloud: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
    }
}

/** Big changes in the forecast since this morning, e.g. "Rain at 3 pm up from 20% to 60% since 7 am". */
@Composable
private fun ChangeLines(changes: List<app.weathertrack.core.sources.ForecastChange>, zone: ZoneId) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Forecast changed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        changes.forEach { Text(it.text(zone), style = MaterialTheme.typography.bodyMedium) }
    }
}

/** "Tokyo 2:52 PM, 4 h behind" style line for another time zone. */
private fun secondClock(name: String, other: ZoneId): String {
    val now = java.time.Instant.now()
    val here = java.time.ZoneId.systemDefault().rules.getOffset(now).totalSeconds
    val there = other.rules.getOffset(now).totalSeconds
    val diff = (there - here) / 3600.0
    val h = if (diff % 1.0 == 0.0) "${kotlin.math.abs(diff).toInt()} h" else String.format(java.util.Locale.US, "%.1f h", kotlin.math.abs(diff))
    val rel = when {
        diff > 0 -> "$h ahead"
        diff < 0 -> "$h behind"
        else -> "same time"
    }
    val day = java.time.LocalDate.now(other).let { d ->
        val local = java.time.LocalDate.now()
        if (d.isAfter(local)) " tomorrow" else if (d.isBefore(local)) " yesterday" else ""
    }
    return "$name ${Format.time(now.epochSecond, other)}$day, $rel"
}

@Composable
private fun HourStrip(f: Forecast, zone: ZoneId) {
    val now = System.currentTimeMillis() / 1000
    val hours = f.hourly.filter { it.time + 3600 > now }.take(24)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(hours) { h -> HourCell(h, zone) }
    }
}

@Composable
private fun HourCell(h: HourPoint, zone: ZoneId) {
    val prob = h.precipitationProbability ?: 0.0
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val tint = app.weathertrack.ui.tempColor(h.apparentTemperature ?: h.temperature, dark)
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            Modifier.width(72.dp)
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(tint, tint.copy(alpha = tint.alpha * 0.25f))))
                .padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(Format.hour(h.time, zone), style = MaterialTheme.typography.labelMedium)
            app.weathertrack.ui.WeatherIcon(h.weatherCode, h.isDay, size = 34.dp)
            Text(Format.temp(h.temperature), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            h.apparentTemperature?.let {
                Text("feels ${Format.temp(it)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val gust = h.windGusts ?: 0.0
            Row(verticalAlignment = Alignment.CenterVertically) {
                h.windDirection?.let { WindArrow(it, 12.dp); Spacer(Modifier.width(2.dp)) }
                Text(
                    (app.weathertrack.core.wind.Wind.compass8(h.windDirection)?.let { "$it " } ?: "") +
                        Format.kmh(h.windSpeed).removeSuffix(" km/h"),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "gust ${Format.kmh(h.windGusts).removeSuffix(" km/h")}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (gust >= 40) FontWeight.Bold else FontWeight.Normal,
                color = if (gust >= 40) Color(0xFFB3261E) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            h.humidity?.let {
                Text("hum ${Format.pct(it)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RainBar(prob, h.precipitation)
        }
    }
}

/** Rain chance as a blue fill along the bottom of an hour, with the amount when there is some. */
@Composable
private fun RainBar(prob: Double, mm: Double?) {
    val wet = prob >= 40
    Box(Modifier.fillMaxWidth().height(26.dp).background(Color(0x142F7DD1)), contentAlignment = Alignment.Center) {
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .fillMaxHeight((prob / 100.0).toFloat().coerceIn(0f, 1f))
                .background(Color(0xFF2F7DD1).copy(alpha = 0.25f + 0.5f * (prob / 100.0).toFloat().coerceIn(0f, 1f))),
        )
        Text(
            if ((mm ?: 0.0) >= 0.1) "${Format.pct(prob)} · ${String.format(java.util.Locale.US, "%.1f", mm)}" else Format.pct(prob),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (wet) FontWeight.Bold else FontWeight.Normal,
            color = if (prob >= 60) Color.White else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun DayRow(d: DayPoint, band: Band?, spread: app.weathertrack.core.accuracy.DaySpread? = null, humidity: DayHumidity? = null) {
    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Format.day(d.date), Modifier.width(64.dp), fontWeight = FontWeight.Medium)
            app.weathertrack.ui.WeatherIcon(d.weatherCode, true, size = 26.dp)
            Spacer(Modifier.width(6.dp))
            Text(WeatherCodes.describe(d.weatherCode), Modifier.weight(1f))
            Text(Format.pct(d.precipitationProbabilityMax), Modifier.width(48.dp))
            Text("UV ${Format.uv(d.uvIndexMax)}", Modifier.width(48.dp))
            Text("${Format.temp(d.temperatureMin)} / ${Format.temp(d.temperatureMax)}")
        }
        if (humidity != null) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Spacer(Modifier.width(64.dp))
                Text(
                    "Humidity ${Format.range(humidity.min, humidity.max, Format::pct)}" + (humidity.dewPoint?.let { " · dew point ${Format.temp(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val high = d.temperatureMax
        if (band != null && high != null && band.confidence != Confidence.UNKNOWN) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(64.dp))
                Text(
                    "High likely ${Format.range(high + band.low, high + band.high, Format::temp, " to ")}",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ConfidenceTag(band.confidence)
            }
        }
        if (spread != null && (spread.rainDisagrees || spread.highsDisagree)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Spacer(Modifier.width(64.dp))
                Text(
                    "Models split: " + listOfNotNull(
                        if (spread.highsDisagree) "highs ${Format.temp(spread.highMin)} to ${Format.temp(spread.highMax)}" else null,
                        if (spread.rainDisagrees) "rain ${spreadMm(spread.rainMin)} to ${spreadMm(spread.rainMax)} (${spread.wetModels} of ${spread.models} wet)" else null,
                    ).joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF8C5A00),
                )
            }
        }
        HorizontalDivider()
    }
    Spacer(Modifier.height(0.dp))
}

/** An arrow pointing the way the wind blows, for a wind coming from [fromDeg]. */
@Composable
private fun WindArrow(fromDeg: Double, size: androidx.compose.ui.unit.Dp) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    androidx.compose.foundation.Canvas(Modifier.size(size).rotate((fromDeg + 180).toFloat())) {
        // An upward arrow, rotated so it points downwind.
        val w = this.size.width; val h = this.size.height
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w / 2, 0f); lineTo(w * 0.9f, h * 0.45f); lineTo(w * 0.6f, h * 0.45f); lineTo(w * 0.6f, h)
            lineTo(w * 0.4f, h); lineTo(w * 0.4f, h * 0.45f); lineTo(w * 0.1f, h * 0.45f); close()
        }
        drawPath(path, color)
    }
}
