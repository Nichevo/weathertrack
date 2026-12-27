package app.weathertrack.pc

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.weathertrack.backup.DropboxBackup
import app.weathertrack.data.db.AppDatabase
import app.weathertrack.data.db.SourceHourEntity
import app.weathertrack.export.DataExporter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Adds the PC's rows to a real database, next to the phone's own. */
@RunWith(AndroidJUnit4::class)
class PcSyncTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val pc = PcSync(context, db, DropboxBackup(context, DataExporter(context, db)), unmetered = { true })
    private val hour = 3600L
    private val now = 1_798_412_656L
    private val time = now / hour * hour + 5 * hour

    @After fun close() = db.close()

    private fun count(table: String): Long = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getLong(0) }

    @Test
    fun theSameFileTwiceAddsNothingAndThePhonesRowsStay() = runBlocking {
        db.sourceHourDao().insertAll(listOf(SourceHourEntity(placeId = 2, source = "gfs_seamless", issuedAt = now, time = time, temperature = 9.0, precipitation = 0.0, rainChance = 5.0)))
        val head = "id,place_id,source,issued_at,time,temperature,precipitation,rain_chance,wind_speed,cloud_cover"
        val first = listOf(head, "-10,2,gfs_seamless,$now,$time,11.5,,70,,")
        pc.store("source_hour", first.asSequence(), now)
        pc.store("source_hour", (first + "-11,2,gfs_seamless,${now + hour},$time,12,0.2,70,3,50").asSequence(), now)
        val rows = db.sourceHourDao().between(2, time, time).sortedBy { it.id }
        assertEquals(listOf(-11L to 12.0, -10L to 11.5, 1L to 9.0), rows.map { it.id to it.temperature })
        assertEquals("the PC's latest counts as fetched", now + hour, db.sourceHourDao().lastIssued(2, "gfs_seamless"))
        // The phone goes on numbering its own rows upwards.
        db.sourceHourDao().insertAll(listOf(rows.last().copy(id = 0)))
        assertTrue(db.sourceHourDao().between(2, time, time).maxOf { it.id } == 2L)
    }

    @Test
    fun forecastsAreAddedOnce() = runBlocking {
        val csv = listOf(
            "pull_id,place_id,issued_at,valid_time,lead_hours,temperature,apparent_temperature,precipitation_probability,precipitation,weather_code,wind_speed,wind_gusts," +
                "wind_direction,uv_index,cloud_cover,humidity,cloud_cover_low,cloud_cover_mid,cloud_cover_high",
            "-20,2,$now,$time,5,11,10,40,0.1,61,5,9,180,1,80,70,50,20,10",
            "-20,2,$now,${time + hour},6,11,10,,,,5,9,180,1,80,70,,,",
            "-20,2,$now,${time + 60 * hour},65,11,10,40,0.1,61,5,9,180,1,80,70,50,20,10",
        )
        repeat(2) { pc.store("forecast_hour", csv.asSequence(), now) }
        assertEquals(2, count("forecast_hour"))
        val rows = db.forecastCheckDao().issuedNearTerm(2, now, time + 100 * hour)
        assertEquals(listOf(61, null), rows.sortedBy { it.validTime }.map { it.weatherCode })
    }
}
