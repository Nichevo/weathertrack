package app.weathertrack.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.weathertrack.data.db.AppDatabase
import app.weathertrack.data.db.PlaceEntity
import app.weathertrack.data.db.RawPullEntity
import app.weathertrack.export.DataExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64
import java.util.Random

/** Makes real copies of a real database on Android and checks them, as a backup does before uploading. */
@RunWith(AndroidJUnit4::class)
class BackupCheckTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var exporter: DataExporter
    private val gz = File(context.cacheDir, "test-backup.db.gz")

    @Before
    fun fill() = runBlocking {
        context.deleteDatabase(AppDatabase.NAME)
        db = AppDatabase.create(context)
        exporter = DataExporter(context, db)
        db.placeDao().insert(PlaceEntity(name = "Test", region = null, country = null, countryCode = null, latitude = 0.0, longitude = 0.0, timezone = null))
        // About 40 MB that doesn't compress much, so unpacking and checking take a realistic time.
        val random = Random(1)
        repeat(PULLS) {
            val body = Base64.getEncoder().encodeToString(ByteArray(300_000).also(random::nextBytes))
            db.rawPullDao().insert(
                RawPullEntity(source = "test", endpoint = "forecast", placeId = null, latitude = null, longitude = null, url = "",
                    fetchedAt = it.toLong(), httpStatus = 200, durationMs = 1, trigger = "test", body = body),
            )
        }
    }

    @After
    fun clean() {
        db.close()
        context.deleteDatabase(AppDatabase.NAME)
        gz.delete()
    }

    @Test
    fun aBackupPassesItsCheck() = runBlocking {
        exporter.snapshotGzip(gz)
        repeat(2) {
            val v = BackupCheck.verify(context, gz)
            assertTrue(v.message, v.ok)
            assertEquals(PULLS.toLong(), v.counts["raw_pull"])
        }
    }

    @Test
    fun checksRunningTogetherDontDisturbEachOther() = runBlocking {
        exporter.snapshotGzip(gz)
        val all = List(4) { n ->
            async(Dispatchers.IO) { delay(n * 150L); BackupCheck.verify(context, gz) }
        }.awaitAll()
        assertTrue(all.joinToString("\n") { it.message }, all.all { it.ok })
    }

    @Test
    fun aDamagedCopyIsRefused() = runBlocking {
        exporter.snapshotGzip(gz)
        val whole = java.util.zip.GZIPInputStream(gz.inputStream()).use { it.readBytes() }
        // Keep the header page, spoil the ones after it.
        for (i in 4096 until minOf(whole.size, 400_000)) whole[i] = 0x5A
        java.util.zip.GZIPOutputStream(gz.outputStream()).use { it.write(whole) }
        val v = BackupCheck.verify(context, gz)
        println("Damaged copy: ${v.message}")
        assertFalse(v.ok)
        assertFalse(v.message, v.message.contains("doesn't exist"))
    }

    private companion object { const val PULLS = 100 }
}
