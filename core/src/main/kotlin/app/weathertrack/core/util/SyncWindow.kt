package app.weathertrack.core.util

import java.time.Instant
import java.time.ZoneOffset

/** Which part files "Sync to web" has to look at again. */
object SyncWindow {
    /** Re-checked before the last complete sync, for rows stored while it ran. */
    const val MARGIN_S = 86_400L

    /**
     * Start (epoch seconds) of the rows to re-check after a complete sync at [lastComplete]. It is always
     * the start of a whole UTC day, or month if [byMonth]: a part counted from its middle would look
     * smaller than the copy already sent and be skipped.
     */
    fun recheckFrom(lastComplete: Long, byMonth: Boolean): Long {
        val day = Instant.ofEpochSecond(lastComplete - MARGIN_S).atZone(ZoneOffset.UTC).toLocalDate()
        return (if (byMonth) day.withDayOfMonth(1) else day).atStartOfDay().toEpochSecond(ZoneOffset.UTC)
    }

    /**
     * Days of history to fetch for a place last synced [lastSync] (epoch seconds; 0 for never): enough to
     * reach back past the last sync, between [min] and [max].
     */
    fun daysSince(lastSync: Long, now: Long, min: Int, max: Int): Int =
        if (lastSync <= 0) max else ((now - lastSync) / 86_400 + 2).coerceIn(min.toLong(), max.toLong()).toInt()
}
