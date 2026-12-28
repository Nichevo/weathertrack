package app.weathertrack.core

import app.weathertrack.core.backup.RestoreSwap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RestoreSwapTest {
    @get:Rule val tmp = TemporaryFolder()
    private val db by lazy { File(tmp.root, "databases/weather.db") }
    private fun side(s: String) = File(db.path + s)
    private fun live(main: String, wal: String? = null) {
        db.parentFile.mkdirs()
        db.writeText(main)
        if (wal != null) { side("-wal").writeText(wal); side("-shm").writeText("shm") } else { side("-wal").delete(); side("-shm").delete() }
    }
    private fun names() = db.parentFile.list().orEmpty().sorted()

    @Test fun nothingWaitingChangesNothing() {
        live("now", "recent")
        assertFalse(RestoreSwap.apply(db))
        assertEquals("now", db.readText())
        assertEquals("recent", side("-wal").readText())
    }

    @Test fun aRestoreReplacesTheDatabaseAndItsRecentWrites() {
        live("now", "recent")
        assertEquals(6L, RestoreSwap.stage(db, "backup".byteInputStream()))
        assertEquals("staging alone changes nothing", "now", db.readText())
        assertTrue(RestoreSwap.apply(db))
        assertEquals("backup", db.readText())
        // The old database's recent writes must not be read into the restored one.
        assertFalse(side("-wal").exists())
        assertFalse(side("-shm").exists())
        assertEquals("now", RestoreSwap.before(db).readText())
        assertEquals("recent", File(RestoreSwap.before(db).path + "-wal").readText())
        assertFalse("only once", RestoreSwap.apply(db))
    }

    @Test fun aRestoreThatWontOpenIsPutBack() {
        live("now", "recent")
        RestoreSwap.stage(db, "broken".byteInputStream())
        RestoreSwap.apply(db)
        side("-wal").writeText("made while trying to open it")
        assertTrue(RestoreSwap.rollBack(db))
        assertEquals("now", db.readText())
        assertEquals("recent", side("-wal").readText())
        assertEquals(listOf("weather.db", "weather.db-shm", "weather.db-wal"), names())
    }

    @Test fun aRestoreCanBeUndoneAndThatCanBeUndoneToo() {
        live("now", "recent")
        RestoreSwap.stage(db, "backup".byteInputStream())
        RestoreSwap.apply(db)
        side("-wal").writeText("since the restore")
        assertTrue(RestoreSwap.stageUndo(db))
        assertTrue(RestoreSwap.apply(db))
        assertEquals("now", db.readText())
        assertEquals("recent", side("-wal").readText())
        assertEquals("backup", RestoreSwap.before(db).readText())
        assertEquals("since the restore", File(RestoreSwap.before(db).path + "-wal").readText())
        RestoreSwap.forget(db)
        assertEquals(listOf("weather.db", "weather.db-shm", "weather.db-wal"), names())
        assertFalse("nothing left to undo", RestoreSwap.stageUndo(db))
    }

    @Test fun aSecondRestoreKeepsOnlyTheLatestEarlierCopy() {
        live("first")
        RestoreSwap.stage(db, "second".byteInputStream()); RestoreSwap.apply(db)
        side("-wal").writeText("w2")
        RestoreSwap.stage(db, "third".byteInputStream()); RestoreSwap.apply(db)
        assertEquals("third", db.readText())
        assertEquals("second", RestoreSwap.before(db).readText())
        assertEquals("w2", File(RestoreSwap.before(db).path + "-wal").readText())
        assertEquals(listOf("weather.db", "weather.db.before-restore", "weather.db.before-restore-wal"), names())
    }

    @Test fun aHalfWrittenOrEmptyRestoreNeverCounts() {
        live("now")
        File(db.path + ".restore-part").writeText("half")
        assertFalse(RestoreSwap.apply(db))
        assertEquals(listOf("weather.db"), names())
        assertTrue(runCatching { RestoreSwap.stage(db, "".byteInputStream()) }.isFailure)
        assertFalse(RestoreSwap.apply(db))
        RestoreSwap.stage(db, "backup".byteInputStream())
        RestoreSwap.cancel(db)
        assertFalse(RestoreSwap.apply(db))
        assertEquals("now", db.readText())
    }

    @Test fun aRestoreOnAPhoneWithNoDatabaseYet() {
        RestoreSwap.stage(db, "backup".byteInputStream())
        assertTrue(RestoreSwap.apply(db))
        assertEquals(listOf("weather.db"), names())
        assertFalse(RestoreSwap.stageUndo(db))
    }
}
