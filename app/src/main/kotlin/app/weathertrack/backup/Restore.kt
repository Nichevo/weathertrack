package app.weathertrack.backup

import android.content.Context
import android.content.Intent
import android.util.Log
import app.weathertrack.core.backup.RestoreSwap
import app.weathertrack.data.db.AppDatabase
import java.io.File
import java.util.zip.GZIPInputStream

/** A backup in Dropbox that can be restored. [daily] is the copy Sync to web sends, the others are the weekly ones. */
data class BackupFile(val name: String, val path: String, val bytes: Long, val modifiedMs: Long, val daily: Boolean = false)

/** How the last restore went, for Settings. */
data class RestoreNote(val atMs: Long, val what: String, val ok: Boolean, val message: String, val canUndo: Boolean, val undoUntilMs: Long)

/**
 * Replaces this phone's database with a backup. The database can't be swapped while the app has it
 * open, so [stage] checks the backup and leaves it beside the database, [restart] starts the app again,
 * and [open] puts it in place before anything reads the database. What was there before is kept for
 * [UNDO_DAYS] days: it comes back by itself if the restored one won't open, or with [stageUndo].
 */
object Restore {
    private const val TAG = "Restore"
    private const val PREFS = "restore"
    private const val WAITING = "waiting"
    private const val AT = "at"
    private const val WHAT = "what"
    private const val OK = "ok"
    private const val MESSAGE = "message"
    private const val PENDING_FORGET = "forget_web"
    const val UNDO_DAYS = 7L
    private const val UNDO_MS = UNDO_DAYS * 86_400_000L
    /** What an undo is called in [RestoreNote.what]. */
    const val BEFORE = "what was here before the restore"

    private fun prefs(context: Context, name: String) =
        context.getSharedPreferences(if (name == AppDatabase.NAME) PREFS else "$PREFS-$name", Context.MODE_PRIVATE)

    /**
     * Opens the database, first putting a waiting restore in place. Called once when the app starts,
     * before anything else uses the database.
     */
    fun open(context: Context, name: String = AppDatabase.NAME): AppDatabase {
        val file = context.getDatabasePath(name)
        val prefs = prefs(context, name)
        val now = System.currentTimeMillis()
        val swapped = runCatching { RestoreSwap.apply(file) }.onFailure { Log.w(TAG, "Couldn't put the restore in place", it) }.getOrDefault(false)
        if (!swapped) {
            // The copy from before an old restore has had its week.
            if (RestoreSwap.before(file).exists() && now - prefs.getLong(AT, 0L) !in 0 until UNDO_MS) RestoreSwap.forget(file)
            return AppDatabase.create(context, name)
        }
        val what = prefs.getString(WAITING, null) ?: "a backup"
        val db = AppDatabase.create(context, name)
        // Opening it runs any upgrade and Room's own check. A damaged file is replaced by an empty one, which has no places.
        val opened = runCatching {
            db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM place").use { c -> c.moveToFirst() && c.getLong(0) > 0 }
        }.onFailure { Log.w(TAG, "The restored database wouldn't open", it) }
        val edit = prefs.edit().remove(WAITING).putLong(AT, now).putString(WHAT, what)
        if (opened.getOrDefault(false)) {
            edit.putBoolean(OK, true).putString(MESSAGE, "").putBoolean(PENDING_FORGET, true).commit()
            if (name == AppDatabase.NAME) forgetSyncTimes(context)
            return db
        }
        runCatching { db.close() }
        val back = runCatching { RestoreSwap.rollBack(file) }.getOrDefault(false)
        val why = opened.exceptionOrNull()?.message ?: "it had no places in it"
        edit.putBoolean(OK, false)
            .putString(MESSAGE, "It wouldn't open ($why). " + if (back) "Everything is as it was before." else "There was nothing here before to put back.")
            .commit()
        return AppDatabase.create(context, name)
    }

    /**
     * The repositories remember when they last fetched each place and skip a place fetched recently. The
     * restored database is older than that, so they start again and fill the days since the backup.
     */
    private fun forgetSyncTimes(context: Context) {
        for (store in listOf("history", "climate", "forecast_check")) {
            val p = context.getSharedPreferences(store, Context.MODE_PRIVATE)
            val edit = p.edit()
            p.all.keys.filter { it.startsWith("synced_") }.forEach { edit.remove(it) }
            edit.apply()
        }
    }

    /**
     * True once after a restore: what was sent to Dropbox for the web page, and what was brought in from
     * the PC, no longer matches this database, so both start again.
     */
    fun takeForgetWeb(context: Context, name: String = AppDatabase.NAME): Boolean {
        val prefs = prefs(context, name)
        if (!prefs.getBoolean(PENDING_FORGET, false)) return false
        prefs.edit().remove(PENDING_FORGET).apply()
        return true
    }

    /**
     * Checks the downloaded backup [gz] and leaves it ready for the next start. Nothing changes until then.
     * Returns what the backup holds. Throws with the reason if it wouldn't restore.
     */
    fun stage(context: Context, gz: File, what: String, name: String = AppDatabase.NAME): String {
        val check = BackupCheck.verify(context, gz)
        if (!check.ok) error("$what doesn't restore: ${check.message}")
        val file = context.getDatabasePath(name)
        GZIPInputStream(gz.inputStream().buffered()).use { RestoreSwap.stage(file, it) }
        // Written before returning: the app is about to be closed.
        prefs(context, name).edit().putString(WAITING, what).commit()
        return check.message
    }

    /** Leaves the database from before the last restore ready for the next start. False if it is no longer kept. */
    fun stageUndo(context: Context, name: String = AppDatabase.NAME): Boolean {
        val ok = RestoreSwap.stageUndo(context.getDatabasePath(name))
        if (ok) prefs(context, name).edit().putString(WAITING, BEFORE).commit()
        return ok
    }

    fun note(context: Context, name: String = AppDatabase.NAME): RestoreNote? {
        val prefs = prefs(context, name)
        val at = prefs.getLong(AT, 0L)
        if (at <= 0) return null
        val ok = prefs.getBoolean(OK, false)
        return RestoreNote(
            at, prefs.getString(WHAT, null) ?: "a backup", ok, prefs.getString(MESSAGE, null).orEmpty(),
            canUndo = ok && RestoreSwap.before(context.getDatabasePath(name)).isFile && System.currentTimeMillis() - at in 0 until UNDO_MS,
            undoUntilMs = at + UNDO_MS,
        )
    }

    /** Closes the app and opens it again, so [open] runs. If Android doesn't reopen it, the next start does the same. */
    fun restart(context: Context) {
        runCatching {
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            launch?.component?.let { context.startActivity(Intent.makeRestartActivityTask(it)) }
        }.onFailure { Log.w(TAG, "Couldn't reopen the app", it) }
        Runtime.getRuntime().exit(0)
    }
}
