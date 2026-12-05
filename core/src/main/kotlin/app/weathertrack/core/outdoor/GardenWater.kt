package app.weathertrack.core.outdoor

import app.weathertrack.core.accuracy.RainLevel
import java.time.LocalDate
import kotlin.math.roundToInt

/** One day of rain and drying for the garden. Past days are Open-Meteo's best estimate; later ones are forecast. */
data class GardenDay(
    val date: LocalDate,
    val rainMm: Double?,
    /** Reference evapotranspiration (FAO ET₀), mm. */
    val et0Mm: Double?,
    /** Highest rain chance in the day, %, for forecast days. */
    val rainChance: Double? = null,
)

/** How open the garden is. A sheltered one catches less rain but also dries more slowly. */
enum class Shelter(val key: String, val label: String, val rainCatch: Double, val drying: Double) {
    OPEN("open", "Open", 1.0, 1.0),
    PARTLY("partly", "Partly sheltered", 0.85, 0.85),
    SHELTERED("sheltered", "Sheltered", 0.7, 0.7);

    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: SHELTERED }
}

enum class GardenStatus(val label: String) {
    WET("Well watered"), FINE("Fine"), DRYING("Drying out"), DRY("Dry: water soon"), VERY_DRY("Very dry: water it")
}

/** One day of the water balance: what fell (after shelter), what dried out, and the soil water left. */
data class GardenStep(val date: LocalDate, val rainMm: Double, val lossMm: Double, val waterMm: Double, val forecast: Boolean, val reported: Boolean)

data class GardenOutlook(
    val status: GardenStatus,
    /** Soil water today as a share of what the soil holds (0..1). */
    val fill: Double,
    /** Days since rain that counts (at least [Garden.USEFUL_RAIN_MM] reaching the beds, or a Rain/Heavy report). */
    val daysSinceRain: Int?,
    val lastRainDate: LocalDate?,
    val lastRainMm: Double?,
    /** Rain and drying over the last [pastDays] days, mm (shelter applied). */
    val pastRainMm: Double,
    val pastLossMm: Double,
    val pastDays: Int,
    /** Next forecast day with useful rain and its amount (before shelter) and chance. */
    val nextRainDate: LocalDate?,
    val nextRainMm: Double?,
    val nextRainChance: Double?,
    /** Would that rain bring the soil back above "fine"? */
    val nextRainEnough: Boolean,
    /** Soil water in 3 days if the forecast is right (0..1). */
    val fillIn3Days: Double?,
    val waterNow: Boolean,
    val steps: List<GardenStep>,
) {
    val summary: String get() = buildString {
        append(status.label)
        if (waterNow) append(". Give it about ${Garden.WATERING_MM.roundToInt()} mm (a good soak)")
    }
}

object Garden {
    /** Water the top of a typical garden bed holds that plants can easily use, mm. */
    const val CAPACITY_MM = 25.0
    /** Garden plants use a bit less than the reference lawn in ET₀. */
    const val CROP_FACTOR = 0.8
    /** Rain under this (after shelter) mostly wets leaves and evaporates. */
    const val USEFUL_RAIN_MM = 5.0
    const val WATERING_MM = 10.0
    /** A Rain or Heavy report on a day the model kept dry counts as this much rain. */
    private val REPORTED_MM = mapOf(RainLevel.RAIN to 4.0, RainLevel.HEAVY to 10.0)

    /** Rain against evaporation (ET₀) over the next [days] days, starting today. */
    fun watering(daily: List<app.weathertrack.core.model.DayPoint>, today: LocalDate, days: Int = 3): Watering? {
        val next = daily.filter { !LocalDate.parse(it.date).isBefore(today) }.take(days)
        if (next.size < days || next.any { it.et0 == null }) return null
        return Watering(next.sumOf { it.precipitationSum ?: 0.0 }, next.sumOf { it.et0 ?: 0.0 }, days)
    }

    /**
     * A simple soil bucket: start half full [days] before today (the past weeks soon outweigh the guess),
     * add rain caught, take away drying, cap at [CAPACITY_MM]. [reports] are your own rain reports by day;
     * a Rain or Heavy one tops up a day the model had dry.
     */
    fun outlook(
        days: List<GardenDay>, today: LocalDate, shelter: Shelter = Shelter.SHELTERED,
        reports: Map<LocalDate, RainLevel> = emptyMap(), pastDays: Int = 14,
    ): GardenOutlook? {
        val sorted = days.sortedBy { it.date }.filter { it.et0Mm != null }
        val past = sorted.filter { it.date.isBefore(today) }
        if (past.size < 7) return null
        var water = CAPACITY_MM / 2
        val steps = sorted.map { d ->
            val forecast = !d.date.isBefore(today)
            val model = d.rainMm ?: 0.0
            val rep = if (forecast) null else reports[d.date]?.let { REPORTED_MM[it] }
            val fell = maxOf(model, rep ?: 0.0)
            val caught = fell * shelter.rainCatch
            val loss = d.et0Mm!! * CROP_FACTOR * shelter.drying
            water = (water + caught - loss).coerceIn(0.0, CAPACITY_MM)
            GardenStep(d.date, caught, loss, water, forecast, rep != null && rep > model)
        }
        val pastSteps = steps.filter { !it.forecast }
        // Today's fill: the end of yesterday, less the part of today already gone (half a day).
        val todayStep = steps.firstOrNull { it.date == today }
        val start = pastSteps.last().waterMm
        val fill = ((todayStep?.let { (start - it.lossMm / 2).coerceAtLeast(0.0) } ?: start) / CAPACITY_MM).coerceIn(0.0, 1.0)

        val lastWet = pastSteps.lastOrNull { it.rainMm >= USEFUL_RAIN_MM || (it.reported && it.rainMm >= REPORTED_MM.getValue(RainLevel.RAIN) * shelter.rainCatch) }
        val recent = pastSteps.takeLast(pastDays)
        val upcoming = sorted.filter { !it.date.isBefore(today) }
        val next = upcoming.firstOrNull { (it.rainMm ?: 0.0) * shelter.rainCatch >= USEFUL_RAIN_MM && (it.rainChance ?: 100.0) >= 40 }
        val in3 = steps.firstOrNull { it.date == today.plusDays(2) }?.waterMm?.div(CAPACITY_MM)
        val status = when {
            fill >= 0.85 -> GardenStatus.WET
            fill >= 0.55 -> GardenStatus.FINE
            fill >= 0.35 -> GardenStatus.DRYING
            fill >= 0.15 -> GardenStatus.DRY
            else -> GardenStatus.VERY_DRY
        }
        val nextEnough = next != null && fill * CAPACITY_MM + (next.rainMm ?: 0.0) * shelter.rainCatch >= 0.55 * CAPACITY_MM
        // Water when it's dry and no useful rain is due within a day.
        val rainSoon = next != null && !next.date.isAfter(today.plusDays(1)) && nextEnough
        val waterNow = status >= GardenStatus.DRY && !rainSoon
        return GardenOutlook(
            status = status, fill = fill,
            daysSinceRain = lastWet?.let { (today.toEpochDay() - it.date.toEpochDay()).toInt() },
            lastRainDate = lastWet?.date, lastRainMm = lastWet?.rainMm,
            pastRainMm = recent.sumOf { it.rainMm }, pastLossMm = recent.sumOf { it.lossMm }, pastDays = recent.size,
            nextRainDate = next?.date, nextRainMm = next?.rainMm, nextRainChance = next?.rainChance,
            nextRainEnough = nextEnough, fillIn3Days = in3, waterNow = waterNow, steps = steps,
        )
    }
}
