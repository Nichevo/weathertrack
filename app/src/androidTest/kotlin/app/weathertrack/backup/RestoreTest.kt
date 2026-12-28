package app.weathertrack.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.weathertrack.core.backup.RestoreSwap
import app.weathertrack.data.db.AppDatabase
import app.weathertrack.data.db.PlaceEntity
import app.weathertrack.export.DataExporter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Restores a real backup over a real database on Android, the way the app does when it starts again. */
@RunWith(AndroidJUnit4::class)
class RestoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "restore-test.db"
    private val file get() = context.getDatabasePath(name)
    private val gz = File(context.cacheDir, "test-restore.db.gz")
    private var db: AppDatabase? = null

    private fun wipe() {
        db?.close()
        db = null
        context.deleteDatabase(name)
        RestoreSwap.cancel(file)
        RestoreSwap.forget(file)
        context.getSharedPreferences("restore-$name", Context.MODE_PRIVATE).edit().clear().commit()
        gz.delete()
    }

    @Before fun start() = wipe()
    @After fun clean() = wipe()

    private fun place(n: String) = PlaceEntity(name = n, region = null, country = null, countryCode = null, latitude = 0.0, longitude = 0.0, timezone = null)
    private fun names(d: AppDatabase) = runBlocking { d.placeDao().all().map { it.name }.sorted() }

    /** Starts the app's database again, as a restart does. */
    private fun reopen(): AppDatabase {
        db?.close()
        return Restore.open(context, name).also { db = it }
    }

    /** A database with place A in a backup, and A and B on the phone. */
    private fun backedUpThenChanged(): AppDatabase = runBlocking {
        val d = reopen()
        d.placeDao().insert(place("A"))
        DataExporter(context, d).snapshotGzip(gz)
        d.placeDao().insert(place("B"))
        d
    }

    @Test
    fun aRestoreReplacesTheDatabaseWhenTheAppStartsAgain() {
        val d = backedUpThenChanged()
        assertNull("no restore yet", Restore.note(context, name))
        val holds = Restore.stage(context, gz, "the test backup", name)
        assertTrue(holds, holds.startsWith("schema v${AppDatabase.VERSION}"))
        assertEquals("nothing changes until the app starts again", listOf("A", "B"), names(d))

        val restored = reopen()
        assertEquals(listOf("A"), names(restored))
        val note = Restore.note(context, name)!!
        assertTrue(note.ok)
        assertEquals("the test backup", note.what)
        assertTrue(note.canUndo)
        assertTrue("the web copy and the PC's record start again, once", Restore.takeForgetWeb(context, name))
        assertFalse(Restore.takeForgetWeb(context, name))
        // It is a working database: new rows go in and survive another start.
        runBlocking { restored.placeDao().insert(place("C")) }
        assertEquals(listOf("A", "C"), names(reopen()))
    }

    @Test
    fun aRestoreCanBeUndone() {
        backedUpThenChanged()
        Restore.stage(context, gz, "the test backup", name)
        assertEquals(listOf("A"), names(reopen()))
        assertTrue(Restore.stageUndo(context, name))
        assertEquals("what was written just before the restore is back too", listOf("A", "B"), names(reopen()))
        assertEquals(Restore.BEFORE, Restore.note(context, name)!!.what)
        // And back again to the backup.
        assertTrue(Restore.stageUndo(context, name))
        assertEquals(listOf("A"), names(reopen()))
    }

    @Test
    fun aBackupThatIsNotADatabaseIsRefusedAndNothingChanges() {
        val d = backedUpThenChanged()
        gz.writeBytes(ByteArray(2000) { 7 })
        val r = runCatching { Restore.stage(context, gz, "a broken file", name) }
        assertTrue(r.exceptionOrNull()?.message.orEmpty(), r.exceptionOrNull()?.message.orEmpty().startsWith("a broken file doesn't restore"))
        assertFalse(RestoreSwap.waiting(file).exists())
        assertEquals(listOf("A", "B"), names(d))
        assertEquals(listOf("A", "B"), names(reopen()))
    }

    @Test
    fun aRestoreThatWontOpenPutsBackWhatWasThere() {
        backedUpThenChanged()
        db?.close()
        db = null
        // Past the check somehow: a file that isn't a database, waiting to be put in place.
        RestoreSwap.stage(file, ByteArray(8192) { 7 }.inputStream())
        val d = reopen()
        assertEquals(listOf("A", "B"), names(d))
        val note = Restore.note(context, name)!!
        assertFalse(note.ok)
        assertTrue(note.message, note.message.endsWith("Everything is as it was before."))
        assertFalse(note.canUndo)
        assertFalse(Restore.takeForgetWeb(context, name))
    }
}
