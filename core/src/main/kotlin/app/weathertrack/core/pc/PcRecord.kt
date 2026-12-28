package app.weathertrack.core.pc

import app.weathertrack.core.map.RainOutlooks.distanceKm
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** A place the PC records. [forecastAt] is when it last stored a forecast for it, epoch ms (0 for never). */
data class PcPlace(val id: Long, val lat: Double, val lon: Double, val sources: Boolean, val forecastAt: Long)

/** The PC's note for the phone: whether it records, and what. */
data class PcStatus(val active: Boolean, val places: List<PcPlace>) {
    val lastAt: Long get() = places.maxOfOrNull { it.forecastAt } ?: 0L
}

/** One file the PC recorded: a table's rows for one place, issued on one UTC day. */
data class PcPart(val table: String, val day: String, val path: String, val fp: String)

data class PcSourceRow(
    val id: Long, val placeId: Long, val source: String, val issuedAt: Long, val time: Long, val temperature: Double?,
    val precipitation: Double?, val rainChance: Double?, val windSpeed: Double?, val cloudCover: Double?,
)

data class PcForecastRow(
    val pullId: Long, val placeId: Long, val issuedAt: Long, val validTime: Long, val leadHours: Int, val temperature: Double?,
    val apparentTemperature: Double?, val precipitationProbability: Double?, val precipitation: Double?, val weatherCode: Int?,
    val windSpeed: Double?, val windGusts: Double?, val windDirection: Double?, val uvIndex: Double?, val cloudCover: Double?,
    val humidity: Double?, val cloudCoverLow: Double?, val cloudCoverMid: Double?, val cloudCoverHigh: Double?,
)

/**
 * What the Windows app records for the places that aren't selected on the phone (desktop/recorder), and
 * what the phone can therefore leave to it. The PC's rows have ids below zero and the phone's are above
 * it, so they never replace each other, and the same row always has the same id.
 */
object PcRecord {
    /**
     * Older than this, the phone does everything itself again. The PC records every hour, so this is a PC
     * that has been asleep or off for a couple of rounds: overnight, say.
     */
    const val TRUST_MS = 3 * 3600_000L
    /** How often the phone reads the PC's note while a PC records: before each hourly run, so [TRUST_MS] can be short. */
    const val LOOK_EVERY_MS = 50 * 60_000L
    /** With no PC recording, or none for [GONE_MS], a look now and then is enough to notice one starting. */
    const val LOOK_RARELY_MS = 5 * 3600_000L + 40 * 60_000L
    private const val GONE_MS = 7 * 86_400_000L
    /** How often the phone still fetches a place the PC records. Runs come about hourly, so a little less counts. */
    const val OTHERS_EVERY_MS = 6 * 3600_000L
    private const val SLACK_MS = 20 * 60_000L
    /** "My location" can shift this far and stay the same place. */
    private const val SAME_KM = 25.0

    private val json = Json { ignoreUnknownKeys = true }
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false

    fun status(text: String): PcStatus? = runCatching {
        val o = json.parseToJsonElement(text).jsonObject
        PcStatus(o.bool("active"), (o["places"] as? JsonArray).orEmpty().mapNotNull { e ->
            val p = e as? JsonObject ?: return@mapNotNull null
            PcPlace(p.long("id") ?: return@mapNotNull null, p.num("lat") ?: return@mapNotNull null, p.num("lon") ?: return@mapNotNull null,
                p.bool("sources"), p.long("forecastAt") ?: 0L)
        })
    }.getOrNull()

    /** Whether the PC is keeping this place's record, so the phone needn't every hour. */
    fun covers(s: PcStatus?, placeId: Long, lat: Double, lon: Double, now: Long): Boolean {
        val p = s?.takeIf { it.active }?.places?.firstOrNull { it.id == placeId } ?: return false
        // A reinstalled phone numbers its places again, so the number alone isn't enough.
        return now - p.forecastAt < TRUST_MS && distanceKm(p.lat, p.lon, lat, lon) <= SAME_KM
    }

    /** How old the phone's copy of the PC's note may be before it reads it again. */
    fun lookEveryMs(s: PcStatus?, now: Long): Long =
        if (s != null && s.active && now - s.lastAt in 0 until GONE_MS) LOOK_EVERY_MS else LOOK_RARELY_MS

    /** Whether a covered place, last fetched at [lastAt], is due on the phone. */
    fun due(lastAt: Long?, now: Long): Boolean = lastAt == null || lastAt > now || now - lastAt >= OTHERS_EVERY_MS - SLACK_MS

    /** The PC's files of [table] for a place from [fromDay] (yyyy-MM-dd) on, newest first. */
    fun parts(manifest: String, table: String, placeId: Long, lat: Double, lon: Double, fromDay: String): List<PcPart> {
        val tables = json.parseToJsonElement(manifest).jsonObject["tables"] as? JsonObject
        val parts = (tables?.get(table) as? JsonObject)?.get("parts") as? JsonObject ?: return emptyList()
        return parts.mapNotNull { (key, e) ->
            val p = e as? JsonObject ?: return@mapNotNull null
            val day = key.substringBefore('_')
            if (p.long("place") != placeId || day < fromDay) return@mapNotNull null
            if (distanceKm(p.num("lat") ?: return@mapNotNull null, p.num("lon") ?: return@mapNotNull null, lat, lon) > SAME_KM) return@mapNotNull null
            PcPart(table, day, p.str("path") ?: return@mapNotNull null, p.str("fp") ?: return@mapNotNull null)
        }.sortedByDescending { it.day }
    }

    /** One CSV line's values by column name. The PC never writes quotes. */
    private class Line(private val columns: Map<String, Int>, private val cells: List<String>) {
        fun text(c: String): String = cells[columns.getValue(c)]
        fun long(c: String): Long = text(c).toLong()
        fun num(c: String): Double? = text(c).toDoubleOrNull()
    }

    private fun lines(csv: Sequence<String>): Sequence<Line> = sequence {
        val it = csv.iterator()
        if (!it.hasNext()) return@sequence
        val columns = it.next().split(',').withIndex().associate { (i, c) -> c to i }
        for (l in it) if (l.isNotEmpty()) yield(Line(columns, l.split(',')))
    }

    /**
     * The rows worth keeping on the phone: hours from [from] on, and for hours before [allRunsFrom] only the
     * latest forecast in each lead group. That is what the phone keeps of its own (see SourceHourDao.prune).
     */
    fun sourceRows(csv: Sequence<String>, from: Long, allRunsFrom: Long): List<PcSourceRow> {
        val rows = lines(csv).map {
            PcSourceRow(it.long("id"), it.long("place_id"), it.text("source"), it.long("issued_at"), it.long("time"), it.num("temperature"),
                it.num("precipitation"), it.num("rain_chance"), it.num("wind_speed"), it.num("cloud_cover"))
        }.filter { it.time >= from }
        val (old, recent) = rows.partition { it.time < allRunsFrom }
        return recent + old.groupBy { Triple(it.source, it.time, leadGroup(it.time - it.issuedAt)) }.values.map { g -> g.maxBy { it.issuedAt } }
    }

    private fun leadGroup(leadS: Long): Int {
        val h = leadS / 3600
        return when { h < 1 -> 0; h <= 3 -> 1; h <= 6 -> 2; h <= 12 -> 3; h <= 24 -> 4; else -> 5 }
    }

    /** Hours up to [maxLeadH] ahead: what Forecast check and the rain-chance record look at. */
    fun forecastRows(csv: Sequence<String>, maxLeadH: Int = 48): List<PcForecastRow> = lines(csv).map {
        PcForecastRow(it.long("pull_id"), it.long("place_id"), it.long("issued_at"), it.long("valid_time"), it.long("lead_hours").toInt(),
            it.num("temperature"), it.num("apparent_temperature"), it.num("precipitation_probability"), it.num("precipitation"),
            it.text("weather_code").toIntOrNull(), it.num("wind_speed"), it.num("wind_gusts"), it.num("wind_direction"), it.num("uv_index"),
            it.num("cloud_cover"), it.num("humidity"), it.num("cloud_cover_low"), it.num("cloud_cover_mid"), it.num("cloud_cover_high"))
    }.filter { it.leadHours in 0..maxLeadH }.toList()
}
