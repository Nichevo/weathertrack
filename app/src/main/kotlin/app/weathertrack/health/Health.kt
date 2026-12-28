package app.weathertrack.health

import android.content.Context
import app.weathertrack.backup.DropboxBackup
import app.weathertrack.core.health.HealthCheck
import app.weathertrack.core.health.HealthInput
import app.weathertrack.core.health.HealthKind
import app.weathertrack.core.health.HealthProblem
import app.weathertrack.notify.Notifier
import app.weathertrack.pc.PcSync
import app.weathertrack.settings.SettingsRepository
import app.weathertrack.websync.WebSync

/**
 * Says when the weekly backup, Sync to web or the PC's recording hasn't worked for some days (see
 * [HealthCheck]): a card on Today, and one notification for each until it works again.
 */
class Health(
    private val context: Context,
    private val backup: DropboxBackup,
    private val webSync: WebSync,
    private val pc: PcSync,
    private val settings: SettingsRepository,
) {
    private val prefs = context.getSharedPreferences("health", Context.MODE_PRIVATE)

    /** What is wrong now. Also remembers when each thing was first seen switched on, and forgets what has cleared. */
    @Synchronized
    fun check(now: Long = System.currentTimeMillis()): List<HealthProblem> {
        val dropbox = backup.status()
        val cfg = settings.current
        val web = webSync.lastWorked()
        val input = HealthInput(
            now = now, connected = dropbox.connected, signInEnded = dropbox.signInEnded,
            backupWeekly = cfg.backupWeekly, lastBackupAt = dropbox.lastAtMs,
            backupError = dropbox.lastResult?.takeIf { it.startsWith("Failed") },
            webSync = cfg.webSync, lastWebNowAt = web.nowAtMs, lastWebDataAt = web.dataAtMs, webError = web.error,
            pc = pc.status(),
            since = HealthKind.values().mapNotNull { k -> prefs.getLong(SINCE + k.name, 0L).takeIf { it in 1..now }?.let { k to it } }.toMap(),
        )
        val watched = HealthCheck.watched(input)
        val problems = HealthCheck.problems(input)
        val edit = prefs.edit()
        for (k in HealthKind.values()) {
            if (k !in watched) edit.remove(SINCE + k.name) else if (k !in input.since) edit.putLong(SINCE + k.name, now)
            if (problems.none { it.kind == k }) edit.remove(TOLD + k.name).remove(HIDDEN + k.name)
        }
        edit.apply()
        return problems
    }

    /** The problems for Today's card: those not dismissed. A dismissed one comes back if it clears and happens again. */
    fun shown(): List<HealthProblem> = check().filterNot { prefs.getBoolean(HIDDEN + it.kind.name, false) }

    fun hide(kind: HealthKind) = prefs.edit().putBoolean(HIDDEN + kind.name, true).apply()

    /** One notification for each new problem. The sign-in ending has its own, sent the moment it happens. */
    fun tell() {
        for (p in check()) {
            if (p.kind == HealthKind.SIGN_IN || prefs.getBoolean(TOLD + p.kind.name, false)) continue
            if (!Notifier.canNotify(context)) continue
            Notifier.show(context, 601 + p.kind.ordinal, Notifier.CHANNEL_ALERTS, p.title, p.text)
            prefs.edit().putBoolean(TOLD + p.kind.name, true).apply()
        }
    }

    private companion object {
        const val SINCE = "since_"
        const val TOLD = "told_"
        const val HIDDEN = "hidden_"
    }
}
