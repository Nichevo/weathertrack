package app.weathertrack.core.kit

import app.weathertrack.core.jacket.JacketCalculator
import app.weathertrack.core.jacket.JacketThresholds
import app.weathertrack.core.jacket.Verdict
import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.model.QuarterHourPoint
import app.weathertrack.core.outdoor.UvBurn
import kotlin.math.roundToInt

/** The things worth taking out, in the order they are shown. */
enum class KitItem(val label: String, val icon: String) {
    RAIN_JACKET("Rain jacket", "🧥"),
    UMBRELLA("Umbrella", "☂"),
    WINDBREAKER("Windbreaker", "🌬"),
    WARM_JACKET("Warm jacket", "🧣"),
    HAT("Hat", "🧢"),
    SUNBLOCK("Sunblock", "🧴"),
}

/**
 * One item's call. [level] is take (YES), maybe, or not needed (NO). [blocked] marks an item that
 * would otherwise be needed but won't work, such as an umbrella in strong gusts. [short] fits a tile.
 */
data class KitCall(val item: KitItem, val level: Verdict, val short: String, val why: String, val blocked: Boolean = false)

data class Kit(
    val calls: List<KitCall>,
    /** The most important thing to take, in words, or a "nothing needed" line. */
    val headline: String,
    /** The call the headline is about, if any. */
    val top: KitCall?,
    val start: Long,
    val end: Long,
    val maxGustKmh: Double?,
    val minFeelsLike: Double?,
    val maxUv: Double?,
    /** When UV is highest, and the first and last hour it is at least the "maybe" level (epoch seconds). */
    val uvPeakAt: Long? = null,
    val uvFrom: Long? = null,
    val uvTo: Long? = null,
) {
    fun call(item: KitItem): KitCall = calls.first { it.item == item }
    /** Items to take (and maybes), for a one-line "Take:" summary. */
    val take: List<KitCall> get() = calls.filter { it.level != Verdict.NO && !it.blocked }
    /** A few words for small spaces (widget badge, lock-screen line). */
    val shortLabel: String get() {
        val t = top ?: return "Nothing extra"
        val name = when {
            t.item == KitItem.RAIN_JACKET && !call(KitItem.UMBRELLA).blocked && t.level == Verdict.YES -> "Umbrella/jacket"
            t.item == KitItem.HAT && t.short == "Warm hat" -> "Warm hat"
            t.item == KitItem.HAT -> "Sun hat"
            else -> t.item.label
        }
        return if (t.level == Verdict.MAYBE) "Maybe ${name.replaceFirstChar { it.lowercase() }}" else name
    }
    /** The overall level: the strongest call. */
    val verdict: Verdict get() = take.maxOfOrNull { it.level } ?: Verdict.NO
}

/**
 * Thresholds for the kit. Rain and cold follow the jacket call's settings, so the two never disagree.
 * Gusts at or above [umbrellaMaxGust] turn an umbrella inside out; a windbreaker is for wind that
 * makes it feel cold, not for a warm breeze.
 */
data class KitThresholds(
    val jacket: JacketThresholds = JacketThresholds(),
    val umbrellaMaxGust: Double = 35.0,
    val windbreakerWindYes: Double = 25.0,
    val windbreakerWindMaybe: Double = 18.0,
    /** Above this feels-like, wind is just a breeze. */
    val windbreakerMaxFeels: Double = 18.0,
    val warmHatFeels: Double = 4.0,
    val uvYes: Double = 6.0,
    val uvMaybe: Double = 3.0,
)

object KitAdvisor {
    /**
     * What to take for the hours from [start] to [end] (epoch seconds). The hour holding [start] counts.
     * [quarterHours] adds the 15-minute nowcast so rain starting soon is caught.
     */
    fun evaluate(
        hours: List<HourPoint>, start: Long, end: Long,
        quarterHours: List<QuarterHourPoint> = emptyList(),
        t: KitThresholds = KitThresholds(),
        skinType: Int = 2,
    ): Kit {
        val window = hours.filter { it.time + 3600 > start && it.time < end }
        val maxProb = window.mapNotNull { it.precipitationProbability }.maxOrNull()
        val totalRain = window.mapNotNull { it.precipitation }.takeIf { it.isNotEmpty() }?.sum()
        val maxGust = window.mapNotNull { it.windGusts }.maxOrNull()
        val maxWind = window.mapNotNull { it.windSpeed }.maxOrNull()
        val minFeels = window.mapNotNull { it.apparentTemperature }.minOrNull()
        val nowcastRain = quarterHours.any { it.time + 900 > start && it.time < end && (it.precipitation ?: 0.0) >= JacketCalculator.NOWCAST_RAIN_MM }
        // UV only counts in daylight hours; Open-Meteo's UV index already allows for cloud.
        val uvHours = window.filter { it.isDay != false && it.uvIndex != null }
        val maxUvHour = uvHours.maxByOrNull { it.uvIndex!! }
        val maxUv = maxUvHour?.uvIndex

        val j = t.jacket
        var rain = maxOf(above(maxProb, j.rainProbabilityYes, j.rainProbabilityMaybe), above(totalRain, j.rainTotalMmYes, j.rainTotalMmMaybe))
        if (nowcastRain) rain = Verdict.YES
        val windy = maxGust != null && maxGust >= t.umbrellaMaxGust
        val rainWhy = buildList {
            maxProb?.let { add("${it.roundToInt()}% chance of rain") }
            totalRain?.takeIf { it > 0 }?.let { add(String.format(java.util.Locale.US, "%.1f mm", it)) }
            if (nowcastRain) add("rain on the 15-minute forecast")
        }.joinToString(", ").ifEmpty { "No rain expected" }

        val rainJacket = when {
            rain == Verdict.NO -> KitCall(KitItem.RAIN_JACKET, Verdict.NO, "Not needed", "Dry: $rainWhy")
            windy -> KitCall(KitItem.RAIN_JACKET, rain, if (rain == Verdict.YES) "Yes" else "Maybe",
                "$rainWhy, and gusts to ${maxGust!!.roundToInt()} km/h")
            else -> KitCall(KitItem.RAIN_JACKET, rain, if (rain == Verdict.YES) "Yes, or umbrella" else "Maybe", rainWhy)
        }
        val umbrella = when {
            rain == Verdict.NO -> KitCall(KitItem.UMBRELLA, Verdict.NO, "Not needed", "Dry")
            windy -> KitCall(KitItem.UMBRELLA, Verdict.NO, "Too windy",
                "Gusts to ${maxGust!!.roundToInt()} km/h would turn it inside out", blocked = true)
            else -> KitCall(KitItem.UMBRELLA, rain, if (rain == Verdict.YES) "Yes" else "Maybe",
                "$rainWhy, light enough wind" + (maxGust?.let { " (gusts ${it.roundToInt()} km/h)" } ?: ""))
        }

        val cold = below(minFeels, j.feelsLikeYes, j.feelsLikeMaybe)
        val warmJacket = if (cold == Verdict.NO) {
            KitCall(KitItem.WARM_JACKET, Verdict.NO, minFeels?.let { "No, feels ${it.roundToInt()}°" } ?: "Not needed", "Mild")
        } else {
            KitCall(KitItem.WARM_JACKET, cold, if (cold == Verdict.YES) "Yes, feels ${minFeels!!.roundToInt()}°" else "Maybe, feels ${minFeels!!.roundToInt()}°",
                "Feels like ${minFeels.roundToInt()}° at the coldest")
        }

        // Wind that makes it feel cool: mean wind, or gusts as a stand-in when the mean is light.
        val windLevel = maxOf(
            above(maxWind, t.windbreakerWindYes, t.windbreakerWindMaybe),
            above(maxGust, j.gustKmhYes, j.gustKmhMaybe),
        )
        val coolEnough = minFeels == null || minFeels <= t.windbreakerMaxFeels
        val windText = listOfNotNull(maxWind?.let { "wind ${it.roundToInt()} km/h" }, maxGust?.let { "gusts ${it.roundToInt()}" }).joinToString(", ")
        val windbreaker = when {
            windLevel == Verdict.NO -> KitCall(KitItem.WINDBREAKER, Verdict.NO, "Not needed", "Light wind" + (windText.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""))
            !coolEnough -> KitCall(KitItem.WINDBREAKER, Verdict.NO, "Warm breeze", "Windy ($windText) but feels ${minFeels!!.roundToInt()}°")
            rainJacket.level == Verdict.YES -> KitCall(KitItem.WINDBREAKER, Verdict.NO, "Rain jacket covers it", "Windy ($windText); a rain jacket keeps the wind out too")
            warmJacket.level == Verdict.YES -> KitCall(KitItem.WINDBREAKER, Verdict.NO, "Warm jacket covers it", "Windy ($windText); wear a windproof warm jacket")
            else -> KitCall(KitItem.WINDBREAKER, windLevel, if (windLevel == Verdict.YES) "Yes" else "Maybe",
                "Cool and windy: $windText" + (minFeels?.let { ", feels ${it.roundToInt()}°" } ?: ""))
        }

        val sunLevel = above(maxUv, t.uvYes, t.uvMaybe)
        val uvHoursOver = uvHours.filter { (it.uvIndex ?: 0.0) >= t.uvMaybe }
        val burn = UvBurn.minutes(maxUv, skinType)
        val hat = when {
            minFeels != null && minFeels <= t.warmHatFeels ->
                KitCall(KitItem.HAT, Verdict.YES, "Warm hat", "Feels like ${minFeels.roundToInt()}°")
            sunLevel != Verdict.NO -> KitCall(KitItem.HAT, sunLevel, (if (sunLevel == Verdict.YES) "Sun hat" else "Maybe") + ", UV ${maxUv!!.roundToInt()}",
                "UV peaks at ${maxUv.roundToInt()}")
            else -> KitCall(KitItem.HAT, Verdict.NO, "Not needed", "Low UV")
        }
        // Sunblock follows UV only; thin skin types burn at lower UV, so they get a maybe from UV 2.
        val sunblockLevel = if (sunLevel == Verdict.NO && skinType <= 2 && (maxUv ?: 0.0) >= 2) Verdict.MAYBE else sunLevel
        val sunblock = if (sunblockLevel == Verdict.NO) {
            KitCall(KitItem.SUNBLOCK, Verdict.NO, "Not needed", "Low UV")
        } else {
            KitCall(KitItem.SUNBLOCK, sunblockLevel, if (sunblockLevel == Verdict.YES) "Yes" else "Maybe",
                "UV up to ${maxUv!!.roundToInt()}" + (burn?.let { ", burn in about $it min" } ?: ""))
        }

        val calls = listOf(rainJacket, umbrella, windbreaker, warmJacket, hat, sunblock)
        val top = calls.filter { it.level != Verdict.NO && !it.blocked }
            .sortedWith(compareByDescending<KitCall> { it.level }.thenBy { PRIORITY.indexOf(it.item) }).firstOrNull()
        val headline = when {
            top == null -> "Nothing extra needed"
            top.item == KitItem.RAIN_JACKET && umbrella.blocked -> if (top.level == Verdict.YES) "Rain jacket, not umbrella" else "Maybe a rain jacket"
            top.item == KitItem.RAIN_JACKET -> if (top.level == Verdict.YES) "Rain jacket or umbrella" else "Maybe a rain jacket"
            top.item == KitItem.HAT && hat.short == "Warm hat" -> "Warm hat"
            top.level == Verdict.YES -> when (top.item) {
                KitItem.SUNBLOCK -> "Sunblock"
                KitItem.HAT -> "Sun hat"
                else -> "Take a ${top.item.label.lowercase()}"
            }
            else -> "Maybe a ${top.item.label.lowercase()}"
        }
        return Kit(calls, headline, top, start, end, maxGust, minFeels, maxUv,
            uvPeakAt = maxUvHour?.time, uvFrom = uvHoursOver.firstOrNull()?.time, uvTo = uvHoursOver.lastOrNull()?.time?.plus(3600))
    }

    private val PRIORITY = listOf(KitItem.RAIN_JACKET, KitItem.WARM_JACKET, KitItem.WINDBREAKER, KitItem.SUNBLOCK, KitItem.HAT, KitItem.UMBRELLA)

    private fun above(v: Double?, yes: Double, maybe: Double) = when {
        v == null -> Verdict.NO
        v >= yes -> Verdict.YES
        v >= maybe -> Verdict.MAYBE
        else -> Verdict.NO
    }

    private fun below(v: Double?, yes: Double, maybe: Double) = when {
        v == null -> Verdict.NO
        v <= yes -> Verdict.YES
        v <= maybe -> Verdict.MAYBE
        else -> Verdict.NO
    }
}
