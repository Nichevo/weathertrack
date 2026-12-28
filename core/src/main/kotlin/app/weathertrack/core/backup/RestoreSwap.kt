package app.weathertrack.core.backup

import java.io.File
import java.io.InputStream

/**
 * Swaps the app's database file for a restored one. The database can't be replaced while it is open, so
 * a restore is first written beside it ([stage]) and put in place the next time the app starts, before
 * anything opens the database ([apply]). What was there is kept beside it, so a restore that won't open
 * is put back ([rollBack]) and one the user regrets can be undone ([stageUndo]).
 *
 * SQLite keeps recent writes in files next to the database (-wal, -shm, -journal). They belong to one
 * database only, so each move takes them along and never leaves one behind for another to pick up.
 */
object RestoreSwap {
    private val SIDES = listOf("", "-wal", "-shm", "-journal")

    /** The restored database waiting to be put in place. */
    fun waiting(db: File) = File(db.path + ".restore")

    /** What was the database before the last restore. */
    fun before(db: File) = File(db.path + ".before-restore")

    private fun set(f: File) = SIDES.map { File(f.path + it) }
    private fun clear(f: File) = set(f).forEach { it.delete() }

    /** Moves a database and its side files. Nothing is left under the old name, whatever happens. */
    private fun move(from: File, to: File): Boolean {
        clear(to)
        if (!from.renameTo(to)) return false
        SIDES.drop(1).forEach { side ->
            val f = File(from.path + side)
            if (f.exists() && !f.renameTo(File(to.path + side))) f.delete()
        }
        return true
    }

    /** Writes [content] as the waiting restore. It only counts once it is complete. Returns its size. */
    fun stage(db: File, content: InputStream): Long {
        val part = File(db.path + ".restore-part")
        try {
            clear(waiting(db))
            db.parentFile?.mkdirs()
            part.outputStream().use { content.copyTo(it) }
            if (part.length() == 0L) throw java.io.IOException("The backup is empty")
            if (!part.renameTo(waiting(db))) throw java.io.IOException("Couldn't save the backup beside the database")
            return waiting(db).length()
        } finally {
            part.delete()
        }
    }

    /** Makes the database from before the last restore the waiting one. False if there is none. */
    fun stageUndo(db: File): Boolean = before(db).isFile && move(before(db), waiting(db))

    fun cancel(db: File) = clear(waiting(db))

    /**
     * Puts a waiting restore in place and keeps the database it replaces. True if one was put in place.
     * If the swap can't be finished, the database is left as it was.
     */
    fun apply(db: File): Boolean {
        File(db.path + ".restore-part").delete()
        val next = waiting(db)
        if (!next.isFile) return false
        if (db.exists() && !move(db, before(db))) return false
        if (move(next, db)) return true
        rollBack(db)
        return false
    }

    /** Puts back the database from before the restore, in place of one that wouldn't open. */
    fun rollBack(db: File): Boolean {
        clear(db)
        return before(db).isFile && move(before(db), db)
    }

    /** Deletes the copy from before the restore. */
    fun forget(db: File) = clear(before(db))
}
