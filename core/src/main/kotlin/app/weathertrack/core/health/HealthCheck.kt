package app.weathertrack.core.health

import app.weathertrack.core.pc.PcStatus

/** The things that run by themselves in the background, and can stop without anyone noticing. */
enum class HealthKind { SIGN_IN, BACKUP, WEB, PC }

data class HealthProblem(val kind: HealthKind, val title: String, val text: String)

/**
 * What is switched on and when each last worked (epoch ms, 0 for never). [since] is when each kind was
 * first seen switched on, so something that has never worked is counted from then and something that
 * was just turned on isn't called late.
 */
data class HealthInput(
    val now: Long,
    val connected: Boolean,
    val signInEnded: Boolean,
    val backupWeekly: Boolean,
    val lastBackupAt: Long,
    /** The last backup's result if it failed. */
    val backupError: String? = null,
    val webSync: Boolean = false,
    /** The last time today's summary went up, and the last time a data sync ended well. */
    val lastWebNowAt: Long = 0,
    val lastWebDataAt: Long = 0,
    val webError: String? = null,
    val pc: PcStatus? = null,
    val since: Map<HealthKind, Long> = emptyMap(),
)

/**
 * Notices a weekly backup, Sync to web or the PC's recording that hasn't worked for some days. Each of
 * them fails quietly: backups were refused for seven releases before anyone saw it.
 */
object HealthCheck {
    private const val DAY_MS = 86_400_000L
    /** Backups are weekly, so this is one missed and a few days' grace. */
    const val BACKUP_MS = 10 * DAY_MS
    /** Sync to web sends something after every refresh on Wi-Fi; a long weekend away from Wi-Fi is fine. */
    const val WEB_MS = 3 * DAY_MS
    /** The PC records hourly while it is awake. */
    const val PC_MS = 3 * DAY_MS

    /** The kinds that are switched on, and so are watched. */
    fun watched(i: HealthInput): Set<HealthKind> = buildSet {
        if (i.signInEnded) add(HealthKind.SIGN_IN)
        if (i.connected && i.backupWeekly) add(HealthKind.BACKUP)
        if (i.connected && i.webSync) add(HealthKind.WEB)
        if (i.connected && i.pc?.active == true) add(HealthKind.PC)
    }

    fun problems(i: HealthInput): List<HealthProblem> {
        val on = watched(i)
        /** Whole days since it worked (or since it was switched on), if that is longer than [limit]. */
        fun late(kind: HealthKind, last: Long, limit: Long): Long? {
            if (kind !in on) return null
            // Not seen switched on before: it starts counting now.
            val from = maxOf(last, i.since[kind] ?: i.now)
            val gap = i.now - from
            return if (gap > limit) gap / DAY_MS else null
        }
        fun why(error: String?) = error?.removePrefix("Failed: ")?.trim()?.takeIf { it.isNotEmpty() }?.let { " The last try said: $it." } ?: ""
        return buildList {
            if (HealthKind.SIGN_IN in on) add(HealthProblem(
                HealthKind.SIGN_IN, "Dropbox sign-in has ended",
                "Backups and Sync to web have stopped. Connect Dropbox again in Settings to restart them.",
            ))
            late(HealthKind.BACKUP, i.lastBackupAt, BACKUP_MS)?.let { days ->
                add(HealthProblem(
                    HealthKind.BACKUP,
                    if (i.lastBackupAt > 0) "No backup for $days days" else "The weekly backup hasn't worked yet",
                    "The weekly backup to Dropbox needs Wi-Fi and a battery that isn't low.${why(i.backupError)} " +
                        "Try Back up now in Settings.",
                ))
            }
            // Either half can stop by itself: the summary after each refresh, or the daily data.
            val web = listOfNotNull(late(HealthKind.WEB, i.lastWebNowAt, WEB_MS), late(HealthKind.WEB, i.lastWebDataAt, WEB_MS)).maxOrNull()
            web?.let { days ->
                add(HealthProblem(
                    HealthKind.WEB, "Sync to web hasn't worked for $days days",
                    "The web page and the Windows app are showing old weather. It only sends on Wi-Fi.${why(i.webError)} " +
                        "Try Sync now in Settings.",
                ))
            }
            late(HealthKind.PC, i.pc?.lastAt ?: 0L, PC_MS)?.let { days ->
                add(HealthProblem(
                    HealthKind.PC, "Your PC hasn't recorded for $days days",
                    "This phone is fetching every place itself meanwhile. If the PC should be recording, open WeatherTrack on it and check Settings.",
                ))
            }
        }
    }
}
