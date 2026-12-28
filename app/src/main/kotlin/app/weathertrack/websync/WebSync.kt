package app.weathertrack.websync

import android.content.Context
import android.net.ConnectivityManager
import app.weathertrack.backup.DropboxBackup
import app.weathertrack.core.util.SyncWindow
import app.weathertrack.data.db.AppDatabase
import app.weathertrack.export.DataExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * "Sync to web": copies the data to the Dropbox app folder in a shape the web page (web/ in the repo)
 * reads straight from the browser. Everything goes under /web:
 *
 * - now.json: what Today shows, for every saved place (see [NowSnapshot]), after each refresh on Wi-Fi;
 * - data/<table>/<part>.csv.gz: every table, split by UTC day or month for the big ones, whole for the rest;
 * - summary/<name>.csv.gz: small pre-aggregated tables for the Forecast check page;
 * - manifest.json: each file's rows and fingerprint, so the browser only downloads what changed;
 * - latest.db.gz: the whole database, once a day.
 *
 * A part already in Dropbox is never replaced by a smaller one, so forecasts the phone later thins out
 * (older than 30 days) or source hours it prunes (older than 7 days) stay in full in Dropbox.
 */
class WebSync(
    private val context: Context,
    private val db: AppDatabase,
    private val backup: DropboxBackup,
    private val exporter: DataExporter,
) {
    private val prefs = context.getSharedPreferences("websync", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val stateFile get() = File(context.filesDir, "websync-manifest.json")

    data class Status(val lastNowAtMs: Long, val lastDataAtMs: Long, val lastResult: String?, val uploadedBytes: Long, val files: Int)

    fun status(): Status {
        val st = runCatching { readLocalState() }.getOrNull()
        return Status(
            prefs.getLong(LAST_NOW, 0L), prefs.getLong(LAST_DATA, 0L), prefs.getString(LAST_RESULT, null),
            st?.values?.sumOf { t -> t.values.sumOf { it.bytes } } ?: 0L, st?.values?.sumOf { it.size } ?: 0,
        )
    }

    /** When each half last worked (epoch ms, 0 for never), and the last data sync's error if it failed. */
    data class Worked(val nowAtMs: Long, val dataAtMs: Long, val error: String?)

    fun lastWorked(): Worked {
        // Starting again (another sign-in, a restore) isn't a failure: the days are counted from then.
        val reset = prefs.getLong(RESET_AT, 0L)
        return Worked(
            maxOf(prefs.getLong(LAST_NOW, 0L), reset), maxOf(prefs.getLong(LAST_DATA, 0L), reset),
            prefs.getString(LAST_RESULT, null)?.takeIf { it.startsWith("Failed") },
        )
    }

    /** True on Wi-Fi or another unmetered network. */
    fun unmetered(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.activeNetwork != null && !cm.isActiveNetworkMetered
    }

    /** Uploads now.json. Skipped if one went up in the last [minGapMs] unless [force]. */
    suspend fun pushNow(build: suspend () -> String, force: Boolean = false, minGapMs: Long = 5 * 60_000L): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!force && System.currentTimeMillis() - prefs.getLong(LAST_NOW, 0L) < minGapMs) return@withContext Result.success(Unit)
            runCatching {
                val text = build()
                backup.uploadBytes(backup.accessToken(), text.toByteArray(Charsets.UTF_8), "$ROOT/now.json")
                prefs.edit().putLong(LAST_NOW, System.currentTimeMillis()).apply()
            }
        }

    /**
     * Uploads every table part that changed, the summaries, the manifest and (once a day) latest.db.gz.
     * Stops after about [budgetMs] and returns false in the pair if there is more to do, so a long first
     * sync carries on in the next run. The manifest is saved after every file, so nothing is sent twice.
     */
    suspend fun syncData(budgetMs: Long = 7 * 60_000L, includeDb: Boolean = true, progress: (String) -> Unit = {}): Result<Pair<String, Boolean>> =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val started = System.currentTimeMillis()
                val result = runCatching {
                    val token = backup.accessToken()
                    val state = loadState(token)
                    val tmp = File(context.cacheDir, "websync").apply { mkdirs() }
                    var sent = 0
                    var sentBytes = 0L
                    var finished = true
                    val columns = TABLES.associate { it.name to columnsOf(it.name) }
                    outer@ for (spec in TABLES) {
                        val parts = state.getOrPut(spec.name) { mutableMapOf() }
                        for (cand in candidates(spec, parts)) {
                            if (System.currentTimeMillis() - started > budgetMs) { finished = false; break@outer }
                            val old = parts[cand.key]
                            if (old != null && old.fp == cand.fp) continue
                            // Never replace a fuller copy with a thinned or pruned one.
                            if (spec.grain != Grain.ALL && old != null && cand.rows < old.rows) continue
                            progress("${spec.name} ${cand.key}")
                            val file = File(tmp, "${spec.name}-${cand.key}.csv.gz")
                            try {
                                val (sql, args) = partSql(spec, cand.key)
                                val rows = exporter.queryCsvGz(sql, args, file)
                                val fp = if (spec.grain == Grain.ALL) "h:" + md5(file) else cand.fp
                                if (old != null && old.fp == fp) continue
                                backup.upload(token, file, "$ROOT/data/${spec.name}/${cand.key}.csv.gz")
                                parts[cand.key] = Part(rows.toLong(), fp, file.length(), System.currentTimeMillis())
                                sent++; sentBytes += file.length()
                                saveLocalState(state)
                            } finally {
                                file.delete()
                            }
                        }
                        if (finished) prefs.edit().putBoolean(FULL_SCAN_DONE + spec.name, true).apply()
                    }
                    if (finished) {
                        prefs.edit().putLong(LAST_COMPLETE, started).apply()
                        for ((name, sql) in SUMMARIES) {
                            progress("summary $name")
                            val file = File(tmp, "summary-$name.csv.gz")
                            try {
                                val since = System.currentTimeMillis() / 1000 - SUMMARY_DAYS * 86_400L
                                val rows = exporter.queryCsvGz(sql, Array(sql.count { it == '?' }) { since }, file)
                                backup.upload(token, file, "$ROOT/summary/$name.csv.gz")
                                state.getOrPut(SUMMARY_KEY) { mutableMapOf() }[name] =
                                    Part(rows.toLong(), "h:" + md5(file), file.length(), System.currentTimeMillis())
                                sentBytes += file.length()
                            } finally {
                                file.delete()
                            }
                        }
                    }
                    saveLocalState(state)
                    backup.uploadBytes(token, manifestJson(state, columns, finished).toByteArray(Charsets.UTF_8), "$ROOT/manifest.json")
                    val dbDue = System.currentTimeMillis() - prefs.getLong(LAST_DB, 0L) > 20 * 3600_000L
                    if (finished && includeDb && dbDue) {
                        progress("latest.db.gz")
                        val file = File(tmp, "latest.db.gz")
                        try {
                            exporter.snapshotGzip(file)
                            backup.upload(token, file, "$ROOT/latest.db.gz")
                            sentBytes += file.length()
                            prefs.edit().putLong(LAST_DB, System.currentTimeMillis()).apply()
                        } finally {
                            file.delete()
                        }
                    }
                    val msg = "Sent $sent data file${if (sent == 1) "" else "s"} (${sentBytes / 1024} KB)" +
                        if (finished) "" else ". More to send; it carries on in the next run."
                    msg to finished
                }
                val edit = prefs.edit().putString(LAST_RESULT, result.fold({ it.first }, { "Failed: ${it.message}" }))
                if (result.isSuccess) edit.putLong(LAST_DATA, System.currentTimeMillis())
                edit.apply()
                result
            }
        }

    // ---- Tables and parts ----

    private enum class Grain { DAY, MONTH, ALL }

    /**
     * [timeCol] is epoch seconds. [appendOnly] tables only gain rows for recent times (rows are keyed by
     * when they were issued), so after a full pass only the parts since the last complete sync are re-checked.
     */
    private data class TableSpec(
        val name: String, val timeCol: String?, val grain: Grain, val appendOnly: Boolean = false,
        /** Rows brought in from the PC have an id below zero. They are in Dropbox already, under /pc, so they aren't sent back. */
        val idCol: String? = null,
    ) {
        val own: String get() = if (idCol == null) "1" else "$idCol >= 0"
    }

    private data class Candidate(val key: String, val rows: Long, val fp: String)

    private class Part(val rows: Long, val fp: String, val bytes: Long, val at: Long)

    private fun partExpr(spec: TableSpec): String = when (spec.grain) {
        Grain.DAY -> "strftime('%Y-%m-%d', ${spec.timeCol}, 'unixepoch')"
        Grain.MONTH -> "strftime('%Y-%m', ${spec.timeCol}, 'unixepoch')"
        Grain.ALL -> "'all'"
    }

    private fun candidates(spec: TableSpec, parts: Map<String, Part>): List<Candidate> {
        if (spec.grain == Grain.ALL) {
            // Small tables: the fingerprint is the file's own hash, worked out after writing it.
            return listOf(Candidate("all", 0, "?"))
        }
        val lastComplete = prefs.getLong(LAST_COMPLETE, 0L)
        val recheckOnly = spec.appendOnly && parts.isNotEmpty() && lastComplete > 0 && prefs.getBoolean(FULL_SCAN_DONE + spec.name, false)
        val where = " WHERE ${spec.own}" + if (recheckOnly) " AND ${spec.timeCol} >= ?" else ""
        val args: Array<Any?> =
            if (recheckOnly) arrayOf(SyncWindow.recheckFrom(lastComplete / 1000, byMonth = spec.grain == Grain.MONTH)) else emptyArray()
        val out = mutableListOf<Candidate>()
        db.openHelper.readableDatabase.query(
            "SELECT ${partExpr(spec)} AS p, COUNT(*) AS n, TOTAL(rowid) AS s FROM ${spec.name}$where GROUP BY p ORDER BY p", args,
        ).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0) ?: continue
                out += Candidate(key, c.getLong(1), "${c.getLong(1)}:${c.getDouble(2).toLong()}")
            }
        }
        return out
    }

    private fun partSql(spec: TableSpec, key: String): Pair<String, Array<Any?>> {
        if (spec.grain == Grain.ALL) return "SELECT * FROM ${spec.name}" to emptyArray()
        val start = when (spec.grain) {
            Grain.DAY -> LocalDate.parse(key)
            else -> LocalDate.parse("$key-01")
        }
        val end = if (spec.grain == Grain.DAY) start.plusDays(1) else start.plusMonths(1)
        val s = start.atStartOfDay().toEpochSecond(ZoneOffset.UTC)
        val e = end.atStartOfDay().toEpochSecond(ZoneOffset.UTC)
        return "SELECT * FROM ${spec.name} WHERE ${spec.own} AND ${spec.timeCol} >= ? AND ${spec.timeCol} < ?" to arrayOf(s, e)
    }

    /** Column names and SQLite types, so the browser reads every month with the same types. */
    private fun columnsOf(table: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        db.openHelper.readableDatabase.query("PRAGMA table_info($table)").use { c ->
            val n = c.getColumnIndex("name")
            val t = c.getColumnIndex("type")
            while (c.moveToNext()) {
                val name = c.getString(n)
                if (name != "body_gz") out += name to (c.getString(t) ?: "TEXT").uppercase()
            }
        }
        return out
    }

    // ---- Manifest ----

    private fun manifestJson(state: Map<String, Map<String, Part>>, columns: Map<String, List<Pair<String, String>>>, complete: Boolean): String =
        buildJsonObject {
            put("version", 1)
            put("generatedAt", System.currentTimeMillis())
            put("complete", complete)
            put("appVersion", runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull() ?: "")
            putJsonObject("tables") {
                for (spec in TABLES) {
                    putJsonObject(spec.name) {
                        put("grain", spec.grain.name.lowercase())
                        put("timeColumn", spec.timeCol ?: "")
                        putJsonArray("columns") {
                            columns[spec.name].orEmpty().forEach { (n, t) -> add(buildJsonObject { put("name", n); put("type", t) }) }
                        }
                        putJsonObject("parts") {
                            state[spec.name].orEmpty().toSortedMap().forEach { (k, p) ->
                                putJsonObject(k) {
                                    put("path", "data/${spec.name}/$k.csv.gz"); put("rows", p.rows); put("fp", p.fp)
                                    put("bytes", p.bytes); put("at", p.at)
                                }
                            }
                        }
                    }
                }
            }
            putJsonObject("summaries") {
                state[SUMMARY_KEY].orEmpty().toSortedMap().forEach { (k, p) ->
                    putJsonObject(k) {
                        put("path", "summary/$k.csv.gz"); put("rows", p.rows); put("fp", p.fp); put("bytes", p.bytes); put("at", p.at)
                    }
                }
            }
        }.toString()

    private fun loadState(token: String): MutableMap<String, MutableMap<String, Part>> {
        // An unreadable local copy (say, a full disk mid-write) falls back to the one in Dropbox.
        runCatching { readLocalState() }.getOrNull()?.let { return it }
        // A reinstalled phone picks up what is already in Dropbox rather than sending it all again.
        val f = File(context.cacheDir, "websync-remote-manifest.json")
        try {
            // Only "no such file" means starting from nothing. On any other problem the sync stops here and
            // is tried again, or it would overwrite the manifest and lose track of the older files.
            if (backup.downloadIfThere(token, "$ROOT/manifest.json", f)) {
                val root = json.parseToJsonElement(f.readText()).jsonObject
                val out = mutableMapOf<String, MutableMap<String, Part>>()
                (root["tables"] as? JsonObject)?.forEach { (table, t) ->
                    out[table] = partsFrom((t as? JsonObject)?.get("parts") as? JsonObject)
                }
                out[SUMMARY_KEY] = partsFrom(root["summaries"] as? JsonObject)
                return out
            }
        } finally {
            f.delete()
        }
        return mutableMapOf()
    }

    /** Forgets what was sent, after connecting to Dropbox again: it may be another account or an emptied folder. */
    fun forgetState() {
        stateFile.delete()
        val edit = prefs.edit().remove(LAST_COMPLETE).remove(LAST_DB).remove(LAST_NOW).remove(LAST_RESULT)
            .putLong(RESET_AT, System.currentTimeMillis())
        TABLES.forEach { edit.remove(FULL_SCAN_DONE + it.name) }
        edit.apply()
    }

    private fun readLocalState(): MutableMap<String, MutableMap<String, Part>>? {
        if (!stateFile.exists()) return null
        val root = json.parseToJsonElement(stateFile.readText()).jsonObject
        return root.mapValues { (_, v) -> partsFrom(v as? JsonObject) }.toMutableMap()
    }

    private fun partsFrom(o: JsonObject?): MutableMap<String, Part> {
        val out = mutableMapOf<String, Part>()
        o?.forEach { (k, v) ->
            val p = v as? JsonObject ?: return@forEach
            fun l(n: String) = (p[n] as? JsonPrimitive)?.longOrNull ?: 0L
            out[k] = Part(l("rows"), (p["fp"] as? JsonPrimitive)?.contentOrNull ?: "", l("bytes"), l("at"))
        }
        return out
    }

    private fun saveLocalState(state: Map<String, Map<String, Part>>) {
        val text = buildJsonObject {
            state.forEach { (table, parts) ->
                putJsonObject(table) {
                    parts.forEach { (k, p) ->
                        putJsonObject(k) { put("rows", p.rows); put("fp", p.fp); put("bytes", p.bytes); put("at", p.at) }
                    }
                }
            }
        }.toString()
        val tmp = File(stateFile.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(stateFile)
    }

    private fun md5(f: File): String {
        val d = MessageDigest.getInstance("MD5")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                d.update(buf, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val ROOT = "/web"
        private const val LAST_NOW = "last_now"
        private const val RESET_AT = "reset_at"
        private const val LAST_DATA = "last_data"
        private const val LAST_DB = "last_db"
        /** When the last sync that got through every table began. */
        private const val LAST_COMPLETE = "last_complete"
        private const val LAST_RESULT = "last_result"
        private const val FULL_SCAN_DONE = "full_scan_"
        private const val SUMMARY_KEY = "_summaries"
        private const val SUMMARY_DAYS = 400L

        private val TABLES = listOf(
            TableSpec("place", null, Grain.ALL),
            TableSpec("forecast_hour", "issued_at", Grain.DAY, appendOnly = true, idCol = "pull_id"),
            TableSpec("forecast_day", "issued_at", Grain.MONTH, appendOnly = true),
            TableSpec("source_hour", "issued_at", Grain.DAY, appendOnly = true, idCol = "id"),
            TableSpec("observed_hour", "valid_time", Grain.MONTH),
            TableSpec("previous_run_hour", "valid_time", Grain.MONTH),
            TableSpec("observed_day", null, Grain.ALL),
            TableSpec("climate_day", null, Grain.ALL),
            TableSpec("source_day", null, Grain.ALL),
            TableSpec("energy_day", null, Grain.ALL),
            TableSpec("user_report", null, Grain.ALL),
            TableSpec("feeling_report", null, Grain.ALL),
        )

        /**
         * Small tables for the Forecast check page. Each "?" is bound to the start of the last [SUMMARY_DAYS] days.
         * Lead groups match the app's Sources screen; "wet" is 0.1 mm or more in the hour.
         */
        private val SUMMARIES = listOf(
            // The first forecast issued at each lead (days ahead) for each day: the one you'd have planned with.
            "forecast_day_by_lead" to """
                SELECT f.place_id, f.date, f.lead_days, f.issued_at, f.weather_code, f.temperature_max, f.temperature_min,
                  f.precipitation_sum, f.precipitation_probability_max, f.wind_gusts_max, f.uv_index_max
                FROM forecast_day f JOIN (
                  SELECT place_id, date, lead_days, MIN(issued_at) AS first_issue FROM forecast_day
                  WHERE lead_days BETWEEN 0 AND 7 AND issued_at >= ? GROUP BY place_id, date, lead_days
                ) x ON f.place_id = x.place_id AND f.date = x.date AND f.lead_days = x.lead_days AND f.issued_at = x.first_issue
            """.trimIndent(),
            // How often it rained when the forecast gave each rain chance, by how far ahead.
            "rain_reliability" to """
                SELECT fh.place_id,
                  CASE WHEN fh.lead_hours <= 6 THEN '1-6 h' WHEN fh.lead_hours <= 24 THEN '7-24 h' ELSE '25-48 h' END AS lead,
                  CAST(fh.precipitation_probability / 10 AS INTEGER) * 10 AS chance_bucket,
                  COUNT(*) AS hours,
                  SUM(CASE WHEN o.precipitation >= 0.1 THEN 1 ELSE 0 END) AS wet_hours,
                  AVG(fh.precipitation_probability) AS mean_chance
                FROM forecast_hour fh JOIN observed_hour o ON o.place_id = fh.place_id AND o.valid_time = fh.valid_time
                WHERE fh.lead_hours BETWEEN 1 AND 48 AND fh.precipitation_probability IS NOT NULL AND o.precipitation IS NOT NULL
                  AND fh.valid_time >= ?
                GROUP BY fh.place_id, lead, chance_bucket
            """.trimIndent(),
            // Hourly misses by month and lead: temperature, wind and whether rain was called right.
            "hourly_error_by_lead" to """
                SELECT fh.place_id, strftime('%Y-%m', fh.valid_time, 'unixepoch') AS month,
                  CASE WHEN fh.lead_hours <= 3 THEN 3 WHEN fh.lead_hours <= 6 THEN 6 WHEN fh.lead_hours <= 12 THEN 12
                    WHEN fh.lead_hours <= 24 THEN 24 WHEN fh.lead_hours <= 48 THEN 48 WHEN fh.lead_hours <= 96 THEN 96 ELSE 168 END AS lead_max_h,
                  COUNT(*) AS hours,
                  AVG(ABS(fh.temperature - o.temperature)) AS temp_mae,
                  AVG(fh.temperature - o.temperature) AS temp_bias,
                  AVG(ABS(fh.wind_speed - o.wind_speed)) AS wind_mae,
                  AVG(ABS(fh.cloud_cover - o.cloud_cover)) AS cloud_mae,
                  AVG(CASE WHEN fh.precipitation_probability IS NULL OR o.precipitation IS NULL THEN NULL
                    WHEN (fh.precipitation_probability >= 50) = (o.precipitation >= 0.1) THEN 1.0 ELSE 0.0 END) AS rain_right,
                  AVG((fh.precipitation_probability / 100.0 - (CASE WHEN o.precipitation >= 0.1 THEN 1.0 ELSE 0.0 END)) *
                      (fh.precipitation_probability / 100.0 - (CASE WHEN o.precipitation >= 0.1 THEN 1.0 ELSE 0.0 END))) AS rain_brier
                FROM forecast_hour fh JOIN observed_hour o ON o.place_id = fh.place_id AND o.valid_time = fh.valid_time
                WHERE fh.lead_hours BETWEEN 1 AND 168 AND fh.valid_time >= ?
                GROUP BY fh.place_id, month, lead_max_h
            """.trimIndent(),
        )
    }
}
