package app.weathertrack.core.today

import app.weathertrack.core.model.HourPoint

/** The rain-and-temperature chart on Today: which hours it covers and the one-line summary under it. */
object DayGraph {
    /** An hour counts as wet at this chance or this much rain. */
    const val WET_CHANCE = 40.0
    const val WET_MM = 0.2

    data class Summary(
        /** First wet hour's start and last wet hour's end (epoch seconds), if any rain is likely. */
        val rainFrom: Long?,
        val rainTo: Long?,
        /** Rain forecast between those times, mm. */
        val rainMm: Double,
        val warmestAt: Long?,
        val warmest: Double?,
        val coolestAt: Long?,
        val coolest: Double?,
    )

    /** The hours from the one holding [now] to [span] hours later. */
    fun window(hours: List<HourPoint>, now: Long, span: Int = 24): List<HourPoint> =
        hours.filter { it.time + 3600 > now && it.time < now + span * 3600L }.sortedBy { it.time }

    fun wet(h: HourPoint) = (h.precipitationProbability ?: 0.0) >= WET_CHANCE || (h.precipitation ?: 0.0) >= WET_MM

    fun summary(window: List<HourPoint>): Summary {
        val wet = window.filter(::wet)
        val from = wet.firstOrNull()?.time
        val to = wet.lastOrNull()?.time?.plus(3600)
        val mm = if (from != null && to != null) window.filter { it.time in from until to }.sumOf { it.precipitation ?: 0.0 } else 0.0
        val warm = window.filter { it.temperature != null }.maxByOrNull { it.temperature!! }
        val cool = window.filter { it.temperature != null }.minByOrNull { it.temperature!! }
        return Summary(from, to, mm, warm?.time, warm?.temperature, cool?.time, cool?.temperature)
    }
}
