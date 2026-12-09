package app.weathertrack.settings

import android.content.Context
import app.weathertrack.core.alerts.TriggerThresholds
import app.weathertrack.core.climate.DegreeDayBases
import app.weathertrack.core.jacket.JacketThresholds
import app.weathertrack.core.walk.WalkThresholds
import app.weathertrack.core.walk.WalkWindow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalTime

/** User settings. "Maybe" jacket levels are derived from the "yes" levels. */
data class AppSettings(
    // Jacket call: YES at these levels.
    val jacketRainChance: Int = 50,
    val jacketRainMm: Double = 0.5,
    val jacketGustKmh: Int = 45,
    val jacketFeelsLike: Int = 11,
    // Triggers
    val hotFeelsLike: Int = 27,
    val coldFeelsLike: Int = 5,
    val rainSoonMinutes: Int = 30,
    // Notifications
    val notifyRainSoon: Boolean = false,
    val notifyHot: Boolean = false,
    val notifyCold: Boolean = false,
    val notifyMorning: Boolean = false,
    val morningTime: LocalTime = LocalTime.of(7, 0),
    val quietStart: LocalTime = LocalTime.of(22, 0),
    val quietEnd: LocalTime = LocalTime.of(7, 0),
    // Background refresh of all saved places, in minutes.
    val refreshMinutes: Int = 60,
    // Walks: two regular windows, local time.
    val walk1Start: LocalTime = LocalTime.of(6, 0),
    val walk1End: LocalTime = LocalTime.of(10, 0),
    val walk2Start: LocalTime = LocalTime.of(16, 0),
    val walk2End: LocalTime = LocalTime.of(21, 0),
    val petHotFeelsLike: Int = 24,
    val notifyWalks: Boolean = false,
    val walkLeadMinutes: Int = 30,
    val walkNotifyOnlyIfNotGood: Boolean = true,
    // Home heating and cooling: degree-day base temperatures, °C.
    val heatingBase: Int = 18,
    val coolingBase: Int = 22,
    // Cold nights, official warnings, sun.
    val notifyColdNight: Boolean = false,
    val coldNightTemp: Int = 2,
    val notifyWarnings: Boolean = false,
    /** Fitzpatrick skin type 1 (always burns) to 6, for UV burn time. */
    val skinType: Int = 2,
    /** Gusts (km/h) from which an umbrella is no use. */
    val umbrellaMaxGust: Int = 35,
    /** How open the garden is: "open", "partly" or "sheltered" (see Shelter). */
    val gardenShelter: String = "sheltered",
    // Weekly Dropbox backup (the app key and tokens live in their own private store).
    val backupWeekly: Boolean = false,
    /** Copy data to Dropbox for the web page (now.json after refreshes on Wi-Fi, data files daily). */
    val webSync: Boolean = false,
    /** Saved place whose local time shows on Today; -1 for none. */
    val clockPlaceId: Long = -1L,
    /** A quiet weather notification that shows on the lock screen. */
    val lockGlance: Boolean = false,
    /** NZ tide port for the tide card; empty picks the nearest one. */
    val tidePort: String = "",
    /** Detail kept for forecasts older than 30 days: "all", "hourly" or "3h" (see KeepOlder). */
    val keepOlder: String = "hourly",
    /** Use what your Chilly / Too warm taps say in place of the jacket and too-hot feels-like settings. */
    val learnComfort: Boolean = true,
    /** Learned from your taps (see Comfort.model); NaN when there aren't enough yet. */
    val learnedChilly: Double = Double.NaN,
    val learnedWarm: Double = Double.NaN,
) {
    /** The feels-like at or below which the jacket call says yes: learned if on and known, else your setting. */
    val jacketFeels: Double
        get() = if (learnComfort && !learnedChilly.isNaN()) learnedChilly else jacketFeelsLike.toDouble()

    /** The feels-like at or above which it's too hot for you. */
    val hotFeels: Double
        get() = if (learnComfort && !learnedWarm.isNaN()) learnedWarm else hotFeelsLike.toDouble()

    val degreeDayBases: DegreeDayBases
        get() = DegreeDayBases(heating = heatingBase.toDouble(), cooling = coolingBase.toDouble())

    val walkWindows: List<WalkWindow>
        get() = listOf(WalkWindow("Morning walk", walk1Start, walk1End), WalkWindow("Evening walk", walk2Start, walk2End))

    val walkThresholds: WalkThresholds
        get() = WalkThresholds(petHotFeelsLike = petHotFeelsLike.toDouble(), coldFeelsLike = coldFeelsLike.toDouble(),
            youWarmFeelsLike = if (learnComfort && !learnedWarm.isNaN()) learnedWarm else null)

    val jacketThresholds: JacketThresholds
        get() = JacketThresholds(
            rainProbabilityYes = jacketRainChance.toDouble(),
            rainProbabilityMaybe = (jacketRainChance - 25).coerceAtLeast(5).toDouble(),
            rainTotalMmYes = jacketRainMm,
            rainTotalMmMaybe = (jacketRainMm / 5).coerceAtLeast(0.1),
            gustKmhYes = jacketGustKmh.toDouble(),
            gustKmhMaybe = (jacketGustKmh - 10).toDouble(),
            feelsLikeYes = jacketFeels,
            feelsLikeMaybe = jacketFeels + 3,
        )

    /** What-to-take thresholds: rain and cold follow the jacket settings so the two agree. */
    val kitThresholds: app.weathertrack.core.kit.KitThresholds
        get() = app.weathertrack.core.kit.KitThresholds(jacket = jacketThresholds, umbrellaMaxGust = umbrellaMaxGust.toDouble())

    val triggerThresholds: TriggerThresholds
        get() = TriggerThresholds(
            hotFeelsLike = hotFeels,
            coldFeelsLike = coldFeelsLike.toDouble(),
            rainSoonMinutes = rainSoonMinutes,
        )

    val anyAlertOn: Boolean get() = notifyRainSoon || notifyHot || notifyCold || notifyWalks || notifyColdNight || notifyWarnings
}

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE).also { p ->
        // 1.12 widened the default walk windows (6–10 am, 4–9 pm). Move saved windows to them once;
        // they can still be changed in Settings afterwards.
        if (!p.getBoolean(WALKS_WIDENED, false)) {
            val d = AppSettings()
            p.edit()
                .putString("walk1_start", d.walk1Start.toString()).putString("walk1_end", d.walk1End.toString())
                .putString("walk2_start", d.walk2Start.toString()).putString("walk2_end", d.walk2End.toString())
                .putBoolean(WALKS_WIDENED, true)
                .apply()
        }
    }
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings

    val current: AppSettings get() = _settings.value

    fun update(change: (AppSettings) -> AppSettings) {
        val next = change(_settings.value)
        write(next)
        _settings.value = next
    }

    private fun read(): AppSettings {
        val d = AppSettings()
        fun time(key: String, def: LocalTime) = prefs.getString(key, null)?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: def
        return AppSettings(
            jacketRainChance = prefs.getInt("jacket_rain_chance", d.jacketRainChance),
            jacketRainMm = prefs.getFloat("jacket_rain_mm", d.jacketRainMm.toFloat()).toDouble(),
            jacketGustKmh = prefs.getInt("jacket_gust", d.jacketGustKmh),
            jacketFeelsLike = prefs.getInt("jacket_feels", d.jacketFeelsLike),
            hotFeelsLike = prefs.getInt("hot_feels", d.hotFeelsLike),
            coldFeelsLike = prefs.getInt("cold_feels", d.coldFeelsLike),
            rainSoonMinutes = prefs.getInt("rain_soon_minutes", d.rainSoonMinutes),
            notifyRainSoon = prefs.getBoolean("notify_rain_soon", d.notifyRainSoon),
            notifyHot = prefs.getBoolean("notify_hot", d.notifyHot),
            notifyCold = prefs.getBoolean("notify_cold", d.notifyCold),
            notifyMorning = prefs.getBoolean("notify_morning", d.notifyMorning),
            morningTime = time("morning_time", d.morningTime),
            quietStart = time("quiet_start", d.quietStart),
            quietEnd = time("quiet_end", d.quietEnd),
            refreshMinutes = prefs.getInt("refresh_minutes", d.refreshMinutes),
            walk1Start = time("walk1_start", d.walk1Start),
            walk1End = time("walk1_end", d.walk1End),
            walk2Start = time("walk2_start", d.walk2Start),
            walk2End = time("walk2_end", d.walk2End),
            petHotFeelsLike = prefs.getInt("pet_hot_feels", d.petHotFeelsLike),
            notifyWalks = prefs.getBoolean("notify_walks", d.notifyWalks),
            walkLeadMinutes = prefs.getInt("walk_lead_minutes", d.walkLeadMinutes),
            walkNotifyOnlyIfNotGood = prefs.getBoolean("walk_only_not_good", d.walkNotifyOnlyIfNotGood),
            heatingBase = prefs.getInt("heating_base", d.heatingBase),
            coolingBase = prefs.getInt("cooling_base", d.coolingBase),
            notifyColdNight = prefs.getBoolean("notify_cold_night", d.notifyColdNight),
            coldNightTemp = prefs.getInt("cold_night_temp", d.coldNightTemp),
            notifyWarnings = prefs.getBoolean("notify_warnings", d.notifyWarnings),
            skinType = prefs.getInt("skin_type", d.skinType),
            umbrellaMaxGust = prefs.getInt("umbrella_max_gust", d.umbrellaMaxGust),
            gardenShelter = prefs.getString("garden_shelter", d.gardenShelter) ?: d.gardenShelter,
            backupWeekly = prefs.getBoolean("backup_weekly", d.backupWeekly),
            webSync = prefs.getBoolean("web_sync", d.webSync),
            clockPlaceId = prefs.getLong("clock_place_id", d.clockPlaceId),
            lockGlance = prefs.getBoolean("lock_glance", d.lockGlance),
            tidePort = prefs.getString("tide_port", d.tidePort) ?: d.tidePort,
            keepOlder = prefs.getString("keep_older", d.keepOlder) ?: d.keepOlder,
            learnComfort = prefs.getBoolean("learn_comfort", d.learnComfort),
            learnedChilly = prefs.getFloat("learned_chilly", Float.NaN).toDouble(),
            learnedWarm = prefs.getFloat("learned_warm", Float.NaN).toDouble(),
        )
    }

    private fun write(s: AppSettings) {
        prefs.edit()
            .putInt("jacket_rain_chance", s.jacketRainChance)
            .putFloat("jacket_rain_mm", s.jacketRainMm.toFloat())
            .putInt("jacket_gust", s.jacketGustKmh)
            .putInt("jacket_feels", s.jacketFeelsLike)
            .putInt("hot_feels", s.hotFeelsLike)
            .putInt("cold_feels", s.coldFeelsLike)
            .putInt("rain_soon_minutes", s.rainSoonMinutes)
            .putBoolean("notify_rain_soon", s.notifyRainSoon)
            .putBoolean("notify_hot", s.notifyHot)
            .putBoolean("notify_cold", s.notifyCold)
            .putBoolean("notify_morning", s.notifyMorning)
            .putString("morning_time", s.morningTime.toString())
            .putString("quiet_start", s.quietStart.toString())
            .putString("quiet_end", s.quietEnd.toString())
            .putInt("refresh_minutes", s.refreshMinutes)
            .putString("walk1_start", s.walk1Start.toString())
            .putString("walk1_end", s.walk1End.toString())
            .putString("walk2_start", s.walk2Start.toString())
            .putString("walk2_end", s.walk2End.toString())
            .putInt("pet_hot_feels", s.petHotFeelsLike)
            .putBoolean("notify_walks", s.notifyWalks)
            .putInt("walk_lead_minutes", s.walkLeadMinutes)
            .putBoolean("walk_only_not_good", s.walkNotifyOnlyIfNotGood)
            .putInt("heating_base", s.heatingBase)
            .putInt("cooling_base", s.coolingBase)
            .putBoolean("notify_cold_night", s.notifyColdNight)
            .putInt("cold_night_temp", s.coldNightTemp)
            .putBoolean("notify_warnings", s.notifyWarnings)
            .putInt("skin_type", s.skinType)
            .putInt("umbrella_max_gust", s.umbrellaMaxGust)
            .putString("garden_shelter", s.gardenShelter)
            .putBoolean("backup_weekly", s.backupWeekly)
            .putBoolean("web_sync", s.webSync)
            .putLong("clock_place_id", s.clockPlaceId)
            .putBoolean("lock_glance", s.lockGlance)
            .putString("tide_port", s.tidePort)
            .putString("keep_older", s.keepOlder)
            .putBoolean("learn_comfort", s.learnComfort)
            .putFloat("learned_chilly", s.learnedChilly.toFloat())
            .putFloat("learned_warm", s.learnedWarm.toFloat())
            .apply()
    }

    private companion object {
        const val WALKS_WIDENED = "walks_widened_1_12"
    }
}
