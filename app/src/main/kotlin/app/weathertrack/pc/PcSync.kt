package app.weathertrack.pc

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import app.weathertrack.backup.DropboxBackup
import app.weathertrack.core.pc.PcPart
import app.weathertrack.core.pc.PcRecord
import app.weathertrack.core.pc.PcStatus
import app.weathertrack.data.WeatherRepository
import app.weathertrack.data.db.AppDatabase
import app.weathertrack.data.db.ForecastHourEntity
import app.weathertrack.data.db.PlaceEntity
import app.weathertrack.data.db.SourceHourEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream

/**
 * The phone's side of the Windows app's recording (see [PcRecord] and docs/WINDOWS.md). It decides which
 * places can be left to the PC, and brings a place's record from Dropbox into this database. Nothing
 * here writes to Dropbox.
 */
class PcSync(
    private val context: Context,
    private val db: AppDatabase,
    private val backup: DropboxBackup,
    /** True on Wi-Fi or another unmetered network. */
    private val unmetered: () -> Boolean,
) {
    private val prefs = context.getSharedPreferences("pc_record", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var manifest: Pair<Long, String>? = null

    /** The PC's last note to the phone, or null if no PC has ever recorded. */
    fun status(): PcStatus? = prefs.getString(STATUS, null)?.let { PcRecord.status(it) }

    fun covers(place: PlaceEntity): Boolean =
        backup.status().connected && PcRecord.covers(status(), place.id, place.latitude, place.longitude, System.currentTimeMillis())

    /** Whether the hourly run should fetch a place's forecast: always, unless the PC covers it and 6 hours haven't passed. */
    suspend fun due(place: PlaceEntity): Boolean = !covers(place) || PcRecord.due(
        db.rawPullDao().lastFetchedAt(place.id, WeatherRepository.SOURCE, WeatherRepository.ENDPOINT_FORECAST), System.currentTimeMillis(),
    )

    /**
     * Reads the PC's note again if the last look is older than [maxAgeMs]: by default about hourly while a PC
     * records, so a PC that went to sleep is noticed within a few hours. Any trouble leaves the last one in place.
     */
    suspend fun look(maxAgeMs: Long = PcRecord.lookEveryMs(status(), System.currentTimeMillis())) = withContext(Dispatchers.IO) {
        if (!backup.status().connected || System.currentTimeMillis() - prefs.getLong(LOOKED_AT, 0L) in 0 until maxAgeMs) return@withContext
        runCatching {
            val text = fetchText(backup.accessToken(), "$ROOT/status.json")
            val places = text?.let { PcRecord.status(it) }?.places.orEmpty().map { it.id.toString() }
            prefs.edit().putLong(LOOKED_AT, System.currentTimeMillis()).putStringSet(WAITING, waiting() + places).apply {
                if (text == null) remove(STATUS) else putString(STATUS, text)
            }.apply()
        }.onFailure { Log.w(TAG, "Couldn't read the PC's status", it) }
    }

    /** Places the PC has recorded since their record was last brought here. */
    private fun waiting(): Set<String> = prefs.getStringSet(WAITING, emptySet()).orEmpty()

    /** Forgets everything about the PC, after connecting to what may be another Dropbox. */
    fun forget() {
        manifest = null
        prefs.edit().clear().apply()
    }

    /**
     * Adds the PC's record of [place] from the last two months to this database, newest day first, leaving out files
     * it already has. On mobile data only the last few days. Returns how many files were added.
     */
    suspend fun bring(place: PlaceEntity): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            val at = "brought_${place.id}"
            if (!backup.status().connected || now - prefs.getLong(at, 0L) in 0 until BRING_EVERY_MS) return@withLock 0
            look(BRING_EVERY_MS)
            val id = place.id.toString()
            if (id !in waiting()) return@withLock 0
            val token = backup.accessToken()
            val list = manifest?.takeIf { now - it.first in 0 until MANIFEST_MS }?.second
                ?: fetchText(token, "$ROOT/manifest.json")?.also { manifest = now to it } ?: return@withLock 0
            val wifi = unmetered()
            val from = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().minusDays(if (wifi) DAYS else MOBILE_DAYS).toString()
            val have = prefs.getStringSet("have_${place.id}", emptySet()).orEmpty().toMutableSet()
            var added = 0
            val parts = TABLES.flatMap { PcRecord.parts(list, it, place.id, place.latitude, place.longitude, from) }.sortedByDescending { it.day }
            for (part in parts) {
                currentCoroutineContext().ensureActive()
                val name = "${part.table}/${part.day}:"
                if (name + part.fp in have) continue
                if (!add(token, part, now / 1000)) continue
                have.removeAll { it.startsWith(name) }
                have += name + part.fp
                // Kept after each file, so a run cut short carries on next time. A copy, as Android asks.
                prefs.edit().putStringSet("have_${place.id}", have.toSet()).apply()
                added++
            }
            // Everything is here, and the PC has stopped recording this place: nothing more to look for.
            val done = wifi && status()?.places.orEmpty().none { it.id == place.id }
            prefs.edit().putLong(at, now).putStringSet(WAITING, if (done) waiting() - id else waiting()).apply()
            added
        }
    }

    /** False if the file isn't there: the list was newer or older than it, and the next one settles that. */
    private suspend fun add(token: String, part: PcPart, now: Long): Boolean {
        val file = File.createTempFile("pc-record", ".csv.gz", context.cacheDir)
        try {
            if (!backup.downloadIfThere(token, part.path, file)) return false
            GZIPInputStream(file.inputStream().buffered()).bufferedReader().use { r -> store(part.table, r.lineSequence(), now) }
            return true
        } finally {
            file.delete()
        }
    }

    /** Stores one file's rows. A row that is already here has the same id, so storing it twice changes nothing. */
    internal suspend fun store(table: String, csv: Sequence<String>, now: Long) {
        if (table == "source_hour") {
            val rows = PcRecord.sourceRows(csv, from = now - DAYS * 86_400, allRunsFrom = now - ALL_RUNS_DAYS * 86_400).map {
                SourceHourEntity(it.id, it.placeId, it.source, it.issuedAt, it.time, it.temperature, it.precipitation, it.rainChance, it.windSpeed, it.cloudCover)
            }
            db.withTransaction { db.sourceHourDao().insertNew(rows) }
        } else {
            val rows = PcRecord.forecastRows(csv).map {
                ForecastHourEntity(
                    pullId = it.pullId, placeId = it.placeId, issuedAt = it.issuedAt, validTime = it.validTime, leadHours = it.leadHours,
                    temperature = it.temperature, apparentTemperature = it.apparentTemperature, precipitationProbability = it.precipitationProbability,
                    precipitation = it.precipitation, weatherCode = it.weatherCode, windSpeed = it.windSpeed, windGusts = it.windGusts,
                    windDirection = it.windDirection, uvIndex = it.uvIndex, cloudCover = it.cloudCover, humidity = it.humidity,
                    cloudCoverLow = it.cloudCoverLow, cloudCoverMid = it.cloudCoverMid, cloudCoverHigh = it.cloudCoverHigh,
                )
            }
            db.withTransaction { db.forecastDao().insertHours(rows) }
        }
    }

    /** The text of a small file, or null if it isn't there. */
    private fun fetchText(token: String, path: String): String? {
        val file = File.createTempFile("pc-record", ".json", context.cacheDir)
        try {
            return if (backup.downloadIfThere(token, path, file)) file.readText() else null
        } finally {
            file.delete()
        }
    }

    companion object {
        private const val TAG = "PcSync"
        private const val ROOT = "/pc"
        private const val STATUS = "status"
        private const val LOOKED_AT = "looked_at"
        private const val WAITING = "waiting"
        private val TABLES = listOf("source_hour", "forecast_hour")
        private const val BRING_EVERY_MS = 50 * 60_000L
        private const val MANIFEST_MS = 10 * 60_000L
        /** Scores look back 60 days. */
        private const val DAYS = 62L
        private const val MOBILE_DAYS = 2L
        /** As the phone keeps its own (see SourceRepository). */
        private const val ALL_RUNS_DAYS = 7L
    }
}
