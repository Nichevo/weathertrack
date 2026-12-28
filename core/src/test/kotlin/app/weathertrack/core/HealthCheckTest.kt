package app.weathertrack.core

import app.weathertrack.core.health.HealthCheck
import app.weathertrack.core.health.HealthInput
import app.weathertrack.core.health.HealthKind
import app.weathertrack.core.pc.PcPlace
import app.weathertrack.core.pc.PcStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthCheckTest {
    private val day = 86_400_000L
    private val now = 1_798_412_656_000L
    private val longAgo = now - 400 * day
    private val all = HealthKind.values().associateWith { longAgo }
    private fun input(
        backupAt: Long = now - day, webNowAt: Long = now - 3600_000L, webDataAt: Long = now - day, pcAt: Long? = null,
        connected: Boolean = true, ended: Boolean = false, weekly: Boolean = true, web: Boolean = true,
        since: Map<HealthKind, Long> = all, backupError: String? = null, pcActive: Boolean = true,
    ) = HealthInput(
        now, connected, ended, weekly, backupAt, backupError, web, webNowAt, webDataAt, null,
        pcAt?.let { PcStatus(pcActive, listOf(PcPlace(2, -12.0, 170.0, true, it))) }, since,
    )
    private fun kinds(i: HealthInput) = HealthCheck.problems(i).map { it.kind }

    @Test fun nothingToSayWhileEverythingWorks() {
        assertEquals(emptyList<HealthKind>(), kinds(input(pcAt = now - 3600_000L)))
        assertEquals("a backup a week old is on time", emptyList<HealthKind>(), kinds(input(backupAt = now - 8 * day)))
        assertEquals("a weekend away from Wi-Fi", emptyList<HealthKind>(), kinds(input(webNowAt = now - 2 * day, webDataAt = now - 2 * day)))
        assertEquals("the PC was off for the weekend", emptyList<HealthKind>(), kinds(input(pcAt = now - 2 * day)))
    }

    @Test fun saysWhatStoppedAndForHowLong() {
        val backup = HealthCheck.problems(input(backupAt = now - 12 * day, backupError = "Failed: no space left")).single()
        assertEquals(HealthKind.BACKUP, backup.kind)
        assertEquals("No backup for 12 days", backup.title)
        assertTrue(backup.text, "The last try said: no space left." in backup.text)
        assertEquals("Sync to web hasn't worked for 4 days", HealthCheck.problems(input(webNowAt = now - 4 * day)).single().title)
        assertEquals("the daily data stopped, the summary didn't", listOf(HealthKind.WEB), kinds(input(webDataAt = now - 5 * day)))
        assertEquals("Your PC hasn't recorded for 5 days", HealthCheck.problems(input(pcAt = now - 5 * day)).single().title)
        assertEquals(listOf(HealthKind.BACKUP, HealthKind.WEB, HealthKind.PC), kinds(input(now - 30 * day, now - 30 * day, now - 30 * day, now - 30 * day)))
    }

    @Test fun somethingThatNeverWorkedCountsFromWhenItWasSwitchedOn() {
        assertEquals(listOf(HealthKind.BACKUP), kinds(input(backupAt = 0)))
        assertEquals("The weekly backup hasn't worked yet", HealthCheck.problems(input(backupAt = 0)).single().title)
        assertEquals("switched on yesterday", emptyList<HealthKind>(), kinds(input(backupAt = 0, since = all + (HealthKind.BACKUP to now - day))))
        assertEquals("switched on again after a year off", emptyList<HealthKind>(), kinds(input(backupAt = longAgo, since = all + (HealthKind.BACKUP to now - day))))
        assertEquals("first seen just now", emptyList<HealthKind>(), kinds(input(backupAt = 0, webNowAt = 0, webDataAt = 0, pcAt = 0, since = emptyMap())))
    }

    @Test fun onlyWatchesWhatIsSwitchedOn() {
        val old = now - 60 * day
        assertEquals(emptyList<HealthKind>(), kinds(input(old, old, old, old, connected = false)))
        assertEquals(emptyList<HealthKind>(), kinds(input(old, old, old, old, weekly = false, web = false, pcActive = false)))
        assertEquals("the sign-in ending explains the rest", listOf(HealthKind.SIGN_IN), kinds(input(old, old, old, old, connected = false, ended = true)))
        assertEquals(setOf(HealthKind.BACKUP, HealthKind.WEB), HealthCheck.watched(input()))
        assertEquals(setOf(HealthKind.BACKUP, HealthKind.WEB, HealthKind.PC), HealthCheck.watched(input(pcAt = now)))
    }
}
