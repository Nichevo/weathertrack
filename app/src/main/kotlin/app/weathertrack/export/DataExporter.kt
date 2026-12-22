package app.weathertrack.export

import android.content.Context
import android.database.Cursor
import android.net.Uri
import app.weathertrack.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.OutputStreamWriter

/** Exports stored data as CSV (one table per file) or as a copy of the whole SQLite database. */
class DataExporter(private val context: Context, private val db: AppDatabase) {

    enum class Table(val sqlName: String, val label: String) {
        FORECAST_HOUR("forecast_hour", "Hourly forecasts as issued"),
        FORECAST_DAY("forecast_day", "Daily forecasts as issued"),
        OBSERVED_DAY("observed_day", "Observed daily history"),
        CLIMATE_DAY("climate_day", "Daily climate for the Home view"),
        ENERGY_DAY("energy_day", "Imported power use"),
        OBSERVED_HOUR("observed_hour", "Actual hours (for Forecast check)"),
        PREVIOUS_RUN_HOUR("previous_run_hour", "Earlier model runs (for Forecast check)"),
        USER_REPORT("user_report", "Your rain reports (dry, spitting, rain, heavy)"),
        SOURCE_HOUR("source_hour", "Every forecast source, hour by hour as issued"),
        SOURCE_DAY("source_day", "Each forecast source's record, day by day"),
        FEELING_REPORT("feeling_report", "Your chilly, too warm and pollen reports, with the weather then"),
        RAW_PULL("raw_pull", "Raw API responses (JSON)"),
        PLACE("place", "Places"),
    }

    /** Writes [table] as CSV to [uri]. Returns the number of data rows written. */
    suspend fun exportCsv(table: Table, uri: Uri): Int = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Can't open file for writing")
        var rows = 0
        BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8)).use { w ->
            db.openHelper.readableDatabase.query("SELECT * FROM ${table.sqlName}").use { c ->
                // Older raw responses are stored gzipped; the CSV always has the plain text in "body".
                val gzCol = c.columnNames.indexOf("body_gz")
                val bodyCol = c.columnNames.indexOf("body")
                val cols = (0 until c.columnCount).filter { it != gzCol }
                w.write(cols.joinToString(",") { csv(c.columnNames[it]) })
                w.newLine()
                while (c.moveToNext()) {
                    cols.forEachIndexed { k, i ->
                        if (k > 0) w.write(",")
                        if (i == bodyCol && gzCol >= 0 && c.getString(i).isNullOrEmpty() && !c.isNull(gzCol)) {
                            w.write(csv(app.weathertrack.core.storage.Storage.gunzip(c.getBlob(gzCol))))
                        } else {
                            w.write(cell(c, i))
                        }
                    }
                    w.newLine()
                    rows++
                }
            }
        }
        rows
    }

    /** Copies the whole database to [uri]. Returns its size in bytes. */
    suspend fun exportSqlite(uri: Uri): Long = withContext(Dispatchers.IO) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Can't open file for writing")
        out.use { copyDatabase(it) }
    }

    /** Writes a gzipped copy of the whole database to [out] (for backups). Returns its size in bytes. */
    suspend fun snapshotGzip(out: java.io.File): Long = withContext(Dispatchers.IO) {
        java.util.zip.GZIPOutputStream(out.outputStream().buffered()).use { copyDatabase(it) }
        out.length()
    }

    /**
     * Writes a consistent copy of the live database to [out], even if a refresh stores a forecast meanwhile.
     * Android 11 on has SQLite's own snapshot (VACUUM INTO); older versions, or a phone without room for
     * the extra file, copy the database file while holding off other writes.
     */
    private fun copyDatabase(out: java.io.OutputStream): Long {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val copy = java.io.File.createTempFile("snapshot", ".db", context.cacheDir)
            try {
                val made = runCatching {
                    copy.delete()
                    db.openHelper.writableDatabase.execSQL("VACUUM INTO '${copy.path.replace("'", "''")}'")
                }.onFailure { android.util.Log.w("Export", "VACUUM INTO failed, copying the file instead", it) }.isSuccess
                if (made) return copy.inputStream().use { it.copyTo(out) }
            } finally {
                copy.delete()
            }
        }
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }
        val file = context.getDatabasePath(AppDatabase.NAME)
        return db.runInTransaction(java.util.concurrent.Callable { file.inputStream().use { it.copyTo(out) } })
    }

    /**
     * Runs [sql] and writes the result as gzipped CSV (header row first) to [out], for the web page.
     * BLOB columns are left out. Returns the number of data rows.
     */
    suspend fun queryCsvGz(sql: String, args: Array<Any?>, out: java.io.File): Int = withContext(Dispatchers.IO) {
        var rows = 0
        BufferedWriter(OutputStreamWriter(java.util.zip.GZIPOutputStream(out.outputStream().buffered(), 1 shl 16), Charsets.UTF_8)).use { w ->
            db.openHelper.readableDatabase.query(sql, args).use { c ->
                val cols = (0 until c.columnCount).filter { c.columnNames[it] != "body_gz" }
                w.write(cols.joinToString(",") { csv(c.columnNames[it]) })
                w.newLine()
                while (c.moveToNext()) {
                    cols.forEachIndexed { k, i ->
                        if (k > 0) w.write(",")
                        w.write(cell(c, i))
                    }
                    w.newLine()
                    rows++
                }
            }
        }
        rows
    }

    private fun cell(c: Cursor, i: Int): String = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> ""
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i).toString()
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).toString()
        Cursor.FIELD_TYPE_BLOB -> ""
        else -> csv(c.getString(i))
    }

    private fun csv(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
